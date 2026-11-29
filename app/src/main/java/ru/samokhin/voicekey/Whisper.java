package ru.samokhin.voicekey;

/**
 * JNI-обёртка над whisper.cpp (arm64-v8a).
 *
 * Контекст модели загружается один раз (это 1–3 с и сотни МБ RAM), поэтому
 * держим его в объекте до конца работы. Распознавание можно прервать из другого
 * потока — whisper.cpp проверяет abort-флаг между сегментами.
 */
public final class Whisper {

    static {
        System.loadLibrary("ai2whisper");
    }

    private long handle;

    private static native long nativeInit(String modelPath);

    private static native void nativeFree(long handle);

    private static native void nativeCancel(long handle);

    private static native String nativeTranscribe(long handle, short[] pcm16k, int threads);

    public synchronized void load(String modelPath) {
        if (handle != 0) {
            return;
        }
        handle = nativeInit(modelPath);
    }

    public boolean loaded() {
        return handle != 0;
    }

    /** Распознать PCM 16 кГц моно. Блокирующий вызов — только из фонового потока. */
    public String transcribe(short[] pcm16k) {
        if (handle == 0) {
            return "";
        }
        int threads = Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors() - 1));
        String text = nativeTranscribe(handle, pcm16k, threads);
        return text == null ? "" : text.trim();
    }

    public synchronized void cancel() {
        if (handle != 0) {
            nativeCancel(handle);
        }
    }

    public synchronized void close() {
        if (handle != 0) {
            nativeFree(handle);
            handle = 0;
        }
    }
}
