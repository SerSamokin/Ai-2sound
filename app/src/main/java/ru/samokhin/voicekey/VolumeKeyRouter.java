package ru.samokhin.voicekey;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

/**
 * Единый обработчик нажатий «громкость вниз» из двух источников:
 * KeyService (AccessibilityService, экран включён) и MediaSession/VolumeProvider
 * (экран выключен). Дедупликация — только между разными источниками, чтобы эхо
 * одного физического нажатия не считалось дважды, а быстрый повторный нажим из
 * того же источника никогда не терялся.
 *
 * Любой отказ запуска пишется в Diag, а если realme UI не дал поднять активность
 * из фона — показывается резервное уведомление с кнопкой запуска.
 */
public final class VolumeKeyRouter {

    private static final String TAG = "VolumeKeyRouter";
    private static final String CHANNEL_FALLBACK = "ai2sound_start";

    /** Окно двойного нажатия. */
    private static final long DOUBLE_MS = 700;
    /** Эхо того же нажатия из второго источника приходит в этом окне. */
    private static final long DEDUP_MS = 120;

    private static long lastEventAt = 0;
    private static long lastDownAt = 0;
    private static String lastSource = null;

    private VolumeKeyRouter() {
    }

    /**
     * Нажатие «громкость вниз».
     *
     * @return true, если нажатие поглощено (второе в паре) и его не надо
     *         отдавать системе — громкость не меняется.
     */
    public static synchronized boolean onVolumeDown(Context ctx, String source) {
        long now = SystemClock.elapsedRealtime();
        notePress(ctx, source);
        boolean otherSource = lastSource != null && !lastSource.equals(source);
        if (otherSource && now - lastEventAt < DEDUP_MS) {
            return false; // эхо того же нажатия из второго источника
        }
        lastSource = source;
        lastEventAt = now;
        if (lastDownAt != 0 && now - lastDownAt <= DOUBLE_MS) {
            lastDownAt = 0;
            toggle(ctx);
            return true;
        }
        lastDownAt = now;
        return false;
    }

    /** Одиночное «громкость вверх» во время записи — стоп. */
    public static synchronized boolean onVolumeUp(Context ctx) {
        if (!RecordService.recording) {
            return false;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastEventAt < DEDUP_MS) {
            return true;
        }
        lastEventAt = now;
        lastDownAt = 0;
        stop(ctx);
        return true;
    }

    /** Сбросить состояние (например, после смены режима экрана). */
    public static synchronized void reset() {
        lastDownAt = 0;
        lastEventAt = 0;
        lastSource = null;
    }

    /**
     * Начать/остановить запись. При погашенном экране сначала поднимаем прозрачную
     * активность: Android 14 не даёт создавать foreground-сервис типа microphone
     * из фона (RECORD_AUDIO — while-in-use), а видимая активность это разрешает.
     * Если активность не поднялась — показываем резервное уведомление.
     */
    private static void toggle(Context ctx) {
        final boolean wasRecording = RecordService.recording;
        if (!isInteractive(ctx)) {
            boolean launched = false;
            try {
                Intent i = new Intent(ctx, RecordStartActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                launched = true;
            } catch (Exception e) {
                Log.w(TAG, "RecordStartActivity: " + e);
                Diag.fail(ctx, "активность записи не поднялась: " + e.getClass().getSimpleName());
            }
            if (!launched) {
                fallbackNotification(ctx);
                return;
            }
            if (!wasRecording) {
                // BAL на некоторых прошивках глотается молча — проверяем результат.
                checkStarted(ctx);
            }
            return;
        }
        try {
            Intent i = new Intent(ctx, RecordService.class);
            i.setAction(RecordService.ACTION_TOGGLE);
            ctx.startForegroundService(i);
        } catch (Exception e) {
            Log.w(TAG, "старт сервиса: " + e);
            Diag.fail(ctx, "сервис записи не стартовал: " + e.getClass().getSimpleName());
            if (!wasRecording) {
                fallbackNotification(ctx);
            }
        }
    }

    /** Через 2,5 с после «старта вслепую» проверяем, пошла ли запись. */
    private static void checkStarted(final Context ctx) {
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (RecordService.recording) {
                return;
            }
            boolean active = SessionStore.activeRel(ctx) != null;
            if (!active) {
                Diag.fail(ctx, "запись не началась после двойного нажатия (экран погашен)");
                fallbackNotification(ctx);
            }
        }, 2500);
    }

    /**
     * Резервный путь: уведомление с fullScreenIntent и кнопкой «Начать запись».
     * Запуск по нажатию уведомления разрешён системе даже из фона.
     */
    private static void fallbackNotification(final Context ctx) {
        try {
            NotificationManager nm =
                    (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL_FALLBACK) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_FALLBACK,
                        "Резервный запуск записи", NotificationManager.IMPORTANCE_HIGH);
                ch.setShowBadge(true);
                nm.createNotificationChannel(ch);
            }
            Intent start = new Intent(ctx, RecordService.class);
            start.setAction(RecordService.ACTION_TOGGLE);
            PendingIntent startPi = PendingIntent.getForegroundService(ctx, 21, start,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Intent open = new Intent(ctx, RecordStartActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent fullPi = PendingIntent.getActivity(ctx, 22, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = new Notification.Builder(ctx, CHANNEL_FALLBACK)
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle("Ai-2sound: запись не началась")
                    .setContentText("Нажмите, чтобы начать запись")
                    .setContentIntent(fullPi)
                    .setFullScreenIntent(fullPi, true)
                    .setAutoCancel(true)
                    .setOngoing(false)
                    .addAction(android.R.drawable.ic_btn_speak_now, "Начать запись", startPi);
            nm.notify(95, b.build());
        } catch (Exception e) {
            Log.w(TAG, "fallback: " + e);
            Diag.fail(ctx, "резервное уведомление не показалось: " + e.getClass().getSimpleName());
        }
    }

    private static void stop(Context ctx) {
        try {
            Intent i = new Intent(ctx, RecordService.class);
            i.setAction(RecordService.ACTION_STOP);
            ctx.startService(i);
        } catch (Exception e) {
            Log.w(TAG, "стоп сервиса: " + e);
            Diag.fail(ctx, "остановка записи: " + e.getClass().getSimpleName());
        }
    }

    /** Отметка нажатия для диагностики в настройках (дошло ли событие и откуда). */
    private static void notePress(Context ctx, String source) {
        try {
            ctx.getSharedPreferences(KeyService.PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putLong(KeyService.KEY_LAST_PRESS, System.currentTimeMillis())
                    .putString("last_press_source", source)
                    .apply();
        } catch (Exception ignored) {
        }
    }

    private static boolean isInteractive(Context ctx) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Exception e) {
            return true;
        }
    }
}
