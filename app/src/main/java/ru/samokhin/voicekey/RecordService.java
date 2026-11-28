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
    public static volatile boolean recording = false;
    /** Время старта текущей записи (0 — записи нет) и путь последнего файла. */
    public static volatile long startedAt = 0L;
    public static volatile String lastFolder = null;
    public static volatile String lastFile = null;
    public static final int NOTIF_STANDBY = 78;

    private static final String CHANNEL = "voicekey";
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
            String folder = SessionStore.begin(this);
            String fileName = "voice_" + stamp + ".m4a";
            startedAt = System.currentTimeMillis();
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
            handler.postDelayed(autoStop, MAX_MS);
            vibrate(70);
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
            vibrate(70);
            toast("Слишком коротко — запись отменена");
            return;
        }
        long began = startedAt;
        long ms = began > 0 ? System.currentTimeMillis() - began : 0L;
        String savedFolder = lastFolder;
        String savedFile = lastFile;
        cleanup(true);
        SessionStore.end(this);
        vibratePattern(0, 60, 90, 60);
        savedNotification(savedFolder, savedFile, ms);
        toast("Запись сохранена" + (savedFolder == null ? "" : ": " + savedFolder));
    }

    private void cleanup(boolean keep) {
        recording = false;
        startedAt = 0L;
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
            SessionStore.discard(this);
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

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {
        }
        wakeLock = null;
    }

    private void ensureChannel(NotificationManager nm) {
        if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Запись голоса", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    /** Живое уведомление: хронометр, путь сохранения и кнопка «Стоп». */
    private Notification recordingNotification(String folder, String file) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        ensureChannel(nm);
        Intent stop = new Intent(this, RecordService.class);
        stop.setAction(ACTION_TOGGLE);
        PendingIntent pi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String where = (folder == null ? "" : folder) + (file == null ? "" : file);
        return new Notification.Builder(this, CHANNEL)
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

    /** Уведомление после остановки: длительность, файл, папка. */
    private void savedNotification(String folder, String file, long ms) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            ensureChannel(nm);
            if (nm == null) {
                return;
            }
            String where = (folder == null ? "" : folder) + (file == null ? "" : file);
            Notification n = new Notification.Builder(this, CHANNEL)
                    .setContentTitle("Запись сохранена")
                    .setContentText(duration(ms) + " · " + where)
                    .setStyle(new Notification.BigTextStyle().bigText(duration(ms) + "\n" + where))
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setOngoing(false)
                    .setAutoCancel(true)
                    .build();
            nm.notify(NOTIF_SAVED, n);
        } catch (Exception ignored) {
        }
    }

    private String duration(long ms) {
        long total = Math.max(0, ms) / 1000;
        return String.format(Locale.US, "%02d:%02d", total / 60, total % 60);
    }

    private Notification notification(String title, String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        ensureChannel(nm);
        return new Notification.Builder(this, CHANNEL)
                .setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .build();
    }

    private void vibrate(int ms) {
        vibratePattern(0, ms);
    }

    private void vibratePattern(long... timings) {
        try {
            Vibrator v;
            if (Build.VERSION.SDK_INT >= 31) {
                VibratorManager vm = getSystemService(VibratorManager.class);
                v = vm == null ? null : vm.getDefaultVibrator();
            } else {
                v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            }
            if (v != null) {
                v.vibrate(VibrationEffect.createWaveform(timings, -1));
            }
        } catch (Exception ignored) {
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

    /** Тихие уведомления дежурного сервиса. */
    public static Notification standbyNotification(android.content.Context ctx) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(android.content.Context.NOTIFICATION_SERVICE);
        if (android.os.Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Ai-2sound", NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        return new Notification.Builder(ctx, CHANNEL)
                .setContentTitle("Ai-2sound готов к записи")
                .setContentText("Двойное нажатие «громкость вниз» — запись")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .build();
    }
}
