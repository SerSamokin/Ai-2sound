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
    private static final String KEY_IDEMP = "active_idempotency";
    private static final String KEY_STOPPED = "stopped_at";
    /** Сколько после «Стоп» фото и холст ещё попадают в ту же встречу. */
    private static final long GRACE_MS = 10 * 60 * 1000L;

    private SessionStore() {
    }

    /** Начать новую сессию (вызывается при старте записи). */
    public static synchronized String begin(Context ctx) {
        String name = "session_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ACTIVE, name)
                .putLong(KEY_STARTED, System.currentTimeMillis())
                .putString(KEY_IDEMP, java.util.UUID.randomUUID().toString())
                .remove(KEY_STOPPED)
                .apply();
        return folder(name);
    }

    /** Папка для фото и холста: текущая запись, иначе — новая сессия. */
    public static synchronized String current(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String name = p.getString(KEY_ACTIVE, null);
        long stopped = p.getLong(KEY_STOPPED, 0L);
        if (name != null && !name.isEmpty() && stopped > 0
                && System.currentTimeMillis() - stopped > GRACE_MS) {
            // grace-период истёк: встреча закрыта окончательно
            p.edit().remove(KEY_ACTIVE).remove(KEY_STARTED).remove(KEY_IDEMP).remove(KEY_STOPPED).apply();
            name = null;
            stopped = 0L;
        }
        if (name == null || name.isEmpty()) {
            name = "session_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            p.edit()
                    .putString(KEY_ACTIVE, name)
                    .putLong(KEY_STARTED, System.currentTimeMillis())
                    .putString(KEY_IDEMP, java.util.UUID.randomUUID().toString())
                    .remove(KEY_STOPPED)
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

    /** Закрыть сессию: записать meta.json и оставить grace-период для фото/холста. */
    public static synchronized void end(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String name = p.getString(KEY_ACTIVE, null);
        long started = p.getLong(KEY_STARTED, 0L);
        if (name != null && !name.isEmpty()) {
            long closed = System.currentTimeMillis();
            writeMeta(ctx, name, started, closed);
            // KEY_ACTIVE и KEY_IDEMP живут ещё GRACE_MS: фото после «Стоп» — та же встреча
            p.edit().putLong(KEY_STOPPED, closed).apply();
            return;
        }
        p.edit().remove(KEY_ACTIVE).remove(KEY_STARTED).remove(KEY_IDEMP).remove(KEY_STOPPED).apply();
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
        p.edit().remove(KEY_ACTIVE).remove(KEY_STARTED).remove(KEY_IDEMP).remove(KEY_STOPPED).apply();
    }

    /** Обновить meta.json, если сессия ещё открыта (после фото или рисунка). */
    public static synchronized void refreshMeta(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String name = p.getString(KEY_ACTIVE, null);
        if (name != null && !name.isEmpty()) {
            writeMeta(ctx, name, p.getLong(KEY_STARTED, 0L), p.getLong(KEY_STOPPED, 0L));
        }
    }

    /** Имена всех сессий в Download/hermes-inbox (по папкам). */
    public static List<String> sessions(Context ctx) {
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
        Uri base = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL);
        try (Cursor c = ctx.getContentResolver().query(
                base,
                new String[]{MediaStore.Downloads.RELATIVE_PATH},
                MediaStore.Downloads.RELATIVE_PATH + " LIKE ?",
                new String[]{ROOT + "/session_%"},
                null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String rel = c.getString(0);
                    if (rel == null) {
                        continue;
                    }
                    for (String part : rel.split("/")) {
                        if (part.startsWith("session_")) {
                            names.add(part);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        List<String> out = new ArrayList<>(names);
        java.util.Collections.sort(out);
        return out;
    }

    /** Файлы сессии с доступными URI: имя, uri, размер. */
    public static List<Object[]> fileEntries(Context ctx, String name) {
        List<Object[]> out = new ArrayList<>();
        Uri base = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL);
        try (Cursor c = ctx.getContentResolver().query(
                base,
                new String[]{MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.SIZE},
                MediaStore.Downloads.RELATIVE_PATH + "=?",
                new String[]{folder(name)},
                MediaStore.Downloads.DISPLAY_NAME + " ASC")) {
            if (c != null) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    String display = c.getString(1);
                    long size = c.getLong(2);
                    Uri uri = android.content.ContentUris.withAppendedId(base, id);
                    out.add(new Object[]{display, uri, size});
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Удалить папку сессии целиком (после успешной отправки на VPS). */
    public static void deleteSession(Context ctx, String name) {
        Uri base = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL);
        try {
            ctx.getContentResolver().delete(base,
                    MediaStore.Downloads.RELATIVE_PATH + "=?",
                    new String[]{folder(name)});
        } catch (Exception ignored) {
        }
        UploadConfig.clearStatus(ctx, name);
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

    /**
     * Однократная миграция старых сессий: плоские voice_*.m4a в корне inbox
     * раскладываются по папкам session_*, а папкам без meta.json он дописывается.
     * Иначе сессии v0.4–0.6 навсегда остаются вне очереди отправки.
     */
    public static synchronized void migrateLegacyIfNeeded(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (p.getBoolean("legacy_migrated", false)) {
            return;
        }
        boolean clean = migrateLegacy(ctx);
        // Флаг только если плоский корень действительно опустел: иначе повторим в следующий раз.
        p.edit().putBoolean("legacy_migrated", clean).commit();
    }

    /** @return true, если в корне inbox не осталось неразобранных аудиофайлов. */
    private static boolean migrateLegacy(Context ctx) {
        Uri base = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        try (Cursor c = ctx.getContentResolver().query(
                base,
                new String[]{MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.DATE_ADDED},
                MediaStore.Downloads.RELATIVE_PATH + "=?",
                new String[]{ROOT + "/"},
                null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    String name = c.getString(1);
                    long added = c.getLong(2);
                    if (name == null) {
                        continue;
                    }
                    String lower = name.toLowerCase();
                    if (!lower.endsWith(".m4a") && !lower.endsWith(".mp4") && !lower.endsWith(".wav")) {
                        continue; // фото/холст без аудио отправлять нечего
                    }
                    String session = "session_" + legacyStamp(name, added);
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Downloads.RELATIVE_PATH, folder(session));
                    try {
                        ctx.getContentResolver().update(
                                android.content.ContentUris.withAppendedId(base, id), cv, null, null);
                        // Свой UUID на каждую сессию: общий ключ склеил бы их на сервере и
                        // после первого 2xx удалил бы остальные файлы с телефона.
                        writeMeta(ctx, session, added * 1000L, added * 1000L,
                                java.util.UUID.randomUUID().toString());
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // Папки session_* без meta.json (созданы в 0.7) — дописываем метаданные.
        String active = activeName(ctx);
        for (String s : sessions(ctx)) {
            if (s != null && s.equals(active)) {
                continue; // запись идёт прямо сейчас — meta.json напишет end()
            }
            boolean hasMeta = false;
            for (String[] f : files(ctx, s)) {
                if ("meta.json".equals(f[0])) {
                    hasMeta = true;
                    break;
                }
            }
            if (!hasMeta) {
                long started = stampOf(s);
                writeMeta(ctx, s, started, System.currentTimeMillis(),
                        java.util.UUID.randomUUID().toString());
            }
        }
        return countFlatAudio(ctx) == 0;
    }

    /** Сколько аудиофайлов осталось в корне inbox (не в папках session_*). */
    private static int countFlatAudio(Context ctx) {
        int n = 0;
        try (Cursor c = ctx.getContentResolver().query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Downloads.DISPLAY_NAME},
                MediaStore.Downloads.RELATIVE_PATH + "=?",
                new String[]{ROOT + "/"},
                null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String name = c.getString(0);
                    if (name == null) {
                        continue;
                    }
                    String lower = name.toLowerCase();
                    if (lower.endsWith(".m4a") || lower.endsWith(".mp4") || lower.endsWith(".wav")) {
                        n++;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return n;
    }

    /** Время начала из имени session_ГГГГММДД_ЧЧММСС. */
    private static long stampOf(String sessionName) {
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(\\d{8}_\\d{6})").matcher(sessionName);
            if (m.find()) {
                return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                        .parse(m.group(1)).getTime();
            }
        } catch (Exception ignored) {
        }
        return System.currentTimeMillis();
    }

    /** Имя из voice_ГГГГММДД_ЧЧММСС.m4a, иначе — из времени добавления файла. */
    private static String legacyStamp(String name, long addedSeconds) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(\\d{8}_\\d{6})").matcher(name);
        if (m.find()) {
            return m.group(1);
        }
        return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                .format(new Date(addedSeconds > 0 ? addedSeconds * 1000L : System.currentTimeMillis()));
    }

    private static void writeMeta(Context ctx, String name, long started, long closed) {
        writeMeta(ctx, name, started, closed, null);
    }

    private static void writeMeta(Context ctx, String name, long started, long closed, String idempotency) {
        try {
            JSONObject meta = new JSONObject();
            meta.put("session", name);
            meta.put("started_at", iso(started));
            if (closed > 0) {
                meta.put("closed_at", iso(closed));
            }
            meta.put("app", "Ai-2sound " + version(ctx));
            meta.put("device", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL);
            meta.put("idempotency_key",
                    (idempotency == null || idempotency.isEmpty()) ? idempotencyKey(ctx) : idempotency);
            JSONArray arr = new JSONArray();
            for (String[] f : files(ctx, name)) {
                if ("meta.json".equals(f[0])) {
                    continue; // сам файл метаданных в список не включаем
                }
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

    /** Idempotency-Key сессии: один и тот же при всех повторах отправки на VPS. */
    public static synchronized String idempotencyKey(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String key = p.getString(KEY_IDEMP, null);
        if (key == null || key.isEmpty()) {
            key = java.util.UUID.randomUUID().toString();
            p.edit().putString(KEY_IDEMP, key).apply();
        }
        return key;
    }

    /** Записать файл в папку сессии, заменив прежнюю версию с тем же именем. */
    public static void writeFile(Context ctx, String name, String fileName, String mime, byte[] data) {
        Uri base = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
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
