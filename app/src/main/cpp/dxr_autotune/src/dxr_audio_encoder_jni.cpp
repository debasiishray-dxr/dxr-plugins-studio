#include "dxr_audio_encoder.h"

#include <jni.h>
#include <algorithm>
#include <cstdint>
#include <cstring>
#include <new>
#include <string>

using dxr::encoder::AudioEncoderConfig;
using dxr::encoder::AudioEncoderStats;
using dxr::encoder::DxrFlacEncoder;
using dxr::encoder::DxrMp3Encoder;
using dxr::encoder::OutputCodecFormat;

namespace {

constexpr jsize kStatsFieldCount = 5;

struct JniByteSinkContext {
    JavaVM* vm = nullptr;
    jobject sink_global_ref = nullptr;
    jbyteArray transfer_buf_global_ref = nullptr;
    jmethodID write_mid = nullptr;
    jmethodID patch_mid = nullptr;
    static constexpr jint kChunkBytes = 32768;

    JNIEnv* getEnv() const noexcept {
        if (vm == nullptr) return nullptr;
        JNIEnv* env = nullptr;
        if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK) {
            return env;
        }
        return nullptr;
    }

    static bool onWrite(void* user_data, const uint8_t* data, size_t size) {
        auto* ctx = static_cast<JniByteSinkContext*>(user_data);
        if (ctx == nullptr || data == nullptr) return false;
        if (size == 0) return true;
        JNIEnv* env = ctx->getEnv();
        if (env == nullptr) return false;

        size_t offset = 0;
        while (offset < size) {
            const jint chunk = static_cast<jint>(
                std::min<size_t>(size - offset, static_cast<size_t>(kChunkBytes))
            );
            env->SetByteArrayRegion(
                ctx->transfer_buf_global_ref,
                0,
                chunk,
                reinterpret_cast<const jbyte*>(data + offset)
            );
            const jboolean ok = env->CallBooleanMethod(
                ctx->sink_global_ref,
                ctx->write_mid,
                ctx->transfer_buf_global_ref,
                chunk
            );
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                return false;
            }
            if (ok == JNI_FALSE) return false;
            offset += static_cast<size_t>(chunk);
        }
        return true;
    }

    static bool onPatch(void* user_data, int64_t file_offset, const uint8_t* data, size_t size) {
        auto* ctx = static_cast<JniByteSinkContext*>(user_data);
        if (ctx == nullptr || ctx->patch_mid == nullptr || data == nullptr) return false;
        if (size == 0) return true;
        JNIEnv* env = ctx->getEnv();
        if (env == nullptr) return false;

        size_t offset = 0;
        while (offset < size) {
            const jint chunk = static_cast<jint>(
                std::min<size_t>(size - offset, static_cast<size_t>(kChunkBytes))
            );
            env->SetByteArrayRegion(
                ctx->transfer_buf_global_ref,
                0,
                chunk,
                reinterpret_cast<const jbyte*>(data + offset)
            );
            const jboolean ok = env->CallBooleanMethod(
                ctx->sink_global_ref,
                ctx->patch_mid,
                static_cast<jlong>(file_offset + static_cast<int64_t>(offset)),
                ctx->transfer_buf_global_ref,
                chunk
            );
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                return false;
            }
            if (ok == JNI_FALSE) return false;
            offset += static_cast<size_t>(chunk);
        }
        return true;
    }

    void release(JNIEnv* env) noexcept {
        if (env != nullptr) {
            if (transfer_buf_global_ref != nullptr) {
                env->DeleteGlobalRef(transfer_buf_global_ref);
                transfer_buf_global_ref = nullptr;
            }
            if (sink_global_ref != nullptr) {
                env->DeleteGlobalRef(sink_global_ref);
                sink_global_ref = nullptr;
            }
        }
    }
};

struct EncoderHandleBox {
    OutputCodecFormat format = OutputCodecFormat::FLAC;
    DxrFlacEncoder flac;
    DxrMp3Encoder mp3;
    JniByteSinkContext* sink_ctx = nullptr;
    int32_t channels = 2;
    std::string last_error;

