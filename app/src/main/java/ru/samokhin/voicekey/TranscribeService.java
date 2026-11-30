package ru.samokhin.voicekey;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import java.util.List;

/**
 * Офлайн-расшифровка записи на устройстве (Vosk), без сети.
 *
 * Запускается сразу после «Стоп» (RecordService) и по кнопке «Расшифровать заново»
 * в карточке события. Работает как foreground-сервис dataSync, чтобы Realme UI
 * не прибил поток распознавания при свёрнутом приложении.
 */
public class TranscribeService extends Service {

    public static final String ACTION_ONE = "ru.samokhin.voicekey.TRANSCRIBE_ONE";
    public static final String ACTION_PENDING = "ru.samokhin.voicekey.TRANSCRIBE_PENDING";
    public static final String EXTRA_REL = "rel";

    private static final String TAG = "Transcribe";
    private static final String CHANNEL = "ai2sound_transcribe";
    private static final int NOTIF_ID = 91;
    private static final int NOTIF_DONE = 92;

    /** Одновременно выполняется максимум одна расшифровка: очередь на один поток. */
    private static final java.util.concurrent.ExecutorService WORKER =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private static final java.util.concurrent.atomic.AtomicReference<Job> CURRENT =
            new java.util.concurrent.atomic.AtomicReference<>();

    /** Задача расшифровки со своим флагом отмены — новый запуск не сбрасывает старый. */
    private static final class Job {
        final boolean one;
        final String rel;
        volatile boolean cancelled;

        Job(boolean one, String rel) {
            this.one = one;
            this.rel = rel;
        }
    }

    public static void startOne(Context ctx, String rel) {
        Intent i = new Intent(ctx, TranscribeService.class);
        i.setAction(ACTION_ONE);
        i.putExtra(EXTRA_REL, rel);
        try {
            ctx.startForegroundService(i);
        } catch (Exception e) {
            Log.w(TAG, "старт сервиса: " + e);
        }
    }

    public static void startPending(Context ctx) {
        Intent i = new Intent(ctx, TranscribeService.class);
        i.setAction(ACTION_PENDING);
        try {
            ctx.startForegroundService(i);
        } catch (Exception e) {
            Log.w(TAG, "старт сервиса: " + e);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        String one = intent == null ? null : intent.getStringExtra(EXTRA_REL);
        startForeground(NOTIF_ID, notification("Готовлю офлайн-модель…"));

        Job job = new Job(ACTION_ONE.equals(action) && one != null, one);
        Job previous = CURRENT.getAndSet(job);
        if (previous != null) {
            // Прежняя задача не убивается извне: она сама увидит флаг и завершится.
            // Так два Vosk-прогона никогда не идут параллельно (single-thread executor).
            previous.cancelled = true;
        }
        WORKER.submit(() -> runJob(job));
        return START_NOT_STICKY;
    }

    private void runJob(Job job) {
        try {
            if (job.one) {
                transcribeOne(job.rel, job);
            } else {
                List<SessionStore.Session> all = SessionStore.list(this);
                for (SessionStore.Session s : all) {
                    if (job.cancelled) {
                        break;
                    }
                    if (s.hasAudio() && SessionStore.STATUS_PENDING.equals(s.transcriptStatus)) {
                        transcribeOne(s.rel, job);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "расшифровка: " + t);
        } finally {
            if (CURRENT.compareAndSet(job, null)) {
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            }
        }
    }

    private void transcribeOne(String rel, Job job) {
        try {
            SessionStore.Session s = null;
            for (SessionStore.Session item : SessionStore.list(this)) {
                if (item.rel.equals(rel)) {
                    s = item;
                    break;
                }
            }
            if (s == null || s.audio() == null || job.cancelled) {
                return;
            }
            update("Расшифровка: " + s.name);
            String text = Asr.transcribe(this, s.audio().uri);
            if (job.cancelled) {
                return; // задачу отменили, пока шло распознавание — результат не пишем
            }
            if (text == null) {
                text = "";
            }
            text = text.trim();
            boolean ok = !text.isEmpty();
            SessionStore.saveTranscript(this, rel, text, ok
                    ? SessionStore.STATUS_DONE : SessionStore.STATUS_FAILED);
            if (ok && (s.title == null || s.title.trim().isEmpty())) {
                String title = text.length() > 60 ? text.substring(0, 60).trim() + "…" : text;
                SessionStore.setTitle(this, rel, title);
            }
            doneNotification(rel, ok ? "Готово: " + s.name : "Не расслышал речь: " + s.name);
        } catch (Throwable t) {
            Log.w(TAG, "сессия " + rel + ": " + t);
            try {
                SessionStore.saveTranscript(this, rel, "", SessionStore.STATUS_FAILED);
            } catch (Exception ignored) {
            }
        }
    }

    private void update(String text) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.notify(NOTIF_ID, notification(text));
            }
        } catch (Exception ignored) {
        }
    }

    private void doneNotification(String rel, String text) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) {
                return;
            }
            Intent open = new Intent(this, EventActivity.class);
            open.putExtra(EventActivity.EXTRA_REL, rel);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 5, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(this, channel())
                    .setContentTitle("Ai-2sound")
                    .setContentText(text)
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            nm.notify(NOTIF_DONE, n);
        } catch (Exception ignored) {
        }
    }

    private String channel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Расшифровка записей",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        return CHANNEL;
    }

    private Notification notification(String text) {
        String ch = channel();
        return new Notification.Builder(this, ch)
                .setContentTitle("Ai-2sound: расшифровка")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .build();
    }

    @Override
    public void onDestroy() {
        Job job = CURRENT.get();
        if (job != null) {
            job.cancelled = true;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
