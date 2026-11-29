package ru.samokhin.voicekey;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Короткая диагностика последнего сбоя запуска записи.
 *
 * Нужна, чтобы на устройстве сразу видеть, где обрыв: не дошло нажатие в
 * MediaSession, система запретила старт микрофон-сервиса или realme UI не дал
 * поднять активность из фона. Пишется в SharedPreferences (синхронно) и
 * показывается в настройках.
 */
public final class Diag {

    private static final String PREFS = "diag";
    private static final String KEY_LAST = "last_failure";

    private Diag() {
    }

    public static void fail(Context ctx, String reason) {
        try {
            String text = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date())
                    + " · " + reason;
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_LAST, text).commit();
        } catch (Exception ignored) {
        }
    }

    public static void clear(Context ctx) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().remove(KEY_LAST).commit();
        } catch (Exception ignored) {
        }
    }

    /** Пустая строка — сбоев не было. */
    public static String last(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return p.getString(KEY_LAST, "");
    }
}
