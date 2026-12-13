package studio.dxr.pluginstudio.autotune

import android.content.Context
import android.net.Uri
import studio.dxr.pluginstudio.audio.AudioMixerProcessor
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioDecoderFactory
import studio.dxr.pluginstudio.autotune.decoder.DxrPcmAudioDecoder
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Non-destructive offline pitch-correction & WAV export pipeline for DXR Custom AutoTune (Stage 3).
 *
 * Processing Flow:
 * `Audio File (WAV/MP3/FLAC) -> Stage 2.5 DxrPcmAudioDecoder -> Bounded PCM Blocks
 *  -> Stage 1 YIN + Stage 2 Quantizer Targets -> Native C++17 DxrPitchShifter (DXR-PSOLA)
 *  -> Exact Latency-Compensated Corrected PCM -> 16-bit PCM RIFF/WAVE Output`
 *
 * Guarantees:
 * - Processes strictly in bounded 4,096-frame blocks; NEVER loads long recordings into RAM.
 * - Preserves exact sample rate, channel count (mono or stereo), duration, and 1:1 frame count.
 * - Keeps imported original WAV/MP3/FLAC files strictly read-only and untouched.
 * - Supports cooperative cancellation, progress reporting, and clean temp-file cleanup on failure.
 * - Pure JVM/Host-JNI testable via [processAudioFileToWav] and [processDecodedStreamToWavFile].
 */
object DxrAutoTuneOfflineProcessor {

    const val STREAM_BLOCK_FRAMES = 4096
    const val MAX_RIFF_DATA_BYTES = 0xFFFF_FFD0L // Standard 32-bit unsigned RIFF/WAVE limit (~4 GiB minus 44-byte header)
    private const val WAV_HEADER_BYTES = 44
    private const val MAX_DENSE_CONTOUR_SPACING_MS = 28.0
    private const val SAF_COPY_BUFFER_BYTES = 16_384

    data class CorrectionProgress(
        val progress: Float,
        val framesProcessed: Long,
        val totalFrames: Long
    )

    /**
     * Offline-corrects any supported local audio [inputFile] (WAV, MP3, or FLAC) into [outputWavFile].
     * Preserves sample rate, channel configuration (1 or 2), exact duration, and exact frame count.
     */
    fun processAudioFileToWav(
        inputFile: File,
        outputWavFile: File,
        quantizerConfig: AutoTuneQuantizerConfig = AutoTuneQuantizerConfig(),
        contourPoints: List<PitchTimelinePoint> = emptyList(),
        sourceUri: String = inputFile.toURI().toString(),
        displayName: String = inputFile.name,
        isCancelled: () -> Boolean = { false },
        onProgress: (CorrectionProgress) -> Unit = {}
    ): Result<AutoTuneCorrectionResult> {
        if (inputFile.canonicalFile == outputWavFile.canonicalFile) {
            return Result.failure(
                IllegalArgumentException("Refusing to overwrite the original source audio file.")
            )
        }
        val decoder = DxrAudioDecoderFactory.openFromFile(inputFile).getOrElse { return Result.failure(it) }
        return decoder.use { dec ->
            processDecodedStreamToWavFile(
                decoder = dec,
                outputWavFile = outputWavFile,
                quantizerConfig = quantizerConfig,
                contourPoints = contourPoints,
                sourceUri = sourceUri,
                displayName = displayName,
                isCancelled = isCancelled,
                onProgress = onProgress
            )
        }
    }

    /**
     * Offline-corrects any Android SAF or `file://` audio source URI (WAV, MP3, or FLAC) into
     * [outputWavFile] using the unified Stage 2.5 decoder and native C++17 `DxrPitchShifter`.
     */
    fun processUriToWav(
        context: Context,
        sourceUri: String,
        displayName: String,
        outputWavFile: File,
        quantizerConfig: AutoTuneQuantizerConfig,
        contourPoints: List<PitchTimelinePoint> = emptyList(),
        isCancelled: () -> Boolean = { false },
        onProgress: (CorrectionProgress) -> Unit = {}
    ): Result<AutoTuneCorrectionResult> {
        val decoder = DxrAudioDecoderFactory.openFromUri(context, sourceUri).getOrElse { return Result.failure(it) }
        return decoder.use { dec ->
            processDecodedStreamToWavFile(
                decoder = dec,
                outputWavFile = outputWavFile,
                quantizerConfig = quantizerConfig,
                contourPoints = contourPoints,
                sourceUri = sourceUri,
                displayName = displayName,
                isCancelled = isCancelled,
                onProgress = onProgress
            )
        }
    }

