package ru.samokhin.voicekey;

import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

/**
 * Единый обработчик нажатий «громкость вниз» из двух источников:
 * KeyService (AccessibilityService, экран включён) и MediaSession/VolumeProvider
 * (экран выключен). Дедупликация — только между разными источниками, чтобы эхо
 * одного физического нажатия не считалось дважды, а быстрый повторный нажим из
 * того же источника никогда не терялся.
 */
public final class VolumeKeyRouter {

    private static final String TAG = "VolumeKeyRouter";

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
     * @return true, если нажатие поглощено (второе в паре) и его не надо отдавать
     *         системе — громкость не меняется.
     */
    public static synchronized boolean onVolumeDown(Context ctx, String source) {
        long now = SystemClock.elapsedRealtime();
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
     */
    private static void toggle(Context ctx) {
        if (!isInteractive(ctx)) {
            try {
                Intent i = new Intent(ctx, RecordStartActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                return;
            } catch (Exception e) {
                Log.w(TAG, "RecordStartActivity: " + e);
            }
        }
        try {
            Intent i = new Intent(ctx, RecordService.class);
            i.setAction(RecordService.ACTION_TOGGLE);
            ctx.startForegroundService(i);
        } catch (Exception e) {
            Log.w(TAG, "старт сервиса: " + e);
        }
    }

    private static void stop(Context ctx) {
        try {
            Intent i = new Intent(ctx, RecordService.class);
            i.setAction(RecordService.ACTION_STOP);
            ctx.startService(i);
        } catch (Exception e) {
            Log.w(TAG, "стоп сервиса: " + e);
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
