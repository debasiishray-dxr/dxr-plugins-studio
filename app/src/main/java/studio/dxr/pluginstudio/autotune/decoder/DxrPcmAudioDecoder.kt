package studio.dxr.pluginstudio.autotune.decoder

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import studio.dxr.pluginstudio.arrangement.StreamingWavClipReader
import studio.dxr.pluginstudio.arrangement.WavStreamHeaderParser
import studio.dxr.pluginstudio.arrangement.WavStreamSpec
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Unified stream metadata produced by [DxrPcmAudioDecoder] for WAV, MP3, and FLAC files.
 */
data class DxrDecodedAudioInfo(
    val format: DxrAudioFormat,
    val sampleRate: Int,
    val channels: Int,
    val bitDepth: Int,
    val audioFormatTag: Int,
    val totalFrames: Long,
    val durationMs: Long,
    val isSeekable: Boolean,
    val encodingLabel: String,
    val ioBufferBytes: Long,
    val nativeHeapBytes: Long = 0L,
    val nativePeakHeapBytes: Long = 0L
)

/**
 * Unified streaming PCM audio decoder contract for DXR Custom AutoTune Stage 2.5:
 *
 * `Audio File URI -> Format Detection -> Format-Specific Decoder -> Unified PCM Stream`
 *
 * Guarantees:
 * - Decodes incrementally in bounded blocks (never loads full long files into RAM).
 * - Preserves frame order, channel layout (mono/stereo), and timestamps.
 * - Clean EOF signaling (returns 0 when no more frames are available).
 * - Safe seeking where supported and leak-free resource cleanup in [close].
 */
interface DxrPcmAudioDecoder : Closeable {
    val info: DxrDecodedAudioInfo

    /**
     * Decodes up to [maxFrames] interleaved float PCM frames in [-1f, 1f].
     * [outInterleaved] must have length >= `maxFrames * info.channels`.
     * Returns actual PCM frames read (0 on EOF).
     */
    fun readInterleavedFloats(outInterleaved: FloatArray, maxFrames: Int): Int

    /**
     * Decodes up to [maxFrames] interleaved signed 16-bit PCM frames.
     * [outInterleaved] must have length >= `maxFrames * info.channels`.
     * Returns actual PCM frames read (0 on EOF).
     */
    fun readInterleavedPcm16(outInterleaved: ShortArray, maxFrames: Int): Int

    /**
     * Seeks to the given absolute PCM frame index when [info.isSeekable] is true.
     */
    fun seekToFrame(frameIndex: Long): Boolean

    fun currentFrame(): Long

    fun currentNativeHeapBytes(): Long = info.nativeHeapBytes

    fun peakNativeHeapBytes(): Long = info.nativePeakHeapBytes
}

/**
 * Streaming WAV decoder wrapping the existing DXR [WavStreamHeaderParser] and
 * [StreamingWavClipReader] sample decoder. Preserves 100% of Stage 1/2 WAV functionality
 * (8/16/24/32-bit PCM and 32-bit IEEE Float, mono & stereo) with bounded chunk buffers.
 */