    /**
     * Core bounded-memory streaming processor shared by WAV, MP3, and FLAC inputs.
     *
     * Uses the precomputed Stage 2 [contourPoints] directly whenever the contour density is
     * high (spacing <= 28 ms), and automatically engages a constant-memory streaming lookahead
     * [NativeAutoTuneSession] pass for long recordings where the UI contour was thinned or
     * when no precomputed contour was supplied.
     */
    fun processDecodedStreamToWavFile(
        decoder: DxrPcmAudioDecoder,
        outputWavFile: File,
        quantizerConfig: AutoTuneQuantizerConfig = AutoTuneQuantizerConfig(),
        contourPoints: List<PitchTimelinePoint> = emptyList(),
        sourceUri: String = "",
        displayName: String = "Audio",
        isCancelled: () -> Boolean = { false },
        onProgress: (CorrectionProgress) -> Unit = {}
    ): Result<AutoTuneCorrectionResult> {
        val startNs = System.nanoTime()
        val cleanQuant = quantizerConfig.sanitized()
        val parentDir = outputWavFile.parentFile
        if (parentDir != null && !parentDir.exists()) {
            parentDir.mkdirs()
        }
        val tempFile = File(
            parentDir ?: outputWavFile.absoluteFile.parentFile,
            ".${outputWavFile.name}.tmp_${System.nanoTime()}"
        )

        return try {
            if (isCancelled()) throw CancellationException("Pitch correction cancelled.")

            val info = decoder.info
            val sampleRate = info.sampleRate
            val channels = info.channels
            if (sampleRate !in 8_000..192_000) {
                return Result.failure(IllegalArgumentException("Unsupported sample rate ($sampleRate Hz)."))
            }
            if (channels !in 1..2) {
                return Result.failure(IllegalArgumentException("Only mono and stereo inputs are supported."))
            }

            val knownTotalFrames = info.totalFrames.coerceAtLeast(0L)
            val useDenseContour = shouldUsePrecomputedContour(contourPoints, sampleRate, knownTotalFrames)

            val shifterConfig = PitchShifterConfig(
                sampleRate = sampleRate,
                channels = channels,
                minFrequencyHz = 65.0f,
                maxFrequencyHz = 1200.0f,
                minConfidence = cleanQuant.minConfidence,
                maxShiftCents = 1200.0f
            )

            NativePitchShifterSession(shifterConfig).use { shifter ->
                if (!shifter.isReady) {
                    return Result.failure(
                        IllegalStateException(
                            DxrAutoTuneNativeBridge.lastLoadError
                                ?: "Native DXR pitch-shifting engine (libdxr_autotune.so) is unavailable."
                        )
                    )
                }

                val shifterLatency = shifter.latencyFrames
                if (useDenseContour) {
                    if (!shifter.setContour(contourPoints)) {
                        return Result.failure(IllegalStateException("Failed to load Stage 2 pitch contour into native shifter."))
                    }
                }

                val hopSize = selectStreamingHopSize(sampleRate)
                val trackerSession: NativeAutoTuneSession? = if (!useDenseContour) {
                    val engineCfg = PitchEngineConfig(
                        sampleRate = sampleRate,
                        analysisWindowSize = 0,
                        hopSize = hopSize,
                        minFrequencyHz = 65.0f,
                        maxFrequencyHz = 1200.0f,
                        yinThreshold = 0.15f,
                        silenceThresholdDb = -52.0f,
                        a4ReferenceHz = cleanQuant.a4ReferenceHz
                    )
                    NativeAutoTuneSession(engineCfg, cleanQuant).also { sess ->
                        if (!sess.isReady) {
                            sess.close()
                            return Result.failure(
                                IllegalStateException("Native DXR pitch analyzer unavailable for streaming correction.")
                            )
                        }
                    }
                } else {
                    null
                }

                try {
                    val trackerLookaheadFrames = if (trackerSession != null) {
                        val lat = trackerSession.getLatestResult()?.algorithmicLatencySamples ?: 2048
                        (lat / 2).coerceAtLeast(hopSize)
                    } else {
                        0
                    }

                    // Constant total algorithmic latency compensated by pre-roll discard + tail flush
                    val totalLatencyFrames = shifterLatency + trackerLookaheadFrames

                    // Bounded scratch buffers (zero per-block allocations!)
                    val inBlock = FloatArray(STREAM_BLOCK_FRAMES * channels)
                    val outBlock = FloatArray(STREAM_BLOCK_FRAMES * channels)
                    val pcm16Bytes = ByteArray(STREAM_BLOCK_FRAMES * channels * 2)
                    val monoSubBlock = if (trackerSession != null) FloatArray(hopSize) else FloatArray(0)
                    val delayedSubBlock = if (trackerSession != null) FloatArray(hopSize * channels) else FloatArray(0)
                    val shiftedSubBlock = if (trackerSession != null) FloatArray(hopSize * channels) else FloatArray(0)

                    // Bounded lookahead circular FIFO for streaming Stage 1+2 tracking (~8-16 KB)
                    val lookaheadCap = max(1, trackerLookaheadFrames)
                    val lookaheadRing = if (trackerLookaheadFrames > 0) {
                        FloatArray(lookaheadCap * channels)
                    } else {
                        FloatArray(0)
                    }
                    var lookaheadPos = 0

                    var inputFramesRead = 0L
                    var rawOutputFramesEmitted = 0L
                    var writtenOutputFrames = 0L
                    var lastProgressFrames = 0L
                    val progressStep = if (knownTotalFrames > 0L) {
                        max(STREAM_BLOCK_FRAMES.toLong(), knownTotalFrames / 50L)
                    } else {
                        max(STREAM_BLOCK_FRAMES.toLong(), sampleRate.toLong() / 2L)
                    }

                    BufferedOutputStream(FileOutputStream(tempFile), 32_768).use { bos ->
                        // Write placeholder 44-byte RIFF/WAVE header (patched with exact size after EOF)
                        writeWavHeader(bos, sampleRate, channels, 0L)

                        fun emitLatencyCompensatedFrames(samples: FloatArray, frameCount: Int) {
                            if (frameCount <= 0) return
                            val framesToSkip = (totalLatencyFrames.toLong() - rawOutputFramesEmitted)
                                .coerceIn(0L, frameCount.toLong())
                                .toInt()
                            rawOutputFramesEmitted += frameCount.toLong()

                            val validStart = framesToSkip
                            val validFrames = frameCount - validStart
                            if (validFrames <= 0) return

                            // Never exceed exact input frame count once EOF has been reached
                            val sampleCount = validFrames * channels
                            val startSampleIdx = validStart * channels
                            var byteOff = 0
                            for (i in 0 until sampleCount) {
                                val v = samples[startSampleIdx + i].coerceIn(-1f, 1f)
                                val s16 = (v * 32767.0f).roundToInt().coerceIn(-32768, 32767)
                                pcm16Bytes[byteOff++] = (s16 and 0xFF).toByte()
                                pcm16Bytes[byteOff++] = ((s16 ushr 8) and 0xFF).toByte()
                            }
                            bos.write(pcm16Bytes, 0, byteOff)
                            writtenOutputFrames += validFrames.toLong()
                        }

                        fun processStreamingLookaheadBlock(srcInterleaved: FloatArray, frameCount: Int) {
                            val sess = trackerSession ?: return
                            var offset = 0
                            while (offset < frameCount) {
                                if (isCancelled()) throw CancellationException("Pitch correction cancelled.")
                                val step = min(hopSize, frameCount - offset)
                                for (f in 0 until step) {
                                    val srcBase = (offset + f) * channels
                                    val l = srcInterleaved[srcBase]
                                    val r = if (channels == 2) srcInterleaved[srcBase + 1] else l
                                    monoSubBlock[f] = if (channels == 2) (l + r) * 0.5f else l

                                    // Pop frame delayed by exactly trackerLookaheadFrames and push current frame
                                    val ringBase = lookaheadPos * channels
                                    val dstBase = f * channels
                                    delayedSubBlock[dstBase] = lookaheadRing[ringBase]
                                    lookaheadRing[ringBase] = l
                                    if (channels == 2) {
                                        delayedSubBlock[dstBase + 1] = lookaheadRing[ringBase + 1]
                                        lookaheadRing[ringBase + 1] = r
                                    }
                                    lookaheadPos++
                                    if (lookaheadPos >= lookaheadCap) lookaheadPos = 0
                                }

                                val res = sess.processFloatBlock(monoSubBlock, 0, step)
                                shifter.processBlock(
                                    inInterleaved = delayedSubBlock,
                                    outInterleaved = shiftedSubBlock,
                                    frameCount = step,
                                    sourceFreqHz = res?.frequencyHz ?: 0f,
                                    targetFreqHz = res?.targetFrequencyHz ?: 0f,
                                    correctionCents = res?.correctionCents ?: 0f,
                                    confidence = res?.confidence ?: 0f,
                                    voiced = res?.isVoiced ?: false,
                                    targetValid = res?.isTargetValid ?: false,
                                    targetTransition = res?.isTargetTransition ?: false
                                )
                                emitLatencyCompensatedFrames(shiftedSubBlock, step)
                                offset += step
                            }
                        }

                        // ---- Main Streaming Decode & Pitch-Shift Loop ----
                        while (true) {
                            if (isCancelled()) throw CancellationException("Pitch correction cancelled.")
                            val framesRead = decoder.readInterleavedFloats(inBlock, STREAM_BLOCK_FRAMES)
                            if (framesRead <= 0) break

                            if (useDenseContour) {
                                shifter.processBlockWithContour(
                                    inInterleaved = inBlock,
                                    outInterleaved = outBlock,
                                    frameCount = framesRead,
                                    firstInputFrameIndex = inputFramesRead
                                )
                                emitLatencyCompensatedFrames(outBlock, framesRead)
                            } else {
                                processStreamingLookaheadBlock(inBlock, framesRead)
                            }

                            inputFramesRead += framesRead.toLong()
                            if (inputFramesRead - lastProgressFrames >= progressStep) {
                                lastProgressFrames = inputFramesRead
                                val prog = if (knownTotalFrames > 0L) {
                                    (inputFramesRead.toFloat() / knownTotalFrames.toFloat()).coerceIn(0f, 0.98f)
                                } else {
                                    (1f - (1f / (1f + inputFramesRead.toFloat() / (sampleRate * 15f)))).coerceIn(0.05f, 0.95f)
                                }
                                onProgress(
                                    CorrectionProgress(
                                        progress = prog,
                                        framesProcessed = inputFramesRead,
                                        totalFrames = if (knownTotalFrames > 0L) knownTotalFrames else inputFramesRead
                                    )
                                )
                            }
                        }

                        if (inputFramesRead <= 0L) {
                            return Result.failure(IllegalArgumentException("Source audio contains zero decodable frames."))
                        }

                        // ---- Exact Latency-Compensation Tail Flush ----
                        // Feeds `totalLatencyFrames` zero samples so final `writtenOutputFrames == inputFramesRead`
                        var remainingFlush = totalLatencyFrames
                        var flushInputCursor = inputFramesRead
                        inBlock.fill(0f)
                        while (remainingFlush > 0) {
                            if (isCancelled()) throw CancellationException("Pitch correction cancelled.")
                            val step = min(STREAM_BLOCK_FRAMES, remainingFlush)
                            if (useDenseContour) {
                                shifter.processBlockWithContour(
                                    inInterleaved = inBlock,
                                    outInterleaved = outBlock,
                                    frameCount = step,
                                    firstInputFrameIndex = flushInputCursor
                                )
                                emitLatencyCompensatedFrames(outBlock, step)
                            } else {
                                processStreamingLookaheadBlock(inBlock, step)
                            }
                            flushInputCursor += step.toLong()
                            remainingFlush -= step
                        }

                        bos.flush()
                    }

                    // Patch exact RIFF/WAVE header chunk sizes for 100% compliant WAV output
                    val dataSizeBytes = writtenOutputFrames * channels.toLong() * 2L
                    if (dataSizeBytes > MAX_RIFF_DATA_BYTES) {
                        tempFile.delete()
                        return Result.failure(IllegalArgumentException("Corrected WAV exceeds 4 GB standard RIFF limit."))
                    }
                    RandomAccessFile(tempFile, "rw").use { raf ->
                        raf.seek(0L)
                        val hdr = buildWavHeaderBytes(sampleRate, channels, dataSizeBytes)
                        raf.write(hdr)
                    }

                    // Atomic promotion into destination path
                    if (outputWavFile.exists()) {
                        outputWavFile.delete()
                    }
                    if (!tempFile.renameTo(outputWavFile)) {
                        tempFile.copyTo(outputWavFile, overwrite = true)
                        tempFile.delete()
                    }

                    val stats = shifter.getStats()
                    val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                    val durationMs = (writtenOutputFrames * 1000L) / sampleRate.toLong()
                    val trackerMem = trackerSession?.getLatestResult()?.engineMemoryBytes ?: 0L
                    val streamingBufBytes = info.ioBufferBytes +
                        (inBlock.size.toLong() * 4L) +
                        (outBlock.size.toLong() * 4L) +
                        pcm16Bytes.size.toLong() +
                        (lookaheadRing.size.toLong() * 4L) +
                        decoder.peakNativeHeapBytes() +
                        stats.memoryBytes +
                        trackerMem

                    onProgress(
                        CorrectionProgress(
                            progress = 1f,
                            framesProcessed = inputFramesRead,
                            totalFrames = inputFramesRead
                        )
                    )

                    Result.success(
                        AutoTuneCorrectionResult(
                            sourceUri = sourceUri,
                            sourceDisplayName = displayName,
                            sourceFormat = info.format,
                            correctedFileUri = "file://${outputWavFile.absolutePath}",
                            correctedFilePath = outputWavFile.absolutePath,
                            sampleRate = sampleRate,
                            channels = channels,
                            bitDepth = 16,
                            inputFrames = inputFramesRead,
                            outputFrames = writtenOutputFrames,
                            durationMs = durationMs,
                            elapsedMs = elapsedMs,
                            voicedFramesShifted = stats.voicedFramesShifted,
                            bypassedFrames = stats.bypassedFrames,
                            peakLinear = stats.peakAbs,
                            peakDb = AudioMixerProcessor.linearToDb(stats.peakAbs),
                            clippedSamples = stats.clippedSamples,
                            nativeMemoryBytes = stats.memoryBytes + trackerMem,
                            streamingBufferBytes = streamingBufBytes,
                            bytesWritten = dataSizeBytes + WAV_HEADER_BYTES.toLong(),
                            quantizerConfig = cleanQuant,
                            usedStreamingLookahead = !useDenseContour
                        )
                    )
                } finally {
                    trackerSession?.close()
                }
            }
        } catch (ce: CancellationException) {
            tempFile.delete()
            throw ce
        } catch (err: Exception) {
            tempFile.delete()
            Result.failure(err)
        }
    }

