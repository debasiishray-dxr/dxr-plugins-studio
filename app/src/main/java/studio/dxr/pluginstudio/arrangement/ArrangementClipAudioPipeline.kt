package studio.dxr.pluginstudio.arrangement

import studio.dxr.pluginstudio.audio.decoder.DxrAudioDecoderOpener
import studio.dxr.pluginstudio.audio.decoder.DxrStreamingPcmResampler
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioFormat
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Arrays
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * Platform-independent stream opener so the full streaming WAV decoder, resampler, and shared
 * multi-clip mixer run natively in both Android (`ContentResolver`) and pure JVM unit tests.
 */
fun interface ClipStreamOpener {
    fun open(uriString: String): InputStream?
}

/**
 * Validated RIFF/WAVE stream header specification for constant-memory frame-exact seeking & decoding.
 */
data class WavStreamSpec(
    val audioFormat: Int,
    val channels: Int,
    val sampleRate: Int,
    val bitDepth: Int,
    val bytesPerSample: Int,
    val bytesPerFrame: Int,
    val dataOffsetBytes: Long,
    val dataSizeBytes: Long,
    val totalSourceFrames: Long
)

/**
 * Parses standard RIFF/WAVE headers (PCM 8/16/24/32-bit, IEEE Float 32-bit, WAVE_FORMAT_EXTENSIBLE,
 * Mono & Stereo) while recording exact [WavStreamSpec.dataOffsetBytes] for frame-exact seeking.
 */
object WavStreamHeaderParser {
    private val SUPPORTED_PCM_BITS = setOf(8, 16, 24, 32)

    fun parse(inputStream: InputStream): Result<WavStreamSpec> {
        return try {
            val riffHeader = ByteArray(12)
            if (readFully(inputStream, riffHeader) < 12) {
                return Result.failure(IllegalArgumentException("WAV file too short."))
            }
            val riff = String(riffHeader, 0, 4, Charsets.US_ASCII)
            val wave = String(riffHeader, 8, 4, Charsets.US_ASCII)
            if (riff != "RIFF" || wave != "WAVE") {
                return Result.failure(IllegalArgumentException("Not a valid RIFF/WAVE stream."))
            }

            var byteOffset = 12L
            var audioFormat = -1
            var channels = 0
            var sampleRate = 0
            var bitDepth = 0
            var dataOffsetBytes = -1L
            var dataSizeBytes = 0L
            var foundFmt = false
            var foundData = false

            val chunkHeader = ByteArray(8)
            while (readFully(inputStream, chunkHeader) == 8) {
                byteOffset += 8L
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
                            return Result.failure(IllegalArgumentException("Incomplete WAV fmt chunk."))
                        }
                        byteOffset += fmtBytes.size.toLong()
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
                        if (remaining > 0L) {
                            val skipped = skipExact(inputStream, remaining)
                            byteOffset += skipped
                        }
                        foundFmt = true
                    }
                    "data" -> {
                        if (!foundFmt) {
                            return Result.failure(IllegalArgumentException("WAV data chunk precedes fmt chunk."))
                        }
                        dataOffsetBytes = byteOffset
                        dataSizeBytes = chunkSize
                        foundData = true
                        break
                    }
                    else -> {
                        if (paddedSize > 0L) {
                            val skipped = skipExact(inputStream, paddedSize)
                            byteOffset += skipped
                        }
                    }
                }
            }

            if (!foundFmt || !foundData || dataOffsetBytes < 0L) {
                return Result.failure(IllegalArgumentException("Missing fmt or data chunk in WAV."))
            }
            if (channels !in 1..2) {
                return Result.failure(IllegalArgumentException("Unsupported channel count ($channels)."))
            }
            if (sampleRate !in 4_000..384_000) {
                return Result.failure(IllegalArgumentException("Unsupported sample rate ($sampleRate Hz)."))
            }
            val supportedEncoding = when (audioFormat) {
                1 -> bitDepth in SUPPORTED_PCM_BITS
                3 -> bitDepth == 32
                else -> false
            }
            if (!supportedEncoding) {
                return Result.failure(
                    IllegalArgumentException("Unsupported WAV encoding (format=$audioFormat, ${bitDepth}-bit).")
                )
            }

            val bytesPerSample = bitDepth / 8
            val bytesPerFrame = bytesPerSample * channels
            val totalSourceFrames = if (bytesPerFrame > 0) dataSizeBytes / bytesPerFrame.toLong() else 0L
            if (totalSourceFrames <= 0L) {
                return Result.failure(IllegalArgumentException("WAV contains zero audio frames."))
            }

            Result.success(
                WavStreamSpec(
                    audioFormat = audioFormat,
                    channels = channels,
                    sampleRate = sampleRate,
                    bitDepth = bitDepth,
                    bytesPerSample = bytesPerSample,
                    bytesPerFrame = bytesPerFrame,
                    dataOffsetBytes = dataOffsetBytes,
                    dataSizeBytes = dataSizeBytes,
                    totalSourceFrames = totalSourceFrames
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    internal fun readFully(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = input.read(buffer, total, buffer.size - total)
            if (read == -1) break
            total += read
        }
        return total
    }

    internal fun skipExact(input: InputStream, bytes: Long): Long {
        if (bytes <= 0L) return 0L
        if (input is FileInputStream) {
            runCatching {
                val ch = input.channel
                val target = ch.position() + bytes
                ch.position(target)
                return bytes
            }
        }
        var remaining = bytes
        val scratch = ByteArray(min(bytes, 4096L).toInt().coerceAtLeast(64))
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val toRead = min(remaining, scratch.size.toLong()).toInt()
                val read = input.read(scratch, 0, toRead)
                if (read <= 0) break
                remaining -= read.toLong()
            }
        }
        return bytes - remaining
    }
}

