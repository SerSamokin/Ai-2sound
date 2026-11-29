package ru.samokhin.voicekey;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;

/**
 * Модели Whisper.
 *
 * base q5_1 (~57 МБ) зашита в APK — офлайн сразу после установки.
 * small q5_1 (~181 МБ) скачивается один раз по Wi-Fi (см. ModelDownloadService)
 * в app-specific каталог и дальше работает офлайн.
 */
public final class WhisperModels {

    public static final String BASE = "base";
    public static final String SMALL = "small";

    private static final String TAG = "WhisperModels";
    private static final String CONFIG_ASSET = "models.json";
    private static volatile JSONObject config;

    private WhisperModels() {
    }

    private static JSONObject config(Context ctx) {
        if (config != null) {
            return config;
        }
        try (InputStream in = ctx.getAssets().open(CONFIG_ASSET)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            config = new JSONObject(out.toString("UTF-8"));
        } catch (Exception e) {
            Log.w(TAG, "models.json: " + e);
            config = new JSONObject();
        }
        return config;
    }

    private static JSONObject entry(Context ctx, String model) {
        JSONObject cfg = config(ctx);
        JSONObject o = cfg.optJSONObject(model);
        return o == null ? new JSONObject() : o;
    }

    public static long size(Context ctx, String model) {
        return entry(ctx, model).optLong("size", 0);
    }

    public static String sha256(Context ctx, String model) {
        return entry(ctx, model).optString("sha256", "");
    }

    public static String url(Context ctx, String model) {
        return entry(ctx, model).optString("url", "");
    }

    /** Файл модели в памяти приложения. */
    public static File file(Context ctx, String model) {
        File dir = new File(ctx.getFilesDir(), "whisper");
        if (!dir.exists() && !dir.mkdirs()) {
            Log.w(TAG, "нет каталога whisper");
        }
        return new File(dir, "ggml-" + model + "-q5_1.bin");
    }

    /** Частично скачанный файл (для докачки). */
    public static File part(Context ctx, String model) {
        return new File(file(ctx, model).getAbsolutePath() + ".part");
    }

    public static boolean ready(Context ctx, String model) {
        File f = file(ctx, model);
        long expected = size(ctx, model);
        if (!f.isFile()) {
            return false;
        }
        return expected <= 0 || f.length() == expected;
    }

    /** base лежит в APK — распаковываем при первом обращении. */
    public static synchronized File ensureBase(Context ctx) throws Exception {
        if (ready(ctx, BASE)) {
            return file(ctx, BASE);
        }
        File target = file(ctx, BASE);
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IllegalStateException("нет каталога для модели");
        }
        String asset = entry(ctx, BASE).optString("asset", "whisper/ggml-base-q5_1.bin");
        AssetManager am = ctx.getAssets();
        try (InputStream in = am.open(asset);
             OutputStream os = new FileOutputStream(target)) {
            byte[] buf = new byte[128 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
            }
        }
        Log.i(TAG, "base распакована: " + target.length() + " байт");
        return target;
    }

    /** sha256 файла — для проверки целостности после скачивания. */
    public static String digest(File file) {
        try (InputStream in = new java.io.FileInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[128 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** Удалить скачанную модель (освободить место). */
    public static void delete(Context ctx, String model) {
        //noinspection ResultOfMethodCallIgnored
        file(ctx, model).delete();
        //noinspection ResultOfMethodCallIgnored
        part(ctx, model).delete();
    }
}
