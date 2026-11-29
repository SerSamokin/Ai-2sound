// JNI-обёртка над whisper.cpp для Ai-2sound.
// Модель загружается один раз (контекст живёт между запусками внутри процесса),
// распознавание можно прервать из Java через nativeCancel.

#include <jni.h>

#include <atomic>
#include <string>
#include <vector>

#include "whisper.h"

namespace {

struct WhisperHandle {
    whisper_context *ctx = nullptr;
    std::atomic<bool> abort{false};
};

bool abort_callback(void *data) {
    auto *handle = static_cast<WhisperHandle *>(data);
    return handle != nullptr && handle->abort.load();
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_ru_samokhin_voicekey_Whisper_nativeInit(JNIEnv *env, jclass, jstring path) {
    if (path == nullptr) {
        return 0;
    }
    const char *raw = env->GetStringUTFChars(path, nullptr);
    if (raw == nullptr) {
        return 0;
    }
    whisper_context_params params = whisper_context_default_params();
    params.use_gpu = false;
    whisper_context *ctx = whisper_init_from_file_with_params(raw, params);
    env->ReleaseStringUTFChars(path, raw);
    if (ctx == nullptr) {
        return 0;
    }
    auto *handle = new WhisperHandle();
    handle->ctx = ctx;
    return reinterpret_cast<jlong>(handle);
}

extern "C" JNIEXPORT void JNICALL
Java_ru_samokhin_voicekey_Whisper_nativeFree(JNIEnv *, jclass, jlong handlePtr) {
    auto *handle = reinterpret_cast<WhisperHandle *>(handlePtr);
    if (handle == nullptr) {
        return;
    }
    if (handle->ctx != nullptr) {
        whisper_free(handle->ctx);
    }
    delete handle;
}

extern "C" JNIEXPORT void JNICALL
Java_ru_samokhin_voicekey_Whisper_nativeCancel(JNIEnv *, jclass, jlong handlePtr) {
    auto *handle = reinterpret_cast<WhisperHandle *>(handlePtr);
    if (handle != nullptr) {
        handle->abort.store(true);
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_ru_samokhin_voicekey_Whisper_nativeTranscribe(
        JNIEnv *env, jclass, jlong handlePtr, jshortArray pcm16k, jint threads) {
    auto *handle = reinterpret_cast<WhisperHandle *>(handlePtr);
    if (handle == nullptr || handle->ctx == nullptr || pcm16k == nullptr) {
        return env->NewStringUTF("");
    }
    const jsize samplesCount = env->GetArrayLength(pcm16k);
    if (samplesCount <= 0) {
        return env->NewStringUTF("");
    }

    jshort *rawSamples = env->GetShortArrayElements(pcm16k, nullptr);
    if (rawSamples == nullptr) {
        return env->NewStringUTF("");
    }
    std::vector<float> samples(static_cast<size_t>(samplesCount));
    for (jsize i = 0; i < samplesCount; i++) {
        samples[i] = static_cast<float>(rawSamples[i]) / 32768.0f;
    }
    env->ReleaseShortArrayElements(pcm16k, rawSamples, JNI_ABORT);

    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.translate = false;
    params.no_context = true;
    params.single_segment = false;
    params.suppress_blank = true;
    params.suppress_nst = true;
    params.language = "ru";
    params.n_threads = threads > 0 ? threads : 4;
    params.abort_callback = abort_callback;
    params.abort_callback_user_data = handle;
    handle->abort.store(false);

    std::string text;
    if (whisper_full(handle->ctx, params, samples.data(),
                     static_cast<int>(samples.size())) == 0) {
        const int segments = whisper_full_n_segments(handle->ctx);
        for (int i = 0; i < segments; i++) {
            const char *segment = whisper_full_get_segment_text(handle->ctx, i);
            if (segment != nullptr) {
                text += segment;
            }
        }
    }
    return env->NewStringUTF(text.c_str());
}
