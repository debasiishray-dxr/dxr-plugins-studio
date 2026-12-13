package studio.dxr.pluginstudio.arrangement

import android.content.Context
import studio.dxr.pluginstudio.audio.decoder.DxrSharedAudioDecoder
import studio.dxr.pluginstudio.autotune.decoder.DxrPcmAudioDecoder
import studio.dxr.pluginstudio.model.WaveformChannelPeaks
import studio.dxr.pluginstudio.model.WaveformPeakData
import java.io.File
import java.io.InputStream
import java.util.concurrent.CancellationException
import kotlin.math.max
import kotlin.math.min

/**
 * Streaming, constant-memory waveform peak generator supporting **WAV, MP3, and FLAC**
 * through DXR's single shared [DxrSharedAudioDecoder] architecture.
 *
 * Guarantees:
 * - Reads decoded float PCM sequentially in fixed-size chunks ([CHUNK_FRAMES] = 4096 frames,
 *   ~32 KB float buffer) so arbitrarily long WAV/MP3/FLAC files never load full PCM into RAM.
 * - Preserves Mono (1 ch) and Stereo (2 ch, separate Left & Right min/max channel peaks).
 * - Handles both known-length seekable sources (`totalFrames > 0`) and unknown-length sequential
 *   streams (`totalFrames <= 0`, e.g., streamed MP3 without Xing header) in strictly bounded O(buckets) RAM
 *   via hierarchical summary-block compaction.
 * - Supports cooperative cancellation checked on every chunk read.
 */
object ArrangementWaveformGenerator {

    const val DEFAULT_BUCKET_COUNT = 384
    const val MIN_BUCKET_COUNT = 16
    const val MAX_BUCKET_COUNT = 2048

    private const val CHUNK_FRAMES = 4096

