package ru.samokhin.voicekey;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Обмен заданиями с Hermes через открытую папку записи (без сети).
 *
 * Приложение кладёт в папку сессии:
 *   hermes_request_<ГГГГММДД_ЧЧММСС>.txt   — текст задания (человекочитаемый)
 *   hermes_request_<ГГГГММДД_ЧЧММСС>.json  — метаданные: id, created, task, status, files
 * Ответ Hermes пишет рядом:
 *   hermes_reply_<ГГГГММДД_ЧЧММСС>.md      — анализ в Markdown
 * и меняет status в request-json на done/error.
 *
 * Hermes на телефоне забирает pending-запросы по расписанию (cron).
 */
public final class HermesStore {

    public static final String REQUEST_PREFIX = "hermes_request_";
    public static final String REPLY_PREFIX = "hermes_reply_";

    public static final String STATUS_PENDING = "pending";
    public static final String STATUS_WORKING = "working";
    public static final String STATUS_DONE = "done";
    public static final String STATUS_ERROR = "error";

    public static final class Request {
        public String id;
        public String rel;
        public String task = "";
        public String status = STATUS_PENDING;
        public String error = "";
        public String files = "";
        public String reply = "";
        public long createdAt;
    }

    private HermesStore() {
    }

    /** Создать задание для Hermes в папке записи. */
    public static synchronized Request create(Context ctx, String rel, String task,
                                              boolean withPhotos, boolean withSketch) {
        Request r = new Request();
        r.id = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        r.rel = rel;
        r.task = task == null ? "" : task.trim();
        r.createdAt = System.currentTimeMillis();
        r.status = STATUS_PENDING;
        SessionStore.Session s = SessionStore.load(ctx, rel);
        StringBuilder files = new StringBuilder();
        if (s != null) {
            if (s.audio() != null) {
                files.append(s.audio().name).append(' ');
            }
            for (SessionStore.Entry e : s.files) {
                String lower = e.name.toLowerCase(Locale.US);
                if (lower.endsWith(".txt") || lower.endsWith(".json")) {
                    continue; // текст и метаданные Hermes прочитает сам
                }
                if (withPhotos && lower.startsWith("photo_")) {
                    files.append(e.name).append(' ');
                }
                if (withSketch && lower.startsWith("sketch_")) {
                    files.append(e.name).append(' ');
                }
            }
        }
        r.files = files.toString().trim();

        try {
            JSONObject meta = new JSONObject();
            meta.put("id", r.id);
            meta.put("created", r.createdAt);
            meta.put("task", r.task);
            meta.put("status", r.status);
            meta.put("files", r.files);
            meta.put("note", SessionStore.NOTE);
            SessionStore.writeFile(ctx, rel, REQUEST_PREFIX + r.id + ".json",
                    "application/json", meta.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            SessionStore.writeFile(ctx, rel, REQUEST_PREFIX + r.id + ".txt",
                    "text/plain", r.task.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            SessionStore.putMeta(ctx, rel, new JSONObject()
                    .put("hermesStatus", STATUS_PENDING)
                    .put("hermesRequest", r.id));
        } catch (Exception ignored) {
        }
        return r;
    }

    /** Все задания Hermes по записи, новые первыми, с подтянутыми ответами. */
    public static List<Request> list(Context ctx, String rel) {
        List<Request> out = new ArrayList<>();
        SessionStore.Session s = SessionStore.load(ctx, rel);
        if (s == null) {
            return out;
        }
        for (SessionStore.Entry e : s.files) {
            if (!e.name.startsWith(REQUEST_PREFIX) || !e.name.endsWith(".json")) {
                continue;
            }
            Request r = new Request();
            r.rel = rel;
            r.id = e.name.substring(REQUEST_PREFIX.length(), e.name.length() - ".json".length());
            String raw = SessionStore.readText(ctx, rel, e.name);
            try {
                JSONObject meta = new JSONObject(raw == null ? "{}" : raw);
                r.task = meta.optString("task", "");
                r.status = meta.optString("status", STATUS_PENDING);
                r.error = meta.optString("error", "");
                r.files = meta.optString("files", "");
                r.createdAt = meta.optLong("created", SessionStore.stampOf(rel));
            } catch (Exception ignored) {
            }
            String reply = SessionStore.readText(ctx, rel, REPLY_PREFIX + r.id + ".md");
            if (reply != null && !reply.trim().isEmpty()) {
                r.reply = reply;
                if (!STATUS_DONE.equals(r.status) && !STATUS_ERROR.equals(r.status)) {
                    r.status = STATUS_DONE;
                }
            }
            out.add(r);
        }
        out.sort((a, b) -> b.id.compareTo(a.id));
        return out;
    }

    /** Есть ли хоть один незакрытый запрос — для индикатора в карточке. */
    public static boolean hasPending(Context ctx, String rel) {
        for (Request r : list(ctx, rel)) {
            if (STATUS_PENDING.equals(r.status) || STATUS_WORKING.equals(r.status)) {
                return true;
            }
        }
        return false;
    }
}