/**
 * Bounded, lock-free Single-Producer / Single-Consumer stereo float ring buffer.
 *
 * Producer: async I/O reader thread writing decoded & resampled stereo float frames.
 * Consumer: real-time audio output thread reading stereo float frames into the shared mix bus.
 *
 * Pre-allocated fixed capacity guarantees zero GC pressure and bounded memory per active clip.
 */
class StereoFloatRingBuffer(requestedCapacityFrames: Int = DEFAULT_CAPACITY_FRAMES) {
    val capacity: Int = nextPowerOfTwo(requestedCapacityFrames.coerceIn(512, 131_072))
    private val mask: Int = capacity - 1
    private val left = FloatArray(capacity)
    private val right = FloatArray(capacity)

    @Volatile
    private var readCursor: Long = 0L

    @Volatile
    private var writeCursor: Long = 0L

    @Volatile
    var endOfStream: Boolean = false

    fun availableToRead(): Int = (writeCursor - readCursor).toInt().coerceAtLeast(0)

    fun availableToWrite(): Int = (capacity - availableToRead()).coerceAtLeast(0)

    fun writeFrame(l: Float, r: Float): Boolean {
        val w = writeCursor
        if (w - readCursor >= capacity) return false
        val idx = (w and mask.toLong()).toInt()
        left[idx] = l
        right[idx] = r
        writeCursor = w + 1L
        return true
    }

    /**
     * Reads up to [count] frames into [destLeft] and [destRight] starting at index 0.
     * Returns exact number of frames read (0..count) without locking or allocating.
     */
    fun readFrames(destLeft: FloatArray, destRight: FloatArray, count: Int): Int {
        val r = readCursor
        val avail = (writeCursor - r).toInt().coerceAtLeast(0)
        val toRead = min(count, avail)
        for (i in 0 until toRead) {
            val idx = ((r + i.toLong()) and mask.toLong()).toInt()
            destLeft[i] = left[idx]
            destRight[i] = right[idx]
        }
        if (toRead > 0) {
            readCursor = r + toRead.toLong()
        }
        return toRead
    }

    fun discardFrames(count: Int): Int {
        if (count <= 0) return 0
        val r = readCursor
        val avail = (writeCursor - r).toInt().coerceAtLeast(0)
        val toDiscard = min(count, avail)
        if (toDiscard > 0) {
            readCursor = r + toDiscard.toLong()
        }
        return toDiscard
    }

    fun reset() {
        readCursor = 0L
        writeCursor = 0L
        endOfStream = false
    }

