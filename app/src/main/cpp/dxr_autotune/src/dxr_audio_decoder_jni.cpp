#include "dxr_audio_decoder.h"

#include <jni.h>
#include <algorithm>
#include <cstdint>
#include <cstring>
#include <new>
#include <string>
#include <unistd.h>

using dxr::autotune::AudioCodecFormat;
using dxr::autotune::DecodedAudioInfo;
using dxr::autotune::DxrAudioDecoder;
using dxr::autotune::SeekOrigin;

namespace {

constexpr jsize kInfoFieldCount = 10;
constexpr jsize kStatsFieldCount = 4;

struct DecoderHandleBox {
    DxrAudioDecoder decoder;
    std::string open_error;
};

inline DecoderHandleBox* fromHandle(jlong handle) noexcept {
    if (handle == 0L) return nullptr;
    return reinterpret_cast<DecoderHandleBox*>(static_cast<intptr_t>(handle));
}

inline AudioCodecFormat toCodecFormat(jint format_id) noexcept {
    switch (format_id) {
        case 1: return AudioCodecFormat::WAV;
        case 2: return AudioCodecFormat::MP3;
        case 3: return AudioCodecFormat::FLAC;
        default: return AudioCodecFormat::UNKNOWN;
    }
}

inline void writeInfoArray(JNIEnv* env, jlongArray out_info, const DecodedAudioInfo& info) {
    if (out_info == nullptr) return;
    if (env->GetArrayLength(out_info) < kInfoFieldCount) return;
    jlong packed[kInfoFieldCount];
    packed[0] = static_cast<jlong>(info.format);
    packed[1] = static_cast<jlong>(info.sample_rate);
    packed[2] = static_cast<jlong>(info.channels);
    packed[3] = static_cast<jlong>(info.bits_per_sample);
    packed[4] = static_cast<jlong>(info.total_pcm_frames);
    packed[5] = static_cast<jlong>(info.duration_ms);
    packed[6] = static_cast<jlong>(info.is_seekable);
    packed[7] = static_cast<jlong>(info.current_heap_bytes);
    packed[8] = static_cast<jlong>(info.peak_heap_bytes);
    packed[9] = static_cast<jlong>(info.io_buffer_bytes);
    env->SetLongArrayRegion(out_info, 0, kInfoFieldCount, packed);
}

/**
 * Callback bridge allowing native dr_mp3/dr_flac to stream incrementally from any Kotlin
 * DxrNativeByteSource (e.g., non-FD InputStream or in-memory test byte source) using a single
 * reusable 16 KB JNI byte[] buffer (zero per-read Java heap allocations).
 */
struct JniByteSourceContext {
    JavaVM* vm = nullptr;
    jobject source_global_ref = nullptr;
    jbyteArray transfer_buf_global_ref = nullptr;
    jmethodID read_mid = nullptr;
    jmethodID seek_mid = nullptr;
    jmethodID tell_mid = nullptr;
    jmethodID close_mid = nullptr;
    static constexpr jint kChunkBytes = 16384;

    JNIEnv* getEnv() const noexcept {
        if (vm == nullptr) return nullptr;
        JNIEnv* env = nullptr;
        const jint status = vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
        if (status == JNI_OK) return env;
        return nullptr;
    }

    static size_t onRead(void* user_data, void* out_buffer, size_t bytes_to_read) {
        auto* ctx = static_cast<JniByteSourceContext*>(user_data);
        if (ctx == nullptr || out_buffer == nullptr || bytes_to_read == 0) return 0;
        JNIEnv* env = ctx->getEnv();
        if (env == nullptr) return 0;

        auto* dst = static_cast<jbyte*>(out_buffer);
        size_t total = 0;
        while (total < bytes_to_read) {
            const jint to_ask = static_cast<jint>(
                std::min<size_t>(bytes_to_read - total, static_cast<size_t>(kChunkBytes))
            );
            const jint got = env->CallIntMethod(
                ctx->source_global_ref,
                ctx->read_mid,
                ctx->transfer_buf_global_ref,
                to_ask
            );
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                break;
            }
            if (got <= 0) {
                break;
            }
            const jint safe_got = std::min(got, to_ask);
            env->GetByteArrayRegion(ctx->transfer_buf_global_ref, 0, safe_got, dst + total);
            total += static_cast<size_t>(safe_got);
            if (safe_got < to_ask) {
                break;
            }
        }
        return total;
    }

