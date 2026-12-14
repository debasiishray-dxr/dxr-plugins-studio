package studio.dxr.pluginstudio.audio.encoder

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Supported output audio formats for Selected Arrangement Tracks Export.
 *
 * Every format produces genuine encoded audio streams:
 * - [WAV]: Uncompressed RIFF/WAVE linear PCM (16-bit or 24-bit).
 * - [FLAC]: Genuine RFC 9639 lossless FLAC stream (16-bit or 24-bit) via DXR C++17 native encoder.
 * - [MP3]: Genuine ISO/IEC 11172-3 MPEG-1 Layer III CBR stream (128–320 kbps) via DXR C++17 native encoder.
 */
enum class DxrExportAudioFormat(
    val displayName: String,
    val extension: String,
    val mimeType: String,
    val supportedSampleRates: List<Int>,
    val supportedBitDepths: List<Int>,
    val supportedBitratesKbps: List<Int>,
    val defaultSampleRate: Int,
    val defaultBitDepth: Int,
    val defaultBitrateKbps: Int
) {
    WAV(
        displayName = "WAV",
        extension = "wav",
        mimeType = "audio/wav",
        supportedSampleRates = listOf(22_050, 44_100, 48_000, 96_000),
        supportedBitDepths = listOf(16, 24),
        supportedBitratesKbps = emptyList(),
        defaultSampleRate = 44_100,
        defaultBitDepth = 16,
        defaultBitrateKbps = 0
    ),
    FLAC(
        displayName = "FLAC",
        extension = "flac",
        mimeType = "audio/flac",
        supportedSampleRates = listOf(22_050, 44_100, 48_000, 96_000),
        supportedBitDepths = listOf(16, 24),
        supportedBitratesKbps = emptyList(),
        defaultSampleRate = 44_100,
        defaultBitDepth = 16,
        defaultBitrateKbps = 0
    ),
    MP3(
        displayName = "MP3",
        extension = "mp3",
        mimeType = "audio/mpeg",
        supportedSampleRates = listOf(32_000, 44_100, 48_000),
        supportedBitDepths = emptyList(),
        supportedBitratesKbps = listOf(128, 192, 256, 320),
        defaultSampleRate = 44_100,
        defaultBitDepth = 16,
        defaultBitrateKbps = 192
    );

    fun coerceSampleRate(requestedRate: Int): Int {
        if (requestedRate in supportedSampleRates) return requestedRate
        return supportedSampleRates.minByOrNull { kotlin.math.abs(it - requestedRate) } ?: defaultSampleRate
    }

    fun coerceBitDepth(requestedBitDepth: Int): Int {
        if (supportedBitDepths.isEmpty()) return defaultBitDepth
        return if (requestedBitDepth in supportedBitDepths) requestedBitDepth else defaultBitDepth
    }

    fun coerceBitrateKbps(requestedBitrateKbps: Int): Int {
        if (supportedBitratesKbps.isEmpty()) return 0
        return if (requestedBitrateKbps in supportedBitratesKbps) requestedBitrateKbps else defaultBitrateKbps
    }
}

enum class DxrExportChannelLayout(val channelCount: Int, val label: String) {
    STEREO(2, "Stereo"),
    MONO(1, "Mono")
}

data class DxrExportEncoderSpec(
    val format: DxrExportAudioFormat,
    val sampleRate: Int = format.defaultSampleRate,
    val channelLayout: DxrExportChannelLayout = DxrExportChannelLayout.STEREO,
    val bitDepth: Int = format.defaultBitDepth,
    val bitrateKbps: Int = format.defaultBitrateKbps,
    val expectedTotalFrames: Long = 0L
) {
    val channels: Int get() = channelLayout.channelCount

    fun validate(): Result<DxrExportEncoderSpec> {
        if (sampleRate !in format.supportedSampleRates) {
            return Result.failure(
                IllegalArgumentException(
                    "${format.displayName} does not support ${sampleRate} Hz. Supported: ${format.supportedSampleRates.joinToString()}."
                )
            )
        }
        if (format.supportedBitDepths.isNotEmpty() && bitDepth !in format.supportedBitDepths) {
            return Result.failure(
                IllegalArgumentException(
                    "${format.displayName} supports ${format.supportedBitDepths.joinToString("/")}-bit depth."
                )
            )
        }
        if (format.supportedBitratesKbps.isNotEmpty() && bitrateKbps !in format.supportedBitratesKbps) {
            return Result.failure(
                IllegalArgumentException(
                    "${format.displayName} supports ${format.supportedBitratesKbps.joinToString("/")} kbps CBR."
                )
            )
        }
        return Result.success(this)
    }
}

