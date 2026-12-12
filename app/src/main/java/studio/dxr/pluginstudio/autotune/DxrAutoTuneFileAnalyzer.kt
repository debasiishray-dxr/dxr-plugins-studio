package studio.dxr.pluginstudio.autotune

import studio.dxr.pluginstudio.arrangement.StreamingWavClipReader
import studio.dxr.pluginstudio.arrangement.WavStreamHeaderParser
import studio.dxr.pluginstudio.arrangement.WavStreamSpec
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioDecoderFactory
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioFormat
import studio.dxr.pluginstudio.autotune.decoder.DxrDecodedAudioInfo
import studio.dxr.pluginstudio.autotune.decoder.DxrPcmAudioDecoder
import studio.dxr.pluginstudio.autotune.decoder.WavPcmAudioDecoder
import studio.dxr.pluginstudio.model.WaveformChannelPeaks
import studio.dxr.pluginstudio.model.WaveformPeakData
import java.io.File
import java.io.InputStream
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Bounded LRU cache associating completed [AudioFilePitchAnalysis] records with their
 * `(projectId, sourceUri, fileSizeBytes, lastModifiedMs)` identity so switching screens
 * or projects preserves the correct analysis without unbounded memory growth.
 */
class AutoTuneFileAnalysisCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    data class CacheKey(
        val projectId: String?,
        val sourceUri: String,
        val fileSizeBytes: Long,
        val lastModifiedMs: Long
    )

    private val lock = Any()
    private val map = object : LinkedHashMap<CacheKey, AudioFilePitchAnalysis>(maxEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, AudioFilePitchAnalysis>?): Boolean {
            return size > maxEntries
        }
    }

    fun get(key: CacheKey): AudioFilePitchAnalysis? = synchronized(lock) { map[key] }

    fun put(key: CacheKey, analysis: AudioFilePitchAnalysis) = synchronized(lock) {
        // Evict stale fingerprints for the same (projectId, sourceUri)
        val stale = map.keys.filter { it.projectId == key.projectId && it.sourceUri == key.sourceUri && it != key }
        stale.forEach { map.remove(it) }
        map[key] = analysis
    }

    fun findLatestForProject(projectId: String?): AudioFilePitchAnalysis? = synchronized(lock) {
        map.entries.lastOrNull { it.key.projectId == projectId }?.value
    }

    fun invalidateUri(sourceUri: String) = synchronized(lock) {
        val keys = map.keys.filter { it.sourceUri == sourceUri }
        keys.forEach { map.remove(it) }
    }

    fun size(): Int = synchronized(lock) { map.size }

    fun clear() = synchronized(lock) { map.clear() }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 12
    }
}

/**
 * Streaming, constant-memory, read-only WAV pitch & waveform analyzer for DXR Custom AutoTune (Stage 1).
 *
 * Architectural guarantees:
 * - Uses the EXACT SAME independently authored native C++17 FFT-YIN engine (`libdxr_autotune.so`
 *   via [NativeAutoTuneSession]) as Path 1 (Live Microphone).
 * - Single-pass incremental streaming read with fixed ~4096-frame read buffer (~8-32 KB byte chunk
 *   + 16 KB mono float analysis block): NEVER loads full audio files into RAM.
 * - Preserves mono/stereo metadata and computes separate L/R normalized waveform peaks for stereo
 *   files while downmixing cleanly to mono for monophonic fundamental pitch tracking.
 * - Caps stored pitch contour density at [MAX_STORED_TIMELINE_POINTS] so multi-minute / multi-hour
 *   files remain strictly bounded in heap memory.
 * - Never writes to or modifies the original source file.
 * - Pure JVM-testable on any [InputStream] when the native host library is loaded.
 */
object DxrAutoTuneFileAnalyzer {

    const val DEFAULT_WAVEFORM_BUCKETS = 512
    const val MAX_STORED_TIMELINE_POINTS = 1536
    const val STREAM_READ_FRAMES = 4096
    const val MIN_NOTE_SEGMENT_DURATION_MS = 45L

    data class AnalysisOptions(
        val waveformBuckets: Int = DEFAULT_WAVEFORM_BUCKETS,
        val maxTimelinePoints: Int = MAX_STORED_TIMELINE_POINTS,
        val a4ReferenceHz: Float = 440.0f,
        val yinThreshold: Float = 0.15f,
        val silenceThresholdDb: Float = -52.0f,
        val quantizerConfig: AutoTuneQuantizerConfig = AutoTuneQuantizerConfig()
    ) {
        fun resolvedQuantizerConfig(): AutoTuneQuantizerConfig {
            val base = if (quantizerConfig.a4ReferenceHz == 440.0f && a4ReferenceHz != 440.0f) {
                quantizerConfig.copy(a4ReferenceHz = a4ReferenceHz)
            } else {
                quantizerConfig
            }
            return base.sanitized()
        }
    }