    static bool onSeek(void* user_data, int64_t offset, SeekOrigin origin) {
        auto* ctx = static_cast<JniByteSourceContext*>(user_data);
        if (ctx == nullptr || ctx->seek_mid == nullptr) return false;
        JNIEnv* env = ctx->getEnv();
        if (env == nullptr) return false;
        const jboolean ok = env->CallBooleanMethod(
            ctx->source_global_ref,
            ctx->seek_mid,
            static_cast<jlong>(offset),
            static_cast<jint>(origin)
        );
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return false;
        }
        return ok != JNI_FALSE;
    }

    static bool onTell(void* user_data, int64_t* out_cursor) {
        auto* ctx = static_cast<JniByteSourceContext*>(user_data);
        if (ctx == nullptr || ctx->tell_mid == nullptr || out_cursor == nullptr) return false;
        JNIEnv* env = ctx->getEnv();
        if (env == nullptr) return false;
        const jlong pos = env->CallLongMethod(ctx->source_global_ref, ctx->tell_mid);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return false;
        }
        if (pos < 0) return false;
        *out_cursor = static_cast<int64_t>(pos);
        return true;
    }

    static void onClose(void* user_data) {
        auto* ctx = static_cast<JniByteSourceContext*>(user_data);
        if (ctx == nullptr) return;
        JNIEnv* env = ctx->getEnv();
        if (env != nullptr) {
            if (ctx->source_global_ref != nullptr && ctx->close_mid != nullptr) {
                env->CallVoidMethod(ctx->source_global_ref, ctx->close_mid);
                if (env->ExceptionCheck()) env->ExceptionClear();
            }
            if (ctx->transfer_buf_global_ref != nullptr) {
                env->DeleteGlobalRef(ctx->transfer_buf_global_ref);
            }
            if (ctx->source_global_ref != nullptr) {
                env->DeleteGlobalRef(ctx->source_global_ref);
            }
        }
        delete ctx;
    }
};

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_studio_dxr_pluginstudio_autotune_decoder_DxrAudioDecoderNativeBridge_nativeOpenFd(
    JNIEnv* env,
    jobject /*thiz*/,
    jint fd,
    jint format_id,
    jlong file_size_bytes,
    jlongArray out_info,
    jobjectArray out_error
) {
    auto* box = new (std::nothrow) DecoderHandleBox();
    if (box == nullptr) {
        return 0L;
    }

    // Duplicate FD so Java ParcelFileDescriptor can be safely closed independently
    const int dup_fd = ::dup(static_cast<int>(fd));
    if (dup_fd < 0) {
        if (out_error != nullptr && env->GetArrayLength(out_error) >= 1) {
            env->SetObjectArrayElement(
                out_error,
                0,
                env->NewStringUTF("Failed to duplicate file descriptor for streaming audio decoder.")
            );
        }
        delete box;
        return 0L;
    }

    if (!box->decoder.openFromFd(dup_fd, toCodecFormat(format_id), static_cast<int64_t>(file_size_bytes), true)) {
        if (out_error != nullptr && env->GetArrayLength(out_error) >= 1) {
            env->SetObjectArrayElement(out_error, 0, env->NewStringUTF(box->decoder.lastError()));
        }
        delete box;
        return 0L;
    }

    writeInfoArray(env, out_info, box->decoder.info());
    return static_cast<jlong>(reinterpret_cast<intptr_t>(box));
}

