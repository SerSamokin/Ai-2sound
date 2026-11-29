package ru.samokhin.voicekey;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Intent;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.MediaStore;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Запись звука в папку сессии Download/hermes-inbox/session_* как .m4a. */
public class RecordService extends Service {

    public static final String ACTION_TOGGLE = "ru.samokhin.voicekey.TOGGLE";
    public static final String ACTION_STOP = "ru.samokhin.voicekey.STOP";
    public static volatile boolean recording = false;
    /** Время старта текущей записи (0 — не пишем) для таймера плавающей панели. */
    public static volatile long startedAt = 0L;

    /** Панель в KeyService подписывается, чтобы появляться и исчезать вместе с записью. */
    public interface Listener {
        void onRecordingChanged(boolean recording);
    }

    private static volatile Listener listener;

    public static void setListener(Listener l) {
        listener = l;
    }

    public static void clearListener(Listener l) {
        if (listener == l) {
            listener = null;
        }
    }

    private static void notifyState(boolean rec) {
        Listener l = listener;
        if (l != null) {
            try {
                l.onRecordingChanged(rec);
            } catch (Exception ignored) {
            }
        }
    }

    /** Время старта текущей записи (0 — записи нет) и путь последнего файла. */
    public static volatile String lastFolder = null;
    public static volatile String lastFile = null;
    public static volatile String lastRel = null;
    public static final int NOTIF_STANDBY = 78;

    private static final String CHANNEL_RECORD = "voicekey_record";
    private static final String CHANNEL_STANDBY = "voicekey_standby";
    private static final int NOTIF_ID = 77;
    private static final int NOTIF_SAVED = 79;
    private static final int MAX_MS = 15 * 60 * 1000;

    private MediaRecorder recorder;
    private ParcelFileDescriptor pfd;
    private Uri uri;
    private PowerManager.WakeLock wakeLock;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable autoStop = this::stopRecording;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            if (recording) {
                stopRecording();
            } else {
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        if (ACTION_TOGGLE.equals(action)) {
            if (recording) {
                stopRecording();
            } else {
                startRecording();
            }
        }
        return START_NOT_STICKY;
    }

