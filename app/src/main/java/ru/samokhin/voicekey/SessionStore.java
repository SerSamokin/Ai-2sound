package ru.samokhin.voicekey;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Одна встреча — одна папка: Download/hermes-inbox/session_ГГГГММДД_ЧЧММСС/.
 * Аудио, фото и рисунок с холста складываются в неё же.
 * meta.json пишется при закрытии сессии: время, устройство, версия, список файлов.
 */
public final class SessionStore {

    public static final String ROOT = "Download/hermes-inbox";
    private static final String PREFS = "sessions";
    private static final String KEY_ACTIVE = "active_session";
    private static final String KEY_STARTED = "active_started";

    private SessionStore() {
    }

    /** Начать новую сессию (вызывается при старте записи). */
    public static synchronized String begin(Context ctx) {
        String name = "session_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ACTIVE, name)
                .putLong(KEY_STARTED, System.currentTimeMillis())
                .apply();
        return folder(name);
    }

    /** Папка для фото и холста: текущая запись, иначе — новая сессия. */
    public static synchronized String current(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String name = p.getString(KEY_ACTIVE, null);
        if (name == null || name.isEmpty()) {
            name = "session_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            p.edit()
                    .putString(KEY_ACTIVE, name)
                    .putLong(KEY_STARTED, System.currentTimeMillis())
                    .apply();
        }
        return folder(name);
    }

    public static synchronized String activeName(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ACTIVE, null);
    }

    public static String folder(String name) {
        return ROOT + "/" + name + "/";
    }

    /** Закрыть сессию: записать meta.json и снять отметку «активная». */
    public static synchronized void end(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String name = p.getString(KEY_ACTIVE, null);
        long started = p.getLong(KEY_STARTED, 0L);
        if (name != null && !name.isEmpty()) {
            writeMeta(ctx, name, started, System.currentTimeMillis());
        }
        p.edit().remove(KEY_ACTIVE).remove(KEY_STARTED).apply();
    }

    /** Отменить сессию: удалить её файлы и снять отметку «активная». */
    public static synchronized void discard(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String name = p.getString(KEY_ACTIVE, null);
        if (name != null && !name.isEmpty()) {
            Uri base = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL);
            try {
                ctx.getContentResolver().delete(
                        base,
                        MediaStore.Downloads.RELATIVE_PATH + "=?",
                        new String[]{folder(name)});
            } catch (Exception ignored) {
            }
        }
        p.edit().remove(KEY_ACTIVE).remove(KEY_STARTED).apply();
    }

    /** Обновить meta.json, если сессия ещё открыта (после фото или рисунка). */
    public static synchronized void refreshMeta(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String name = p.getString(KEY_ACTIVE, null);
        if (name != null && !name.isEmpty()) {
            writeMeta(ctx, name, p.getLong(KEY_STARTED, 0L), 0L);
        }
    }

    /** Файлы сессии: имя и размер. */
    public static List<String[]> files(Context ctx, String name) {
        List<String[]> out = new ArrayList<>();
        Uri base = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL);
        String[] cols = {MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.SIZE};
        try (Cursor c = ctx.getContentResolver().query(
                base, cols,
                MediaStore.Downloads.RELATIVE_PATH + "=?",
                new String[]{folder(name)},
                MediaStore.Downloads.DISPLAY_NAME + " ASC")) {
            if (c != null) {
                while (c.moveToNext()) {
                    out.add(new String[]{c.getString(0), String.valueOf(c.getLong(1))});
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static void writeMeta(Context ctx, String name, long started, long closed) {
        try {
            JSONObject meta = new JSONObject();
            meta.put("session", name);
            meta.put("started_at", iso(started));
            if (closed > 0) {
                meta.put("closed_at", iso(closed));
            }
            meta.put("app", "Ai-2sound " + version(ctx));
            meta.put("device", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL);
            JSONArray arr = new JSONArray();
            for (String[] f : files(ctx, name)) {
                JSONObject item = new JSONObject();
                item.put("name", f[0]);
                item.put("bytes", Long.parseLong(f[1]));
                arr.put(item);
            }
            meta.put("files", arr);
            writeFile(ctx, name, "meta.json", "application/json", meta.toString(2).getBytes("UTF-8"));
        } catch (Exception ignored) {
        }
    }

    /** Записать файл в папку сессии, заменив прежнюю версию с тем же именем. */
    public static void writeFile(Context ctx, String name, String fileName, String mime, byte[] data) {
        Uri base = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL);
        try (Cursor c = ctx.getContentResolver().query(
                base, new String[]{MediaStore.Downloads._ID},
                MediaStore.Downloads.RELATIVE_PATH + "=? AND " + MediaStore.Downloads.DISPLAY_NAME + "=?",
                new String[]{folder(name), fileName},
                null)) {
            if (c != null && c.moveToNext()) {
                Uri old = android.content.ContentUris.withAppendedId(base, c.getLong(0));
                try {
                    ctx.getContentResolver().delete(old, null, null);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
        cv.put(MediaStore.Downloads.MIME_TYPE, mime);
        cv.put(MediaStore.Downloads.RELATIVE_PATH, folder(name));
        Uri uri = ctx.getContentResolver().insert(base, cv);
        if (uri == null) {
            return;
        }
        try (OutputStream os = ctx.getContentResolver().openOutputStream(uri)) {
            if (os != null) {
                os.write(data);
            }
        } catch (Exception ignored) {
        }
    }

    private static String iso(long ms) {
        return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(new Date(ms));
    }

    private static String version(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }
}
