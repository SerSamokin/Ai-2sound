package ru.samokhin.voicekey;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Офлайн-распознавание речи на устройстве: Vosk + vosk-model-small-ru.
 *
 * Модель лежит в assets/vosk-model.zip (её кладёт CI на этапе сборки), при первом
 * запуске распаковывается в filesDir/vosk/model. Сеть не нужна.
 */
public final class Asr {

    public static final int SAMPLE_RATE = 16000;
    private static final String ASSET = "vosk-model.zip";
    private static final String TAG = "Asr";

    private static Model model;

    private Asr() {
    }

    /** Готова ли модель (распакована) — для экрана настроек. */
    public static boolean unpacked(Context ctx) {
        return new File(new File(ctx.getFilesDir(), "vosk"), "model.ok").exists();
    }

    /** Загрузить модель (распаковывает при первом вызове). */
    public static synchronized Model model(Context ctx) throws Exception {
        if (model != null) {
            return model;
        }
        File base = new File(ctx.getFilesDir(), "vosk");
        File dir = new File(base, "model");
        File stamp = new File(base, "model.ok");
        if (!stamp.exists() || !new File(dir, "am").isDirectory()) {
            unpack(ctx, dir, stamp);
        }
        model = new Model(dir.getAbsolutePath());
        return model;
    }

    /** Расшифровать аудиофайл сессии. Возвращает текст (может быть пустым). */
    public static String transcribe(Context ctx, Uri audio) throws Exception {
        Model m = model(ctx);
        short[] pcm = AudioDecoder.decode(ctx, audio);
        Recognizer rec = new Recognizer(m, SAMPLE_RATE);
        try {
            rec.setWords(false);
            int chunk = 4096;
            for (int i = 0; i < pcm.length; i += chunk) {
                int n = Math.min(chunk, pcm.length - i);
                short[] part = new short[n];
                System.arraycopy(pcm, i, part, 0, n);
                rec.acceptWaveForm(part, n);
            }
            return textOf(rec.getFinalResult());
        } finally {
            try {
                rec.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String textOf(String json) {
        if (json == null) {
            return "";
        }
        try {
            org.json.JSONObject o = new org.json.JSONObject(json);
            String text = o.optString("text", "");
            if (!text.isEmpty()) {
                return text.trim();
            }
            org.json.JSONArray arr = o.optJSONArray("result");
            if (arr != null) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < arr.length(); i++) {
                    sb.append(arr.getJSONObject(i).optString("word", "")).append(' ');
                }
                return sb.toString().trim();
            }
            return "";
        } catch (Exception e) {
            return "";
        }
    }

    /** Распознать короткий PCM (голосовое задание, 16 кГц моно). */
    public static String recognizePcm(Context ctx, short[] pcm) throws Exception {
        Model m = model(ctx);
        Recognizer rec = new Recognizer(m, SAMPLE_RATE);
        try {
            rec.setWords(false);
            int chunk = 4096;
            for (int i = 0; i < pcm.length; i += chunk) {
                int n = Math.min(chunk, pcm.length - i);
                short[] part = new short[n];
                System.arraycopy(pcm, i, part, 0, n);
                rec.acceptWaveForm(part, n);
            }
            return textOf(rec.getFinalResult());
        } finally {
            try {
                rec.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** Распаковать модель из assets (zip с корневой папкой внутри). */
    private static void unpack(Context ctx, File dir, File stamp) throws Exception {
        File base = dir.getParentFile();
        if (base == null) {
            throw new IllegalStateException("нет каталога для модели");
        }
        if (stamp.exists()) {
            stamp.delete();
        }
        deleteTree(dir);
        if (!dir.mkdirs() && !dir.isDirectory()) {
            throw new IllegalStateException("не удалось создать каталог модели");
        }
        long startedAt = System.currentTimeMillis();
        int files = 0;
        try (ZipInputStream zip = new ZipInputStream(ctx.getAssets().open(ASSET))) {
            ZipEntry entry;
            byte[] buf = new byte[64 * 1024];
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName().replace('\\', '/');
                if (name.isEmpty() || name.endsWith("/")) {
                    continue;
                }
                // Модель упакована с корневой папкой: vosk-model-small-ru-0.22/am/...
                int slash = name.indexOf('/');
                if (slash < 0) {
                    continue;
                }
                String rel = name.substring(slash + 1);
                if (rel.isEmpty()) {
                    continue;
                }
                File out = new File(dir, rel);
                File parent = out.getParentFile();
                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                    continue;
                }
                try (OutputStream os = new FileOutputStream(out)) {
                    int n;
                    while ((n = zip.read(buf)) > 0) {
                        os.write(buf, 0, n);
                    }
                }
                files++;
            }
        }
        if (files == 0) {
            throw new IllegalStateException("модель не найдена в APK");
        }
        try (OutputStream os = new FileOutputStream(stamp)) {
            os.write(Long.toString(startedAt).getBytes("UTF-8"));
        }
        Log.i(TAG, "модель распакована: " + files + " файлов за "
                + (System.currentTimeMillis() - startedAt) + " мс");
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                deleteTree(k);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    /** Размер распакованной модели (для настроек). */
    public static long unpackedBytes(Context ctx) {
        return sizeOf(new File(new File(ctx.getFilesDir(), "vosk"), "model"));
    }

    private static long sizeOf(File f) {
        if (f == null || !f.exists()) {
            return 0;
        }
        if (f.isFile()) {
            return f.length();
        }
        long total = 0;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                total += sizeOf(k);
            }
        }
        return total;
    }

    static InputStream openAsset(Context ctx) throws Exception {
        return ctx.getAssets().open(ASSET);
    }
}