    private void startRecording() {
        if (recording) {
            return;
        }
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        try {
            String rel = SessionStore.begin(this);
            String folder = SessionStore.folder(rel);
            String fileName = SessionStore.AUDIO;
            startedAt = System.currentTimeMillis();
            lastRel = rel;
            lastFolder = folder;
            lastFile = fileName;
            startForeground(NOTIF_ID, recordingNotification(folder, fileName));

            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
            cv.put(MediaStore.Downloads.MIME_TYPE, "audio/mp4");
            cv.put(MediaStore.Downloads.RELATIVE_PATH, folder);
            uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) {
                throw new IllegalStateException("не удалось создать файл");
            }
            pfd = getContentResolver().openFileDescriptor(uri, "w");
            if (pfd == null) {
                throw new IllegalStateException("нет доступа к файлу");
            }

            recorder = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioChannels(1);
            recorder.setAudioSamplingRate(44100);
            recorder.setAudioEncodingBitRate(48000);
            recorder.setOutputFile(pfd.getFileDescriptor());
            recorder.prepare();
            recorder.start();

            recording = true;
            acquireWakeLock();
            // Экран специально не будим: панель покажется, когда пользователь сам его
            // включит. Запись стартует «вслепую» из кармана или со стола.
            notifyState(true);
            handler.postDelayed(autoStop, MAX_MS);
            refreshTile();
            vibrateStart();
            toast("Запись началась");
        } catch (Exception e) {
            cleanup(false);
            toast("Не смог начать запись: " + e.getClass().getSimpleName() + " (дайте разрешение на микрофон)");
        }
    }

    private void stopRecording() {
        if (!recording) {
            stopSelf();
            return;
        }
        try {
            recorder.stop();
        } catch (RuntimeException e) {
            // слишком короткая запись — файл удалим
            cleanup(false);
            vibrateStart();
            toast("Слишком коротко — запись отменена");
            return;
        }
        long began = startedAt;
        long ms = began > 0 ? System.currentTimeMillis() - began : 0L;
        String savedFolder = lastFolder;
        String savedFile = lastFile;
        String savedRel = lastRel;
        cleanup(true);
        SessionStore.end(this, (int) (ms / 1000L));
        if (savedRel != null) {
            TranscribeService.startOne(this, savedRel);
        }
        vibrateStop();
        StandbyService.recheck(this);
        savedNotification(savedFolder, savedFile, ms, savedRel);
        toast("Запись сохранена" + (savedFolder == null ? "" : ": " + savedFolder));
    }

    private void cleanup(boolean keep) {
        recording = false;
        startedAt = 0L;
        notifyState(false);
        refreshTile();
        releaseWakeLock();
        handler.removeCallbacks(autoStop);
        try {
            if (recorder != null) {
                recorder.reset();
                recorder.release();
            }
        } catch (Exception ignored) {
        }
        recorder = null;
        try {
            if (pfd != null) {
                pfd.close();
            }
        } catch (Exception ignored) {
        }
        pfd = null;
        if (!keep && uri != null) {
            try {
                getContentResolver().delete(uri, null, null);
            } catch (Exception ignored) {
            }
        }
        if (!keep) {
            // Короткая запись: убираем только её, фото и рисунок этой сессии не трогаем.
            String rel = SessionStore.activeRel(this);
            boolean hasOther = false;
            if (rel != null) {
                SessionStore.Session s = SessionStore.load(this, rel);
                if (s != null) {
                    for (SessionStore.Entry e : s.files) {
                        if (!SessionStore.AUDIO.equals(e.name) && !SessionStore.META.equals(e.name)) {
                            hasOther = true;
                            break;
                        }
                    }
                }
            }
            if (hasOther) {
                SessionStore.end(this, 0);
            } else {
                SessionStore.discard(this);
            }
        }
        uri = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    /** WakeLock только на время записи: экран может быть погашен, запись не должна рваться. */
    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null) {
                return;
            }
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Ai2Sound:record");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(MAX_MS + 60_000L);
        } catch (Exception ignored) {
        }
    }

    /** Если экран погашен — коротко будим его, чтобы панель была видна сразу. */
    private void wakeScreen() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null || pm.isInteractive()) {
                return;
            }
            PowerManager.WakeLock screen = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                            | PowerManager.ACQUIRE_CAUSES_WAKEUP
                            | PowerManager.ON_AFTER_RELEASE,
                    "Ai2Sound:screen");
            screen.setReferenceCounted(false);
            screen.acquire(5000L);
        } catch (Exception ignored) {
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {
        }
        wakeLock = null;
    }

    /** Два разных канала: важность уже созданного канала поднять нельзя, поэтому
     *  дежурный (MIN) и запись (DEFAULT) разведены навсегда. */
    private void ensureRecordChannel(NotificationManager nm) {
        if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CHANNEL_RECORD) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_RECORD, "Запись голоса", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
        }
    }

    private void ensureStandbyChannel(NotificationManager nm) {
        if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CHANNEL_STANDBY) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_STANDBY, "Ai-2sound: дежурный режим", NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
        }
    }

    /** Живое уведомление: хронометр, путь сохранения и кнопка «Стоп». */
    private Notification recordingNotification(String folder, String file) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        ensureRecordChannel(nm);
        Intent stop = new Intent(this, RecordService.class);
        stop.setAction(ACTION_STOP);
        PendingIntent pi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String where = (folder == null ? "" : folder) + (file == null ? "" : file);
        return new Notification.Builder(this, CHANNEL_RECORD)
                .setContentTitle("Идёт запись")
                .setContentText(where)
                .setStyle(new Notification.BigTextStyle().bigText(
                        "Файл: " + where + "\nСтоп: кнопка ниже, «громкость вверх» или двойное «громкость вниз»"))
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .setWhen(startedAt)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .addAction(android.R.drawable.ic_media_pause, "Стоп", pi)
                .build();
    }

    /** Уведомление после остановки: длительность, файл, папка и переход в карточку. */
    private void savedNotification(String folder, String file, long ms, String rel) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            ensureRecordChannel(nm);
            if (nm == null) {
                return;
            }
            String where = (folder == null ? "" : folder) + (file == null ? "" : file);
            Notification.Builder b = new Notification.Builder(this, CHANNEL_RECORD)
                    .setContentTitle("Запись сохранена")
                    .setContentText(duration(ms) + " · " + where)
                    .setStyle(new Notification.BigTextStyle().bigText(duration(ms) + "\n" + where))
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setOngoing(false)
                    .setAutoCancel(true);
            if (rel != null) {
                Intent open = new Intent(this, EventActivity.class);
                open.putExtra(EventActivity.EXTRA_REL, rel);
                b.setContentIntent(PendingIntent.getActivity(this, 2, open,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            }
            nm.notify(NOTIF_SAVED, b.build());
        } catch (Exception ignored) {
        }
    }

    private String duration(long ms) {
        long total = Math.max(0, ms) / 1000;
        return String.format(Locale.US, "%02d:%02d", total / 60, total % 60);
    }

    /** Плитка в шторке не узнаёт о смене состояния сама — просим её обновиться. */
    private void refreshTile() {
        try {
            android.service.quicksettings.TileService.requestListeningState(this,
                    new android.content.ComponentName(this, RecordTileService.class));
        } catch (Exception ignored) {
        }
    }

    /** Старт записи: один длинный импульс максимальной амплитуды. */
    private void vibrateStart() {
        vibrateWave(new long[]{0, 250}, new int[]{0, 255});
    }

    /** Остановка: два импульса по 150 мс с паузой 120 мс — слышно и в кармане. */
    private void vibrateStop() {
        vibrateWave(new long[]{0, 150, 120, 150}, new int[]{0, 255, 0, 255});
    }

    /** Вибрация с USAGE_ALARM: realme UI не приглушает её в беззвучном режиме. */
    private void vibrateWave(long[] timings, int[] amplitudes) {
        try {
            Vibrator v;
            if (Build.VERSION.SDK_INT >= 31) {
                VibratorManager vm = getSystemService(VibratorManager.class);
                v = vm == null ? null : vm.getDefaultVibrator();
            } else {
                v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            }
            if (v == null) {
                return;
            }
            android.media.AudioAttributes attrs = new android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_ALARM)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build();
            VibrationEffect effect = VibrationEffect.createWaveform(timings, amplitudes, -1);
            v.vibrate(effect, attrs);
        } catch (Exception e) {
            try {
                // запасной путь без амплитуд и атрибутов
                Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
                if (v != null) {
                    v.vibrate(VibrationEffect.createWaveform(timings, -1));
                }
            } catch (Exception ignored) {
            }
        }
    }

    private void toast(String text) {
        try {
            Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    /** Тихие уведомления дежурного сервиса (отдельный канал MIN). */
    public static Notification standbyNotification(android.content.Context ctx) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(android.content.Context.NOTIFICATION_SERVICE);
        if (android.os.Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CHANNEL_STANDBY) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_STANDBY, "Ai-2sound: дежурный режим", NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
        }
        return new Notification.Builder(ctx, CHANNEL_STANDBY)
                .setContentTitle("Ai-2sound готов к записи")
                .setContentText("Двойное нажатие «громкость вниз» — запись")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .build();
    }
}
