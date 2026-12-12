package studio.dxr.pluginstudio.autotune.decoder

import studio.dxr.pluginstudio.autotune.DxrAutoTuneNativeBridge

/**
 * Callback interface consumed by `dxr_audio_decoder_jni.cpp` when decoding from a non-FD
 * byte source (such as an in-memory stream or virtual SAF document stream).
 *
 * Method names and signatures MUST match the JNI `GetMethodID` lookups in
 * `app/src/main/cpp/dxr_autotune/src/dxr_audio_decoder_jni.cpp`.
 */
interface DxrNativeByteSource {
    fun readBytes(dst: ByteArray, maxLen: Int): Int
    fun seekBytes(offset: Long, origin: Int): Boolean
    fun tellBytes(): Long
    fun close()
}

/**
 * JNI bridge for the native C++17 streaming MP3/FLAC decoder compiled into `libdxr_autotune.so`
 * (and `libdxr_autotune_host.so` during JVM/JNI host tests).
 */
object DxrAudioDecoderNativeBridge {

    const val INFO_FIELD_COUNT = 10
    const val STATS_FIELD_COUNT = 4

    fun ensureLoaded(): Boolean = DxrAutoTuneNativeBridge.ensureLoaded()

    val lastLoadError: String?
        get() = DxrAutoTuneNativeBridge.lastLoadError

    external fun nativeOpenFd(
        fd: Int,
        formatId: Int,
        fileSizeBytes: Long,
        outInfo: LongArray,
        outError: Array<String?>
    ): Long

    external fun nativeOpenFilePath(
        filePath: String,
        formatId: Int,
        outInfo: LongArray,
        outError: Array<String?>
    ): Long

    external fun nativeOpenCallbackSource(
        byteSource: DxrNativeByteSource,
        formatId: Int,
        seekable: Boolean,
        outInfo: LongArray,
        outError: Array<String?>
    ): Long

    external fun nativeReadFloat(
        handle: Long,
        outInterleaved: FloatArray,
        maxFrames: Int
    ): Int

    external fun nativeReadPcm16(
        handle: Long,
        outInterleaved: ShortArray,
        maxFrames: Int
    ): Int

    external fun nativeSeekToFrame(
        handle: Long,
        frameIndex: Long
    ): Boolean

    external fun nativeGetStats(
        handle: Long,
        outStats: LongArray
    ): Boolean

    external fun nativeClose(handle: Long)
}
