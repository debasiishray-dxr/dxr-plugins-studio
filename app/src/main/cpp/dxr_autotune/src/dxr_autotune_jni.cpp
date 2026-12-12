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

JNIEXPORT void JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrAutoTuneNativeBridge_nativeConfigureQuantizer(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong handle,
    jint root_note,
    jint scale_type_id,
    jint custom_scale_mask,
    jfloat a4_reference_hz,
    jint min_octave,
    jint max_octave,
    jfloat min_confidence,
    jfloat hysteresis_cents,
    jint stability_hold_hops
) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return;

    dxr::autotune::QuantizerConfig qcfg{};
    qcfg.root_note = root_note;
    qcfg.scale_type = static_cast<dxr::autotune::ScaleType>(scale_type_id);
    qcfg.custom_scale_mask = static_cast<uint16_t>(custom_scale_mask & 0x0FFF);
    qcfg.a4_reference_hz = a4_reference_hz;
    qcfg.min_octave = min_octave;
    qcfg.max_octave = max_octave;
    qcfg.min_confidence = min_confidence;
    qcfg.hysteresis_cents = hysteresis_cents;
    qcfg.stability_hold_hops = stability_hold_hops;
    engine->configureQuantizer(qcfg);
}

JNIEXPORT jboolean JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrAutoTuneNativeBridge_nativeQuantizePitchSequence(
    JNIEnv* env,
    jobject /*thiz*/,
    jint root_note,
    jint scale_type_id,
    jint custom_scale_mask,
    jfloat a4_reference_hz,
    jint min_octave,
    jint max_octave,
    jfloat min_confidence,
    jfloat hysteresis_cents,
    jint stability_hold_hops,
    jfloatArray in_freqs_hz,
    jfloatArray in_confidences,
    jbooleanArray in_voiced_flags,
    jdoubleArray out_packed_points
) {
    if (in_freqs_hz == nullptr || in_confidences == nullptr ||
        in_voiced_flags == nullptr || out_packed_points == nullptr) {
        return JNI_FALSE;
    }

    const jsize count = env->GetArrayLength(in_freqs_hz);
    if (count <= 0) {
        return JNI_TRUE;
    }
    if (env->GetArrayLength(in_confidences) < count ||
        env->GetArrayLength(in_voiced_flags) < count) {
        return JNI_FALSE;
    }

    const jlong required_out =
        static_cast<jlong>(count) * static_cast<jlong>(dxr::autotune::QUANTIZED_POINT_FIELD_COUNT);
    if (env->GetArrayLength(out_packed_points) < required_out) {
        return JNI_FALSE;
    }

    jfloat* freqs_ptr = env->GetFloatArrayElements(in_freqs_hz, nullptr);
    jfloat* confs_ptr = env->GetFloatArrayElements(in_confidences, nullptr);
    jboolean* voiced_ptr = env->GetBooleanArrayElements(in_voiced_flags, nullptr);
    if (freqs_ptr == nullptr || confs_ptr == nullptr || voiced_ptr == nullptr) {
        if (freqs_ptr != nullptr) env->ReleaseFloatArrayElements(in_freqs_hz, freqs_ptr, JNI_ABORT);
        if (confs_ptr != nullptr) env->ReleaseFloatArrayElements(in_confidences, confs_ptr, JNI_ABORT);
        if (voiced_ptr != nullptr) env->ReleaseBooleanArrayElements(in_voiced_flags, voiced_ptr, JNI_ABORT);
        return JNI_FALSE;
    }

    dxr::autotune::DxrNoteQuantizer quantizer;
    dxr::autotune::QuantizerConfig qcfg{};
    qcfg.root_note = root_note;
    qcfg.scale_type = static_cast<dxr::autotune::ScaleType>(scale_type_id);
    qcfg.custom_scale_mask = static_cast<uint16_t>(custom_scale_mask & 0x0FFF);
    qcfg.a4_reference_hz = a4_reference_hz;
    qcfg.min_octave = min_octave;
    qcfg.max_octave = max_octave;
    qcfg.min_confidence = min_confidence;
    qcfg.hysteresis_cents = hysteresis_cents;
    qcfg.stability_hold_hops = stability_hold_hops;
    quantizer.configure(qcfg);

    double packed_point[dxr::autotune::QUANTIZED_POINT_FIELD_COUNT];
    for (jsize i = 0; i < count; ++i) {
        quantizer.quantizePointToArray(
            freqs_ptr[i],
            confs_ptr[i],
            voiced_ptr[i] != JNI_FALSE,
            packed_point
        );
        env->SetDoubleArrayRegion(
            out_packed_points,
            i * dxr::autotune::QUANTIZED_POINT_FIELD_COUNT,
            dxr::autotune::QUANTIZED_POINT_FIELD_COUNT,
            packed_point
        );
    }

    env->ReleaseFloatArrayElements(in_freqs_hz, freqs_ptr, JNI_ABORT);
    env->ReleaseFloatArrayElements(in_confidences, confs_ptr, JNI_ABORT);
    env->ReleaseBooleanArrayElements(in_voiced_flags, voiced_ptr, JNI_ABORT);
    return JNI_TRUE;
}

}  // extern "C"
