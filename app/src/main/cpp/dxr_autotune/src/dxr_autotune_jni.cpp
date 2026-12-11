#include "dxr_autotune_engine.h"

#include <jni.h>
#include <algorithm>
#include <cstdint>
#include <new>

using dxr::autotune::DxrAutoTuneEngine;
using dxr::autotune::PITCH_RESULT_FIELD_COUNT;
using dxr::autotune::PitchAnalysisResult;
using dxr::autotune::PitchEngineConfig;

namespace {

inline DxrAutoTuneEngine* fromHandle(jlong handle) noexcept {
    if (handle == 0L) return nullptr;
    return reinterpret_cast<DxrAutoTuneEngine*>(static_cast<intptr_t>(handle));
}

inline void writeResultToJDoubleArray(JNIEnv* env, jdoubleArray out_arr, const PitchAnalysisResult& res) noexcept {
    if (out_arr == nullptr) return;
    const jsize out_len = env->GetArrayLength(out_arr);
    if (out_len < PITCH_RESULT_FIELD_COUNT) return;
    double packed[PITCH_RESULT_FIELD_COUNT];
    DxrAutoTuneEngine::packResultToDoubleArray(res, packed);
    env->SetDoubleArrayRegion(out_arr, 0, PITCH_RESULT_FIELD_COUNT, packed);
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrAutoTuneNativeBridge_nativeCreate(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint sample_rate,
    jint window_size,
    jint hop_size,
    jfloat min_freq_hz,
    jfloat max_freq_hz,
    jfloat yin_threshold,
    jfloat silence_threshold_db,
    jfloat a4_reference_hz
) {
    auto* engine = new (std::nothrow) DxrAutoTuneEngine();
    if (engine == nullptr) {
        return 0L;
    }
    PitchEngineConfig cfg{};
    cfg.sample_rate = sample_rate;
    cfg.analysis_window_size = window_size;
    cfg.hop_size = hop_size;
    cfg.min_frequency_hz = min_freq_hz;
    cfg.max_frequency_hz = max_freq_hz;
    cfg.yin_threshold = yin_threshold;
    cfg.silence_threshold_db = silence_threshold_db;
    cfg.a4_reference_hz = a4_reference_hz;
    engine->configure(cfg);
    return static_cast<jlong>(reinterpret_cast<intptr_t>(engine));
}

JNIEXPORT void JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrAutoTuneNativeBridge_nativeConfigure(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong handle,
    jint sample_rate,
    jint window_size,
    jint hop_size,
    jfloat min_freq_hz,
    jfloat max_freq_hz,
    jfloat yin_threshold,
    jfloat silence_threshold_db,
    jfloat a4_reference_hz
) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return;

    PitchEngineConfig cfg{};
    cfg.sample_rate = sample_rate;
    cfg.analysis_window_size = window_size;
    cfg.hop_size = hop_size;
    cfg.min_frequency_hz = min_freq_hz;
    cfg.max_frequency_hz = max_freq_hz;
    cfg.yin_threshold = yin_threshold;
    cfg.silence_threshold_db = silence_threshold_db;
    cfg.a4_reference_hz = a4_reference_hz;
    engine->configure(cfg);
}

JNIEXPORT void JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrAutoTuneNativeBridge_nativeReset(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong handle
) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return;
    engine->reset();
}

JNIEXPORT void JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrAutoTuneNativeBridge_nativeDestroy(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong handle
) {
    auto* engine = fromHandle(handle);
    delete engine;
}

