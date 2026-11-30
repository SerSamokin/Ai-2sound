package ru.samokhin.voicekey;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Локальный архив записей (v1.0-local), без сервера.
 *
 * Одна встреча — одна папка:
 *   Download/Ai2sound-Archive/ГГГГ-ММ/session_ГГГГММДД_ЧЧММСС/
 * Внутри: audio.m4a, photo_*.jpg, sketch_*.png, transcript.txt, meta.json.
 *
 * meta.json: id, timestamp, durationSec, title, transcriptStatus, files,
 * category, tags, summary (последние три зарезервированы под будущую аналитику).
 */
public final class SessionStore {

    public static final String ROOT = "Download/Ai2sound-Archive";
    /** Корень архива предыдущих версий — переносится один раз. */
    public static final String LEGACY_ROOT = "Download/hermes-inbox";

    public static final String AUDIO = "audio.m4a";
    public static final String META = "meta.json";
    /** Рабочий текст заметки (его правит пользователь). */
    public static final String NOTE = "note.txt";
    /** Предыдущая версия заметки — для отката. */
    public static final String NOTE_BAK = "note.bak.txt";
    /** Сырая расшифровка Vosk. */
    public static final String VOSK_TXT = "transcript_vosk.txt";
    /** Сырые расшифровки Whisper: transcript_whisper_<модель>.txt */
    public static final String WHISPER_PREFIX = "transcript_whisper_";
    /** Старый файл расшифровки (совместимость с архивом до 1.2). */
    public static final String TRANSCRIPT = "transcript.txt";

    public static final String STATUS_PENDING = "pending";
    public static final String STATUS_DONE = "done";
    public static final String STATUS_FAILED = "failed";
    public static final String STATUS_NONE = "none";

    private static final String PREFS = "sessions";
    private static final String KEY_ACTIVE = "active_rel";
    private static final String KEY_STARTED = "active_started";
    private static final String KEY_STOPPED = "stopped_at";
    private static final String KEY_MIGRATED = "legacy_migrated_v1";
    /** Сколько после «Стоп» фото и холст ещё попадают в ту же встречу. */
    private static final long GRACE_MS = 10 * 60 * 1000L;

    private SessionStore() {
    }

    /** Один файл в архиве. */
    public static final class Entry {
        public final String name;
        public final Uri uri;
        public final long size;

        Entry(String name, Uri uri, long size) {
            this.name = name;
            this.uri = uri;
            this.size = size;
        }
    }

    /** Одна запись архива. */
    public static final class Session {
        public String rel;          // "2026-11/session_20261129_183000"
        public String name;         // "session_20261129_183000"
        public String month;        // "2026-11"
        public long startedAt;
        public int durationSec;
        public String title = "";
        public String transcriptStatus = STATUS_NONE;
        public String category = "";
        /** Откуда рабочий текст: vosk | whisper | user. */
        public String textSource = "";
        /** Статус последней Whisper-расшифровки: none|pending|done|failed. */
        public String whisperStatus = "";
        /** Модель, которой сделан последний Whisper-прогон (base/small). */
        public String whisperModel = "";
        /** Применён ли результат Whisper к заметке. */
        public boolean appliedToNote = false;
        /** Пользователь правил заметку вручную. */
        public boolean editedByUser = false;
        /** Замеры Whisper: секунды работы, длина аудио и длина после VAD. */
        public int whisperSeconds = 0;
        public int whisperAudioSec = 0;
        public int whisperVadSec = 0;

        /** Теги записи (хранятся в meta.json внутри папки сессии). */
        public final List<TagStore.Tag> tags = new ArrayList<>();
        public String summary = "";
        public final List<Entry> files = new ArrayList<>();
        private String transcript;

        public boolean hasAudio() {
            for (Entry e : files) {
                if (AUDIO.equals(e.name)) {
                    return true;
                }
            }
            return false;
        }

        public Entry audio() {
            for (Entry e : files) {
                if (AUDIO.equals(e.name)) {
                    return e;
                }
            }
            return null;
        }