class WavPcmAudioDecoder private constructor(
    private val spec: WavStreamSpec,
    private val inputStream: InputStream?,
    private val randomAccessFile: RandomAccessFile?,
    private val pfdStream: FileInputStream? = null,
    private val parcelFileDescriptor: ParcelFileDescriptor? = null,
    override val info: DxrDecodedAudioInfo
) : DxrPcmAudioDecoder {

    private val rawChunkBytes = ByteArray(STREAM_CHUNK_FRAMES * spec.bytesPerFrame.coerceAtLeast(1))
    private var framesReadSoFar: Long = 0L
    private var closed: Boolean = false

    override fun readInterleavedFloats(outInterleaved: FloatArray, maxFrames: Int): Int {
        if (closed || maxFrames <= 0) return 0
        val remaining = (spec.totalSourceFrames - framesReadSoFar).coerceAtLeast(0L)
        if (remaining <= 0L) return 0

        val maxByOut = outInterleaved.size / spec.channels.coerceAtLeast(1)
        val toRead = minOf(maxFrames.toLong(), remaining, maxByOut.toLong(), STREAM_CHUNK_FRAMES.toLong()).toInt()
        if (toRead <= 0) return 0

        val bytesNeeded = toRead * spec.bytesPerFrame
        val bytesRead = readRawBytes(rawChunkBytes, bytesNeeded)
        val framesGot = bytesRead / spec.bytesPerFrame
        if (framesGot <= 0) return 0

        val ch = spec.channels
        val bps = spec.bytesPerSample
        var byteOffset = 0
        var outIdx = 0
        for (f in 0 until framesGot) {
            for (c in 0 until ch) {
                outInterleaved[outIdx++] = StreamingWavClipReader.decodeSample(
                    rawChunkBytes,
                    byteOffset,
                    spec.audioFormat,
                    spec.bitDepth
                )
                byteOffset += bps
            }
        }
        framesReadSoFar += framesGot.toLong()
        return framesGot
    }

    override fun readInterleavedPcm16(outInterleaved: ShortArray, maxFrames: Int): Int {
        if (closed || maxFrames <= 0) return 0
        val remaining = (spec.totalSourceFrames - framesReadSoFar).coerceAtLeast(0L)
        if (remaining <= 0L) return 0

        val maxByOut = outInterleaved.size / spec.channels.coerceAtLeast(1)
        val toRead = minOf(maxFrames.toLong(), remaining, maxByOut.toLong(), STREAM_CHUNK_FRAMES.toLong()).toInt()
        if (toRead <= 0) return 0

        val bytesNeeded = toRead * spec.bytesPerFrame
        val bytesRead = readRawBytes(rawChunkBytes, bytesNeeded)
        val framesGot = bytesRead / spec.bytesPerFrame
        if (framesGot <= 0) return 0

        val ch = spec.channels
        val bps = spec.bytesPerSample
        var byteOffset = 0
        var outIdx = 0
        if (spec.audioFormat == 1 && spec.bitDepth == 16) {
            // Fast path for PCM16 WAV (exact lossless pass-through)
            for (i in 0 until framesGot * ch) {
                val lo = rawChunkBytes[byteOffset].toInt() and 0xFF
                val hi = rawChunkBytes[byteOffset + 1].toInt()
                outInterleaved[outIdx++] = ((hi shl 8) or lo).toShort()
                byteOffset += 2
            }
        } else {
            for (f in 0 until framesGot) {
                for (c in 0 until ch) {
                    val sample = StreamingWavClipReader.decodeSample(
                        rawChunkBytes,
                        byteOffset,
                        spec.audioFormat,
                        spec.bitDepth
                    ).coerceIn(-1f, 1f)
                    outInterleaved[outIdx++] = (sample * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                    byteOffset += bps
                }
            }
        }
        framesReadSoFar += framesGot.toLong()
        return framesGot
    }

    override fun seekToFrame(frameIndex: Long): Boolean {
        if (closed) return false
        val clamped = frameIndex.coerceIn(0L, spec.totalSourceFrames)
        val bytePos = spec.dataOffsetBytes + clamped * spec.bytesPerFrame.toLong()
        return try {
            when {
                randomAccessFile != null -> {
                    randomAccessFile.seek(bytePos)
                    framesReadSoFar = clamped
                    true
                }
                pfdStream != null -> {
                    pfdStream.channel.position(bytePos)
                    framesReadSoFar = clamped
                    true
                }
                else -> false
            }
        } catch (_: Exception) {
            false
        }
    }

    override fun currentFrame(): Long = framesReadSoFar

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        runCatching { inputStream?.close() }
        runCatching { randomAccessFile?.close() }
        runCatching { pfdStream?.close() }
        runCatching { parcelFileDescriptor?.close() }
    }

    private fun readRawBytes(dst: ByteArray, length: Int): Int {
        var total = 0
        while (total < length) {
            val n = when {
                randomAccessFile != null -> randomAccessFile.read(dst, total, length - total)
                pfdStream != null -> {
                    val bb = ByteBuffer.wrap(dst, total, length - total)
                    pfdStream.channel.read(bb)
                }
                else -> inputStream?.read(dst, total, length - total) ?: -1
            }
            if (n <= 0) break
            total += n
        }
        return total
    }

    companion object {
        const val STREAM_CHUNK_FRAMES = 4096

        fun openFromStream(inputStream: InputStream): Result<WavPcmAudioDecoder> {
            val spec = WavStreamHeaderParser.parse(inputStream).getOrElse { return Result.failure(it) }
            validateSpec(spec)?.let { return Result.failure(it) }
            return Result.success(
                WavPcmAudioDecoder(
                    spec = spec,
                    inputStream = inputStream,
                    randomAccessFile = null,
                    info = buildInfo(spec, isSeekable = false)
                )
            )
        }

        fun openFromFile(file: File): Result<WavPcmAudioDecoder> {
            var raf: RandomAccessFile? = null
            return try {
                val spec = FileInputStream(file).use { fis ->
                    WavStreamHeaderParser.parse(fis).getOrElse { return Result.failure(it) }
                }
                validateSpec(spec)?.let { return Result.failure(it) }
                raf = RandomAccessFile(file, "r")
                raf.seek(spec.dataOffsetBytes)
                Result.success(
                    WavPcmAudioDecoder(
                        spec = spec,
                        inputStream = null,
                        randomAccessFile = raf,
                        info = buildInfo(spec, isSeekable = true)
                    )
                )
            } catch (err: Exception) {
                runCatching { raf?.close() }
                Result.failure(err)
            }
        }

        fun openFromParcelFileDescriptor(pfd: ParcelFileDescriptor): Result<WavPcmAudioDecoder> {
            var fis: FileInputStream? = null
            return try {
                fis = FileInputStream(pfd.fileDescriptor)
                val spec = WavStreamHeaderParser.parse(fis).getOrElse {
                    runCatching { fis.close() }
                    runCatching { pfd.close() }
                    return Result.failure(it)
                }
                validateSpec(spec)?.let {
                    runCatching { fis.close() }
                    runCatching { pfd.close() }
                    return Result.failure(it)
                }
                val seekable = runCatching {
                    fis.channel.position(spec.dataOffsetBytes)
                    true
                }.getOrDefault(false)
                Result.success(
                    WavPcmAudioDecoder(
                        spec = spec,
                        inputStream = if (seekable) null else fis,
                        randomAccessFile = null,
                        pfdStream = if (seekable) fis else null,
                        parcelFileDescriptor = pfd,
                        info = buildInfo(spec, isSeekable = seekable)
                    )
                )
            } catch (err: Exception) {
                runCatching { fis?.close() }
                runCatching { pfd.close() }
                Result.failure(err)
            }
        }

        private fun validateSpec(spec: WavStreamSpec): IllegalArgumentException? {
            if (spec.sampleRate !in 8_000..192_000) {
                return IllegalArgumentException(
                    "Unsupported WAV sample rate (${spec.sampleRate} Hz). Supported range: 8 kHz – 192 kHz."
                )
            }
            if (spec.channels !in 1..2) {
                return IllegalArgumentException(
                    "Unsupported WAV channel count (${spec.channels}). Mono and stereo WAV files are supported."
                )
            }
            return null
        }

        private fun buildInfo(spec: WavStreamSpec, isSeekable: Boolean): DxrDecodedAudioInfo {
            val enc = if (spec.audioFormat == 3 && spec.bitDepth == 32) {
                "WAV 32-bit Float"
            } else {
                "WAV ${spec.bitDepth}-bit PCM"
            }
            val durationMs = if (spec.sampleRate > 0) {
                (spec.totalSourceFrames * 1000L) / spec.sampleRate.toLong()
            } else {
                0L
            }
            return DxrDecodedAudioInfo(
                format = DxrAudioFormat.WAV,
                sampleRate = spec.sampleRate,
                channels = spec.channels,
                bitDepth = spec.bitDepth,
                audioFormatTag = spec.audioFormat,
                totalFrames = spec.totalSourceFrames,
                durationMs = durationMs,
                isSeekable = isSeekable,
                encodingLabel = enc,
                ioBufferBytes = (STREAM_CHUNK_FRAMES * spec.bytesPerFrame).toLong()
            )
        }
    }
}