JNIEXPORT jlong JNICALL
Java_studio_dxr_pluginstudio_autotune_decoder_DxrAudioDecoderNativeBridge_nativeOpenFilePath(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring file_path,
    jint format_id,
    jlongArray out_info,
    jobjectArray out_error
) {
    if (file_path == nullptr) {
        return 0L;
    }
    auto* box = new (std::nothrow) DecoderHandleBox();
    if (box == nullptr) {
        return 0L;
    }

    const char* path_chars = env->GetStringUTFChars(file_path, nullptr);
    if (path_chars == nullptr) {
        delete box;
        return 0L;
    }
    const bool ok = box->decoder.openFromFilePath(path_chars, toCodecFormat(format_id));
    env->ReleaseStringUTFChars(file_path, path_chars);

    if (!ok) {
        if (out_error != nullptr && env->GetArrayLength(out_error) >= 1) {
            env->SetObjectArrayElement(out_error, 0, env->NewStringUTF(box->decoder.lastError()));
        }
        delete box;
        return 0L;
    }

    writeInfoArray(env, out_info, box->decoder.info());
    return static_cast<jlong>(reinterpret_cast<intptr_t>(box));
}

JNIEXPORT jlong JNICALL
Java_studio_dxr_pluginstudio_autotune_decoder_DxrAudioDecoderNativeBridge_nativeOpenCallbackSource(
    JNIEnv* env,
    jobject /*thiz*/,
    jobject byte_source,
    jint format_id,
    jboolean seekable,
    jlongArray out_info,
    jobjectArray out_error
) {
    if (byte_source == nullptr) {
        return 0L;
    }
    auto* box = new (std::nothrow) DecoderHandleBox();
    auto* ctx = new (std::nothrow) JniByteSourceContext();
    if (box == nullptr || ctx == nullptr) {
        delete box;
        delete ctx;
        return 0L;
    }

    if (env->GetJavaVM(&ctx->vm) != JNI_OK) {
        delete box;
        delete ctx;
        return 0L;
    }

    jclass cls = env->GetObjectClass(byte_source);
    ctx->read_mid = env->GetMethodID(cls, "readBytes", "([BI)I");
    ctx->seek_mid = env->GetMethodID(cls, "seekBytes", "(JI)Z");
    ctx->tell_mid = env->GetMethodID(cls, "tellBytes", "()J");
    ctx->close_mid = env->GetMethodID(cls, "close", "()V");
    env->DeleteLocalRef(cls);

    if (ctx->read_mid == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        delete box;
        delete ctx;
        return 0L;
    }

    ctx->source_global_ref = env->NewGlobalRef(byte_source);
    jbyteArray local_buf = env->NewByteArray(JniByteSourceContext::kChunkBytes);
    if (ctx->source_global_ref == nullptr || local_buf == nullptr) {
        if (local_buf != nullptr) env->DeleteLocalRef(local_buf);
        if (ctx->source_global_ref != nullptr) env->DeleteGlobalRef(ctx->source_global_ref);
        delete box;
        delete ctx;
        return 0L;
    }
    ctx->transfer_buf_global_ref = static_cast<jbyteArray>(env->NewGlobalRef(local_buf));
    env->DeleteLocalRef(local_buf);

    const bool ok = box->decoder.openFromCallbacks(
        toCodecFormat(format_id),
        &JniByteSourceContext::onRead,
        (ctx->seek_mid != nullptr) ? &JniByteSourceContext::onSeek : nullptr,
        (ctx->tell_mid != nullptr) ? &JniByteSourceContext::onTell : nullptr,
        &JniByteSourceContext::onClose,
        ctx,
        seekable != JNI_FALSE
    );

    if (!ok) {
        if (out_error != nullptr && env->GetArrayLength(out_error) >= 1) {
            env->SetObjectArrayElement(out_error, 0, env->NewStringUTF(box->decoder.lastError()));
        }
        // openFromCallbacks already closed & freed ctx on failure
        delete box;
        return 0L;
    }

    writeInfoArray(env, out_info, box->decoder.info());
    return static_cast<jlong>(reinterpret_cast<intptr_t>(box));
}

