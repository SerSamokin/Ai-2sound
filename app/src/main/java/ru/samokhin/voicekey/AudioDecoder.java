package ru.samokhin.voicekey;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Декодирование m4a/aac в PCM 16 кГц моно — общий шаг для Vosk и Whisper.
 *
 * MediaExtractor + MediaCodec дают 44.1/48 кГц; ресемплируем линейной
 * интерполяцией до 16 кГц. Результат — short[] (сохраняем в память: 15 минут
 * речи ≈ 29 МБ).
 */
public final class AudioDecoder {

    public static final int SAMPLE_RATE = 16000;

    private AudioDecoder() {
    }

    public static short[] decode(Context ctx, Uri uri) throws Exception {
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

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean inputDone = false;
        boolean outputDone = false;
        long deadline = System.currentTimeMillis() + 60 * 60 * 1000L;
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
                    ByteBuffer buffer = codec.getOutputBuffer(outIdx);
                    if (buffer != null && info.size > 0) {
                        buffer.position(info.offset);
                        buffer.limit(info.offset + info.size);
                        short[] pcm = rs.process(buffer);
                        for (short s : pcm) {
                            out.write(s & 0xFF);
                            out.write((s >> 8) & 0xFF);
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

        byte[] bytes = out.toByteArray();
        short[] pcm = new short[bytes.length / 2];
        for (int i = 0; i < pcm.length; i++) {
            pcm[i] = (short) ((bytes[i * 2] & 0xFF) | (bytes[i * 2 + 1] << 8));
        }
        return pcm;
    }

    /** PCM → моно 16 кГц с линейной интерполяцией между буферами кодека. */
    static final class Resampler {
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
}
