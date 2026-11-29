package ru.samokhin.voicekey;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.net.Uri;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/**
 * Фоновая отправка сессий на VPS.
 *
 * - JobScheduler: setPersisted(true), NETWORK_TYPE_ANY, период 15 минут, backoff.
 * - Один multipart-запрос на сессию: audio + фото + холст + meta.json.
 * - Idempotency-Key берётся из meta.json (или имени сессии) — повторы не дублируют.
 * - 2xx: сессия удаляется с телефона. 4xx (кроме 401/413): помечается «отклонена».
 * - 5xx, сеть, таймаут: остаётся в очереди, повтор при следующем запуске.
 */
public class UploadJobService extends JobService {

    public static final int JOB_ID = 4211;
    private static final int TIMEOUT_MS = 120_000;

    public static void schedule(Context ctx) {
        try {
            JobScheduler js = ctx.getSystemService(JobScheduler.class);
            if (js == null) {
                return;
            }
            JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(ctx, UploadJobService.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .setPeriodic(15 * 60 * 1000L)
                    .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                    .build();
            js.schedule(job);
        } catch (Exception ignored) {
        }
    }

    /** Немедленная попытка (кнопка «Отправить сейчас»). */
    public static void runNow(Context ctx) {
        try {
            JobScheduler js = ctx.getSystemService(JobScheduler.class);
            if (js == null) {
                return;
            }
            JobInfo job = new JobInfo.Builder(JOB_ID + 1, new ComponentName(ctx, UploadJobService.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setOverrideDeadline(0)
                    .build();
            js.schedule(job);
        } catch (Exception ignored) {
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        Context ctx = getApplicationContext();
        new Thread(() -> {
            boolean retry = false;
            try {
                retry = uploadAll(ctx);
            } catch (Exception ignored) {
            }
            jobFinished(params, retry);
        }, "ai2sound-upload").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true; // прервали — повторим
    }

    private boolean uploadAll(Context ctx) {
        SessionStore.migrateLegacyIfNeeded(ctx);
        if (!UploadConfig.configured(ctx)) {
            return false;
        }
        boolean retry = false;
        String active = SessionStore.activeName(ctx);
        boolean recordingNow = RecordService.recording;
        for (String session : SessionStore.sessions(ctx)) {
            if (recordingNow && session.equals(active)) {
                continue; // сессия ещё пишется: meta.json появится после «Стоп»
            }
            String status = UploadConfig.status(ctx, session);
            if (status != null && status.startsWith("sent:")) {
                SessionStore.deleteSession(ctx, session);
                continue;
            }
            if (status != null && status.startsWith("rejected:")) {
                continue;
            }
            List<Object[]> entries = SessionStore.fileEntries(ctx, session);
            if (entries.isEmpty()) {
                continue;
            }
            boolean hasMeta = false;
            for (Object[] e : entries) {
                if ("meta.json".equals(e[0])) {
                    hasMeta = true;
                    break;
                }
            }
            if (!hasMeta) {
                continue; // сессия не закрыта: отправлять частичный m4a нельзя
            }
            boolean hasAudio = false;
            for (Object[] e : entries) {
                String n = ((String) e[0]).toLowerCase();
                if (n.endsWith(".m4a") || n.endsWith(".mp4") || n.endsWith(".wav")) {
                    hasAudio = true;
                    break;
                }
            }
            if (!hasAudio) {
                continue; // фото/холст без аудио сервер отклонит (422) — не отправляем
            }
            int code;
            try {
                code = send(ctx, session, entries);
            } catch (IOException e) {
                UploadConfig.setStatus(ctx, session, "error:" + e.getClass().getSimpleName());
                retry = true;
                continue;
            }
            if (code >= 200 && code < 300) {
                UploadConfig.setStatus(ctx, session, "sent:" + System.currentTimeMillis());
                SessionStore.deleteSession(ctx, session);
            } else if (code == 401 || code == 413) {
                UploadConfig.setStatus(ctx, session, "error:HTTP " + code);
                return false; // нет смысла долбить все сессии тем же токеном
            } else if (code >= 400 && code < 500) {
                UploadConfig.setStatus(ctx, session, "rejected:" + code);
            } else {
                UploadConfig.setStatus(ctx, session, "error:HTTP " + code);
                retry = true;
            }
        }
        return retry;
    }

    private int send(Context ctx, String session, List<Object[]> entries) throws IOException {
        String base = UploadConfig.url(ctx);
        String token = UploadConfig.token(ctx);
        String boundary = "----ai2sound" + UUID.randomUUID().toString().replace("-", "");
        File body = new File(ctx.getCacheDir(), "upload-" + session + ".bin");

        String metaJson = "{}";
        String idempotency = session;
        for (Object[] e : entries) {
            if ("meta.json".equals(e[0])) {
                try (InputStream in = ctx.getContentResolver().openInputStream((Uri) e[1])) {
                    if (in != null) {
                        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
                        copy(in, buf);
                        metaJson = buf.toString("UTF-8");
                        idempotency = extractIdempotency(metaJson, session);
                    }
                }
                break;
            }
        }

        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(body))) {
            writeText(out, "--" + boundary + "\r\n"
                    + "Content-Disposition: form-data; name=\"meta\"\r\n"
                    + "Content-Type: application/json; charset=utf-8\r\n\r\n");
            writeText(out, metaJson);
            writeText(out, "\r\n");
            for (Object[] e : entries) {
                String name = (String) e[0];
                if ("meta.json".equals(name)) {
                    continue; // уже ушёл form-полем meta
                }
                Uri uri = (Uri) e[1];
                String field = fieldFor(name);
                String mime = mimeFor(name);
                writeText(out, "--" + boundary + "\r\n"
                        + "Content-Disposition: form-data; name=\"" + field + "\"; filename=\"" + name + "\"\r\n"
                        + "Content-Type: " + mime + "\r\n\r\n");
                try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
                    if (in != null) {
                        copy(in, out);
                    }
                }
                writeText(out, "\r\n");
            }
            writeText(out, "--" + boundary + "--\r\n");
        }

        HttpURLConnection conn = null;
        try {
            URL url = new URL(base + "/upload");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(30_000);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(body.length());
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Idempotency-Key", idempotency);
            conn.setRequestProperty("Accept", "application/json");
            try (InputStream in = new java.io.FileInputStream(body);
                 OutputStream out = conn.getOutputStream()) {
                copy(in, out);
            }
            return conn.getResponseCode();
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
            if (body.exists()) {
                body.delete();
            }
        }
    }

    private String extractIdempotency(String json, String fallback) {
        try {
            org.json.JSONObject o = new org.json.JSONObject(json);
            String key = o.optString("idempotency_key", "");
            return key.isEmpty() ? fallback : key;
        } catch (Exception e) {
            return fallback;
        }
    }

    private String fieldFor(String name) {
        String n = name.toLowerCase();
        if (n.endsWith(".m4a") || n.endsWith(".mp4") || n.endsWith(".wav")) {
            return "audio";
        }
        if (n.startsWith("photo") || n.endsWith(".jpg") || n.endsWith(".jpeg")) {
            return "photo";
        }
        if (n.startsWith("draw") || n.endsWith(".png")) {
            return "canvas";
        }
        return "file";
    }

    private String mimeFor(String name) {
        String n = name.toLowerCase();
        if (n.endsWith(".m4a") || n.endsWith(".mp4")) {
            return "audio/mp4";
        }
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (n.endsWith(".png")) {
            return "image/png";
        }
        if (n.endsWith(".json")) {
            return "application/json";
        }
        return "application/octet-stream";
    }

    private void writeText(OutputStream out, String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.UTF_8));
    }

    private void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
    }
}
