package ru.samokhin.voicekey;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.util.Log;

import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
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
        Recognizer rec = new Recognizer(m, SAMPLE_RATE);
        try {
            rec.setWords(false);
            feed(ctx, audio, rec);
            String result = rec.getFinalResult();
            return textOf(result);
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

    /** Декодировать m4a/aac в PCM 16 кГц моно и скормить распознавателю. */
    private static void feed(Context ctx, Uri uri, Recognizer rec) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(ctx, uri, null);
        int track = -1;
        MediaFormat fmt = null;
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat f = ex.getTrackFormat(i);
            String mime = f.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                track = i;
                fmt = f;
                break;
            }
        }
        if (track < 0 || fmt == null) {
            ex.release();
            throw new IllegalStateException("в файле нет аудиодорожки");
        }
        ex.selectTrack(track);
        String mime = fmt.getString(MediaFormat.KEY_MIME);
        MediaCodec codec = MediaCodec.createDecoderByType(mime);
        codec.configure(fmt, null, null, 0);
        codec.start();

        Resampler rs = new Resampler(
                fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100,
                fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 1);

        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean inputDone = false;
        boolean outputDone = false;
        long deadline = System.currentTimeMillis() + 30 * 60 * 1000L;
        try {
            while (!outputDone && System.currentTimeMillis() < deadline) {
                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer in = codec.getInputBuffer(inIdx);
                        int size = in == null ? -1 : ex.readSampleData(in, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int outIdx = codec.dequeueOutputBuffer(info, 10000);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    rs = new Resampler(
                            of.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? of.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 16000,
                            of.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? of.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 1);
                } else if (outIdx >= 0) {
                    ByteBuffer out = codec.getOutputBuffer(outIdx);
                    if (out != null && info.size > 0) {
                        out.position(info.offset);
                        out.limit(info.offset + info.size);
                        short[] pcm = rs.process(out);
                        if (pcm.length > 0) {
                            rec.acceptWaveForm(pcm, pcm.length);
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                }
            }
        } finally {
            try {
                codec.stop();
                codec.release();
            } catch (Exception ignored) {
            }
            try {
                ex.release();
            } catch (Exception ignored) {
            }
        }
    }

    /** PCM → моно 16 кГц с линейной интерполяцией, кусками между буферами. */
    private static final class Resampler {
        private final int channels;
        private final double step;
        private double pos = 0;
        private short prev = 0;

        Resampler(int srcRate, int channels) {
            this.channels = Math.max(1, channels);
            this.step = Math.max(1.0, srcRate / (double) SAMPLE_RATE);
        }

        short[] process(ByteBuffer buf) {
            buf.order(ByteOrder.LITTLE_ENDIAN);
            int frames = buf.remaining() / (2 * channels);
            if (frames <= 0) {
                return new short[0];
            }
            short[] mono = new short[frames];
            for (int f = 0; f < frames; f++) {
                int sum = 0;
                for (int c = 0; c < channels; c++) {
                    sum += buf.getShort();
                }
                mono[f] = (short) (sum / channels);
            }
            int capacity = (int) ((frames + 1) / step) + 2;
            short[] out = new short[capacity];
            int n = 0;
            while (true) {
                int i = (int) pos;
                if (i + 1 > frames) {
                    break;
                }
                double frac = pos - i;
                short a = i == 0 ? prev : mono[i - 1];
                short b = mono[i];
                double v = a * (1 - frac) + b * frac;
                if (n >= out.length) {
                    short[] bigger = new short[out.length * 2 + 2];
                    System.arraycopy(out, 0, bigger, 0, n);
                    out = bigger;
                }
                out[n++] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, v));
                pos += step;
            }
            pos -= frames;
            prev = mono[frames - 1];
            if (n == out.length) {
                return out;
            }
            short[] trimmed = new short[n];
            System.arraycopy(out, 0, trimmed, 0, n);
            return trimmed;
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