    data class ProgressUpdate(
        val progress: Float,
        val framesProcessed: Long,
        val totalFrames: Long,
        val latestPitch: PitchDetectionResult?
    )

    /**
     * Progressively decodes, extracts mono/stereo waveform peaks, and analyzes pitch across any
     * supported audio file (WAV, MP3, or FLAC) from a local [File] via [DxrAudioDecoderFactory].
     */
    fun analyzeAudioFile(
        file: File,
        sourceUri: String = file.toURI().toString(),
        displayName: String = file.name,
        projectId: String? = null,
        hasPersistablePermission: Boolean = true,
        options: AnalysisOptions = AnalysisOptions(),
        isCancelled: () -> Boolean = { false },
        onProgress: (ProgressUpdate) -> Unit = {}
    ): Result<AudioFilePitchAnalysis> {
        val decoder = DxrAudioDecoderFactory.openFromFile(file).getOrElse { return Result.failure(it) }
        return decoder.use { dec ->
            analyzeDecodedStream(
                decoder = dec,
                sourceUri = sourceUri,
                displayName = displayName,
                projectId = projectId,
                hasPersistablePermission = hasPersistablePermission,
                options = options,
                isCancelled = isCancelled,
                onProgress = onProgress
            )
        }
    }

    /**
     * Progressively detects format (WAV, MP3, or FLAC) and analyzes any [InputStream] through
     * the unified streaming PCM pipeline and shared native C++ [NativeAutoTuneSession].
     */
    fun analyzeAudioStream(
        inputStream: InputStream,
        sourceUri: String,
        displayName: String,
        projectId: String? = null,
        hasPersistablePermission: Boolean = false,
        options: AnalysisOptions = AnalysisOptions(),
        isCancelled: () -> Boolean = { false },
        onProgress: (ProgressUpdate) -> Unit = {}
    ): Result<AudioFilePitchAnalysis> {
        val decoder = DxrAudioDecoderFactory.openFromStream(inputStream).getOrElse { return Result.failure(it) }
        return decoder.use { dec ->
            analyzeDecodedStream(
                decoder = dec,
                sourceUri = sourceUri,
                displayName = displayName,
                projectId = projectId,
                hasPersistablePermission = hasPersistablePermission,
                options = options,
                isCancelled = isCancelled,
                onProgress = onProgress
            )
        }
    }

    /**
     * Progressively decodes, extracts mono/stereo waveform peaks, and analyzes pitch across an entire
     * RIFF/WAVE stream using the shared native C++ [NativeAutoTuneSession].
     * Preserved for Stage 1/2 API & test backward compatibility.
     */
    fun analyzeWavStream(
        inputStream: InputStream,
        sourceUri: String,
        displayName: String,
        projectId: String? = null,
        hasPersistablePermission: Boolean = false,
        options: AnalysisOptions = AnalysisOptions(),
        isCancelled: () -> Boolean = { false },
        onProgress: (ProgressUpdate) -> Unit = {}
    ): Result<AudioFilePitchAnalysis> {
        if (isCancelled()) throw CancellationException("Audio file pitch analysis cancelled")
        val decoder = WavPcmAudioDecoder.openFromStream(inputStream).getOrElse { return Result.failure(it) }
        return decoder.use { dec ->
            analyzeDecodedStream(
                decoder = dec,
                sourceUri = sourceUri,
                displayName = displayName,
                projectId = projectId,
                hasPersistablePermission = hasPersistablePermission,
                options = options,
                isCancelled = isCancelled,
                onProgress = onProgress
            )
        }
    }

