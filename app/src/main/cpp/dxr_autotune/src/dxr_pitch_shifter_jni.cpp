#include "dxr_pitch_shifter.h"

#include <jni.h>
#include <algorithm>
#include <cstdint>
#include <new>
#include <vector>

using dxr::autotune::DxrPitchShifter;
using dxr::autotune::PitchContourPoint;
using dxr::autotune::PitchControlFrame;
using dxr::autotune::PitchShifterConfig;
using dxr::autotune::PitchShifterStats;

namespace {

constexpr jsize kStatsFieldCount = 9;

inline DxrPitchShifter* fromHandle(jlong handle) noexcept {
    if (handle == 0L) return nullptr;
    return reinterpret_cast<DxrPitchShifter*>(static_cast<intptr_t>(handle));
}

inline void writeStats(JNIEnv* env, jdoubleArray out_stats, const PitchShifterStats& s) noexcept {
    if (out_stats == nullptr) return;
    if (env->GetArrayLength(out_stats) < kStatsFieldCount) return;
    double packed[kStatsFieldCount];
    packed[0] = static_cast<double>(s.frames_processed);
    packed[1] = static_cast<double>(s.voiced_frames_shifted);
    packed[2] = static_cast<double>(s.bypassed_frames);
    packed[3] = static_cast<double>(s.peak_abs);
    packed[4] = static_cast<double>(s.clipped_samples);
    packed[5] = static_cast<double>(s.memory_bytes);
    packed[6] = static_cast<double>(s.latency_frames);
    packed[7] = static_cast<double>(s.last_applied_ratio);
    packed[8] = static_cast<double>(s.last_wet_mix);
    env->SetDoubleArrayRegion(out_stats, 0, kStatsFieldCount, packed);
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrPitchShifterNativeBridge_nativeCreate(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint sample_rate,
    jint channels,
    jfloat min_freq_hz,
    jfloat max_freq_hz,
    jfloat min_confidence,
    jfloat max_shift_cents
) {
    auto* shifter = new (std::nothrow) DxrPitchShifter();
    if (shifter == nullptr) return 0L;

    PitchShifterConfig cfg{};
    cfg.sample_rate = sample_rate;
    cfg.channels = channels;
    cfg.min_frequency_hz = min_freq_hz;
    cfg.max_frequency_hz = max_freq_hz;
    cfg.min_confidence = min_confidence;
    cfg.max_shift_cents = max_shift_cents;

    if (!shifter->configure(cfg)) {
        delete shifter;
        return 0L;
    }
    return static_cast<jlong>(reinterpret_cast<intptr_t>(shifter));
}

JNIEXPORT void JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrPitchShifterNativeBridge_nativeReset(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong handle
) {
    auto* shifter = fromHandle(handle);
    if (shifter != nullptr) {
        shifter->reset();
    }
}

JNIEXPORT void JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrPitchShifterNativeBridge_nativeDestroy(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong handle
) {
    auto* shifter = fromHandle(handle);
    delete shifter;
}

JNIEXPORT jint JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrPitchShifterNativeBridge_nativeGetLatencyFrames(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong handle
) {
    auto* shifter = fromHandle(handle);
    return (shifter != nullptr) ? static_cast<jint>(shifter->latencyFrames()) : 0;
}

JNIEXPORT jboolean JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrPitchShifterNativeBridge_nativeSetContour(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jlongArray frame_indices,
    jfloatArray source_freqs_hz,
    jfloatArray target_freqs_hz,
    jfloatArray correction_cents,
    jfloatArray confidences,
    jbooleanArray voiced_flags,
    jbooleanArray target_valid_flags,
    jbooleanArray transition_flags
) {
    auto* shifter = fromHandle(handle);
    if (shifter == nullptr) return JNI_FALSE;

    if (frame_indices == nullptr || source_freqs_hz == nullptr || target_freqs_hz == nullptr ||
        correction_cents == nullptr || confidences == nullptr || voiced_flags == nullptr ||
        target_valid_flags == nullptr || transition_flags == nullptr) {
        shifter->clearContour();
        return JNI_TRUE;
    }

    const jsize n = env->GetArrayLength(frame_indices);
    if (n <= 0) {
        shifter->clearContour();
        return JNI_TRUE;
    }
    if (env->GetArrayLength(source_freqs_hz) < n ||
        env->GetArrayLength(target_freqs_hz) < n ||
        env->GetArrayLength(correction_cents) < n ||
        env->GetArrayLength(confidences) < n ||
        env->GetArrayLength(voiced_flags) < n ||
        env->GetArrayLength(target_valid_flags) < n ||
        env->GetArrayLength(transition_flags) < n) {
        return JNI_FALSE;
    }

    jlong* frames = env->GetLongArrayElements(frame_indices, nullptr);
    jfloat* src_f = env->GetFloatArrayElements(source_freqs_hz, nullptr);
    jfloat* tgt_f = env->GetFloatArrayElements(target_freqs_hz, nullptr);
    jfloat* cents = env->GetFloatArrayElements(correction_cents, nullptr);
    jfloat* confs = env->GetFloatArrayElements(confidences, nullptr);
    jboolean* voiced = env->GetBooleanArrayElements(voiced_flags, nullptr);
    jboolean* valid = env->GetBooleanArrayElements(target_valid_flags, nullptr);
    jboolean* trans = env->GetBooleanArrayElements(transition_flags, nullptr);

    bool ok = false;
    if (frames != nullptr && src_f != nullptr && tgt_f != nullptr && cents != nullptr &&
        confs != nullptr && voiced != nullptr && valid != nullptr && trans != nullptr) {
        std::vector<PitchContourPoint> pts(static_cast<size_t>(n));
        for (jsize i = 0; i < n; ++i) {
            auto& p = pts[static_cast<size_t>(i)];
            p.frame_index = static_cast<int64_t>(frames[i]);
            p.control.source_freq_hz = src_f[i];
            p.control.target_freq_hz = tgt_f[i];
            p.control.correction_cents = cents[i];
            p.control.confidence = confs[i];
            p.control.voiced = (voiced[i] != JNI_FALSE);
            p.control.target_valid = (valid[i] != JNI_FALSE);
            p.control.target_transition = (trans[i] != JNI_FALSE);
        }
        ok = shifter->setContour(pts.data(), pts.size());
    }

    if (frames != nullptr) env->ReleaseLongArrayElements(frame_indices, frames, JNI_ABORT);
    if (src_f != nullptr) env->ReleaseFloatArrayElements(source_freqs_hz, src_f, JNI_ABORT);
    if (tgt_f != nullptr) env->ReleaseFloatArrayElements(target_freqs_hz, tgt_f, JNI_ABORT);
    if (cents != nullptr) env->ReleaseFloatArrayElements(correction_cents, cents, JNI_ABORT);
    if (confs != nullptr) env->ReleaseFloatArrayElements(confidences, confs, JNI_ABORT);
    if (voiced != nullptr) env->ReleaseBooleanArrayElements(voiced_flags, voiced, JNI_ABORT);
    if (valid != nullptr) env->ReleaseBooleanArrayElements(target_valid_flags, valid, JNI_ABORT);
    if (trans != nullptr) env->ReleaseBooleanArrayElements(transition_flags, trans, JNI_ABORT);

    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrPitchShifterNativeBridge_nativeProcessBlock(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jfloatArray in_interleaved,
    jfloatArray out_interleaved,
    jint frame_count,
    jfloat source_freq_hz,
    jfloat target_freq_hz,
    jfloat correction_cents,
    jfloat confidence,
    jboolean voiced,
    jboolean target_valid,
    jboolean target_transition
) {
    auto* shifter = fromHandle(handle);
    if (shifter == nullptr || in_interleaved == nullptr || out_interleaved == nullptr || frame_count <= 0) {
        return 0;
    }

    const int32_t ch = shifter->channels();
    const jsize max_in = env->GetArrayLength(in_interleaved) / ch;
    const jsize max_out = env->GetArrayLength(out_interleaved) / ch;
    const jint safe_frames = std::min(frame_count, std::min(max_in, max_out));
    if (safe_frames <= 0) return 0;

    jfloat* in_ptr = env->GetFloatArrayElements(in_interleaved, nullptr);
    jfloat* out_ptr = env->GetFloatArrayElements(out_interleaved, nullptr);
    size_t processed = 0;

    if (in_ptr != nullptr && out_ptr != nullptr) {
        PitchControlFrame ctrl{};
        ctrl.source_freq_hz = source_freq_hz;
        ctrl.target_freq_hz = target_freq_hz;
        ctrl.correction_cents = correction_cents;
        ctrl.confidence = confidence;
        ctrl.voiced = (voiced != JNI_FALSE);
        ctrl.target_valid = (target_valid != JNI_FALSE);
        ctrl.target_transition = (target_transition != JNI_FALSE);

        processed = shifter->processBlock(in_ptr, out_ptr, static_cast<size_t>(safe_frames), ctrl);
    }

    if (in_ptr != nullptr) env->ReleaseFloatArrayElements(in_interleaved, in_ptr, JNI_ABORT);
    if (out_ptr != nullptr) env->ReleaseFloatArrayElements(out_interleaved, out_ptr, 0);
    return static_cast<jint>(processed);
}

JNIEXPORT jint JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrPitchShifterNativeBridge_nativeProcessBlockWithContour(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jfloatArray in_interleaved,
    jfloatArray out_interleaved,
    jint frame_count,
    jlong first_input_frame_index
) {
    auto* shifter = fromHandle(handle);
    if (shifter == nullptr || in_interleaved == nullptr || out_interleaved == nullptr || frame_count <= 0) {
        return 0;
    }

    const int32_t ch = shifter->channels();
    const jsize max_in = env->GetArrayLength(in_interleaved) / ch;
    const jsize max_out = env->GetArrayLength(out_interleaved) / ch;
    const jint safe_frames = std::min(frame_count, std::min(max_in, max_out));
    if (safe_frames <= 0) return 0;

    jfloat* in_ptr = env->GetFloatArrayElements(in_interleaved, nullptr);
    jfloat* out_ptr = env->GetFloatArrayElements(out_interleaved, nullptr);
    size_t processed = 0;

    if (in_ptr != nullptr && out_ptr != nullptr) {
        processed = shifter->processBlockWithContour(
            in_ptr,
            out_ptr,
            static_cast<size_t>(safe_frames),
            static_cast<int64_t>(first_input_frame_index)
        );
    }

    if (in_ptr != nullptr) env->ReleaseFloatArrayElements(in_interleaved, in_ptr, JNI_ABORT);
    if (out_ptr != nullptr) env->ReleaseFloatArrayElements(out_interleaved, out_ptr, 0);
    return static_cast<jint>(processed);
}

JNIEXPORT jboolean JNICALL
Java_studio_dxr_pluginstudio_autotune_DxrPitchShifterNativeBridge_nativeGetStats(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jdoubleArray out_stats
) {
    auto* shifter = fromHandle(handle);
    if (shifter == nullptr || out_stats == nullptr) return JNI_FALSE;
    writeStats(env, out_stats, shifter->stats());
    return JNI_TRUE;
}

}  // extern "C"