/**
 * Native C++17 streaming MP3/FLAC decoder backed by `dr_mp3` & `dr_flac` (MIT-0 / Public Domain)
 * inside `libdxr_autotune.so`.
 */
class NativeStreamingAudioDecoder private constructor(
    private var nativeHandle: Long,
    override val info: DxrDecodedAudioInfo
) : DxrPcmAudioDecoder {

    private val statsOut = LongArray(DxrAudioDecoderNativeBridge.STATS_FIELD_COUNT)
    private var lastCurrentFrame: Long = 0L
    private var lastHeapBytes: Long = info.nativeHeapBytes
    private var lastPeakHeapBytes: Long = info.nativePeakHeapBytes

    override fun readInterleavedFloats(outInterleaved: FloatArray, maxFrames: Int): Int {
        val h = nativeHandle
        if (h == 0L || maxFrames <= 0) return 0
        val read = DxrAudioDecoderNativeBridge.nativeReadFloat(h, outInterleaved, maxFrames)
        if (read > 0) {
            lastCurrentFrame += read.toLong()
        }
        return read
    }

    override fun readInterleavedPcm16(outInterleaved: ShortArray, maxFrames: Int): Int {
        val h = nativeHandle
        if (h == 0L || maxFrames <= 0) return 0
        val read = DxrAudioDecoderNativeBridge.nativeReadPcm16(h, outInterleaved, maxFrames)
        if (read > 0) {
            lastCurrentFrame += read.toLong()
        }
        return read
    }

    override fun seekToFrame(frameIndex: Long): Boolean {
        val h = nativeHandle
        if (h == 0L || !info.isSeekable) return false
        val ok = DxrAudioDecoderNativeBridge.nativeSeekToFrame(h, frameIndex.coerceAtLeast(0L))
        if (ok) {
            refreshStatsLocked(h)
        }
        return ok
    }

    override fun currentFrame(): Long {
        val h = nativeHandle
        if (h != 0L) {
            refreshStatsLocked(h)
        }
        return lastCurrentFrame
    }

    override fun currentNativeHeapBytes(): Long {
        val h = nativeHandle
        if (h != 0L) {
            refreshStatsLocked(h)
        }
        return lastHeapBytes
    }

    override fun peakNativeHeapBytes(): Long {
        val h = nativeHandle
        if (h != 0L) {
            refreshStatsLocked(h)
        }
        return lastPeakHeapBytes
    }

    private fun refreshStatsLocked(h: Long) {
        if (DxrAudioDecoderNativeBridge.nativeGetStats(h, statsOut)) {
            lastCurrentFrame = statsOut[0]
            lastHeapBytes = statsOut[1]
            lastPeakHeapBytes = statsOut[2]
        }
    }

    @Synchronized
    override fun close() {
        val h = nativeHandle
        if (h != 0L) {
            refreshStatsLocked(h)
            nativeHandle = 0L
            DxrAudioDecoderNativeBridge.nativeClose(h)
            lastHeapBytes = 0L
        }
    }

    companion object {
        fun openFromFd(
            fd: Int,
            format: DxrAudioFormat,
            fileSizeBytes: Long
        ): Result<NativeStreamingAudioDecoder> {
            if (!DxrAudioDecoderNativeBridge.ensureLoaded()) {
                return Result.failure(
                    IllegalStateException(
                        DxrAudioDecoderNativeBridge.lastLoadError
                            ?: "Native DXR audio decoder library (libdxr_autotune.so) is unavailable."
                    )
                )
            }
            val outInfo = LongArray(DxrAudioDecoderNativeBridge.INFO_FIELD_COUNT)
            val outErr = arrayOfNulls<String>(1)
            val handle = DxrAudioDecoderNativeBridge.nativeOpenFd(fd, format.nativeId, fileSizeBytes, outInfo, outErr)
            if (handle == 0L) {
                return Result.failure(
                    IllegalArgumentException(outErr[0] ?: "Failed to initialize native ${format.displayLabel} decoder.")
                )
            }
            return Result.success(NativeStreamingAudioDecoder(handle, parseInfo(outInfo, format)))
        }

        fun openFromFilePath(file: File, format: DxrAudioFormat): Result<NativeStreamingAudioDecoder> {
            if (!DxrAudioDecoderNativeBridge.ensureLoaded()) {
                return Result.failure(
                    IllegalStateException(
                        DxrAudioDecoderNativeBridge.lastLoadError
                            ?: "Native DXR audio decoder library (libdxr_autotune.so) is unavailable."
                    )
                )
            }
            val outInfo = LongArray(DxrAudioDecoderNativeBridge.INFO_FIELD_COUNT)
            val outErr = arrayOfNulls<String>(1)
            val handle = DxrAudioDecoderNativeBridge.nativeOpenFilePath(file.absolutePath, format.nativeId, outInfo, outErr)
            if (handle == 0L) {
                return Result.failure(
                    IllegalArgumentException(outErr[0] ?: "Failed to open ${format.displayLabel} file.")
                )
            }
            return Result.success(NativeStreamingAudioDecoder(handle, parseInfo(outInfo, format)))
        }

        fun openFromCallbackSource(
            source: DxrNativeByteSource,
            format: DxrAudioFormat,
            seekable: Boolean
        ): Result<NativeStreamingAudioDecoder> {
            if (!DxrAudioDecoderNativeBridge.ensureLoaded()) {
                runCatching { source.close() }
                return Result.failure(
                    IllegalStateException(
                        DxrAudioDecoderNativeBridge.lastLoadError
                            ?: "Native DXR audio decoder library (libdxr_autotune.so) is unavailable."
                    )
                )
            }
            val outInfo = LongArray(DxrAudioDecoderNativeBridge.INFO_FIELD_COUNT)
            val outErr = arrayOfNulls<String>(1)
            val handle = DxrAudioDecoderNativeBridge.nativeOpenCallbackSource(
                source,
                format.nativeId,
                seekable,
                outInfo,
                outErr
            )
            if (handle == 0L) {
                return Result.failure(
                    IllegalArgumentException(outErr[0] ?: "Failed to decode ${format.displayLabel} stream.")
                )
            }
            return Result.success(NativeStreamingAudioDecoder(handle, parseInfo(outInfo, format)))
        }

        private fun parseInfo(packed: LongArray, fallbackFormat: DxrAudioFormat): DxrDecodedAudioInfo {
            val fmt = DxrAudioFormat.fromNativeId(packed[0].toInt()).takeIf { it != DxrAudioFormat.UNSUPPORTED }
                ?: fallbackFormat
            val sr = packed[1].toInt()
            val ch = packed[2].toInt()
            val bps = packed[3].toInt()
            val totalFrames = packed[4].coerceAtLeast(0L)
            val durMs = packed[5].coerceAtLeast(0L)
            val seekable = packed[6] != 0L
            val heap = packed[7].coerceAtLeast(0L)
            val peakHeap = packed[8].coerceAtLeast(0L)
            val ioBuf = packed[9].coerceAtLeast(0L)
            val label = when (fmt) {
                DxrAudioFormat.MP3 -> "MP3 (MPEG Layer III)"
                DxrAudioFormat.FLAC -> "FLAC ${bps}-bit Lossless"
                DxrAudioFormat.WAV -> "WAV ${bps}-bit PCM"
                DxrAudioFormat.UNSUPPORTED -> "Unsupported"
            }
            return DxrDecodedAudioInfo(
                format = fmt,
                sampleRate = sr,
                channels = ch,
                bitDepth = bps,
                audioFormatTag = if (fmt == DxrAudioFormat.WAV) 1 else fmt.nativeId,
                totalFrames = totalFrames,
                durationMs = durMs,
                isSeekable = seekable,
                encodingLabel = label,
                ioBufferBytes = ioBuf,
                nativeHeapBytes = heap,
                nativePeakHeapBytes = peakHeap
            )
        }
    }
}

