package studio.dxr.pluginstudio.arrangement

import studio.dxr.pluginstudio.model.WaveformChannelPeaks
import studio.dxr.pluginstudio.model.WaveformPeakData
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.math.min

/**
 * Streaming, constant-memory PCM WAV waveform peak generator.
 *
 * Reads WAV audio sequentially using a fixed-size ~16 KB read buffer so arbitrarily large files
 * (tens or hundreds of megabytes) are processed without loading full audio payloads into RAM.
 *
 * Supported formats (actually decoded & verified):
 * - Uncompressed PCM (`audioFormat == 1`): 8-bit unsigned, 16-bit signed LE, 24-bit signed LE, 32-bit signed LE
 * - IEEE 754 Float (`audioFormat == 3`): 32-bit float LE
 * - `WAVE_FORMAT_EXTENSIBLE` (`audioFormat == 0xFFFE`) resolving to PCM (1) or IEEE Float (3)
 * - Channels: Mono (1 ch) and Stereo (2 ch, preserving separate Left and Right channel peaks)
 */
object ArrangementWaveformGenerator {

    const val DEFAULT_BUCKET_COUNT = 384
    const val MIN_BUCKET_COUNT = 16
    const val MAX_BUCKET_COUNT = 2048

    private const val TARGET_READ_BUFFER_BYTES = 16_384
    private const val MAX_SUPPORTED_CHANNELS = 2

    private val SUPPORTED_PCM_BIT_DEPTHS = setOf(8, 16, 24, 32)