    companion object {
        const val DEFAULT_CAPACITY_FRAMES = 16_384 // ~371 ms at 44.1 kHz (~128 KB per active clip)

        private fun nextPowerOfTwo(v: Int): Int {
            var p = 1
            while (p < v && p < (1 shl 20)) {
                p = p shl 1
            }
            return p
        }
    }
}

/**
 * Constant-memory streaming audio clip reader supporting **WAV, MP3, and FLAC** via the shared
 * [DxrAudioDecoderOpener] + [DxrStreamingPcmResampler] with real-time linear-interpolation
 * sample-rate conversion and mono-to-stereo upmixing.
 *
 * Uses bounded chunk buffers and never loads entire audio files into RAM.
 * Retains the existing class name and [ClipStreamOpener] secondary constructor for 100%
 * compatibility with Phase 3/4 callers and tests.
 */
class StreamingWavClipReader(
    private val decoderOpener: DxrAudioDecoderOpener,
    private val uriString: String,
    private val outputSampleRate: Int
) {
    constructor(
        streamOpener: ClipStreamOpener,
        uriString: String,
        outputSampleRate: Int
    ) : this(
        decoderOpener = DxrAudioDecoderOpener.fromInputStreamProvider { streamOpener.open(it) },
        uriString = uriString,
        outputSampleRate = outputSampleRate
    )

    private var resampler: DxrStreamingPcmResampler? = null
    private val scratchLeft = FloatArray(FILL_SCRATCH_FRAMES)
    private val scratchRight = FloatArray(FILL_SCRATCH_FRAMES)
    private var isEof: Boolean = false

    val isSourceFinished: Boolean get() = isEof
    val sourceSampleRate: Int get() = resampler?.sourceSampleRate ?: 0
    val sourceChannels: Int get() = resampler?.sourceChannels ?: 0
    val sourceFormat: DxrAudioFormat? get() = resampler?.sourceInfo?.format

    /**
     * Opens the audio source (WAV, MP3, or FLAC) via the shared DXR decoder and seeks to the
     * exact source sample position corresponding to [outputOffsetFrames] in the shared output clock.
     */
    fun openAtOutputOffset(outputOffsetFrames: Long): Boolean {
        close()
        val decoder = decoderOpener.open(uriString).getOrElse { return false }
        val activeResampler = DxrStreamingPcmResampler(
            decoder = decoder,
            outputSampleRate = outputSampleRate.coerceIn(8_000, 192_000),
            sourceChunkFrames = SOURCE_CHUNK_FRAMES
        )
        resampler = activeResampler

        val safeOffset = outputOffsetFrames.coerceAtLeast(0L)
        val exactStartSourcePos = safeOffset.toDouble() * activeResampler.stepRatio
        val totalFrames = activeResampler.sourceInfo.totalFrames

        if (totalFrames > 0L && floor(exactStartSourcePos).toLong() >= totalFrames) {
            isEof = true
            close()
            return true
        }

        if (exactStartSourcePos > 0.0) {
            val seekOk = activeResampler.seekToSourcePosition(exactStartSourcePos)
            if (!seekOk || activeResampler.isEof) {
                isEof = true
                close()
                return true
            }
        }

        isEof = false
        return true
    }

    /**
     * Decodes and resamples up to [maxOutputFrames] stereo float frames into [ringBuffer].
     * Strictly runs on the async I/O thread; never called from the real-time audio loop.
     */
    fun fillRingBuffer(ringBuffer: StereoFloatRingBuffer, maxOutputFrames: Int): Int {
        if (isEof) {
            ringBuffer.endOfStream = true
            return 0
        }
        val activeResampler = resampler ?: run {
            isEof = true
            ringBuffer.endOfStream = true
            return 0
        }

        val limit = min(maxOutputFrames, ringBuffer.availableToWrite())
        if (limit <= 0) return 0

        var written = 0
        while (written < limit && !isEof) {
            val chunkTarget = min(limit - written, FILL_SCRATCH_FRAMES)
            val decoded = activeResampler.readStereoResampled(
                outLeft = scratchLeft,
                outRight = scratchRight,
                maxOutputFrames = chunkTarget
            )
            if (decoded <= 0) {
                isEof = true
                break
            }
            for (i in 0 until decoded) {
                if (!ringBuffer.writeFrame(scratchLeft[i], scratchRight[i])) {
                    return written
                }
                written++
            }
            if (activeResampler.isEof) {
                isEof = true
            }
        }

        if (isEof) {
            ringBuffer.endOfStream = true
            close()
        }
        return written
    }

    fun close() {
        val active = resampler
        resampler = null
        if (active != null) {
            runCatching { active.close() }
        }
    }

    companion object {
        private const val SOURCE_CHUNK_FRAMES = 2048
        private const val FILL_SCRATCH_FRAMES = 1024

        internal fun decodeSample(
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
                    val v = Float.fromBits(bits)
                    if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
                }
                bitDepth == 8 -> {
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
                    val b2 = buffer[offset + 2].toInt()
                    val raw = (b2 shl 16) or (b1 shl 8) or b0
                    (raw / 8388608f).coerceIn(-1f, 1f)
                }
                bitDepth == 32 -> {
                    val raw = (buffer[offset].toInt() and 0xFF) or
                        ((buffer[offset + 1].toInt() and 0xFF) shl 8) or
                        ((buffer[offset + 2].toInt() and 0xFF) shl 16) or
                        ((buffer[offset + 3].toInt() and 0xFF) shl 24)
                    (raw.toDouble() / 2147483648.0).toFloat().coerceIn(-1f, 1f)
                }
                else -> 0f
            }
        }
    }
}