data class DxrEncoderStats(
    val framesEncoded: Long = 0L,
    val bytesWritten: Long = 0L,
    val peakNativeHeapBytes: Long = 0L
)

/**
 * Bounded streaming encoder interface shared by WAV, FLAC, and MP3 export paths.
 */
interface DxrAudioStreamEncoder : Closeable {
    val spec: DxrExportEncoderSpec
    fun writeInterleavedFloat(interleavedPcm: FloatArray, frameCount: Int)
    fun finish(): DxrEncoderStats
}

/**
 * Seekable file-backed byte sink for native FLAC/MP3 encoders with a bounded 32 KB write buffer.
 */
internal class RandomAccessFileByteSink(
    private val file: File
) : DxrNativeByteSink, Closeable {

    private val raf: RandomAccessFile = RandomAccessFile(file, "rw").apply {
        setLength(0L)
    }
    private val writeBuf = ByteArray(32_768)
    private var bufFill = 0
    private var totalWritten = 0L
    private var closed = false

    val bytesWritten: Long get() = totalWritten

    override fun writeBytes(data: ByteArray, length: Int): Boolean {
        if (closed || length < 0 || length > data.size) return false
        if (length == 0) return true
        return try {
            var offset = 0
            while (offset < length) {
                val space = writeBuf.size - bufFill
                val take = minOf(space, length - offset)
                System.arraycopy(data, offset, writeBuf, bufFill, take)
                bufFill += take
                offset += take
                totalWritten += take.toLong()
                if (bufFill == writeBuf.size) {
                    flushBuffer()
                }
            }
            true
        } catch (_: IOException) {
            false
        }
    }

    override fun patchBytes(fileOffset: Long, data: ByteArray, length: Int): Boolean {
        if (closed || fileOffset < 0L || length < 0 || length > data.size) return false
        return try {
            flushBuffer()
            val savedPos = raf.filePointer
            raf.seek(fileOffset)
            raf.write(data, 0, length)
            raf.seek(savedPos)
            true
        } catch (_: IOException) {
            false
        }
    }

    fun flush() {
        if (!closed) {
            flushBuffer()
            raf.fd.sync()
        }
    }

    private fun flushBuffer() {
        if (bufFill > 0) {
            raf.write(writeBuf, 0, bufFill)
            bufFill = 0
        }
    }

    override fun close() {
        if (!closed) {
            runCatching { flushBuffer() }
            closed = true
            runCatching { raf.close() }
        }
    }
}

/**
 * Bounded streaming RIFF/WAVE linear PCM encoder supporting 16-bit and 24-bit signed little-endian PCM,
 * Mono and Stereo, across 22.05 / 44.1 / 48 / 96 kHz.
 */