    /**
     * Pure JVM-testable streaming waveform peak extraction from any RIFF/WAVE [InputStream].
     *
     * @param inputStream Open stream positioned at byte 0 of the WAV file.
     * @param bucketCount Desired number of peak buckets across the clip duration.
     * @param isCancelled Cooperative cancellation check polled on every ~16 KB chunk read.
     */
    fun generateFromStream(
        inputStream: InputStream,
        bucketCount: Int = DEFAULT_BUCKET_COUNT,
        isCancelled: () -> Boolean = { false }
    ): Result<WaveformPeakData> {
        return try {
            val targetBuckets = bucketCount.coerceIn(MIN_BUCKET_COUNT, MAX_BUCKET_COUNT)

            val header = ByteArray(12)
            if (readFully(inputStream, header) < 12) {
                return Result.failure(IllegalArgumentException("File is too short to be a valid WAV file."))
            }
            val riff = String(header, 0, 4, Charsets.US_ASCII)
            val wave = String(header, 8, 4, Charsets.US_ASCII)
            if (riff != "RIFF" || wave != "WAVE") {
                return Result.failure(IllegalArgumentException("Invalid RIFF/WAVE signature."))
            }

            var audioFormat = -1
            var channels = 0
            var sampleRate = 0
            var bitDepth = 0
            var dataSizeBytes = 0L
            var foundFmt = false
            var foundData = false

            val chunkHeader = ByteArray(8)
            while (readFully(inputStream, chunkHeader) == 8) {
                if (isCancelled()) throw CancellationException("Waveform generation cancelled")
                val chunkId = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                val chunkSize = ByteBuffer.wrap(chunkHeader, 4, 4)
                    .order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                val paddedSize = chunkSize + (chunkSize and 1L)

                when (chunkId) {
                    "fmt " -> {
                        if (chunkSize < 16L) {
                            return Result.failure(IllegalArgumentException("Truncated WAV fmt chunk."))
                        }
                        val toRead = min(chunkSize, 64L).toInt()
                        val fmtBytes = ByteArray(toRead)
                        if (readFully(inputStream, fmtBytes) < 16) {
                            return Result.failure(IllegalArgumentException("Truncated WAV fmt header."))
                        }
                        val bb = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
                        var formatTag = bb.short.toInt() and 0xFFFF
                        channels = bb.short.toInt() and 0xFFFF
                        sampleRate = bb.int
                        bb.int // byteRate
                        bb.short // blockAlign
                        bitDepth = bb.short.toInt() and 0xFFFF
                        if (formatTag == 0xFFFE && fmtBytes.size >= 26) {
                            formatTag = ByteBuffer.wrap(fmtBytes, 24, 2)
                                .order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                        }
                        audioFormat = formatTag
                        val remaining = paddedSize - fmtBytes.size.toLong()
                        if (remaining > 0L) skipFully(inputStream, remaining)
                        foundFmt = true
                    }
                    "data" -> {
                        if (!foundFmt) {
                            return Result.failure(
                                IllegalArgumentException("Unsupported WAV layout (data chunk precedes fmt chunk).")
                            )
                        }
                        dataSizeBytes = chunkSize
                        foundData = true
                        break
                    }
                    else -> {
                        if (paddedSize > 0L) skipFully(inputStream, paddedSize)
                    }
                }
            }

            if (!foundFmt || !foundData) {
                return Result.failure(IllegalArgumentException("Missing fmt or data chunk in WAV file."))
            }
            if (channels !in 1..MAX_SUPPORTED_CHANNELS) {
                return Result.failure(
                    IllegalArgumentException("Unsupported channel count ($channels ch). Mono and stereo WAV are supported.")
                )
            }
            if (sampleRate !in 4000..384000) {
                return Result.failure(IllegalArgumentException("Unsupported sample rate ($sampleRate Hz)."))
            }

            val isSupportedEncoding = when (audioFormat) {
                1 -> bitDepth in SUPPORTED_PCM_BIT_DEPTHS
                3 -> bitDepth == 32
                else -> false
            }
            if (!isSupportedEncoding) {
                return Result.failure(
                    IllegalArgumentException(
                        "Unsupported WAV encoding (format=$audioFormat, ${bitDepth}-bit). Supported: PCM 8/16/24/32-bit and IEEE Float 32-bit."
                    )
                )
            }

            val bytesPerSample = bitDepth / 8
            val bytesPerFrame = bytesPerSample * channels
            val totalFrames = if (bytesPerFrame > 0) dataSizeBytes / bytesPerFrame.toLong() else 0L
            if (totalFrames <= 0L) {
                return Result.failure(IllegalArgumentException("WAV file contains no audio frames."))
            }

            val effectiveBuckets = min(targetBuckets.toLong(), totalFrames).toInt().coerceAtLeast(1)
            val leftMins = FloatArray(effectiveBuckets) { Float.POSITIVE_INFINITY }
            val leftMaxs = FloatArray(effectiveBuckets) { Float.NEGATIVE_INFINITY }
            val rightMins = if (channels == 2) FloatArray(effectiveBuckets) { Float.POSITIVE_INFINITY } else null
            val rightMaxs = if (channels == 2) FloatArray(effectiveBuckets) { Float.NEGATIVE_INFINITY } else null

            // Frame-aligned constant-size streaming buffer (~16 KB)
            val framesPerRead = (TARGET_READ_BUFFER_BYTES / bytesPerFrame).coerceAtLeast(256)
            val buffer = ByteArray(framesPerRead * bytesPerFrame)

            var remainingDataBytes = dataSizeBytes
            var frameIndex = 0L
            var leftoverBytes = 0

            while (remainingDataBytes > 0L && frameIndex < totalFrames) {
                if (isCancelled()) throw CancellationException("Waveform generation cancelled")

                val spaceAvailable = buffer.size - leftoverBytes
                val maxToRead = min(spaceAvailable.toLong(), remainingDataBytes).toInt()
                if (maxToRead <= 0) break

                val bytesRead = inputStream.read(buffer, leftoverBytes, maxToRead)
                if (bytesRead <= 0) break

                remainingDataBytes -= bytesRead.toLong()
                val totalBuffered = leftoverBytes + bytesRead
                val completeFrames = totalBuffered / bytesPerFrame
                val bytesConsumed = completeFrames * bytesPerFrame

                var byteOffset = 0
                for (f in 0 until completeFrames) {
                    if (frameIndex >= totalFrames) break
                    val bucket = ((frameIndex * effectiveBuckets.toLong()) / totalFrames)
                        .toInt()
                        .coerceIn(0, effectiveBuckets - 1)

                    val sampleL = decodeSample(buffer, byteOffset, audioFormat, bitDepth)
                    byteOffset += bytesPerSample
                    if (sampleL < leftMins[bucket]) leftMins[bucket] = sampleL
                    if (sampleL > leftMaxs[bucket]) leftMaxs[bucket] = sampleL

                    if (channels == 2 && rightMins != null && rightMaxs != null) {
                        val sampleR = decodeSample(buffer, byteOffset, audioFormat, bitDepth)
                        byteOffset += bytesPerSample
                        if (sampleR < rightMins[bucket]) rightMins[bucket] = sampleR
                        if (sampleR > rightMaxs[bucket]) rightMaxs[bucket] = sampleR
                    }
                    frameIndex++
                }

                // Shift any trailing partial frame bytes (< bytesPerFrame) to the start of buffer
                leftoverBytes = totalBuffered - bytesConsumed
                if (leftoverBytes > 0) {
                    System.arraycopy(buffer, bytesConsumed, buffer, 0, leftoverBytes)
                }
            }

            if (frameIndex == 0L) {
                return Result.failure(IllegalArgumentException("WAV data chunk is empty or truncated."))
            }

            sanitizePeaks(leftMins, leftMaxs)
            if (rightMins != null && rightMaxs != null) {
                sanitizePeaks(rightMins, rightMaxs)
            }

            val durationMs = (totalFrames * 1000L) / sampleRate.toLong()
            Result.success(
                WaveformPeakData(
                    bucketCount = effectiveBuckets,
                    channelCount = channels,
                    sampleRate = sampleRate,
                    bitDepth = bitDepth,
                    durationMs = durationMs,
                    totalFrames = totalFrames,
                    left = WaveformChannelPeaks(leftMins, leftMaxs),
                    right = if (rightMins != null && rightMaxs != null) {
                        WaveformChannelPeaks(rightMins, rightMaxs)
                    } else {
                        null
                    }
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            Result.failure(err)
        }
    }

    private fun decodeSample(
        buffer: ByteArray,
        offset: Int,
        audioFormat: Int,
        bitDepth: Int
    ): Float {
        return when {
            audioFormat == 3 && bitDepth == 32 -> {
                val bits = (buffer[offset].toInt() and 0xFF) or
                    ((buffer[offset + 1].toInt() and 0xFF) shl 8) or
                    ((buffer[offset + 2].toInt() and 0xFF) shl 16) or
                    ((buffer[offset + 3].toInt() and 0xFF) shl 24)
                val value = Float.fromBits(bits)
                if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
            }
            bitDepth == 8 -> {
                // RIFF WAV 8-bit PCM is unsigned [0..255] with silence at 128
                (((buffer[offset].toInt() and 0xFF) - 128) / 128f).coerceIn(-1f, 1f)
            }
            bitDepth == 16 -> {
                val lo = buffer[offset].toInt() and 0xFF
                val hi = buffer[offset + 1].toInt()
                val raw = (hi shl 8) or lo
                (raw / 32768f).coerceIn(-1f, 1f)
            }
            bitDepth == 24 -> {
                val b0 = buffer[offset].toInt() and 0xFF
                val b1 = buffer[offset + 1].toInt() and 0xFF
                val b2 = buffer[offset + 2].toInt() // sign-extended
                val raw = (b2 shl 16) or (b1 shl 8) or b0
                (raw / 8388608f).coerceIn(-1f, 1f)
            }
            bitDepth == 32 -> {
                val raw = (buffer[offset].toInt() and 0xFF) or
                    ((buffer[offset + 1].toInt() and 0xFF) shl 8) or
                    ((buffer[offset + 2].toInt() and 0xFF) shl 16) or
                    (buffer[offset + 3].toInt() shl 24)
                (raw.toDouble() / 2147483648.0).toFloat().coerceIn(-1f, 1f)
            }
            else -> 0f
        }
    }

    private fun sanitizePeaks(mins: FloatArray, maxs: FloatArray) {
        for (i in mins.indices) {
            if (!mins[i].isFinite() || !maxs[i].isFinite()) {
                mins[i] = 0f
                maxs[i] = 0f
            } else {
                mins[i] = mins[i].coerceIn(-1f, 1f)
                maxs[i] = maxs[i].coerceIn(-1f, 1f)
            }
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = input.read(buffer, total, buffer.size - total)
            if (read == -1) break
            total += read
        }
        return total
    }

    private fun skipFully(input: InputStream, bytes: Long) {
        var remaining = bytes
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped <= 0L) {
                if (input.read() == -1) break
                remaining -= 1L
            } else {
                remaining -= skipped
            }
        }
    }
}