JNIEXPORT jint JNICALL
Java_studio_dxr_pluginstudio_autotune_decoder_DxrAudioDecoderNativeBridge_nativeReadFloat(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jfloatArray out_interleaved,
    jint max_frames
) {
    auto* box = fromHandle(handle);
    if (box == nullptr || out_interleaved == nullptr || max_frames <= 0 || !box->decoder.isOpen()) {
        return 0;
    }
    const DecodedAudioInfo info = box->decoder.info();
    const jsize arr_len = env->GetArrayLength(out_interleaved);
    const jint safe_frames = std::min(
        max_frames,
        info.channels > 0 ? static_cast<jint>(arr_len / info.channels) : 0
    );
    if (safe_frames <= 0) return 0;

    jfloat* ptr = env->GetFloatArrayElements(out_interleaved, nullptr);
    if (ptr == nullptr) return 0;
    const int64_t read_frames = box->decoder.readInterleavedFloat(ptr, static_cast<int64_t>(safe_frames));
    env->ReleaseFloatArrayElements(out_interleaved, ptr, 0);
    return static_cast<jint>(read_frames);
}

JNIEXPORT jint JNICALL
Java_studio_dxr_pluginstudio_autotune_decoder_DxrAudioDecoderNativeBridge_nativeReadPcm16(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jshortArray out_interleaved,
    jint max_frames
) {
    auto* box = fromHandle(handle);
    if (box == nullptr || out_interleaved == nullptr || max_frames <= 0 || !box->decoder.isOpen()) {
        return 0;
    }
    const DecodedAudioInfo info = box->decoder.info();
    const jsize arr_len = env->GetArrayLength(out_interleaved);
    const jint safe_frames = std::min(
        max_frames,
        info.channels > 0 ? static_cast<jint>(arr_len / info.channels) : 0
    );
    if (safe_frames <= 0) return 0;

    jshort* ptr = env->GetShortArrayElements(out_interleaved, nullptr);
    if (ptr == nullptr) return 0;
    const int64_t read_frames = box->decoder.readInterleavedPcm16(ptr, static_cast<int64_t>(safe_frames));
    env->ReleaseShortArrayElements(out_interleaved, ptr, 0);
    return static_cast<jint>(read_frames);
}

JNIEXPORT jboolean JNICALL
Java_studio_dxr_pluginstudio_autotune_decoder_DxrAudioDecoderNativeBridge_nativeSeekToFrame(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong handle,
    jlong frame_index
) {
    auto* box = fromHandle(handle);
    if (box == nullptr || !box->decoder.isOpen()) return JNI_FALSE;
    return box->decoder.seekToFrame(static_cast<int64_t>(frame_index)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_studio_dxr_pluginstudio_autotune_decoder_DxrAudioDecoderNativeBridge_nativeGetStats(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jlongArray out_stats
) {
    auto* box = fromHandle(handle);
    if (box == nullptr || out_stats == nullptr || env->GetArrayLength(out_stats) < kStatsFieldCount) {
        return JNI_FALSE;
    }
    const DecodedAudioInfo info = box->decoder.info();
    jlong stats[kStatsFieldCount];
    stats[0] = static_cast<jlong>(box->decoder.currentFrame());
    stats[1] = static_cast<jlong>(info.current_heap_bytes);
    stats[2] = static_cast<jlong>(info.peak_heap_bytes);
    stats[3] = static_cast<jlong>(info.io_buffer_bytes);
    env->SetLongArrayRegion(out_stats, 0, kStatsFieldCount, stats);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_studio_dxr_pluginstudio_autotune_decoder_DxrAudioDecoderNativeBridge_nativeClose(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong handle
) {
    auto* box = fromHandle(handle);
    if (box == nullptr) return;
    box->decoder.close();
    delete box;
}

}  // extern "C"