class DxrWavStreamEncoder(
    private val outputFile: File,
    override val spec: DxrExportEncoderSpec
) : DxrAudioStreamEncoder {

    private val channels = spec.channels
    private val bytesPerSample = spec.bitDepth / 8
    private val bytesPerFrame = channels * bytesPerSample
    private val outStream: BufferedOutputStream
    private var byteScratch = ByteArray(2048 * bytesPerFrame)
    private var framesEncoded = 0L
    private var dataBytesWritten = 0L
    private var finished = false
    private var closed = false

    init {
        spec.validate().getOrThrow()
        require(spec.format == DxrExportAudioFormat.WAV) { "DxrWavStreamEncoder requires WAV spec." }
        outputFile.parentFile?.mkdirs()
        outStream = BufferedOutputStream(FileOutputStream(outputFile), 32_768)
        // Write 44-byte placeholder RIFF/WAVE header (patched on finish)
        outStream.write(buildWavHeader(0L))
    }

    override fun writeInterleavedFloat(interleavedPcm: FloatArray, frameCount: Int) {
        check(!closed && !finished) { "WAV encoder is already finalized or closed." }
        if (frameCount <= 0) return

        val sampleCount = frameCount * channels
        val neededBytes = frameCount * bytesPerFrame
        if (byteScratch.size < neededBytes) {
            byteScratch = ByteArray(neededBytes)
        }

        var outIdx = 0
        if (spec.bitDepth == 16) {
            for (i in 0 until sampleCount) {
                val raw = interleavedPcm[i]
                val clamped = if (raw.isFinite()) raw.coerceIn(-1f, 1f) else 0f
                val scaled = if (clamped >= 0f) {
                    (clamped * 32767f).roundToInt().coerceIn(0, 32767)
                } else {
                    (clamped * 32768f).roundToInt().coerceIn(-32768, 0)
                }
                byteScratch[outIdx++] = (scaled and 0xFF).toByte()
                byteScratch[outIdx++] = ((scaled ushr 8) and 0xFF).toByte()
            }
        } else {
            // 24-bit signed little-endian PCM
            for (i in 0 until sampleCount) {
                val raw = interleavedPcm[i]
                val clamped = if (raw.isFinite()) raw.coerceIn(-1f, 1f) else 0f
                val scaled = if (clamped >= 0f) {
                    (clamped.toDouble() * 8388607.0).roundToInt().coerceIn(0, 8388607)
                } else {
                    (clamped.toDouble() * 8388608.0).roundToInt().coerceIn(-8388608, 0)
                }
                byteScratch[outIdx++] = (scaled and 0xFF).toByte()
                byteScratch[outIdx++] = ((scaled ushr 8) and 0xFF).toByte()
                byteScratch[outIdx++] = ((scaled ushr 16) and 0xFF).toByte()
            }
        }

        outStream.write(byteScratch, 0, neededBytes)
        framesEncoded += frameCount.toLong()
        dataBytesWritten += neededBytes.toLong()
    }

    override fun finish(): DxrEncoderStats {
        if (finished) {
            return DxrEncoderStats(
                framesEncoded = framesEncoded,
                bytesWritten = 44L + dataBytesWritten,
                peakNativeHeapBytes = 0L
            )
        }
        outStream.flush()
        outStream.close()
        closed = true

        // Patch final RIFF chunk size and data chunk size
        RandomAccessFile(outputFile, "rw").use { raf ->
            raf.seek(0L)
            raf.write(buildWavHeader(dataBytesWritten))
            raf.fd.sync()
        }
        finished = true
        return DxrEncoderStats(
            framesEncoded = framesEncoded,
            bytesWritten = 44L + dataBytesWritten,
            peakNativeHeapBytes = 0L
        )
    }

    override fun close() {
        if (!closed) {
            closed = true
            runCatching { outStream.flush() }
            runCatching { outStream.close() }
        }
    }

    private fun buildWavHeader(dataSizeBytes: Long): ByteArray {
        val safeDataSize = dataSizeBytes.coerceIn(0L, 0xFFFFFFFFL - 36L)
        val riffChunkSize = (36L + safeDataSize).toInt()
        val byteRate = spec.sampleRate * bytesPerFrame
        val bb = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        bb.put('R'.code.toByte()).put('I'.code.toByte()).put('F'.code.toByte()).put('F'.code.toByte())
        bb.putInt(riffChunkSize)
        bb.put('W'.code.toByte()).put('A'.code.toByte()).put('V'.code.toByte()).put('E'.code.toByte())
        bb.put('f'.code.toByte()).put('m'.code.toByte()).put('t'.code.toByte()).put(' '.code.toByte())
        bb.putInt(16) // PCM fmt chunk size
        bb.putShort(1) // PCM format tag
        bb.putShort(channels.toShort())
        bb.putInt(spec.sampleRate)
        bb.putInt(byteRate)
        bb.putShort(bytesPerFrame.toShort())
        bb.putShort(spec.bitDepth.toShort())
        bb.put('d'.code.toByte()).put('a'.code.toByte()).put('t'.code.toByte()).put('a'.code.toByte())
        bb.putInt(safeDataSize.toInt())
        return bb.array()
    }
}

/**
 * Bounded streaming native C++17 FLAC (RFC 9639) / MP3 (ISO/IEC 11172-3) encoder wrapper.
 */
