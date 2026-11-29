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

import java.io.File;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Загрузка опциональной модели Whisper small (181 МБ) по Wi-Fi.
 *
 * realme UI агрессивно усыпляет фоновые процессы, поэтому качаем в
 * foreground-сервисе (dataSync) с уведомлением и кнопкой отмены, в app-specific
 * каталог, с докачкой через Range и проверкой sha256 в конце.
 */
public class ModelDownloadService extends Service {

    public static final String ACTION_START = "ru.samokhin.voicekey.MODEL_DOWNLOAD";
    public static final String ACTION_CANCEL = "ru.samokhin.voicekey.MODEL_DOWNLOAD_CANCEL";

    private static final String TAG = "ModelDownload";
    private static final String CHANNEL = "ai2sound_model";
    private static final int NOTIF_ID = 96;

    private volatile boolean cancelled = false;
    private Thread worker;

    public static void start(Context ctx) {
        if (WhisperModels.ready(ctx, WhisperModels.SMALL)) {
            return;
        }
        try {
            Intent i = new Intent(ctx, ModelDownloadService.class);
            i.setAction(ACTION_START);
            ctx.startForegroundService(i);
        } catch (Exception e) {
            Log.w(TAG, "start: " + e);
            Diag.fail(ctx, "загрузка модели не началась: " + e.getClass().getSimpleName());
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_CANCEL.equals(action)) {
            cancelled = true;
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(NOTIF_ID, notification("Загрузка модели…", -1, 0));
        if (worker != null && worker.isAlive()) {
            return START_NOT_STICKY;
        }
        worker = new Thread(this::download, "model-download");
        worker.start();
        return START_NOT_STICKY;
    }

    private void download() {
        File target = WhisperModels.file(this, WhisperModels.SMALL);
        File part = WhisperModels.part(this, WhisperModels.SMALL);
        long expected = WhisperModels.size(this, WhisperModels.SMALL);
        String expectedSha = WhisperModels.sha256(this, WhisperModels.SMALL);
        String url = WhisperModels.url(this, WhisperModels.SMALL);
        try {
            if (expected <= 0 || url.isEmpty()) {
                throw new IllegalStateException("нет описания модели в models.json");
            }
            if (target.isFile() && target.length() == expected) {
                finishOk(target);
                return;
            }
            long have = part.isFile() ? part.length() : 0L;
            if (have >= expected) {
                have = 0L;
                //noinspection ResultOfMethodCallIgnored
                part.delete();
            }

            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(30_000);
            conn.setReadTimeout(60_000);
            conn.setRequestProperty("User-Agent", "Ai-2sound/1.2");
            if (have > 0) {
                conn.setRequestProperty("Range", "bytes=" + have + "-");
            }
            int code = conn.getResponseCode();
            boolean resumed = code == 206;
            if (code != 200 && !resumed) {
                throw new IllegalStateException("HTTP " + code);
            }
            if (!resumed) {
                have = 0L;
            }
            long total = expected;
            try (InputStream in = conn.getInputStream();
                 RandomAccessFile raf = new RandomAccessFile(part, "rw")) {
                raf.seek(have);
                byte[] buf = new byte[128 * 1024];
                long done = have;
                long lastNotify = 0L;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancelled) {
                        raf.close();
                        throw new IllegalStateException("отменено");
                    }
                    raf.write(buf, 0, n);
                    done += n;
                    long now = System.currentTimeMillis();
                    if (now - lastNotify > 700) {
                        lastNotify = now;
                        int percent = total > 0 ? (int) (done * 100 / total) : -1;
                        update(percent, done, total);
                    }
                }
            }
            conn.disconnect();

            long length = part.length();
            if (length != expected) {
                throw new IllegalStateException("размер " + length + " вместо " + expected);
            }
            if (!expectedSha.isEmpty()) {
                String actual = WhisperModels.digest(part);
                if (!expectedSha.equalsIgnoreCase(actual)) {
                    //noinspection ResultOfMethodCallIgnored
                    part.delete();
                    throw new IllegalStateException("sha256 не совпал");
                }
            }
            if (!part.renameTo(target)) {
                throw new IllegalStateException("не удалось переименовать файл модели");
            }
            finishOk(target);
        } catch (Throwable t) {
            Log.w(TAG, "download: " + t);
            Diag.fail(this, "модель small не скачалась: " + t.getMessage());
            failNotification("Модель не скачалась: " + t.getMessage());
        } finally {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private void finishOk(File target) {
        Diag.clear(this);
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) {
                return;
            }
            Intent open = new Intent(this, SettingsActivity.class);
            PendingIntent pi = PendingIntent.getActivity(this, 31, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(this, channel())
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("Модель Whisper готова")
                    .setContentText("small q5_1 · " + (target.length() / (1024 * 1024)) + " МБ")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            nm.notify(NOTIF_ID + 1, n);
        } catch (Exception ignored) {
        }
    }

    private void failNotification(String text) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                Notification n = new Notification.Builder(this, channel())
                        .setSmallIcon(android.R.drawable.stat_notify_error)
                        .setContentTitle("Ai-2sound")
                        .setContentText(text)
                        .setAutoCancel(true)
                        .build();
                nm.notify(NOTIF_ID + 2, n);
            }
        } catch (Exception ignored) {
        }
    }

    private void update(int percent, long done, long total) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.notify(NOTIF_ID, notification(
                        percent >= 0 ? percent + "% · " + mb(done) + " из " + mb(total)
                                : mb(done) + " скачано",
                        percent, 0));
            }
        } catch (Exception ignored) {
        }
    }

    private String mb(long bytes) {
        return (bytes / (1024 * 1024)) + " МБ";
    }

    private String channel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Загрузка модели Whisper",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        return CHANNEL;
    }

    private Notification notification(String text, int percent, int ignored) {
        Intent cancel = new Intent(this, ModelDownloadService.class);
        cancel.setAction(ACTION_CANCEL);
        PendingIntent pi = PendingIntent.getService(this, 32, cancel,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, channel())
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Ai-2sound: модель Whisper")
                .setContentText(text)
                .setOngoing(true)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Отменить", pi);
        if (percent >= 0) {
            b.setProgress(100, percent, false);
        } else {
            b.setProgress(0, 0, true);
        }
        return b.build();
    }

    @Override
    public void onDestroy() {
        cancelled = true;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