/**
 * Sequential [DxrNativeByteSource] adapter wrapping any [InputStream] without loading the whole file.
 */
private class SequentialInputStreamByteSource(
    private val stream: InputStream
) : DxrNativeByteSource {
    private var cursor: Long = 0L

    override fun readBytes(dst: ByteArray, maxLen: Int): Int {
        val want = min(maxLen, dst.size)
        if (want <= 0) return 0
        var total = 0
        while (total < want) {
            val n = stream.read(dst, total, want - total)
            if (n <= 0) break
            total += n
        }
        cursor += total.toLong()
        return total
    }

    override fun seekBytes(offset: Long, origin: Int): Boolean {
        // Forward-only skip supported for non-seekable streams
        if (origin == 1 && offset >= 0L) {
            var remaining = offset
            while (remaining > 0L) {
                val skipped = stream.skip(remaining)
                if (skipped <= 0L) {
                    if (stream.read() == -1) return false
                    remaining -= 1L
                    cursor += 1L
                } else {
                    remaining -= skipped
                    cursor += skipped
                }
            }
            return true
        }
        return false
    }

    override fun tellBytes(): Long = cursor

    override fun close() {
        runCatching { stream.close() }
    }
}

/**
 * Unified factory routing any audio file or Android SAF URI through:
 * `Source -> Magic-Byte Format Detection -> Format-Specific Streaming Decoder -> Unified PCM Stream`.
 */
