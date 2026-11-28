package ru.samokhin.voicekey;

import android.content.Context;
import android.content.SharedPreferences;

/** Настройки отправки на VPS и состояние очереди сессий. */
public final class UploadConfig {

    private static final String PREFS = "upload";
    private static final String STATE = "upload_state";

    public static final String KEY_URL = "server_url";
    public static final String KEY_TOKEN = "bearer_token";

    private UploadConfig() {
    }

    private static SharedPreferences p(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static SharedPreferences s(Context ctx) {
        return ctx.getSharedPreferences(STATE, Context.MODE_PRIVATE);
    }

    public static String url(Context ctx) {
        return p(ctx).getString(KEY_URL, "").trim();
    }

    public static String token(Context ctx) {
        return p(ctx).getString(KEY_TOKEN, "").trim();
    }

    public static boolean configured(Context ctx) {
        return !url(ctx).isEmpty() && !token(ctx).isEmpty();
    }

    public static void save(Context ctx, String url, String token) {
        String u = url == null ? "" : url.trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        p(ctx).edit()
                .putString(KEY_URL, u)
                .putString(KEY_TOKEN, token == null ? "" : token.trim())
                .apply();
    }

    /** sent:метка, rejected:код, error:текст — по имени сессии. */
    public static String status(Context ctx, String session) {
        return s(ctx).getString(session, null);
    }

    public static void setStatus(Context ctx, String session, String value) {
        s(ctx).edit().putString(session, value).apply();
    }

    public static void clearStatus(Context ctx, String session) {
        s(ctx).edit().remove(session).apply();
    }

    /** Короткая сводка для экрана настроек. */
    public static String summary(Context ctx, int total, int pending) {
        if (total == 0) {
            return "Сессий пока нет";
        }
        return "Сессий найдено: " + total + ", ждут отправки: " + pending;
    }
}
