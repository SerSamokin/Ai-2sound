package ru.samokhin.voicekey;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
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
    public static final int NOTIF_STANDBY = 78;

    private static final String CHANNEL = "voicekey";
    private static final int NOTIF_ID = 77;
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
            startForeground(NOTIF_ID, notification("Идёт запись", "Двойное нажатие «громкость вниз» — остановить"));

            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, "voice_" + stamp + ".m4a");
            cv.put(MediaStore.Downloads.MIME_TYPE, "audio/mp4");
            cv.put(MediaStore.Downloads.RELATIVE_PATH, SessionStore.begin(this));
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
        String session = SessionStore.activeName(this);
        cleanup(true);
        SessionStore.end(this);
        vibrate(120);
        toast(session == null ? "Запись сохранена" : "Запись сохранена: " + session);
    }

    private void cleanup(boolean keep) {
        recording = false;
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

    private Notification notification(String title, String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Запись голоса", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        return new Notification.Builder(this, CHANNEL)
                .setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .build();
    }

    private void vibrate(int ms) {
        try {
            Vibrator v;
            if (Build.VERSION.SDK_INT >= 31) {
                VibratorManager vm = getSystemService(VibratorManager.class);
                v = vm == null ? null : vm.getDefaultVibrator();
            } else {
                v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            }
            if (v != null) {
                v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE));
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
