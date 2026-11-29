package ru.samokhin.voicekey;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

/**
 * Единый обработчик нажатий «громкость вниз» из двух источников:
 * KeyService (AccessibilityService, экран включён) и MediaSession/VolumeProvider
 * (экран выключен). Дедупликация по времени, чтобы одно физическое нажатие,
 * пришедшее в оба места, не считалось дважды.
 */
public final class VolumeKeyRouter {

    /** Окно двойного нажатия. */
    private static final long DOUBLE_MS = 700;
    /** Нажатие из второго источника в этом окне — дубль того же события. */
    private static final long DEDUP_MS = 120;

    private static long lastEventAt = 0;
    private static long lastDownAt = 0;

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
        if (now - lastEventAt < DEDUP_MS) {
            return false; // то же нажатие пришло из второго источника
        }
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
    }

    private static void toggle(Context ctx) {
        try {
            Intent i = new Intent(ctx, RecordService.class);
            i.setAction(RecordService.ACTION_TOGGLE);
            ctx.startForegroundService(i);
        } catch (Exception ignored) {
        }
    }

    private static void stop(Context ctx) {
        try {
            Intent i = new Intent(ctx, RecordService.class);
            i.setAction(RecordService.ACTION_STOP);
            ctx.startService(i);
        } catch (Exception ignored) {
        }
    }
}