object DxrAudioDecoderFactory {

    /**
     * Opens a read-only streaming PCM decoder for a local [File] (WAV, MP3, or FLAC).
     */
    fun openFromFile(file: File): Result<DxrPcmAudioDecoder> {
        return when (val detection = DxrAudioFormatDetector.detectFile(file)) {
            is DxrFormatDetectionResult.Unsupported -> Result.failure(IllegalArgumentException(detection.reason))
            is DxrFormatDetectionResult.Supported -> when (detection.format) {
                DxrAudioFormat.WAV -> WavPcmAudioDecoder.openFromFile(file)
                DxrAudioFormat.MP3,
                DxrAudioFormat.FLAC -> NativeStreamingAudioDecoder.openFromFilePath(file, detection.format)
                DxrAudioFormat.UNSUPPORTED -> Result.failure(IllegalArgumentException("Unsupported audio format."))
            }
        }
    }

    /**
     * Opens a read-only streaming PCM decoder from an arbitrary [InputStream] (non-seekable).
     * Never reads the full stream into RAM.
     */
    fun openFromStream(inputStream: InputStream): Result<DxrPcmAudioDecoder> {
        val (detection, rewindStream) = DxrAudioFormatDetector.detectAndRewind(inputStream)
        return when (detection) {
            is DxrFormatDetectionResult.Unsupported -> {
                runCatching { rewindStream.close() }
                Result.failure(IllegalArgumentException(detection.reason))
            }
            is DxrFormatDetectionResult.Supported -> when (detection.format) {
                DxrAudioFormat.WAV -> WavPcmAudioDecoder.openFromStream(rewindStream).onFailure {
                    runCatching { rewindStream.close() }
                }
                DxrAudioFormat.MP3,
                DxrAudioFormat.FLAC -> NativeStreamingAudioDecoder.openFromCallbackSource(
                    source = SequentialInputStreamByteSource(rewindStream),
                    format = detection.format,
                    seekable = false
                )
                DxrAudioFormat.UNSUPPORTED -> {
                    runCatching { rewindStream.close() }
                    Result.failure(IllegalArgumentException("Unsupported audio format."))
                }
            }
        }
    }

