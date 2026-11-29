package ru.samokhin.voicekey;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;

/**
 * Офлайн-распознавание Whisper по кнопке в карточке.
 *
 * base q5_1 (~57 МБ) — в APK, small q5_1 (~181 МБ) — скачивается отдельно.
 * Перед подачей в Whisper аудио проходит энергетический VAD (Vad.trim).
 * Работает в foreground-сервисе dataSync: realme UI не усыпит, есть отмена.
 */
public class WhisperService extends Service {

    public static final String ACTION_START = "ru.samokhin.voicekey.WHISPER_START";
    public static final String ACTION_CANCEL = "ru.samokhin.voicekey.WHISPER_CANCEL";
    public static final String EXTRA_REL = "rel";
    public static final String EXTRA_MODEL = "model";

    private static final String TAG = "WhisperService";
    private static final String CHANNEL = "ai2sound_whisper";
    private static final int NOTIF_ID = 97;
    private static final int NOTIF_DONE = 98;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean cancelled = false;
    private Thread worker;
    private Whisper whisper;
    private String currentRel;
    private String currentModel;

    public static void start(Context ctx, String rel, String model) {
        Intent i = new Intent(ctx, WhisperService.class);
        i.setAction(ACTION_START);
        i.putExtra(EXTRA_REL, rel);
        i.putExtra(EXTRA_MODEL, model);
        try {
            ctx.startForegroundService(i);
        } catch (Exception e) {
            Log.w(TAG, "start: " + e);
            Diag.fail(ctx, "Whisper не запустился: " + e.getClass().getSimpleName());
        }
    }

    public static void cancel(Context ctx) {
        Intent i = new Intent(ctx, WhisperService.class);
        i.setAction(ACTION_CANCEL);
        try {
            ctx.startService(i);
        } catch (Exception ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_CANCEL.equals(action)) {
            cancelled = true;
            Whisper w = whisper;
            if (w != null) {
                w.cancel();
            }
            update("Отмена…", true);
            return START_NOT_STICKY;
        }
        currentRel = intent == null ? null : intent.getStringExtra(EXTRA_REL);
        currentModel = intent == null ? WhisperModels.BASE : intent.getStringExtra(EXTRA_MODEL);
        if (currentModel == null || currentModel.isEmpty()) {
            currentModel = WhisperModels.BASE;
        }
        startForeground(NOTIF_ID, notification("Готовлю распознавание…", true));
        if (worker != null && worker.isAlive()) {
            return START_NOT_STICKY;
        }
        cancelled = false;
        worker = new Thread(this::run, "whisper");
        worker.start();
        return START_NOT_STICKY;
    }

    private void run() {
        final String rel = currentRel;
        final String model = currentModel;
        long started = System.currentTimeMillis();
        try {
            if (rel == null) {
                throw new IllegalStateException("не указана запись");
            }
            SessionStore.Session session = null;
            for (SessionStore.Session s : SessionStore.list(this)) {
                if (s.rel.equals(rel)) {
                    session = s;
                    break;
                }
            }
            if (session == null || session.audio() == null) {
                throw new IllegalStateException("в записи нет аудио");
            }

            File modelFile;
            if (WhisperModels.BASE.equals(model)) {
                update("Распаковка модели base…", true);
                modelFile = WhisperModels.ensureBase(this);
            } else {
                modelFile = WhisperModels.file(this, model);
                if (!modelFile.isFile()) {
                    throw new IllegalStateException("модель " + model + " не скачана");
                }
            }

            update("Декодирование аудио…", true);
            short[] pcm = AudioDecoder.decode(this, session.audio().uri);
            int srcSeconds = pcm.length / AudioDecoder.SAMPLE_RATE;

            update("Отсечение тишины (VAD)…", true);
            short[] speech = Vad.trim(pcm, AudioDecoder.SAMPLE_RATE);
            int vadSeconds = speech.length / AudioDecoder.SAMPLE_RATE;
            // освобождаем оригинал: для 15-минутной записи это ~29 МБ
            pcm = null;

            update("Распознавание (" + model + ")…", true);
            Whisper engine = new Whisper();
            whisper = engine;
            engine.load(modelFile.getAbsolutePath());
            if (!engine.loaded()) {
                throw new IllegalStateException("модель не загрузилась");
            }
            String text = engine.transcribe(speech);
            engine.close();
            whisper = null;

            long seconds = Math.max(0, System.currentTimeMillis() - started) / 1000L;
            if (cancelled) {
                Diag.fail(this, "распознавание Whisper отменено");
                update("Отменено", false);
                return;
            }
            SessionStore.saveWhisperResult(this, rel, model, text);
            JSONObject extra = new JSONObject();
            extra.put("whisperSeconds", seconds);
            extra.put("whisperAudioSec", srcSeconds);
            extra.put("whisperVadSec", vadSeconds);
            SessionStore.putMeta(this, rel, extra);

            boolean edited = session.editedByUser;
            if (!edited && !text.trim().isEmpty()) {
                SessionStore.applyWhisper(this, rel, "replace");
            }
            done(rel, model, text, edited, seconds, srcSeconds, vadSeconds);
        } catch (Throwable t) {
            Log.w(TAG, "run: " + t);
            Diag.fail(this, "Whisper: " + t.getMessage());
            update("Ошибка: " + t.getMessage(), false);
        } finally {
            Whisper w = whisper;
            if (w != null) {
                w.close();
                whisper = null;
            }
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private void done(String rel, String model, String text, boolean edited,
                      long seconds, int srcSec, int vadSec) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) {
                return;
            }
            Intent open = new Intent(this, EventActivity.class);
            open.putExtra(EventActivity.EXTRA_REL, rel);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 41, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            String body;
            if (text.trim().isEmpty()) {
                body = "Речь не распознана (" + model + ")";
            } else if (edited) {
                body = "Готово (" + model + ", " + seconds + " с). Текст не заменён: откройте карточку";
            } else {
                body = "Готово (" + model + ", " + seconds + " с). Заметка обновлена";
            }
            Notification n = new Notification.Builder(this, channel())
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle("Ai-2sound: Whisper")
                    .setContentText(body)
                    .setStyle(new Notification.BigTextStyle().bigText(body
                            + "\nАудио " + srcSec + " с, после VAD " + vadSec + " с"))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            nm.notify(NOTIF_DONE, n);
        } catch (Exception ignored) {
        }
    }

    private void update(String text, boolean indeterminate) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.notify(NOTIF_ID, notification(text, indeterminate));
            }
        } catch (Exception ignored) {
        }
    }

    private String channel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Распознавание Whisper",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        return CHANNEL;
    }

    private Notification notification(String text, boolean indeterminate) {
        Intent cancel = new Intent(this, WhisperService.class);
        cancel.setAction(ACTION_CANCEL);
        PendingIntent pi = PendingIntent.getService(this, 42, cancel,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, channel())
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Ai-2sound: Whisper")
                .setContentText(text)
                .setOngoing(true)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Отменить", pi);
        if (indeterminate) {
            b.setProgress(0, 0, true);
        }
        return b.build();
    }

    @Override
    public void onDestroy() {
        cancelled = true;
        Whisper w = whisper;
        if (w != null) {
            w.cancel();
        }
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