        /** Есть ли рисунок с холста (sketch_*.png). */
        public boolean hasSketch() {
            for (Entry e : files) {
                if (e.name.toLowerCase(Locale.US).startsWith("sketch_")) {
                    return true;
                }
            }
            return false;
        }

        /** Только снимки камеры (photo_*), без рисунков с холста. */
        public List<Entry> photos() {
            List<Entry> out = new ArrayList<>();
            for (Entry e : files) {
                if (e.name.toLowerCase(Locale.US).startsWith("photo_")) {
                    out.add(e);
                }
            }
            return out;
        }

        public List<Entry> images() {
            List<Entry> out = new ArrayList<>();
            for (Entry e : files) {
                String lower = e.name.toLowerCase(Locale.US);
                if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                        || lower.endsWith(".png") || lower.endsWith(".webp")) {
                    out.add(e);
                }
            }
            return out;
        }

        /** Когда запись была: из meta, иначе из имени папки. */
        public String dateKey() {
            return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(startedAt));
        }
    }

    // ---------------------------------------------------------------- сессии

    /** Начать запись: новая папка сессии текущего месяца. */
    public static synchronized String begin(Context ctx) {
        long now = System.currentTimeMillis();
        String rel = relFor(now);
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ACTIVE, rel)
                .putLong(KEY_STARTED, now)
                .remove(KEY_STOPPED)
                .apply();
        ensureDir(ctx, rel);
        return rel;
    }

    /** Папка для фото и холста: текущая запись, иначе — новая сессия. */
    public static synchronized String current(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String rel = p.getString(KEY_ACTIVE, null);
        long stopped = p.getLong(KEY_STOPPED, 0L);
        if (rel != null && !rel.isEmpty() && stopped > 0
                && System.currentTimeMillis() - stopped > GRACE_MS) {
            p.edit().remove(KEY_ACTIVE).remove(KEY_STARTED).remove(KEY_STOPPED).apply();
            rel = null;
        }
        if (rel == null || rel.isEmpty()) {
            long now = System.currentTimeMillis();
            rel = relFor(now);
            p.edit()
                    .putString(KEY_ACTIVE, rel)
                    .putLong(KEY_STARTED, now)
                    .remove(KEY_STOPPED)
                    .apply();
        }
        ensureDir(ctx, rel);
        return rel;
    }

    public static synchronized String activeRel(Context ctx) {
        String rel = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ACTIVE, null);
        if (rel == null || rel.isEmpty()) {
            return null;
        }
        long stopped = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_STOPPED, 0L);
        if (stopped > 0 && System.currentTimeMillis() - stopped > GRACE_MS) {
            return null;
        }
        return rel;
    }

    /** Закрыть сессию: записать meta.json, оставить grace-период для фото/холста. */
    public static synchronized void end(Context ctx, int durationSec) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String rel = p.getString(KEY_ACTIVE, null);
        long started = p.getLong(KEY_STARTED, 0L);
        String stoppedRel = p.getString("last_rel", null);
        if (rel == null || rel.isEmpty()) {
            rel = stoppedRel;
        }
        if (rel == null || rel.isEmpty()) {
            return;
        }
        Map<String, Object[]> files = scanFilesIn(ctx, rel);
        String status = files.containsKey(AUDIO) ? STATUS_PENDING : STATUS_NONE;
        writeMeta(ctx, rel, started, durationSec, status, null);
        p.edit().putLong(KEY_STOPPED, System.currentTimeMillis())
                .putString("last_rel", rel)
                .apply();
    }

    /** Отменить сессию: удалить её файлы и снять отметку «активная». */
    public static synchronized void discard(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String rel = p.getString(KEY_ACTIVE, null);
        if (rel != null && !rel.isEmpty()) {
            deleteSession(ctx, rel);
        }
        p.edit().remove(KEY_ACTIVE).remove(KEY_STARTED).remove(KEY_STOPPED).apply();
    }

    /** Обновить meta.json (после фото или рисунка). */
    public static synchronized void refreshMeta(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String rel = p.getString(KEY_ACTIVE, null);
        if (rel == null || rel.isEmpty()) {
            return;
        }
        long started = p.getLong(KEY_STARTED, 0L);
        JSONObject old = readMetaObject(ctx, rel);
        String status = old == null ? STATUS_NONE
                : old.optString("transcriptStatus", STATUS_NONE);
        if (STATUS_PENDING.equals(status)) {
            // файлы поменялись, но аудио уже ждёт расшифровки — статус не сбрасываем
            status = STATUS_PENDING;
        }
        writeMeta(ctx, rel, started, 0, status, old);
    }

    public static String folder(String rel) {
        return ROOT + "/" + rel + "/";
    }

    /** Относительный путь сессии: "ГГГГ-ММ/session_ГГГГММДД_ЧЧММСС". */
    private static String relFor(long ms) {
        Date d = new Date(ms);
        return new SimpleDateFormat("yyyy-MM", Locale.US).format(d)
                + "/session_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(d);
    }

    /** Все сессии архива, новые первыми. */
    public static List<Session> list(Context ctx) {
        Map<String, List<Entry>> byRel = scanAll(ctx);
        List<Session> out = new ArrayList<>();
        for (Map.Entry<String, List<Entry>> e : byRel.entrySet()) {
            Session s = build(ctx, e.getKey(), e.getValue());
            if (s != null) {
                out.add(s);
            }
        }
        Collections.sort(out, (a, b) -> Long.compare(b.startedAt, a.startedAt));
        return out;
    }

    /** Одна сессия по относительному пути (null, если папки нет). */
    public static Session load(Context ctx, String rel) {
        Map<String, Object[]> files = scanFilesIn(ctx, rel);
        if (files.isEmpty()) {
            return null;
        }
        List<Entry> entries = new ArrayList<>();
        for (Map.Entry<String, Object[]> f : files.entrySet()) {
            entries.add(new Entry(f.getKey(), (Uri) f.getValue()[0], (Long) f.getValue()[1]));
        }
        return build(ctx, rel, entries);
    }

    /** Прочитать transcript.txt сессии ("" если ещё нет). */
    public static String transcript(Context ctx, Session s) {
        if (s == null) {
            return "";
        }
        if (s.transcript != null) {
            return s.transcript;
        }
        String text = readText(ctx, s.rel, NOTE);
        if (text == null) {
            text = readText(ctx, s.rel, TRANSCRIPT); // архив до 1.2
        }
        s.transcript = text == null ? "" : text;
        return s.transcript;
    }

    public static String readText(Context ctx, String rel, String name) {
        Map<String, Object[]> files = scanFilesIn(ctx, rel);
        Object[] f = files.get(name);
        if (f == null) {
            return null;
        }
        try (InputStream in = ctx.getContentResolver().openInputStream((Uri) f[0])) {
            if (in == null) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toString("UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Результат Vosk: сырой текст в transcript_vosk.txt, рабочий — в note.txt,
     * но только если пользователь ещё не правил заметку вручную.
     */
    public static synchronized void saveTranscript(Context ctx, String rel, String text, String status) {
        byte[] bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        writeFile(ctx, rel, VOSK_TXT, "text/plain", bytes);
        JSONObject old = readMetaObject(ctx, rel);
        boolean edited = old != null && old.optBoolean("editedByUser", false);
        if (!edited) {
            writeFile(ctx, rel, NOTE, "text/plain", bytes);
        }
        long started = old == null ? stampOf(rel) : parseIso(old.optString("timestamp", ""), stampOf(rel));
        int duration = old == null ? 0 : old.optInt("durationSec", 0);
        writeMeta(ctx, rel, started, duration, status, old);
        JSONObject patch = new JSONObject();
        try {
            patch.put("textSource", "vosk");
            patch.put("appliedToNote", !edited);
        } catch (Exception ignored) {
        }
        patchMeta(ctx, rel, patch);
    }

    /** Сохранить ручную правку заметки: note.txt + бэкап предыдущей версии. */
    public static synchronized void saveEditedTranscript(Context ctx, String rel, String text) {
        String previous = readText(ctx, rel, NOTE);
        if (previous == null) {
            previous = readText(ctx, rel, TRANSCRIPT);
        }
        if (previous != null && !previous.trim().isEmpty() && !previous.equals(text)) {
            writeFile(ctx, rel, NOTE_BAK, "text/plain",
                    previous.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        writeFile(ctx, rel, NOTE, "text/plain", text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        JSONObject old = readMetaObject(ctx, rel);
        long started = old == null ? stampOf(rel) : parseIso(old.optString("timestamp", ""), stampOf(rel));
        int duration = old == null ? 0 : old.optInt("durationSec", 0);
        writeMeta(ctx, rel, started, duration,
                text.trim().isEmpty() ? STATUS_NONE : STATUS_DONE, old);
        JSONObject patch = new JSONObject();
        try {
            patch.put("textSource", "user");
            patch.put("editedByUser", true);
            patch.put("appliedToNote", true);
        } catch (Exception ignored) {
        }
        patchMeta(ctx, rel, patch);
    }

    /** Сохранить результат Whisper (сырой текст в отдельный файл). */
    public static synchronized void saveWhisperResult(Context ctx, String rel, String model, String text) {
        String file = WHISPER_PREFIX + model + ".txt";
        writeFile(ctx, rel, file, "text/plain",
                text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        JSONObject patch = new JSONObject();
        try {
            patch.put("whisperStatus", text.trim().isEmpty() ? STATUS_FAILED : STATUS_DONE);
            patch.put("whisperModel", model);
            patch.put("whisperFile", file);
        } catch (Exception ignored) {
        }
        patchMeta(ctx, rel, patch);
    }

    /** Прочитать последний результат Whisper ("" если ещё не было). */
    public static String whisperText(Context ctx, String rel, String model) {
        JSONObject meta = readMetaObject(ctx, rel);
        String file = meta == null ? null : meta.optString("whisperFile", "");
        if (file == null || file.isEmpty()) {
            file = WHISPER_PREFIX + model + ".txt";
        }
        String text = readText(ctx, rel, file);
        return text == null ? "" : text;
    }

    /**
     * Применить результат Whisper к заметке.
     * mode = "append" — добавить в конец, "replace" — заменить (с бэкапом note.bak.txt).
     */
    public static synchronized void applyWhisper(Context ctx, String rel, String mode) {
        JSONObject meta = readMetaObject(ctx, rel);
        String model = meta == null ? "" : meta.optString("whisperModel", "");
        String whisper = whisperText(ctx, rel, model);
        if (whisper.trim().isEmpty()) {
            return;
        }
        String note = readText(ctx, rel, NOTE);
        if (note == null) {
            note = readText(ctx, rel, TRANSCRIPT);
        }
        if (note == null) {
            note = "";
        }
        if ("replace".equals(mode)) {
            if (!note.trim().isEmpty()) {
                writeFile(ctx, rel, NOTE_BAK, "text/plain",
                        note.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            note = whisper;
        } else {
            String glue = note.trim().isEmpty() ? "" : "\n\n";
            note = note + glue + whisper;
        }
        writeFile(ctx, rel, NOTE, "text/plain",
                note.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        JSONObject patch = new JSONObject();
        try {
            patch.put("appliedToNote", true);
            patch.put("textSource", "whisper");
        } catch (Exception ignored) {
        }
        patchMeta(ctx, rel, patch);
    }

    /** Есть ли предыдущая версия заметки для отката. */
    public static boolean hasNoteBackup(Context ctx, String rel) {
        return readText(ctx, rel, NOTE_BAK) != null;
    }

    /** Вернуть предыдущую версию заметки из note.bak.txt. */
    public static synchronized void restoreNoteBackup(Context ctx, String rel) {
        String backup = readText(ctx, rel, NOTE_BAK);
        if (backup == null) {
            return;
        }
        writeFile(ctx, rel, NOTE, "text/plain",
                backup.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** Публичная запись произвольных полей в meta.json (замеры Whisper и т.п.). */
    public static synchronized void putMeta(Context ctx, String rel, JSONObject values) {
        patchMeta(ctx, rel, values);
    }

    /** Текст конкретного источника: note | vosk | whisper_base | whisper_small. */
    public static String sourceText(Context ctx, String rel, String source) {
        switch (source) {
            case "vosk":
                return valueOr(readText(ctx, rel, VOSK_TXT), "");
            case "small":
                return valueOr(readText(ctx, rel, WHISPER_PREFIX + "small.txt"), "");
            case "base":
                return valueOr(readText(ctx, rel, WHISPER_PREFIX + "base.txt"), "");
            default:
                String note = readText(ctx, rel, NOTE);
                if (note == null) {
                    note = readText(ctx, rel, TRANSCRIPT);
                }
                return valueOr(note, "");
        }
    }

    private static String valueOr(String value, String fallback) {
        return value == null ? fallback : value;
    }

    /** Применить выбранный текст источника к заметке (с бэкапом предыдущей версии). */
    public static synchronized void applyTextToNote(Context ctx, String rel, String text, String source) {
        String note = readText(ctx, rel, NOTE);
        if (note == null) {
            note = readText(ctx, rel, TRANSCRIPT);
        }
        if (note != null && !note.trim().isEmpty() && !note.equals(text)) {
            writeFile(ctx, rel, NOTE_BAK, "text/plain",
                    note.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        writeFile(ctx, rel, NOTE, "text/plain",
                text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        JSONObject patch = new JSONObject();
        try {
            patch.put("appliedToNote", true);
            patch.put("textSource", source);
        } catch (Exception ignored) {
        }
        patchMeta(ctx, rel, patch);
    }

    /** Есть ли текст от конкретного движка. */
    public static boolean hasSource(Context ctx, String rel, String source) {
        return !sourceText(ctx, rel, source).trim().isEmpty();
    }

    /** Дописать поля в meta.json, не затирая остальные. */
    private static synchronized void patchMeta(Context ctx, String rel, JSONObject patch) {
        JSONObject meta = readMetaObject(ctx, rel);
        if (meta == null) {
            meta = new JSONObject();
        }
        try {
            java.util.Iterator<String> keys = patch.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                meta.put(key, patch.get(key));
            }
            writeFile(ctx, rel, META, "application/json",
                    meta.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    /** Назначить записи набор тегов (пишется в meta.json внутри папки сессии). */
    public static synchronized void setTags(Context ctx, String rel, List<TagStore.Tag> tags) {
        JSONObject old = readMetaObject(ctx, rel);
        if (old == null) {
            old = new JSONObject();
        }
        try {
            JSONArray arr = new JSONArray();
            for (TagStore.Tag t : tags) {
                arr.put(t.toJson());
            }
            old.put("tags", arr);
            if (!old.has("id")) {
                old.put("id", java.util.UUID.randomUUID().toString());
            }
            if (!old.has("timestamp")) {
                old.put("timestamp", iso(stampOf(rel)));
            }
            if (!old.has("transcriptStatus")) {
                old.put("transcriptStatus", STATUS_NONE);
            }
            if (!old.has("files")) {
                JSONArray files = new JSONArray();
                for (String name : scanFilesIn(ctx, rel).keySet()) {
                    if (META.equals(name) || name.startsWith(".")) {
                        continue;
                    }
                    JSONObject item = new JSONObject();
                    item.put("name", name);
                    files.put(item);
                }
                old.put("files", files);
            }
            writeFile(ctx, rel, META, "application/json",
                    old.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    /** Переименовать/задать заголовок записи. */
    public static synchronized void setTitle(Context ctx, String rel, String title) {
        JSONObject old = readMetaObject(ctx, rel);
        long started = old == null ? stampOf(rel) : parseIso(old.optString("timestamp", ""), stampOf(rel));
        int duration = old == null ? 0 : old.optInt("durationSec", 0);
        String status = old == null ? STATUS_NONE : old.optString("transcriptStatus", STATUS_NONE);
        writeMeta(ctx, rel, started, duration, status, old, title);
    }

    /** Удалить папку сессии целиком. */
    public static void deleteSession(Context ctx, String rel) {
        for (Object[] f : scanFilesIn(ctx, rel).values()) {
            try {
                ctx.getContentResolver().delete((Uri) f[0], null, null);
            } catch (Exception ignored) {
            }
        }
    }

    // ------------------------------------------------------- файлы и запись

    /** Записать файл в папку сессии, заменив прежнюю версию с тем же именем. */
    public static void writeFile(Context ctx, String rel, String fileName, String mime, byte[] data) {
        Uri base = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        try (Cursor c = ctx.getContentResolver().query(
                base, new String[]{MediaStore.Downloads._ID},
                MediaStore.Downloads.RELATIVE_PATH + "=? AND " + MediaStore.Downloads.DISPLAY_NAME + "=?",
                new String[]{folder(rel), fileName},
                null)) {
            if (c != null && c.moveToNext()) {
                try {
                    ctx.getContentResolver().delete(
                            ContentUris.withAppendedId(base, c.getLong(0)), null, null);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
        cv.put(MediaStore.Downloads.MIME_TYPE, mime);
        cv.put(MediaStore.Downloads.RELATIVE_PATH, folder(rel));
        Uri uri = ctx.getContentResolver().insert(base, cv);
        if (uri == null) {
            Log.w("SessionStore", "не удалось создать файл " + fileName);
            return;
        }
        try (OutputStream os = ctx.getContentResolver().openOutputStream(uri)) {
            if (os != null) {
                os.write(data);
            }
        } catch (Exception e) {
            Log.w("SessionStore", "ошибка записи " + fileName + ": " + e);
        }
    }

    /** Создать (пустую) папку сессии — вставкой служебного файла. */
    private static void ensureDir(Context ctx, String rel) {
        if (!scanFilesIn(ctx, rel).isEmpty()) {
            return;
        }
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Downloads.DISPLAY_NAME, ".nomedia");
        cv.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
        cv.put(MediaStore.Downloads.RELATIVE_PATH, folder(rel));
        try {
            ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------------- meta

    private static JSONObject readMetaObject(Context ctx, String rel) {
        String text = readText(ctx, rel, META);
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        try {
            return new JSONObject(text);
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeMeta(Context ctx, String rel, long started, int durationSec,
                                  String status, JSONObject old) {
        writeMeta(ctx, rel, started, durationSec, status, old, null);
    }

    private static synchronized void writeMeta(Context ctx, String rel, long started, int durationSec,
                                               String status, JSONObject old, String titleOverride) {
        try {
            Map<String, Object[]> files = scanFilesIn(ctx, rel);
            // Начинаем с копии существующего meta.json: неизвестные и добавленные
            // позже поля (textSource, whisperStatus, appliedToNote, editedByUser,
            // замеры Whisper и т.п.) должны переживать любое обновление.
            JSONObject meta = new JSONObject();
            if (old != null) {
                java.util.Iterator<String> keys = old.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    meta.put(key, old.get(key));
                }
            }
            meta.put("id", old == null ? java.util.UUID.randomUUID().toString()
                    : old.optString("id", java.util.UUID.randomUUID().toString()));
            meta.put("session", nameOf(rel));
            meta.put("timestamp", iso(started > 0 ? started : stampOf(rel)));
            meta.put("durationSec", durationSec > 0 ? durationSec : (old == null ? 0 : old.optInt("durationSec", 0)));
            String title = titleOverride;
            if (title == null) {
                title = old == null ? "" : old.optString("title", "");
            }
            meta.put("title", title);
            meta.put("transcriptStatus", status == null ? STATUS_NONE : status);
            JSONArray arr = new JSONArray();
            for (String fileName : files.keySet()) {
                if (META.equals(fileName)) {
                    continue;
                }
                if (fileName.startsWith(".")) {
                    continue;
                }
                JSONObject item = new JSONObject();
                item.put("name", fileName);
                item.put("bytes", files.get(fileName)[1]);
                arr.put(item);
            }
            meta.put("files", arr);
            if (!meta.has("category")) {
                meta.put("category", "");
            }
            if (!meta.has("tags")) {
                meta.put("tags", new JSONArray());
            }
            if (!meta.has("summary")) {
                meta.put("summary", "");
            }
            meta.put("device", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL);
            writeFile(ctx, rel, META, "application/json",
                    meta.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            Log.w("SessionStore", "meta.json: " + e);
        }
    }

    // ------------------------------------------------------------ миграция

    /**
     * Однократный перенос старых сессий Download/hermes-inbox в новый архив.
     * Копируем файлы (не перемещаем) — старый каталог остаётся нетронутым.
     */
    public static synchronized void migrateLegacyIfNeeded(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (p.getBoolean(KEY_MIGRATED, false)) {
            return;
        }
        boolean clean = migrateLegacy(ctx);
        p.edit().putBoolean(KEY_MIGRATED, clean).apply();
    }

    private static boolean migrateLegacy(Context ctx) {
        Uri base = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        Map<String, List<Entry>> legacy = new LinkedHashMap<>();
        try (Cursor c = ctx.getContentResolver().query(
                base,
                new String[]{MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME,
                        MediaStore.Downloads.RELATIVE_PATH, MediaStore.Downloads.SIZE},
                MediaStore.Downloads.RELATIVE_PATH + " LIKE ?",
                new String[]{LEGACY_ROOT + "%"},
                null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    String name = c.getString(1);
                    String relPath = c.getString(2);
                    long size = c.getLong(3);
                    if (name == null || relPath == null) {
                        continue;
                    }
                    String sub = relPath.startsWith(LEGACY_ROOT)
                            ? relPath.substring(LEGACY_ROOT.length()) : relPath;
                    for (String part : sub.split("/")) {
                        if (part.startsWith("session_")) {
                            legacy.computeIfAbsent(part, k -> new ArrayList<>())
                                    .add(new Entry(name,
                                            ContentUris.withAppendedId(base, id), size));
                            break;
                        }
                    }
                }
            }
        } catch (Exception e) {
            return false;
        }
        if (legacy.isEmpty()) {
            return true;
        }
        boolean ok = true;
        for (Map.Entry<String, List<Entry>> e : legacy.entrySet()) {
            long stamp = stampOf(e.getKey());
            String rel = new SimpleDateFormat("yyyy-MM", Locale.US).format(new Date(stamp))
                    + "/" + e.getKey();
            try {
                if (!scanFilesIn(ctx, rel).isEmpty()) {
                    continue; // уже перенесена
                }
                for (Entry f : e.getValue()) {
                    String target = f.name;
                    if ("voice_".length() > 0 && target.startsWith("voice_")) {
                        target = AUDIO;
                    } else if (target.startsWith("draw_")) {
                        target = "sketch_" + target.substring(5);
                    }
                    byte[] data = readAll(ctx, f.uri);
                    if (data != null) {
                        writeFile(ctx, rel, target, mimeOf(target), data);
                    }
                }
                writeMeta(ctx, rel, stamp, 0, STATUS_PENDING, null);
            } catch (Exception ex) {
                ok = false;
            }
        }
        return ok;
    }

    private static byte[] readAll(Context ctx, Uri uri) {
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private static String mimeOf(String name) {
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".m4a") || lower.endsWith(".mp4")) {
            return "audio/mp4";
        }
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        return "application/octet-stream";
    }

    // ---------------------------------------------------------------- скан

    /** Все файлы под корнем архива, сгруппированные по папке сессии. */
    private static Map<String, List<Entry>> scanAll(Context ctx) {
        Map<String, List<Entry>> out = new LinkedHashMap<>();
        Uri base = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        try (Cursor c = ctx.getContentResolver().query(
                base,
                new String[]{MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME,
                        MediaStore.Downloads.RELATIVE_PATH, MediaStore.Downloads.SIZE},
                MediaStore.Downloads.RELATIVE_PATH + " LIKE ?",
                new String[]{ROOT + "/%"},
                null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    String name = c.getString(1);
                    String relPath = c.getString(2);
                    long size = c.getLong(3);
                    if (name == null || relPath == null) {
                        continue;
                    }
                    String rel = relOf(relPath);
                    if (rel == null) {
                        continue;
                    }
                    out.computeIfAbsent(rel, k -> new ArrayList<>())
                            .add(new Entry(name, ContentUris.withAppendedId(base, id), size));
                }
            }
        } catch (Exception e) {
            Log.w("SessionStore", "scan: " + e);
        }
        return out;
    }

    /** Файлы одной сессии: имя -> [uri, размер]. */
    private static Map<String, Object[]> scanFilesIn(Context ctx, String rel) {
        Map<String, Object[]> out = new LinkedHashMap<>();
        Uri base = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        try (Cursor c = ctx.getContentResolver().query(
                base,
                new String[]{MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME,
                        MediaStore.Downloads.SIZE},
                MediaStore.Downloads.RELATIVE_PATH + "=?",
                new String[]{folder(rel)},
                MediaStore.Downloads.DISPLAY_NAME + " ASC")) {
            if (c != null) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    String name = c.getString(1);
                    if (name == null) {
                        continue;
                    }
                    out.put(name, new Object[]{ContentUris.withAppendedId(base, id), c.getLong(2)});
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static String relOf(String relPath) {
        if (relPath == null || !relPath.startsWith(ROOT + "/")) {
            return null;
        }
        String sub = relPath.substring((ROOT + "/").length());
        String[] parts = sub.split("/");
        if (parts.length < 2) {
            return null;
        }
        if (!parts[1].startsWith("session_")) {
            return null;
        }
        return parts[0] + "/" + parts[1];
    }

    private static Session build(Context ctx, String rel, List<Entry> entries) {
        if (entries == null || entries.isEmpty()) {
            return null;
        }
        Session s = new Session();
        s.rel = rel;
        String[] parts = rel.split("/");
        s.month = parts[0];
        s.name = parts[1];
        s.files.addAll(entries);
        s.startedAt = stampOf(rel);
        JSONObject meta = readMetaObject(ctx, rel);
        if (meta != null) {
            String ts = meta.optString("timestamp", "");
            if (!ts.isEmpty()) {
                s.startedAt = parseIso(ts, s.startedAt);
            }
            s.durationSec = meta.optInt("durationSec", 0);
            s.title = meta.optString("title", "");
            s.transcriptStatus = meta.optString("transcriptStatus", STATUS_NONE);
            s.textSource = meta.optString("textSource", "");
            s.whisperStatus = meta.optString("whisperStatus", "");
            s.whisperModel = meta.optString("whisperModel", "");
            s.appliedToNote = meta.optBoolean("appliedToNote", false);
            s.editedByUser = meta.optBoolean("editedByUser", false);
            s.whisperSeconds = meta.optInt("whisperSeconds", 0);
            s.whisperAudioSec = meta.optInt("whisperAudioSec", 0);
            s.whisperVadSec = meta.optInt("whisperVadSec", 0);
            s.category = meta.optString("category", "");
            s.summary = meta.optString("summary", "");
            JSONArray tags = meta.optJSONArray("tags");
            if (tags != null) {
                for (int i = 0; i < tags.length(); i++) {
                    Object item = tags.opt(i);
                    if (item instanceof JSONObject) {
                        JSONObject o = (JSONObject) item;
                        String name = o.optString("name", "");
                        if (!name.isEmpty()) {
                            s.tags.add(new TagStore.Tag(
                                    o.optString("id", ""), name,
                                    o.optInt("color", TagStore.PALETTE[0])));
                        }
                    } else if (item != null) {
                        // старый формат: просто имена
                        String name = String.valueOf(item);
                        if (!name.trim().isEmpty()) {
                            s.tags.add(new TagStore.Tag("", name.trim(), TagStore.PALETTE[0]));
                        }
                    }
                }
            }
        } else {
            s.transcriptStatus = s.hasAudio() ? STATUS_PENDING : STATUS_NONE;
        }
        return s;
    }

    /** Время начала из имени session_ГГГГММДД_ЧЧММСС. */
    public static long stampOf(String relOrName) {
        Matcher m = Pattern.compile("(\\d{8}_\\d{6})").matcher(relOrName);
        if (m.find()) {
            try {
                return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(m.group(1)).getTime();
            } catch (Exception ignored) {
            }
        }
        return System.currentTimeMillis();
    }

    private static String nameOf(String rel) {
        String[] parts = rel.split("/");
        return parts[parts.length - 1];
    }

    private static long parseIso(String iso, long fallback) {
        if (iso == null || iso.isEmpty()) {
            return fallback;
        }
        try {
            return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).parse(iso).getTime();
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String iso(long ms) {
        return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(new Date(ms));
    }
}