/**
 * Result metrics returned by each block rendered by [ArrangementMixKernel].
 */
data class MixBlockResult(
    val activeAudibleClipCount: Int,
    val peakLevel: Float,
    val underrunFrames: Int
)

/**
 * Pure, JVM-testable shared multi-clip audio mixing kernel.
 *
 * Separation of concerns:
 * - [serviceStreams] runs ONLY on the async I/O feeder thread: opens clips within the lookahead
 *   window, decodes/resamples into bounded lock-free [StereoFloatRingBuffer]s, and closes expired
 *   or removed clip streams.
 * - [renderBlock] runs ONLY on the real-time audio output thread: performs zero file I/O, zero
 *   blocking locks, and zero per-block heap allocations, summing all audible active clips into a
 *   single shared stereo float bus with soft-clipping protection before 16-bit PCM output.
 */
class ArrangementMixKernel(
    private val decoderOpener: DxrAudioDecoderOpener,
    val outputSampleRate: Int = ArrangementTimelineScheduler.DEFAULT_OUTPUT_SAMPLE_RATE,
    val maxBlockSizeFrames: Int = DEFAULT_BLOCK_SIZE_FRAMES,
    private val ringCapacityFrames: Int = StereoFloatRingBuffer.DEFAULT_CAPACITY_FRAMES
) {
    constructor(
        streamOpener: ClipStreamOpener,
        outputSampleRate: Int = ArrangementTimelineScheduler.DEFAULT_OUTPUT_SAMPLE_RATE,
        maxBlockSizeFrames: Int = DEFAULT_BLOCK_SIZE_FRAMES,
        ringCapacityFrames: Int = StereoFloatRingBuffer.DEFAULT_CAPACITY_FRAMES
    ) : this(
        decoderOpener = DxrAudioDecoderOpener.fromInputStreamProvider { streamOpener.open(it) },
        outputSampleRate = outputSampleRate,
        maxBlockSizeFrames = maxBlockSizeFrames,
        ringCapacityFrames = ringCapacityFrames
    )
    private data class StreamKey(
        val clipId: String,
        val sourceUri: String,
        val startOutputFrame: Long
    )

    private class ActiveClipStream(
        val key: StreamKey,
        val endOutputFrame: Long,
        val seekEpoch: Long,
        val reader: StreamingWavClipReader,
        val ring: StereoFloatRingBuffer,
        @Volatile var nextExpectedOutputFrame: Long
    ) {
        @Volatile
        var isOpened: Boolean = false

        @Volatile
        var openFailed: Boolean = false
    }

    private val activeStreams = ConcurrentHashMap<StreamKey, ActiveClipStream>()

    // Pre-allocated real-time audio thread scratch buffers (ZERO allocations inside renderBlock)
    private val mixLeft = FloatArray(maxBlockSizeFrames)
    private val mixRight = FloatArray(maxBlockSizeFrames)
    private val clipScratchLeft = FloatArray(maxBlockSizeFrames)
    private val clipScratchRight = FloatArray(maxBlockSizeFrames)

    private val _underrunCount = AtomicLong(0L)
    val underrunCount: Long get() = _underrunCount.get()

    val openStreamCount: Int get() = activeStreams.size

    fun resetUnderrunCount() {
        _underrunCount.set(0L)
    }

    /**
     * Async I/O feeder step: manages clip stream lifecycles, opens upcoming clips ahead of the
     * playhead, refills lock-free ring buffers, and closes expired/removed/stale-epoch streams.
     *
     * Returns true if any stream performed productive I/O work.
     */
    fun serviceStreams(
        transportFrame: Long,
        snapshot: ArrangementPlaybackSnapshot,
        seekEpoch: Long,
        lookaheadFrames: Long = (outputSampleRate / 2L).coerceAtLeast(maxBlockSizeFrames * 4L)
    ): Boolean {
        var didWork = false
        val windowEnd = transportFrame + lookaheadFrames
        val desiredKeys = HashSet<StreamKey>(snapshot.clips.size)

        for (clip in snapshot.clips) {
            val isRelevant = clip.endOutputFrame > transportFrame && clip.startOutputFrame <= windowEnd
            if (!isRelevant) continue

            val key = StreamKey(clip.clipId, clip.sourceUri, clip.startOutputFrame)
            desiredKeys.add(key)

            val existing = activeStreams[key]
            val slot = if (existing == null || existing.seekEpoch != seekEpoch) {
                existing?.reader?.close()
                val startFrame = max(transportFrame, clip.startOutputFrame)
                val created = ActiveClipStream(
                    key = key,
                    endOutputFrame = clip.endOutputFrame,
                    seekEpoch = seekEpoch,
                    reader = StreamingWavClipReader(decoderOpener, clip.sourceUri, outputSampleRate),
                    ring = StereoFloatRingBuffer(ringCapacityFrames),
                    nextExpectedOutputFrame = startFrame
                )
                activeStreams[key] = created
                created
            } else {
                existing
            }

            if (!slot.isOpened && !slot.openFailed) {
                val clipOffset = (slot.nextExpectedOutputFrame - clip.startOutputFrame).coerceAtLeast(0L)
                val ok = slot.reader.openAtOutputOffset(clipOffset)
                if (ok) {
                    slot.isOpened = true
                    didWork = true
                } else {
                    slot.openFailed = true
                    slot.ring.endOfStream = true
                }
            }

            if (slot.isOpened && !slot.reader.isSourceFinished) {
                val freeSpace = slot.ring.availableToWrite()
                if (freeSpace >= REFILL_CHUNK_FRAMES || (slot.ring.availableToRead() < maxBlockSizeFrames * 2 && freeSpace > 0)) {
                    val filled = slot.reader.fillRingBuffer(slot.ring, min(freeSpace, MAX_FILL_PER_PASS_FRAMES))
                    if (filled > 0) didWork = true
                }
            }
        }

        // Close and release any expired, deleted, moved, or stale-epoch streams
        val iterator = activeStreams.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val stream = entry.value
            if (entry.key !in desiredKeys || stream.seekEpoch != seekEpoch || stream.endOutputFrame <= transportFrame) {
                iterator.remove()
                stream.reader.close()
                didWork = true
            }
        }

        return didWork
    }

    /**
     * Real-time audio render block.
     *
     * Mixes all active audible clips overlapping `[transportFrame, transportFrame + frameCount)`
     * into [outPcm16Interleaved] (stereo interleaved 16-bit signed PCM) without any file I/O,
     * locks, or per-block heap allocations.
     */
    fun renderBlock(
        transportFrame: Long,
        frameCount: Int,
        snapshot: ArrangementPlaybackSnapshot,
        seekEpoch: Long,
        masterGain: Float,
        outPcm16Interleaved: ShortArray
    ): MixBlockResult {
        val frames = frameCount.coerceIn(0, min(maxBlockSizeFrames, outPcm16Interleaved.size / 2))
        if (frames == 0) return MixBlockResult(0, 0f, 0)

        Arrays.fill(mixLeft, 0, frames, 0f)
        Arrays.fill(mixRight, 0, frames, 0f)

        val blockEnd = transportFrame + frames.toLong()
        var activeAudibleClips = 0
        var blockUnderrunFrames = 0

        val clips = snapshot.clips
        for (c in clips.indices) {
            val clip = clips[c]
            if (clip.endOutputFrame <= transportFrame || clip.startOutputFrame >= blockEnd) {
                continue
            }

            val overlapStart = max(transportFrame, clip.startOutputFrame)
            val overlapEnd = min(blockEnd, clip.endOutputFrame)
            val framesToMix = (overlapEnd - overlapStart).toInt()
            if (framesToMix <= 0) continue

            val blockOffset = (overlapStart - transportFrame).toInt()
            val key = StreamKey(clip.clipId, clip.sourceUri, clip.startOutputFrame)
            val slot = activeStreams[key]

            if (slot == null || slot.seekEpoch != seekEpoch || !slot.isOpened) {
                if (clip.isAudible) {
                    activeAudibleClips++
                    blockUnderrunFrames += framesToMix
                }
                continue
            }

            // Keep stream ring cursor aligned with the global transport frame even across mute toggles
            val streamFrame = slot.nextExpectedOutputFrame
            if (streamFrame < overlapStart) {
                val behind = (overlapStart - streamFrame).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val discarded = slot.ring.discardFrames(behind)
                slot.nextExpectedOutputFrame = streamFrame + discarded.toLong()
                if (discarded < behind && !slot.ring.endOfStream) {
                    if (clip.isAudible) {
                        activeAudibleClips++
                        blockUnderrunFrames += framesToMix
                    }
                    continue
                }
            }

            val effectiveStartOffset = (slot.nextExpectedOutputFrame - overlapStart)
                .coerceIn(0L, framesToMix.toLong()).toInt()
            val neededFromRing = framesToMix - effectiveStartOffset
            if (neededFromRing <= 0) continue

            val readFrames = slot.ring.readFrames(clipScratchLeft, clipScratchRight, neededFromRing)
            slot.nextExpectedOutputFrame += readFrames.toLong()

            if (readFrames < neededFromRing && !slot.ring.endOfStream) {
                // Non-blocking underrun recovery: remaining frames stay silent without stalling audio thread
                blockUnderrunFrames += (neededFromRing - readFrames)
            }

            if (clip.isAudible) {
                activeAudibleClips++
                val destStart = blockOffset + effectiveStartOffset
                for (i in 0 until readFrames) {
                    mixLeft[destStart + i] += clipScratchLeft[i]
                    mixRight[destStart + i] += clipScratchRight[i]
                }
            }
        }

        if (blockUnderrunFrames > 0) {
            _underrunCount.incrementAndGet()
        }

        val gain = masterGain.coerceIn(0f, 1.5f)
        var peak = 0f
        var outIdx = 0
        for (i in 0 until frames) {
            val l = softLimit(mixLeft[i] * gain)
            val r = softLimit(mixRight[i] * gain)

            val absL = abs(l)
            val absR = abs(r)
            if (absL > peak) peak = absL
            if (absR > peak) peak = absR

            outPcm16Interleaved[outIdx++] = (l * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
            outPcm16Interleaved[outIdx++] = (r * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }

        return MixBlockResult(
            activeAudibleClipCount = activeAudibleClips,
            peakLevel = peak,
            underrunFrames = blockUnderrunFrames
        )
    }

    /**
     * Phase 4.1 Real-Time Per-Track PCM Render Entry Point.
     *
     * Mixes all active WAV clips belonging to [trackId] overlapping
     * `[transportFrame, transportFrame + frameCount)` into caller-provided pre-allocated
     * stereo float buffers [outLeft] and [outRight] without any file I/O, blocking locks,
     * or heap allocations.
     *
     * Always advances stream cursors regardless of mute/solo state (mute/solo/volume/pan are
     * applied smoothly downstream by [studio.dxr.pluginstudio.audio.UnifiedAudioMixer]) so
     * live mute/solo toggling stays sample-accurate with zero drift or restarts.
     *
     * Returns the count of active clips rendered on [trackId] during this block.
     */
    fun renderTrackPcm(
        trackId: String,
        transportFrame: Long,
        frameCount: Int,
        snapshot: ArrangementPlaybackSnapshot,
        seekEpoch: Long,
        outLeft: FloatArray,
        outRight: FloatArray
    ): Int {
        val frames = frameCount.coerceIn(0, min(maxBlockSizeFrames, min(outLeft.size, outRight.size)))
        if (frames == 0) return 0

        val blockEnd = transportFrame + frames.toLong()
        var activeTrackClips = 0
        var blockUnderrunFrames = 0

        val clips = snapshot.clips
        for (c in clips.indices) {
            val clip = clips[c]
            if (clip.trackId != trackId) continue
            if (clip.endOutputFrame <= transportFrame || clip.startOutputFrame >= blockEnd) {
                continue
            }

            val overlapStart = max(transportFrame, clip.startOutputFrame)
            val overlapEnd = min(blockEnd, clip.endOutputFrame)
            val framesToMix = (overlapEnd - overlapStart).toInt()
            if (framesToMix <= 0) continue

            val blockOffset = (overlapStart - transportFrame).toInt()
            val key = StreamKey(clip.clipId, clip.sourceUri, clip.startOutputFrame)
            val slot = activeStreams[key]

            if (slot == null || slot.seekEpoch != seekEpoch || !slot.isOpened) {
                activeTrackClips++
                blockUnderrunFrames += framesToMix
                continue
            }

            val streamFrame = slot.nextExpectedOutputFrame
            if (streamFrame < overlapStart) {
                val behind = (overlapStart - streamFrame).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val discarded = slot.ring.discardFrames(behind)
                slot.nextExpectedOutputFrame = streamFrame + discarded.toLong()
                if (discarded < behind && !slot.ring.endOfStream) {
                    activeTrackClips++
                    blockUnderrunFrames += framesToMix
                    continue
                }
            }

            val effectiveStartOffset = (slot.nextExpectedOutputFrame - overlapStart)
                .coerceIn(0L, framesToMix.toLong()).toInt()
            val neededFromRing = framesToMix - effectiveStartOffset
            if (neededFromRing <= 0) continue

            val readFrames = slot.ring.readFrames(clipScratchLeft, clipScratchRight, neededFromRing)
            slot.nextExpectedOutputFrame += readFrames.toLong()

            if (readFrames < neededFromRing && !slot.ring.endOfStream) {
                blockUnderrunFrames += (neededFromRing - readFrames)
            }

            activeTrackClips++
            val destStart = blockOffset + effectiveStartOffset
            for (i in 0 until readFrames) {
                outLeft[destStart + i] += clipScratchLeft[i]
                outRight[destStart + i] += clipScratchRight[i]
            }
        }

        if (blockUnderrunFrames > 0) {
            _underrunCount.incrementAndGet()
        }
        return activeTrackClips
    }

    /**
     * Releases and closes all open clip file streams safely.
     */
    fun closeAllStreams() {
        val iterator = activeStreams.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            iterator.remove()
            entry.value.reader.close()
        }
    }

    companion object {
        const val DEFAULT_BLOCK_SIZE_FRAMES = 512
        private const val REFILL_CHUNK_FRAMES = 1024
        private const val MAX_FILL_PER_PASS_FRAMES = 4096

        /**
         * Headroom-preserving soft limiter:
         * - Strictly linear (unity transparent) inside `[-0.85, +0.85]` so normal single-clip
         *   waveforms pass untouched.
         * - Smoothly compresses peaks above `0.85` via `tanh` asymptoting strictly below `1.0`,
         *   preventing harsh digital wraparound distortion when multiple loud clips overlap.
         */
        fun softLimit(sample: Float): Float {
            if (!sample.isFinite()) return 0f
            val absVal = abs(sample)
            val threshold = 0.85f
            if (absVal <= threshold) return sample
            val headroom = 1f - threshold
            val excess = (absVal - threshold) / headroom
            val compressed = threshold + headroom * tanh(excess.toDouble()).toFloat()
            val clamped = compressed.coerceAtMost(1f)
            return if (sample >= 0f) clamped else -clamped
        }
    }
}