    const char* currentError() const noexcept {
        if (!last_error.empty()) return last_error.c_str();
        return (format == OutputCodecFormat::FLAC) ? flac.lastError() : mp3.lastError();
    }
};

inline EncoderHandleBox* fromHandle(jlong handle) noexcept {
    if (handle == 0L) return nullptr;
    return reinterpret_cast<EncoderHandleBox*>(static_cast<intptr_t>(handle));
}

inline void writeErrorOut(JNIEnv* env, jobjectArray out_error, const char* msg) {
    if (out_error != nullptr && env->GetArrayLength(out_error) >= 1 && msg != nullptr) {
        env->SetObjectArrayElement(out_error, 0, env->NewStringUTF(msg));
    }
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_studio_dxr_pluginstudio_audio_encoder_DxrNativeAudioEncoderBridge_nativeOpen(
    JNIEnv* env,
    jobject /*thiz*/,
    jint format_id,
    jint sample_rate,
    jint channels,
    jint bits_per_sample,
    jint bitrate_kbps,
    jlong expected_total_frames,
    jobject byte_sink,
    jobjectArray out_error
) {
    if (byte_sink == nullptr) {
        writeErrorOut(env, out_error, "Native encoder byte sink cannot be null.");
        return 0L;
    }
    if (format_id != 1 && format_id != 2) {
        writeErrorOut(env, out_error, "Unsupported native encoder format id.");
        return 0L;
    }

    auto* box = new (std::nothrow) EncoderHandleBox();
    auto* ctx = new (std::nothrow) JniByteSinkContext();
    if (box == nullptr || ctx == nullptr) {
        delete box;
        delete ctx;
        writeErrorOut(env, out_error, "Out of native memory allocating audio encoder.");
        return 0L;
    }

    if (env->GetJavaVM(&ctx->vm) != JNI_OK) {
        delete box;
        delete ctx;
        writeErrorOut(env, out_error, "Unable to attach JavaVM for native audio encoder.");
        return 0L;
    }

    jclass cls = env->GetObjectClass(byte_sink);
    ctx->write_mid = env->GetMethodID(cls, "writeBytes", "([BI)Z");
    ctx->patch_mid = env->GetMethodID(cls, "patchBytes", "(J[BI)Z");
    env->DeleteLocalRef(cls);

    if (ctx->write_mid == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        delete box;
        delete ctx;
        writeErrorOut(env, out_error, "Byte sink missing writeBytes([BI)Z method.");
        return 0L;
    }

    ctx->sink_global_ref = env->NewGlobalRef(byte_sink);
    jbyteArray local_buf = env->NewByteArray(JniByteSinkContext::kChunkBytes);
    if (ctx->sink_global_ref == nullptr || local_buf == nullptr) {
        if (local_buf != nullptr) env->DeleteLocalRef(local_buf);
        ctx->release(env);
        delete box;
        delete ctx;
        writeErrorOut(env, out_error, "Failed to allocate encoder JNI transfer buffer.");
        return 0L;
    }
    ctx->transfer_buf_global_ref = static_cast<jbyteArray>(env->NewGlobalRef(local_buf));
    env->DeleteLocalRef(local_buf);

    AudioEncoderConfig cfg{};
    cfg.format = (format_id == 1) ? OutputCodecFormat::FLAC : OutputCodecFormat::MP3;
    cfg.sample_rate = static_cast<int32_t>(sample_rate);
    cfg.channels = static_cast<int32_t>(channels);
    cfg.bits_per_sample = static_cast<int32_t>(bits_per_sample);
    cfg.bitrate_kbps = static_cast<int32_t>(bitrate_kbps);
    cfg.expected_total_frames = static_cast<int64_t>(expected_total_frames);

    box->format = cfg.format;
    box->channels = cfg.channels;
    box->sink_ctx = ctx;

    const bool ok = (cfg.format == OutputCodecFormat::FLAC)
        ? box->flac.open(
              cfg,
              &JniByteSinkContext::onWrite,
              (ctx->patch_mid != nullptr) ? &JniByteSinkContext::onPatch : nullptr,
              ctx
          )
        : box->mp3.open(
              cfg,
              &JniByteSinkContext::onWrite,
              (ctx->patch_mid != nullptr) ? &JniByteSinkContext::onPatch : nullptr,
              ctx
          );

    if (!ok) {
        writeErrorOut(env, out_error, box->currentError());
        ctx->release(env);
        delete ctx;
        delete box;
        return 0L;
    }

    return static_cast<jlong>(reinterpret_cast<intptr_t>(box));
}

JNIEXPORT jboolean JNICALL
Java_studio_dxr_pluginstudio_audio_encoder_DxrNativeAudioEncoderBridge_nativeEncodeFloat(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jfloatArray interleaved_pcm,
    jint frame_count
) {
    auto* box = fromHandle(handle);
    if (box == nullptr || interleaved_pcm == nullptr || frame_count < 0) {
        return JNI_FALSE;
    }
    if (frame_count == 0) return JNI_TRUE;

    const jsize arr_len = env->GetArrayLength(interleaved_pcm);
    const jint max_frames = (box->channels > 0) ? static_cast<jint>(arr_len / box->channels) : 0;
    const jint safe_frames = std::min(frame_count, max_frames);
    if (safe_frames <= 0) return JNI_TRUE;

    jfloat* ptr = env->GetFloatArrayElements(interleaved_pcm, nullptr);
    if (ptr == nullptr) return JNI_FALSE;

    const bool ok = (box->format == OutputCodecFormat::FLAC)
        ? box->flac.encodeInterleavedFloat(ptr, static_cast<int32_t>(safe_frames))
        : box->mp3.encodeInterleavedFloat(ptr, static_cast<int32_t>(safe_frames));

    env->ReleaseFloatArrayElements(interleaved_pcm, ptr, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_studio_dxr_pluginstudio_audio_encoder_DxrNativeAudioEncoderBridge_nativeFinish(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong handle
) {
    auto* box = fromHandle(handle);
    if (box == nullptr) return JNI_FALSE;
    const bool ok = (box->format == OutputCodecFormat::FLAC)
        ? box->flac.finish()
        : box->mp3.finish();
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_studio_dxr_pluginstudio_audio_encoder_DxrNativeAudioEncoderBridge_nativeGetStats(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jlongArray out_stats
) {
    auto* box = fromHandle(handle);
    if (box == nullptr || out_stats == nullptr || env->GetArrayLength(out_stats) < kStatsFieldCount) {
        return JNI_FALSE;
    }
    const AudioEncoderStats st = (box->format == OutputCodecFormat::FLAC)
        ? box->flac.stats()
        : box->mp3.stats();
    jlong packed[kStatsFieldCount];
    packed[0] = static_cast<jlong>(st.frames_encoded);
    packed[1] = static_cast<jlong>(st.bytes_written);
    packed[2] = static_cast<jlong>(st.peak_heap_bytes);
    packed[3] = static_cast<jlong>(st.encoder_delay_frames);
    packed[4] = static_cast<jlong>(st.encoder_padding_frames);
    env->SetLongArrayRegion(out_stats, 0, kStatsFieldCount, packed);
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_studio_dxr_pluginstudio_audio_encoder_DxrNativeAudioEncoderBridge_nativeGetLastError(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle
) {
    auto* box = fromHandle(handle);
    if (box == nullptr) return env->NewStringUTF("");
    return env->NewStringUTF(box->currentError());
}

JNIEXPORT void JNICALL
Java_studio_dxr_pluginstudio_audio_encoder_DxrNativeAudioEncoderBridge_nativeClose(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle
) {
    auto* box = fromHandle(handle);
    if (box == nullptr) return;
    box->flac.close();
    box->mp3.close();
    if (box->sink_ctx != nullptr) {
        box->sink_ctx->release(env);
        delete box->sink_ctx;
        box->sink_ctx = nullptr;
    }
    delete box;
}

}  // extern "C"
