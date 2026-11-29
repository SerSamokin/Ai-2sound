package ru.samokhin.voicekey;

import java.util.ArrayList;
import java.util.List;

/**
 * Простой энергетический VAD: режет тишину до подачи в Whisper.
 *
 * Зачем: в бытовых записях 20–40% времени — паузы. Обрезка даёт пропорциональное
 * ускорение и убирает галлюцинации/повторы Whisper на тишине. Отдельная модель
 * (Silero) не нужна: RMS по кадрам 20 мс + гистерезис 400 мс.
 */
public final class Vad {

    private static final int FRAME_MS = 20;
    /** Пауза короче этого остаётся как есть. */
    private static final int KEEP_GAP_MS = 400;
    /** Паузы длиннее вырезаются, оставляя столько. */
    private static final int LONG_GAP_MS = 900;

    private Vad() {
    }

    /**
     * @return обрезанный PCM 16 кГц моно (или исходный, если речи не нашлось).
     */
    public static short[] trim(short[] pcm, int rate) {
        if (pcm == null || pcm.length == 0) {
            return pcm;
        }
        int frame = Math.max(1, rate / (1000 / FRAME_MS));
        int frames = pcm.length / frame;
        if (frames < 5) {
            return pcm;
        }

        float[] rms = new float[frames];
        float max = 0f;
        for (int i = 0; i < frames; i++) {
            long sum = 0;
            int base = i * frame;
            for (int j = 0; j < frame; j++) {
                int v = pcm[base + j];
                sum += (long) v * v;
            }
            rms[i] = (float) Math.sqrt(sum / (double) frame);
            if (rms[i] > max) {
                max = rms[i];
            }
        }
        if (max < 150f) {
            return pcm; // сплошная тишина — нечего резать
        }
        float threshold = Math.max(150f, max * 0.08f);

        boolean[] voice = new boolean[frames];
        for (int i = 0; i < frames; i++) {
            voice[i] = rms[i] >= threshold;
        }
        // Заполнить короткие провалы, чтобы не рвать слова.
        int keepGap = Math.max(1, KEEP_GAP_MS / FRAME_MS);
        for (int i = 0; i < frames; i++) {
            if (!voice[i]) {
                continue;
            }
            int j = i + 1;
            while (j < frames && !voice[j] && j - i <= keepGap) {
                j++;
            }
            if (j < frames && voice[j]) {
                for (int k = i; k < j; k++) {
                    voice[k] = true;
                }
            }
        }

        int first = -1;
        int last = -1;
        for (int i = 0; i < frames; i++) {
            if (voice[i]) {
                if (first < 0) {
                    first = i;
                }
                last = i;
            }
        }
        if (first < 0) {
            return pcm;
        }

        // Оставляем куски речи, длинные паузы сжимаем до LONG_GAP_MS.
        List<int[]> chunks = new ArrayList<>();
        int start = first;
        int i = first;
        int longGap = Math.max(1, LONG_GAP_MS / FRAME_MS);
        while (i <= last) {
            if (voice[i]) {
                i++;
                continue;
            }
            int j = i;
            while (j <= last && !voice[j]) {
                j++;
            }
            if (j - i > longGap) {
                chunks.add(new int[]{start, i + longGap / 3});
                start = j - longGap / 3;
                if (start < i) {
                    start = i;
                }
            }
            i = j;
        }
        chunks.add(new int[]{start, Math.min(frames, last + 1)});

        int totalFrames = 0;
        for (int[] c : chunks) {
            totalFrames += Math.max(0, c[1] - c[0]);
        }
        if (totalFrames <= 0) {
            return pcm;
        }
        short[] out = new short[totalFrames * frame];
        int offset = 0;
        for (int[] c : chunks) {
            int from = Math.max(0, c[0]) * frame;
            int to = Math.min(pcm.length, c[1] * frame);
            if (to <= from) {
                continue;
            }
            System.arraycopy(pcm, from, out, offset, to - from);
            offset += to - from;
        }
        if (offset >= out.length) {
            return out;
        }
        short[] trimmed = new short[offset];
        System.arraycopy(out, 0, trimmed, 0, offset);

        // Защита от слишком агрессивной обрезки: если осталось меньше 30% —
        // возвращаем исходник, качество важнее скорости.
        if (trimmed.length < pcm.length * 0.3) {
            return pcm;
        }
        return trimmed;
    }
}