    /**
     * Unified, constant-memory, streaming pitch & waveform analyzer accepting any
     * [DxrPcmAudioDecoder] (WAV, MP3, or FLAC) and feeding the exact same native C++17 FFT-YIN
     * detector and Stage 2 Note Quantizer (`libdxr_autotune.so`).
     */
    fun analyzeDecodedStream(
        decoder: DxrPcmAudioDecoder,
        sourceUri: String,
        displayName: String,
        projectId: String? = null,
        hasPersistablePermission: Boolean = false,
        options: AnalysisOptions = AnalysisOptions(),
        isCancelled: () -> Boolean = { false },
        onProgress: (ProgressUpdate) -> Unit = {}
    ): Result<AudioFilePitchAnalysis> {
        val startWallNs = System.nanoTime()
        return try {
            if (isCancelled()) throw CancellationException("Audio file pitch analysis cancelled")

            val info = decoder.info
            if (info.sampleRate !in 8_000..192_000) {
                return Result.failure(
                    IllegalArgumentException(
                        "Unsupported ${info.format.displayLabel} sample rate (${info.sampleRate} Hz). Supported range: 8 kHz – 192 kHz."
                    )
                )
            }
            if (info.channels !in 1..2) {
                return Result.failure(
                    IllegalArgumentException(
                        "Unsupported ${info.format.displayLabel} channel count (${info.channels}). Mono and stereo are supported."
                    )
                )
            }

            val knownTotalFrames = info.totalFrames.coerceAtLeast(0L)
            val analysisHopSize = selectFileAnalysisHopSize(
                info.sampleRate,
                if (knownTotalFrames > 0L) knownTotalFrames else info.sampleRate.toLong() * 30L
            )
            val effectiveQuantizerConfig = options.resolvedQuantizerConfig()
            val engineConfig = PitchEngineConfig(
                sampleRate = info.sampleRate,
                analysisWindowSize = 0, // Auto-sized power-of-two window inside C++ engine
                hopSize = analysisHopSize,
                yinThreshold = options.yinThreshold,
                silenceThresholdDb = options.silenceThresholdDb,
                a4ReferenceHz = effectiveQuantizerConfig.a4ReferenceHz
            )

            NativeAutoTuneSession(engineConfig, effectiveQuantizerConfig).use { session ->
                if (!session.isReady) {
                    return Result.failure(
                        IllegalStateException(
                            DxrAutoTuneNativeBridge.lastLoadError
                                ?: "Native DXR AutoTune DSP library (libdxr_autotune.so) is unavailable."
                        )
                    )
                }

                val desiredBuckets = options.waveformBuckets.coerceIn(32, 2048)
                val targetBuckets = if (knownTotalFrames > 0L) {
                    min(desiredBuckets.toLong(), knownTotalFrames).toInt().coerceAtLeast(1)
                } else {
                    desiredBuckets
                }

                val leftMins = FloatArray(targetBuckets) { Float.POSITIVE_INFINITY }
                val leftMaxs = FloatArray(targetBuckets) { Float.NEGATIVE_INFINITY }
                val rightMins = if (info.channels == 2) FloatArray(targetBuckets) { Float.POSITIVE_INFINITY } else null
                val rightMaxs = if (info.channels == 2) FloatArray(targetBuckets) { Float.NEGATIVE_INFINITY } else null

                // For unknown-length non-seekable streams, dynamically double frames-per-bucket on overflow
                var dynamicFramesPerBucket = max(1L, (info.sampleRate.toLong() * 10L) / targetBuckets.toLong())

                // Bounded timeline point stride so even multi-hour files stay strictly bounded in RAM
                val maxPoints = options.maxTimelinePoints.coerceIn(64, 4096)
                val estimatedTotalHops = if (knownTotalFrames > 0L) {
                    max(1L, knownTotalFrames / analysisHopSize.toLong())
                } else {
                    maxPoints.toLong()
                }
                var pointKeepStrideHops = max(1L, (estimatedTotalHops + maxPoints - 1L) / maxPoints.toLong())
                val timelinePoints = ArrayList<PitchTimelinePoint>(min(estimatedTotalHops, maxPoints.toLong()).toInt())

                // Constant-size streaming PCM decode & analysis scratch buffers (ZERO per-chunk allocations)
                val interleavedFloats = FloatArray(STREAM_READ_FRAMES * info.channels)
                val monoChunkFloats = FloatArray(STREAM_READ_FRAMES)

                var frameIndex = 0L
                var lastCapturedHopCount = 0L
                var lastProgressEmitFrames = 0L
                val progressEmitIntervalFrames = if (knownTotalFrames > 0L) {
                    max(STREAM_READ_FRAMES.toLong(), knownTotalFrames / 50L)
                } else {
                    max(STREAM_READ_FRAMES.toLong(), info.sampleRate.toLong() / 2L)
                }

                var latestResult: PitchDetectionResult? = session.getLatestResult()

                while (true) {
                    if (isCancelled()) throw CancellationException("Audio file pitch analysis cancelled")

                    val framesRead = decoder.readInterleavedFloats(interleavedFloats, STREAM_READ_FRAMES)
                    if (framesRead <= 0) break

                    if (knownTotalFrames == 0L) {
                        while ((frameIndex + framesRead.toLong()) >= dynamicFramesPerBucket * targetBuckets.toLong()) {
                            compactPeaksInHalf(leftMins, leftMaxs)
                            if (rightMins != null && rightMaxs != null) {
                                compactPeaksInHalf(rightMins, rightMaxs)
                            }
                            dynamicFramesPerBucket *= 2L
                        }
                    }

                    val ch = info.channels
                    for (f in 0 until framesRead) {
                        val absFrame = frameIndex + f.toLong()
                        val bucket = if (knownTotalFrames > 0L) {
                            ((absFrame * targetBuckets.toLong()) / knownTotalFrames)
                                .toInt()
                                .coerceIn(0, targetBuckets - 1)
                        } else {
                            (absFrame / dynamicFramesPerBucket).toInt().coerceIn(0, targetBuckets - 1)
                        }

                        val sampleL = interleavedFloats[f * ch].coerceIn(-1f, 1f)
                        if (sampleL < leftMins[bucket]) leftMins[bucket] = sampleL
                        if (sampleL > leftMaxs[bucket]) leftMaxs[bucket] = sampleL

                        val monoSample = if (ch == 2 && rightMins != null && rightMaxs != null) {
                            val sampleR = interleavedFloats[f * 2 + 1].coerceIn(-1f, 1f)
                            if (sampleR < rightMins[bucket]) rightMins[bucket] = sampleR
                            if (sampleR > rightMaxs[bucket]) rightMaxs[bucket] = sampleR
                            (sampleL + sampleR) * 0.5f
                        } else {
                            sampleL
                        }
                        monoChunkFloats[f] = monoSample
                    }

                    // Feed bounded sub-blocks aligned to analysisHopSize into the shared C++ native engine
                    var localOffset = 0
                    while (localOffset < framesRead) {
                        if (isCancelled()) throw CancellationException("Audio file pitch analysis cancelled")
                        val step = min(analysisHopSize, framesRead - localOffset)
                        val res = session.processFloatBlock(monoChunkFloats, localOffset, step)
                        if (res != null) {
                            latestResult = res
                            val completedHops = res.analysisHopsCompleted
                            if (completedHops > lastCapturedHopCount) {
                                val shouldRecord = lastCapturedHopCount == 0L ||
                                    ((completedHops - 1L) % pointKeepStrideHops == 0L)
                                if (shouldRecord) {
                                    if (timelinePoints.size >= maxPoints && knownTotalFrames == 0L) {
                                        // Thin in-place to remain strictly bounded for unknown-length streams
                                        compactTimelinePointsInHalf(timelinePoints)
                                        pointKeepStrideHops *= 2L
                                    }
                                    if (timelinePoints.size < maxPoints) {
                                        val upperBoundFrame = if (knownTotalFrames > 0L) {
                                            max(knownTotalFrames, frameIndex + localOffset + step.toLong())
                                        } else {
                                            frameIndex + localOffset + step.toLong()
                                        }
                                        val centerFrame = (frameIndex + localOffset + step.toLong() -
                                            (res.algorithmicLatencySamples / 2L)).coerceIn(0L, upperBoundFrame)
                                        val timeMs = (centerFrame * 1000L) / info.sampleRate.toLong()
                                        timelinePoints.add(
                                            PitchTimelinePoint(
                                                timeMs = timeMs,
                                                frameIndex = centerFrame,
                                                frequencyHz = res.frequencyHz,
                                                midiNote = res.midiNote,
                                                noteClass = res.noteClass,
                                                octave = res.octave,
                                                centsDeviation = res.centsDeviation,
                                                confidence = res.confidence,
                                                levelDb = res.levelDb,
                                                isVoiced = res.isVoiced,
                                                targetMidiNote = res.targetMidiNote,
                                                targetNoteClass = res.targetNoteClass,
                                                targetOctave = res.targetOctave,
                                                targetFrequencyHz = res.targetFrequencyHz,
                                                correctionCents = res.correctionCents,
                                                isTargetValid = res.isTargetValid,
                                                isTargetTransition = res.isTargetTransition,
                                                naturalTuneWeight = res.naturalTuneWeight,
                                                isHardTuneReady = res.isHardTuneReady
                                            )
                                        )
                                    }
                                }
                                lastCapturedHopCount = completedHops
                            }
                        }
                        localOffset += step
                    }

                    frameIndex += framesRead.toLong()

                    if (frameIndex - lastProgressEmitFrames >= progressEmitIntervalFrames ||
                        (knownTotalFrames > 0L && frameIndex >= knownTotalFrames)
                    ) {
                        lastProgressEmitFrames = frameIndex
                        val progress = if (knownTotalFrames > 0L) {
                            (frameIndex.toFloat() / knownTotalFrames.toFloat()).coerceIn(0f, 1f)
                        } else {
                            // Asymptotic bounded progress for unknown-length non-seekable streams
                            (1f - (1f / (1f + frameIndex.toFloat() / (info.sampleRate.toFloat() * 15f)))).coerceIn(0.05f, 0.95f)
                        }
                        onProgress(
                            ProgressUpdate(
                                progress = progress,
                                framesProcessed = frameIndex,
                                totalFrames = if (knownTotalFrames > 0L) knownTotalFrames else frameIndex,
                                latestPitch = latestResult
                            )
                        )
                    }
                }

                if (frameIndex <= 0L) {
                    return Result.failure(
                        IllegalArgumentException("${info.format.displayLabel} audio stream contains no decodable PCM frames.")
                    )
                }

                // Finalize peaks (if unknown length only filled prefix buckets, stretch cleanly to full width)
                val finalLeftMins: FloatArray
                val finalLeftMaxs: FloatArray
                val finalRightMins: FloatArray?
                val finalRightMaxs: FloatArray?
                if (knownTotalFrames == 0L) {
                    val usedBuckets = ((frameIndex - 1L) / dynamicFramesPerBucket + 1L)
                        .toInt()
                        .coerceIn(1, targetBuckets)
                    finalLeftMins = resampleFilledBuckets(leftMins, usedBuckets, targetBuckets)
                    finalLeftMaxs = resampleFilledBuckets(leftMaxs, usedBuckets, targetBuckets)
                    finalRightMins = rightMins?.let { resampleFilledBuckets(it, usedBuckets, targetBuckets) }
                    finalRightMaxs = rightMaxs?.let { resampleFilledBuckets(it, usedBuckets, targetBuckets) }
                } else {
                    finalLeftMins = leftMins
                    finalLeftMaxs = leftMaxs
                    finalRightMins = rightMins
                    finalRightMaxs = rightMaxs
                }

                sanitizePeaks(finalLeftMins, finalLeftMaxs)
                if (finalRightMins != null && finalRightMaxs != null) {
                    sanitizePeaks(finalRightMins, finalRightMaxs)
                }

                val durationMs = (frameIndex * 1000L) / info.sampleRate.toLong()
                val waveform = WaveformPeakData(
                    bucketCount = targetBuckets,
                    channelCount = info.channels,
                    sampleRate = info.sampleRate,
                    bitDepth = info.bitDepth,
                    durationMs = durationMs,
                    totalFrames = frameIndex,
                    left = WaveformChannelPeaks(finalLeftMins, finalLeftMaxs),
                    right = if (finalRightMins != null && finalRightMaxs != null) {
                        WaveformChannelPeaks(finalRightMins, finalRightMaxs)
                    } else {
                        null
                    }
                )

                val noteSegments = extractNoteSegments(timelinePoints, durationMs)
                val elapsedMs = ((System.nanoTime() - startWallNs) / 1_000_000L).coerceAtLeast(1L)
                val finalNativeResult = latestResult ?: session.getLatestResult() ?: PitchDetectionResult()
                val streamingBufferBytes = info.ioBufferBytes +
                    (interleavedFloats.size.toLong() * 4L) +
                    (monoChunkFloats.size.toLong() * 4L) +
                    decoder.peakNativeHeapBytes()

                val summary = buildSummary(
                    points = timelinePoints,
                    segments = noteSegments,
                    elapsedMs = elapsedMs,
                    totalHops = finalNativeResult.analysisHopsCompleted,
                    nativeMemoryBytes = finalNativeResult.engineMemoryBytes,
                    streamingBufferBytes = streamingBufferBytes
                )
                val preparation = buildStage3PreparationStatus(info, effectiveQuantizerConfig)

                Result.success(
                    AudioFilePitchAnalysis(
                        projectId = projectId,
                        sourceUri = sourceUri,
                        displayName = displayName.trim().ifEmpty { "Imported.${info.format.extension.ifEmpty { "wav" }}" },
                        sampleRate = info.sampleRate,
                        channels = info.channels,
                        bitDepth = info.bitDepth,
                        audioFormat = info.audioFormatTag,
                        durationMs = durationMs,
                        totalFrames = frameIndex,
                        hasPersistablePermission = hasPersistablePermission,
                        waveformPeaks = waveform,
                        pitchPoints = timelinePoints,
                        noteSegments = noteSegments,
                        summary = summary,
                        exportPreparation = preparation,
                        quantizerConfig = effectiveQuantizerConfig,
                        sourceFormat = info.format,
                        encodingSummary = info.encodingLabel
                    )
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            Result.failure(err)
        }
    }

    /**
     * Re-quantizes an existing [AudioFilePitchAnalysis] through the native C++17 `DxrNoteQuantizer`
     * whenever the user changes Key, Scale, Custom Scale, Octave Range, or Tuning Reference —
     * preserving the original detected pitch frequencies and never re-decoding or touching the WAV file.
     */
    fun requantizeAnalysis(
        analysis: AudioFilePitchAnalysis,
        newConfig: AutoTuneQuantizerConfig
    ): Result<AudioFilePitchAnalysis> {
        val clean = newConfig.sanitized()
        if (analysis.pitchPoints.isEmpty()) {
            return Result.success(analysis.copy(quantizerConfig = clean))
        }
        return try {
            val count = analysis.pitchPoints.size
            val freqs = FloatArray(count)
            val confs = FloatArray(count)
            val voiced = BooleanArray(count)
            for (i in 0 until count) {
                val pt = analysis.pitchPoints[i]
                freqs[i] = pt.frequencyHz
                confs[i] = pt.confidence
                voiced[i] = pt.isVoiced
            }

            val packed = DxrAutoTuneNativeBridge.quantizePitchSequence(
                config = clean,
                freqsHz = freqs,
                confidences = confs,
                voicedFlags = voiced
            ) ?: return Result.failure(
                IllegalStateException(
                    DxrAutoTuneNativeBridge.lastLoadError
                        ?: "Native DXR AutoTune DSP library unavailable for requantization."
                )
            )

            val stride = PitchDetectionResult.QUANTIZED_POINT_FIELD_COUNT
            val updatedPoints = ArrayList<PitchTimelinePoint>(count)
            for (i in 0 until count) {
                val pt = analysis.pitchPoints[i]
                val base = i * stride
                updatedPoints.add(
                    pt.copy(
                        midiNote = packed[base + 0].toInt(),
                        noteClass = packed[base + 1].toInt(),
                        octave = packed[base + 2].toInt(),
                        centsDeviation = packed[base + 3].toFloat(),
                        targetMidiNote = packed[base + 4].toInt(),
                        targetNoteClass = packed[base + 5].toInt(),
                        targetOctave = packed[base + 6].toInt(),
                        targetFrequencyHz = packed[base + 7].toFloat().coerceAtLeast(0f),
                        correctionCents = packed[base + 8].toFloat(),
                        isTargetValid = packed[base + 9] >= 0.5,
                        isTargetTransition = packed[base + 10] >= 0.5,
                        naturalTuneWeight = packed[base + 11].toFloat().coerceIn(0f, 1f),
                        isHardTuneReady = packed[base + 12] >= 0.5
                    )
                )
            }

            val updatedSegments = extractNoteSegments(updatedPoints, analysis.durationMs)
            val updatedSummary = buildSummary(
                points = updatedPoints,
                segments = updatedSegments,
                elapsedMs = analysis.summary.analysisElapsedMs,
                totalHops = analysis.summary.totalHopsAnalyzed,
                nativeMemoryBytes = analysis.summary.nativeEngineMemoryBytes,
                streamingBufferBytes = analysis.summary.streamingBufferBytes
            )
            val updatedPrep = analysis.exportPreparation.copy(
                statusLabel = "Ready for Stage 3 Correction (${clean.compactKeyScaleLabel})",
                detail = "Original ${analysis.sourceFormat.displayLabel} file untouched (read-only). ${analysis.channelLabel} ${analysis.sampleRate} Hz ${analysis.encodingLabel} contour mapped to ${clean.displayKeyScaleLabel} (A4=${clean.a4ReferenceHz.toInt()} Hz). Future Stage 3 export targets WAV."
            )

            Result.success(
                analysis.copy(
                    pitchPoints = updatedPoints,
                    noteSegments = updatedSegments,
                    summary = updatedSummary,
                    exportPreparation = updatedPrep,
                    quantizerConfig = clean
                )
            )
        } catch (err: Exception) {
            Result.failure(err)
        }
    }

    /**
     * Selects an analysis hop size balanced for both short vocal phrases (high temporal detail)
     * and long recordings (fast streaming completion).
     */
    internal fun selectFileAnalysisHopSize(sampleRate: Int, totalFrames: Long): Int {
        val baseHop = when {
            sampleRate <= 12_000 -> 128
            sampleRate <= 24_000 -> 256
            sampleRate <= 48_000 -> 512
            sampleRate <= 96_000 -> 1024
            else -> 2048
        }
        val durationSeconds = totalFrames.toDouble() / sampleRate.coerceAtLeast(8_000).toDouble()
        return if (durationSeconds > 120.0) {
            baseHop * 2
        } else {
            baseHop
        }
    }

    /**
     * Groups contiguous voiced [PitchTimelinePoint]s sharing the same musical MIDI note into
     * clean [DetectedNoteSegment] transitions, filtering single-frame transient blips.
     */
    internal fun extractNoteSegments(
        points: List<PitchTimelinePoint>,
        durationMs: Long
    ): List<DetectedNoteSegment> {
        if (points.isEmpty()) return emptyList()

        val rawSegments = mutableListOf<DetectedNoteSegment>()
        val avgStepMs = if (points.size >= 2) {
            ((points.last().timeMs - points.first().timeMs) / (points.size - 1)).coerceAtLeast(10L)
        } else {
            20L
        }

        var segStartMs = 0L
        var segEndMs = 0L
        var segMidi = -1
        var segNoteName = ""
        var segOctave = -1
        var freqSum = 0.0
        var centsSum = 0.0
        var confSum = 0.0
        var corrSum = 0.0
        var validTargetCount = 0
        val targetHistogram = HashMap<Int, Int>()
        var count = 0

        fun flushSegment() {
            if (count <= 0 || segMidi < 0) return
            val finalEnd = min(durationMs.coerceAtLeast(segEndMs), segEndMs + avgStepMs)
            val segDuration = (finalEnd - segStartMs).coerceAtLeast(0L)
            if (segDuration >= MIN_NOTE_SEGMENT_DURATION_MS || count >= 3) {
                val dominantTarget = targetHistogram.maxByOrNull { it.value }?.key ?: -1
                val avgCorr = if (validTargetCount > 0) (corrSum / validTargetCount).toFloat() else 0f
                rawSegments.add(
                    DetectedNoteSegment(
                        startTimeMs = segStartMs,
                        endTimeMs = finalEnd,
                        midiNote = segMidi,
                        noteName = segNoteName,
                        octave = segOctave,
                        averageFrequencyHz = (freqSum / count).toFloat(),
                        averageCentsDeviation = (centsSum / count).toFloat(),
                        averageConfidence = (confSum / count).toFloat(),
                        pointCount = count,
                        dominantTargetMidiNote = dominantTarget,
                        averageCorrectionCents = avgCorr
                    )
                )
            }
            count = 0
            segMidi = -1
            corrSum = 0.0
            validTargetCount = 0
            targetHistogram.clear()
        }

        for (pt in points) {
            if (!pt.isVoiced || pt.midiNote < 0 || pt.noteClass !in 0..11) {
                flushSegment()
                continue
            }
            if (count == 0) {
                segStartMs = pt.timeMs
                segEndMs = pt.timeMs
                segMidi = pt.midiNote
                segNoteName = pt.noteName
                segOctave = pt.octave
                freqSum = pt.frequencyHz.toDouble()
                centsSum = pt.centsDeviation.toDouble()
                confSum = pt.confidence.toDouble()
                corrSum = 0.0
                validTargetCount = 0
                targetHistogram.clear()
                if (pt.isTargetValid && pt.targetMidiNote >= 0) {
                    corrSum += pt.correctionCents.toDouble()
                    validTargetCount++
                    targetHistogram[pt.targetMidiNote] = (targetHistogram[pt.targetMidiNote] ?: 0) + 1
                }
                count = 1
            } else if (pt.midiNote == segMidi && (pt.timeMs - segEndMs) <= max(120L, avgStepMs * 4L)) {
                segEndMs = pt.timeMs
                freqSum += pt.frequencyHz.toDouble()
                centsSum += pt.centsDeviation.toDouble()
                confSum += pt.confidence.toDouble()
                if (pt.isTargetValid && pt.targetMidiNote >= 0) {
                    corrSum += pt.correctionCents.toDouble()
                    validTargetCount++
                    targetHistogram[pt.targetMidiNote] = (targetHistogram[pt.targetMidiNote] ?: 0) + 1
                }
                count++
            } else {
                flushSegment()
                segStartMs = pt.timeMs
                segEndMs = pt.timeMs
                segMidi = pt.midiNote
                segNoteName = pt.noteName
                segOctave = pt.octave
                freqSum = pt.frequencyHz.toDouble()
                centsSum = pt.centsDeviation.toDouble()
                confSum = pt.confidence.toDouble()
                corrSum = 0.0
                validTargetCount = 0
                targetHistogram.clear()
                if (pt.isTargetValid && pt.targetMidiNote >= 0) {
                    corrSum += pt.correctionCents.toDouble()
                    validTargetCount++
                    targetHistogram[pt.targetMidiNote] = (targetHistogram[pt.targetMidiNote] ?: 0) + 1
                }
                count = 1
            }
        }
        flushSegment()
        return rawSegments
    }

    private fun buildSummary(
        points: List<PitchTimelinePoint>,
        segments: List<DetectedNoteSegment>,
        elapsedMs: Long,
        totalHops: Long,
        nativeMemoryBytes: Long,
        streamingBufferBytes: Long
    ): AudioFilePitchSummary {
        var voicedCount = 0
        var quantizedCount = 0
        var targetTransitions = 0
        var minMidi = Int.MAX_VALUE
        var maxMidi = Int.MIN_VALUE
        var absCentsSum = 0.0
        var absCorrectionSum = 0.0
        var confSum = 0.0

        for (pt in points) {
            if (pt.isVoiced && pt.midiNote >= 0) {
                voicedCount++
                if (pt.midiNote < minMidi) minMidi = pt.midiNote
                if (pt.midiNote > maxMidi) maxMidi = pt.midiNote
                absCentsSum += abs(pt.centsDeviation.toDouble())
                confSum += pt.confidence.toDouble()
            }
            if (pt.isTargetValid && pt.targetMidiNote >= 0) {
                quantizedCount++
                absCorrectionSum += abs(pt.correctionCents.toDouble())
                if (pt.isTargetTransition) {
                    targetTransitions++
                }
            }
        }

        val total = points.size
        return AudioFilePitchSummary(
            voicedPointCount = voicedCount,
            totalPointCount = total,
            voicedRatio = if (total > 0) voicedCount.toFloat() / total.toFloat() else 0f,
            minMidiNote = if (voicedCount > 0) minMidi else -1,
            maxMidiNote = if (voicedCount > 0) maxMidi else -1,
            averageAbsCents = if (voicedCount > 0) (absCentsSum / voicedCount).toFloat() else 0f,
            averageConfidence = if (voicedCount > 0) (confSum / voicedCount).toFloat() else 0f,
            noteTransitionCount = segments.size,
            analysisElapsedMs = elapsedMs,
            totalHopsAnalyzed = totalHops,
            nativeEngineMemoryBytes = nativeMemoryBytes,
            streamingBufferBytes = streamingBufferBytes,
            quantizedPointCount = quantizedCount,
            averageAbsCorrectionCents = if (quantizedCount > 0) {
                (absCorrectionSum / quantizedCount).toFloat()
            } else {
                0f
            },
            targetTransitionCount = targetTransitions
        )
    }

    private fun buildStage3PreparationStatus(
        info: DxrDecodedAudioInfo,
        quantizerConfig: AutoTuneQuantizerConfig
    ): AutoTuneExportPreparationStatus {
        val chLabel = if (info.channels == 1) "Mono" else "Stereo"
        return AutoTuneExportPreparationStatus(
            isSourceAccessible = true,
            isFormatSupportedForProcessing = true,
            channelsPreserved = info.channels,
            sourceReadOnlyPreserved = true,
            statusLabel = "Ready for Stage 3 Correction (${quantizerConfig.compactKeyScaleLabel})",
            detail = "Original ${info.format.displayLabel} file untouched (read-only). $chLabel ${info.sampleRate} Hz ${info.encodingLabel} contour mapped to ${quantizerConfig.displayKeyScaleLabel} (A4=${quantizerConfig.a4ReferenceHz.toInt()} Hz). Future Stage 3 export targets WAV."
        )
    }

    private fun compactPeaksInHalf(mins: FloatArray, maxs: FloatArray) {
        val half = mins.size / 2
        for (i in 0 until half) {
            mins[i] = min(mins[i * 2], mins[i * 2 + 1])
            maxs[i] = max(maxs[i * 2], maxs[i * 2 + 1])
        }
        for (i in half until mins.size) {
            mins[i] = Float.POSITIVE_INFINITY
            maxs[i] = Float.NEGATIVE_INFINITY
        }
    }

    private fun compactTimelinePointsInHalf(points: ArrayList<PitchTimelinePoint>) {
        var writeIdx = 0
        var readIdx = 0
        while (readIdx < points.size) {
            points[writeIdx++] = points[readIdx]
            readIdx += 2
        }
        while (points.size > writeIdx) {
            points.removeAt(points.lastIndex)
        }
    }

    private fun resampleFilledBuckets(src: FloatArray, usedCount: Int, targetCount: Int): FloatArray {
        if (usedCount >= targetCount) return src
        val out = FloatArray(targetCount)
        for (i in 0 until targetCount) {
            val srcIdx = ((i.toLong() * usedCount.toLong()) / targetCount.toLong()).toInt().coerceIn(0, usedCount - 1)
            out[i] = src[srcIdx]
        }
        return out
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
