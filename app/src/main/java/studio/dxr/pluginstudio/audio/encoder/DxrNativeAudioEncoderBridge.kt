package studio.dxr.pluginstudio.audio.encoder

import studio.dxr.pluginstudio.autotune.DxrAutoTuneNativeBridge

/**
 * Callback sink invoked by native C++17 FLAC and MP3 encoders (`dxr_audio_encoder_jni.cpp`)
 * using a single reusable 32 KB byte transfer buffer.
 *
 * Method names and JVM signatures MUST match `GetMethodID` lookups in
 * `app/src/main/cpp/dxr_autotune/src/dxr_audio_encoder_jni.cpp`.
 */
interface DxrNativeByteSink {
    fun writeBytes(data: ByteArray, length: Int): Boolean
    fun patchBytes(fileOffset: Long, data: ByteArray, length: Int): Boolean
}

/**
 * JNI bridge for DXR's independently authored native C++17 FLAC (RFC 9639) and
 * MP3 (ISO/IEC 11172-3 MPEG-1 Layer III) streaming audio encoders compiled into
 * `libdxr_autotune.so` (and `libdxr_autotune_host.so` during JVM/Host-JNI tests).
 */
object DxrNativeAudioEncoderBridge {

    const val FORMAT_FLAC = 1
    const val FORMAT_MP3 = 2
    const val STATS_FIELD_COUNT = 5

    fun ensureLoaded(): Boolean = DxrAutoTuneNativeBridge.ensureLoaded()

    val lastLoadError: String?
        get() = DxrAutoTuneNativeBridge.lastLoadError

    external fun nativeOpen(
        formatId: Int,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        bitrateKbps: Int,
        expectedTotalFrames: Long,
        byteSink: DxrNativeByteSink,
        outError: Array<String?>
    ): Long

    external fun nativeEncodeFloat(
        handle: Long,
        interleavedPcm: FloatArray,
        frameCount: Int
    ): Boolean

    external fun nativeFinish(handle: Long): Boolean

    external fun nativeGetStats(
        handle: Long,
        outStats: LongArray
    ): Boolean

    external fun nativeGetLastError(handle: Long): String

    external fun nativeClose(handle: Long)
}