    /**
     * Generates waveform peak data from an Android SAF `content://` or local `file://` URI
     * for WAV, MP3, or FLAC using [DxrSharedAudioDecoder.openFromUri].
     */
    fun generateFromUri(
        context: Context,
        uriString: String,
        bucketCount: Int = DEFAULT_BUCKET_COUNT,
        isCancelled: () -> Boolean = { false }
    ): Result<WaveformPeakData> {
        return try {
            val decoder = DxrSharedAudioDecoder.openFromUri(context, uriString)
                .getOrElse { return Result.failure(it) }
            decoder.use { generateFromDecoder(it, bucketCount, isCancelled) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            Result.failure(err)
        }
    }

    /**
     * Generates waveform peak data from any local WAV, MP3, or FLAC [File].
     */
    fun generateFromFile(
        file: File,
        bucketCount: Int = DEFAULT_BUCKET_COUNT,
        isCancelled: () -> Boolean = { false }
    ): Result<WaveformPeakData> {
        return try {
            val decoder = DxrSharedAudioDecoder.openFromFile(file)
                .getOrElse { return Result.failure(it) }
            decoder.use { generateFromDecoder(it, bucketCount, isCancelled) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            Result.failure(err)
        }
    }

    /**
     * Pure JVM-testable streaming waveform peak extraction from any WAV, MP3, or FLAC [InputStream].
     * Routes directly through [DxrSharedAudioDecoder.openFromStream].
     */
    fun generateFromStream(
        inputStream: InputStream,
        bucketCount: Int = DEFAULT_BUCKET_COUNT,
        isCancelled: () -> Boolean = { false }
    ): Result<WaveformPeakData> {
        return try {
            val decoder = DxrSharedAudioDecoder.openFromStream(inputStream)
                .getOrElse { return Result.failure(it) }
            decoder.use { generateFromDecoder(it, bucketCount, isCancelled) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            Result.failure(err)
        }
    }

    /**
     * Streaming peak extraction from an already-open [DxrPcmAudioDecoder] (WAV, MP3, or FLAC).
     * Never allocates memory proportional to file length.
     */
    fun generateFromDecoder(
        decoder: DxrPcmAudioDecoder,
        bucketCount: Int = DEFAULT_BUCKET_COUNT,
        isCancelled: () -> Boolean = { false }
    ): Result<WaveformPeakData> {
        return try {
            val targetBuckets = bucketCount.coerceIn(MIN_BUCKET_COUNT, MAX_BUCKET_COUNT)
            val info = decoder.info
            val channels = info.channels
            val sampleRate = info.sampleRate
            val bitDepth = info.bitDepth.coerceAtLeast(8)

            if (channels !in 1..2) {
                return Result.failure(
                    IllegalArgumentException("Unsupported channel count ($channels ch). Mono and stereo audio are supported.")
                )
            }
            if (sampleRate !in 4_000..384_000) {
                return Result.failure(IllegalArgumentException("Unsupported sample rate ($sampleRate Hz)."))
            }

            if (isCancelled()) throw CancellationException("Waveform generation cancelled")

            val interleavedBuf = FloatArray(CHUNK_FRAMES * channels)

            return if (info.totalFrames > 0L) {
                generateKnownLength(
                    decoder = decoder,
                    interleavedBuf = interleavedBuf,
                    totalFrames = info.totalFrames,
                    targetBuckets = targetBuckets,
                    channels = channels,
                    sampleRate = sampleRate,
                    bitDepth = bitDepth,
                    isCancelled = isCancelled
                )
            } else {
                generateStreamingUnknownLength(
                    decoder = decoder,
                    interleavedBuf = interleavedBuf,
                    targetBuckets = targetBuckets,
                    channels = channels,
                    sampleRate = sampleRate,
                    bitDepth = bitDepth,
                    isCancelled = isCancelled
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            Result.failure(err)
        }
    }

    private fun generateKnownLength(
        decoder: DxrPcmAudioDecoder,
        interleavedBuf: FloatArray,
        totalFrames: Long,
        targetBuckets: Int,
        channels: Int,
        sampleRate: Int,
        bitDepth: Int,
        isCancelled: () -> Boolean
    ): Result<WaveformPeakData> {
        val effectiveBuckets = min(targetBuckets.toLong(), totalFrames).toInt().coerceAtLeast(1)
        val leftMins = FloatArray(effectiveBuckets) { Float.POSITIVE_INFINITY }
        val leftMaxs = FloatArray(effectiveBuckets) { Float.NEGATIVE_INFINITY }
        val rightMins = if (channels == 2) FloatArray(effectiveBuckets) { Float.POSITIVE_INFINITY } else null
        val rightMaxs = if (channels == 2) FloatArray(effectiveBuckets) { Float.NEGATIVE_INFINITY } else null

        var frameIndex = 0L
        while (true) {
            if (isCancelled()) throw CancellationException("Waveform generation cancelled")
            val readFrames = decoder.readInterleavedFloats(interleavedBuf, CHUNK_FRAMES)
            if (readFrames <= 0) break

            if (channels == 1) {
                for (f in 0 until readFrames) {
                    val bucket = ((frameIndex * effectiveBuckets.toLong()) / totalFrames)
                        .toInt()
                        .coerceIn(0, effectiveBuckets - 1)
                    val s = interleavedBuf[f].let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
                    if (s < leftMins[bucket]) leftMins[bucket] = s
                    if (s > leftMaxs[bucket]) leftMaxs[bucket] = s
                    frameIndex++
                }
            } else {
                val rMins = rightMins!!
                val rMaxs = rightMaxs!!
                for (f in 0 until readFrames) {
                    val bucket = ((frameIndex * effectiveBuckets.toLong()) / totalFrames)
                        .toInt()
                        .coerceIn(0, effectiveBuckets - 1)
                    val base = f * 2
                    val sL = interleavedBuf[base].let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
                    val sR = interleavedBuf[base + 1].let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
                    if (sL < leftMins[bucket]) leftMins[bucket] = sL
                    if (sL > leftMaxs[bucket]) leftMaxs[bucket] = sL
                    if (sR < rMins[bucket]) rMins[bucket] = sR
                    if (sR > rMaxs[bucket]) rMaxs[bucket] = sR
                    frameIndex++
                }
            }
        }

        if (frameIndex <= 0L) {
            return Result.failure(IllegalArgumentException("Audio stream contains no decodable frames."))
        }

        sanitizePeaks(leftMins, leftMaxs)
        if (rightMins != null && rightMaxs != null) {
            sanitizePeaks(rightMins, rightMaxs)
        }

        val reportedFrames = max(totalFrames, frameIndex)
        val durationMs = (reportedFrames * 1000L) / sampleRate.toLong()
        return Result.success(
            WaveformPeakData(
                bucketCount = effectiveBuckets,
                channelCount = channels,
                sampleRate = sampleRate,
                bitDepth = bitDepth,
                durationMs = durationMs,
                totalFrames = reportedFrames,
                left = WaveformChannelPeaks(leftMins, leftMaxs),
                right = if (rightMins != null && rightMaxs != null) {
                    WaveformChannelPeaks(rightMins, rightMaxs)
                } else {
                    null
                }
            )
        )
    }

    /**
     * Bounded-memory hierarchical peak accumulator for sequential streams whose exact total frame
     * count is unknown upfront (e.g., non-seekable MP3 `InputStream`).
     *
     * Stores at most `capacity = targetBuckets * 4` summary blocks (~64 KB max) and merges adjacent
     * pairs in-place whenever full, guaranteeing O(targetBuckets) memory regardless of file length.
     */
    private fun generateStreamingUnknownLength(
        decoder: DxrPcmAudioDecoder,
        interleavedBuf: FloatArray,
        targetBuckets: Int,
        channels: Int,
        sampleRate: Int,
        bitDepth: Int,
        isCancelled: () -> Boolean
    ): Result<WaveformPeakData> {
        val capacity = (targetBuckets * 4).coerceAtLeast(64)
        val blkLMin = FloatArray(capacity)
        val blkLMax = FloatArray(capacity)
        val blkRMin = if (channels == 2) FloatArray(capacity) else null
        val blkRMax = if (channels == 2) FloatArray(capacity) else null

        var blockCount = 0
        var framesPerBlock = 1L
        var curBlockFrames = 0L
        var curLMin = Float.POSITIVE_INFINITY
        var curLMax = Float.NEGATIVE_INFINITY
        var curRMin = Float.POSITIVE_INFINITY
        var curRMax = Float.NEGATIVE_INFINITY
        var totalFrames = 0L

        fun compactBlocks() {
            val newCount = blockCount / 2
            for (i in 0 until newCount) {
                val a = i * 2
                val b = a + 1
                blkLMin[i] = min(blkLMin[a], blkLMin[b])
                blkLMax[i] = max(blkLMax[a], blkLMax[b])
                if (blkRMin != null && blkRMax != null) {
                    blkRMin[i] = min(blkRMin[a], blkRMin[b])
                    blkRMax[i] = max(blkRMax[a], blkRMax[b])
                }
            }
            if (blockCount % 2 == 1) {
                val last = blockCount - 1
                blkLMin[newCount] = blkLMin[last]
                blkLMax[newCount] = blkLMax[last]
                if (blkRMin != null && blkRMax != null) {
                    blkRMin[newCount] = blkRMin[last]
                    blkRMax[newCount] = blkRMax[last]
                }
                blockCount = newCount + 1
            } else {
                blockCount = newCount
            }
            framesPerBlock *= 2L
        }

        fun commitCurrentBlock() {
            if (curBlockFrames <= 0L) return
            if (blockCount >= capacity) compactBlocks()
            blkLMin[blockCount] = curLMin
            blkLMax[blockCount] = curLMax
            if (blkRMin != null && blkRMax != null) {
                blkRMin[blockCount] = curRMin
                blkRMax[blockCount] = curRMax
            }
            blockCount++
            curBlockFrames = 0L
            curLMin = Float.POSITIVE_INFINITY
            curLMax = Float.NEGATIVE_INFINITY
            curRMin = Float.POSITIVE_INFINITY
            curRMax = Float.NEGATIVE_INFINITY
        }

        while (true) {
            if (isCancelled()) throw CancellationException("Waveform generation cancelled")
            val readFrames = decoder.readInterleavedFloats(interleavedBuf, CHUNK_FRAMES)
            if (readFrames <= 0) break

            for (f in 0 until readFrames) {
                if (channels == 1) {
                    val s = interleavedBuf[f].let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
                    if (s < curLMin) curLMin = s
                    if (s > curLMax) curLMax = s
                } else {
                    val base = f * 2
                    val sL = interleavedBuf[base].let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
                    val sR = interleavedBuf[base + 1].let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
                    if (sL < curLMin) curLMin = sL
                    if (sL > curLMax) curLMax = sL
                    if (sR < curRMin) curRMin = sR
                    if (sR > curRMax) curRMax = sR
                }
                curBlockFrames++
                totalFrames++
                if (curBlockFrames >= framesPerBlock) {
                    commitCurrentBlock()
                }
            }
        }
        commitCurrentBlock()

        if (totalFrames <= 0L || blockCount <= 0) {
            return Result.failure(IllegalArgumentException("Audio stream contains no decodable frames."))
        }

        val effectiveBuckets = min(targetBuckets, blockCount).coerceAtLeast(1)
        val leftMins = FloatArray(effectiveBuckets) { Float.POSITIVE_INFINITY }
        val leftMaxs = FloatArray(effectiveBuckets) { Float.NEGATIVE_INFINITY }
        val rightMins = if (channels == 2) FloatArray(effectiveBuckets) { Float.POSITIVE_INFINITY } else null
        val rightMaxs = if (channels == 2) FloatArray(effectiveBuckets) { Float.NEGATIVE_INFINITY } else null

        for (i in 0 until blockCount) {
            val bucket = ((i.toLong() * effectiveBuckets.toLong()) / blockCount.toLong())
                .toInt()
                .coerceIn(0, effectiveBuckets - 1)
            if (blkLMin[i] < leftMins[bucket]) leftMins[bucket] = blkLMin[i]
            if (blkLMax[i] > leftMaxs[bucket]) leftMaxs[bucket] = blkLMax[i]
            if (blkRMin != null && blkRMax != null && rightMins != null && rightMaxs != null) {
                if (blkRMin[i] < rightMins[bucket]) rightMins[bucket] = blkRMin[i]
                if (blkRMax[i] > rightMaxs[bucket]) rightMaxs[bucket] = blkRMax[i]
            }
        }

        sanitizePeaks(leftMins, leftMaxs)
        if (rightMins != null && rightMaxs != null) {
            sanitizePeaks(rightMins, rightMaxs)
        }

        val durationMs = (totalFrames * 1000L) / sampleRate.toLong()
        return Result.success(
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
}