    /**
     * Opens a read-only streaming PCM decoder for an Android SAF `content://` URI or `file://` URI.
     *
     * For SAF `content://` URIs:
     * - Preserves read-only access and never modifies the source document.
     * - Prefers `openFileDescriptor(uri, "r")` so native MP3/FLAC decoders stream directly over a
     *   duplicated POSIX FD with bounded 16 KB buffering and sample-accurate seeking (zero temp copies).
     * - Falls back cleanly to a streaming [InputStream] when the document provider does not expose an FD.
     */
    fun openFromUri(context: Context, uriString: String): Result<DxrPcmAudioDecoder> {
        if (uriString.isBlank()) {
            return Result.failure(IllegalArgumentException("Audio file URI is empty."))
        }
        return try {
            if (uriString.startsWith("file://")) {
                val path = Uri.parse(uriString).path
                    ?: return Result.failure(IllegalArgumentException("Invalid local audio file path."))
                return openFromFile(File(path))
            }

            val uri = Uri.parse(uriString)
            // Step 1: Detect format cleanly via bounded header probe (read-only)
            val detection = context.contentResolver.openInputStream(uri)?.use { probeStream ->
                DxrAudioFormatDetector.detectAndRewind(probeStream).first
            } ?: return Result.failure(
                FileNotFoundException("Unable to open audio file stream (file missing or permission revoked).")
            )

            when (detection) {
                is DxrFormatDetectionResult.Unsupported -> Result.failure(IllegalArgumentException(detection.reason))
                is DxrFormatDetectionResult.Supported -> when (detection.format) {
                    DxrAudioFormat.WAV -> {
                        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
                        if (pfd != null) {
                            WavPcmAudioDecoder.openFromParcelFileDescriptor(pfd)
                        } else {
                            val stream = context.contentResolver.openInputStream(uri)
                                ?: return Result.failure(FileNotFoundException("Unable to open WAV stream."))
                            WavPcmAudioDecoder.openFromStream(stream).onFailure {
                                runCatching { stream.close() }
                            }
                        }
                    }
                    DxrAudioFormat.MP3,
                    DxrAudioFormat.FLAC -> {
                        // Prefer ParcelFileDescriptor (read-only) for zero-copy streaming + sample-accurate seeking
                        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
                        if (pfd != null) {
                            pfd.use { descriptor ->
                                NativeStreamingAudioDecoder.openFromFd(
                                    fd = descriptor.fd,
                                    format = detection.format,
                                    fileSizeBytes = descriptor.statSize
                                )
                            }
                        } else {
                            val stream = context.contentResolver.openInputStream(uri)
                                ?: return Result.failure(FileNotFoundException("Unable to open ${detection.format.displayLabel} stream."))
                            NativeStreamingAudioDecoder.openFromCallbackSource(
                                source = SequentialInputStreamByteSource(stream),
                                format = detection.format,
                                seekable = false
                            )
                        }
                    }
                    DxrAudioFormat.UNSUPPORTED -> Result.failure(IllegalArgumentException("Unsupported audio format."))
                }
            }
        } catch (_: SecurityException) {
            Result.failure(
                SecurityException("Read permission was denied or revoked for this audio file. Please re-import it via SAF.")
            )
        } catch (_: FileNotFoundException) {
            Result.failure(
                FileNotFoundException("Source audio file was moved, deleted, or is no longer accessible.")
            )
        } catch (err: Exception) {
            Result.failure(err)
        }
    }

    /**
     * Header-only inspection returning unified [DxrDecodedAudioInfo] without reading full audio payload.
     */
    fun inspectUri(context: Context, uriString: String): Result<DxrDecodedAudioInfo> {
        return openFromUri(context, uriString).mapCatching { decoder ->
            decoder.use { it.info }
        }
    }

    /**
     * Header-only inspection for a local [File] (WAV, MP3, or FLAC) without reading full audio payload.
     */
    fun inspectFile(file: File): Result<DxrDecodedAudioInfo> {
        return openFromFile(file).mapCatching { decoder ->
            decoder.use { it.info }
        }
    }

    /**
     * Header-only inspection for an [InputStream] (WAV, MP3, or FLAC) without reading full audio payload.
     */
    fun inspectStream(inputStream: InputStream): Result<DxrDecodedAudioInfo> {
        return openFromStream(inputStream).mapCatching { decoder ->
            decoder.use { it.info }
        }
    }
}