class DxrNativeStreamEncoder(
    private val outputFile: File,
    override val spec: DxrExportEncoderSpec
) : DxrAudioStreamEncoder {

    private val sink: RandomAccessFileByteSink
    private var handle: Long = 0L
    private var finished = false
    private var closed = false
    private var lastStats = DxrEncoderStats()

    init {
        spec.validate().getOrThrow()
        require(spec.format == DxrExportAudioFormat.FLAC || spec.format == DxrExportAudioFormat.MP3) {
            "DxrNativeStreamEncoder requires FLAC or MP3 spec."
        }
        if (!DxrNativeAudioEncoderBridge.ensureLoaded()) {
            throw IllegalStateException(
                "Native DXR audio encoder library could not be loaded: ${DxrNativeAudioEncoderBridge.lastLoadError ?: "unknown error"}"
            )
        }
        outputFile.parentFile?.mkdirs()
        sink = RandomAccessFileByteSink(outputFile)
        val formatId = when (spec.format) {
            DxrExportAudioFormat.FLAC -> DxrNativeAudioEncoderBridge.FORMAT_FLAC
            DxrExportAudioFormat.MP3 -> DxrNativeAudioEncoderBridge.FORMAT_MP3
            DxrExportAudioFormat.WAV -> error("Unreachable")
        }
        val errOut = arrayOfNulls<String>(1)
        val opened = DxrNativeAudioEncoderBridge.nativeOpen(
            formatId = formatId,
            sampleRate = spec.sampleRate,
            channels = spec.channels,
            bitsPerSample = spec.bitDepth,
            bitrateKbps = spec.bitrateKbps,
            expectedTotalFrames = spec.expectedTotalFrames,
            byteSink = sink,
            outError = errOut
        )
        if (opened == 0L) {
            sink.close()
            throw IOException(errOut[0] ?: "Failed to initialize native ${spec.format.displayName} encoder.")
        }
        handle = opened
    }

    override fun writeInterleavedFloat(interleavedPcm: FloatArray, frameCount: Int) {
        check(!closed && !finished && handle != 0L) { "Native encoder is already finalized or closed." }
        if (frameCount <= 0) return
        val ok = DxrNativeAudioEncoderBridge.nativeEncodeFloat(handle, interleavedPcm, frameCount)
        if (!ok) {
            val detail = DxrNativeAudioEncoderBridge.nativeGetLastError(handle)
            throw IOException(
                detail.ifBlank { "Native ${spec.format.displayName} encoder failed while writing audio block." }
            )
        }
    }

    override fun finish(): DxrEncoderStats {
        if (finished) return lastStats
        check(!closed && handle != 0L) { "Native encoder is closed." }
        val ok = DxrNativeAudioEncoderBridge.nativeFinish(handle)
        if (!ok) {
            val detail = DxrNativeAudioEncoderBridge.nativeGetLastError(handle)
            close()
            throw IOException(
                detail.ifBlank { "Native ${spec.format.displayName} encoder failed during finalization." }
            )
        }
        val rawStats = LongArray(DxrNativeAudioEncoderBridge.STATS_FIELD_COUNT)
        DxrNativeAudioEncoderBridge.nativeGetStats(handle, rawStats)
        sink.flush()
        lastStats = DxrEncoderStats(
            framesEncoded = rawStats[0],
            bytesWritten = max(rawStats[1], sink.bytesWritten),
            peakNativeHeapBytes = rawStats[2]
        )
        finished = true
        close()
        return lastStats
    }

    override fun close() {
        if (!closed) {
            closed = true
            val h = handle
            handle = 0L
            if (h != 0L) {
                runCatching { DxrNativeAudioEncoderBridge.nativeClose(h) }
            }
            runCatching { sink.close() }
        }
    }
}

/**
 * Factory creating the appropriate bounded streaming encoder (WAV, FLAC, or MP3) for an output file.
 */
object DxrAudioStreamEncoderFactory {
    fun open(outputFile: File, spec: DxrExportEncoderSpec): Result<DxrAudioStreamEncoder> {
        return runCatching {
            spec.validate().getOrThrow()
            when (spec.format) {
                DxrExportAudioFormat.WAV -> DxrWavStreamEncoder(outputFile, spec)
                DxrExportAudioFormat.FLAC,
                DxrExportAudioFormat.MP3 -> DxrNativeStreamEncoder(outputFile, spec)
            }
        }
    }
}