    /**
     * Copies a rendered corrected WAV file to a user-chosen Android SAF destination URI without
     * loading the file into RAM and strictly refusing to overwrite [originalSourceUri].
     */
    fun exportCorrectedWavToSafUri(
        context: Context,
        correctedWavFile: File,
        destinationUri: Uri,
        originalSourceUri: String?
    ): Result<Long> = runCatching {
        if (!correctedWavFile.isFile || correctedWavFile.length() < WAV_HEADER_BYTES) {
            error("Corrected audio file is unavailable. Process pitch correction first.")
        }
        val destStr = destinationUri.toString()
        if (!originalSourceUri.isNullOrBlank() && destStr == originalSourceUri) {
            error("Refusing to overwrite the original imported source file. Please choose a new export filename.")
        }
        val outStream = context.contentResolver.openOutputStream(destinationUri, "w")
            ?: error("Unable to open destination SAF document for writing.")

        var totalBytes = 0L
        FileInputStream(correctedWavFile).use { input ->
            BufferedOutputStream(outStream, SAF_COPY_BUFFER_BYTES).use { output ->
                val buf = ByteArray(SAF_COPY_BUFFER_BYTES)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                    totalBytes += read.toLong()
                }
                output.flush()
            }
        }
        totalBytes
    }

    internal fun shouldUsePrecomputedContour(
        contourPoints: List<PitchTimelinePoint>,
        sampleRate: Int,
        knownTotalFrames: Long
    ): Boolean {
        if (contourPoints.size < 2 || sampleRate <= 0) return false
        val totalFrames = if (knownTotalFrames > 0L) knownTotalFrames else contourPoints.last().frameIndex
        if (totalFrames <= 0L) return false
        val avgFramesPerPoint = totalFrames.toDouble() / contourPoints.size.toDouble()
        val avgMsPerPoint = (avgFramesPerPoint * 1000.0) / sampleRate.toDouble()
        return avgMsPerPoint <= MAX_DENSE_CONTOUR_SPACING_MS
    }

    private fun selectStreamingHopSize(sampleRate: Int): Int = when {
        sampleRate <= 12_000 -> 128
        sampleRate <= 24_000 -> 256
        sampleRate <= 48_000 -> 512
        sampleRate <= 96_000 -> 1024
        else -> 2048
    }

    private fun writeWavHeader(out: BufferedOutputStream, sampleRate: Int, channels: Int, dataSizeBytes: Long) {
        out.write(buildWavHeaderBytes(sampleRate, channels, dataSizeBytes))
    }

    internal fun buildWavHeaderBytes(sampleRate: Int, channels: Int, dataSizeBytes: Long): ByteArray {
        val blockAlign = (channels * 2).toShort()
        val byteRate = sampleRate * channels * 2
        val clampedDataBytes = dataSizeBytes.coerceIn(0L, MAX_RIFF_DATA_BYTES)
        val dataSizeU32 = (clampedDataBytes and 0xFFFF_FFFFL).toInt()
        val riffSizeU32 = ((36L + clampedDataBytes) and 0xFFFF_FFFFL).toInt()
        return ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(riffSizeU32)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)                 // PCM fmt chunk size
            putShort(1)                // AudioFormat = 1 (PCM)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign)
            putShort(16)               // 16-bit PCM
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSizeU32)
        }.array()
    }
}