JNIEXPORT jboolean JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrAutoTuneNativeBridge_nativeProcessFloatBlock(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jfloatArray pcm_samples,
    jint offset,
    jint frame_count,
    jdoubleArray out_result
) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr || pcm_samples == nullptr || out_result == nullptr) {
        return JNI_FALSE;
    }

    const jsize arr_len = env->GetArrayLength(pcm_samples);
    const jsize out_len = env->GetArrayLength(out_result);
    if (offset < 0 || frame_count <= 0 || offset + frame_count > arr_len || out_len < PITCH_RESULT_FIELD_COUNT) {
        return JNI_FALSE;
    }

    jfloat* samples_ptr = env->GetFloatArrayElements(pcm_samples, nullptr);
    if (samples_ptr == nullptr) {
        return JNI_FALSE;
    }

    const PitchAnalysisResult& res = engine->processBlock(
        samples_ptr + offset,
        static_cast<size_t>(frame_count)
    );
    env->ReleaseFloatArrayElements(pcm_samples, samples_ptr, JNI_ABORT);

    writeResultToJDoubleArray(env, out_result, res);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrAutoTuneNativeBridge_nativeProcessPcm16Block(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jshortArray pcm16_samples,
    jint offset,
    jint frame_count,
    jdoubleArray out_result
) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr || pcm16_samples == nullptr || out_result == nullptr) {
        return JNI_FALSE;
    }

    const jsize arr_len = env->GetArrayLength(pcm16_samples);
    const jsize out_len = env->GetArrayLength(out_result);
    if (offset < 0 || frame_count <= 0 || offset + frame_count > arr_len || out_len < PITCH_RESULT_FIELD_COUNT) {
        return JNI_FALSE;
    }

    jshort* samples_ptr = env->GetShortArrayElements(pcm16_samples, nullptr);
    if (samples_ptr == nullptr) {
        return JNI_FALSE;
    }

    // Fixed stack chunk conversion (ZERO heap allocation in JNI)
    constexpr int32_t kStackChunk = 512;
    float float_chunk[kStackChunk];
    constexpr float kInvInt16 = 1.0f / 32768.0f;

    int32_t remaining = frame_count;
    int32_t cursor = offset;
    while (remaining > 0) {
        const int32_t batch = std::min(remaining, kStackChunk);
        for (int32_t i = 0; i < batch; ++i) {
            float_chunk[i] = static_cast<float>(samples_ptr[cursor + i]) * kInvInt16;
        }
        engine->processBlock(float_chunk, static_cast<size_t>(batch));
        cursor += batch;
        remaining -= batch;
    }

    env->ReleaseShortArrayElements(pcm16_samples, samples_ptr, JNI_ABORT);

    writeResultToJDoubleArray(env, out_result, engine->latestResult());
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrAutoTuneNativeBridge_nativePushPcm16ToRing(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jshortArray pcm16_samples,
    jint offset,
    jint frame_count
) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr || pcm16_samples == nullptr) {
        return 0;
    }
    const jsize arr_len = env->GetArrayLength(pcm16_samples);
    if (offset < 0 || frame_count <= 0 || offset + frame_count > arr_len) {
        return 0;
    }

    jshort* samples_ptr = env->GetShortArrayElements(pcm16_samples, nullptr);
    if (samples_ptr == nullptr) {
        return 0;
    }

    constexpr int32_t kStackChunk = 512;
    float float_chunk[kStackChunk];
    constexpr float kInvInt16 = 1.0f / 32768.0f;

    size_t total_written = 0;
    int32_t remaining = frame_count;
    int32_t cursor = offset;
    while (remaining > 0) {
        const int32_t batch = std::min(remaining, kStackChunk);
        for (int32_t i = 0; i < batch; ++i) {
            float_chunk[i] = static_cast<float>(samples_ptr[cursor + i]) * kInvInt16;
        }
        total_written += engine->pushAudioBlock(float_chunk, static_cast<size_t>(batch));
        cursor += batch;
        remaining -= batch;
    }

    env->ReleaseShortArrayElements(pcm16_samples, samples_ptr, JNI_ABORT);
    return static_cast<jint>(total_written);
}

JNIEXPORT jint JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrAutoTuneNativeBridge_nativeDrainRingAndAnalyze(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jdoubleArray out_result
) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr || out_result == nullptr) {
        return 0;
    }
    const jsize out_len = env->GetArrayLength(out_result);
    if (out_len < PITCH_RESULT_FIELD_COUNT) {
        return 0;
    }
    const size_t drained = engine->drainRingBuffer();
    writeResultToJDoubleArray(env, out_result, engine->latestResult());
    return static_cast<jint>(drained);
}

JNIEXPORT jboolean JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrAutoTuneNativeBridge_nativeGetLatestResult(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jdoubleArray out_result
) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr || out_result == nullptr) {
        return JNI_FALSE;
    }
    const jsize out_len = env->GetArrayLength(out_result);
    if (out_len < PITCH_RESULT_FIELD_COUNT) {
        return JNI_FALSE;
    }
    writeResultToJDoubleArray(env, out_result, engine->latestResult());
    return JNI_TRUE;
}

}  // extern "C"
