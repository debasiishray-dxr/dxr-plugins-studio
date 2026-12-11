package studio.dxr.pluginstudio.autotune

import studio.dxr.pluginstudio.arrangement.StreamingWavClipReader
import studio.dxr.pluginstudio.arrangement.WavStreamHeaderParser
import studio.dxr.pluginstudio.arrangement.WavStreamSpec
import studio.dxr.pluginstudio.model.WaveformChannelPeaks
import studio.dxr.pluginstudio.model.WaveformPeakData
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
        val silenceThresholdDb: Float = -52.0f
    )

    data class ProgressUpdate(
        val progress: Float,
        val framesProcessed: Long,
        val totalFrames: Long,
        val latestPitch: PitchDetectionResult?
    )

    /**
     * Progressively decodes, extracts mono/stereo waveform peaks, and analyzes pitch across an entire
     * RIFF/WAVE stream using the shared native C++ [NativeAutoTuneSession].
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
        val startWallNs = System.nanoTime()
        return try {
            if (isCancelled()) throw CancellationException("Audio file pitch analysis cancelled")

            val spec = WavStreamHeaderParser.parse(inputStream).getOrElse { err ->
                return Result.failure(err)
            }
            if (spec.sampleRate !in 8_000..192_000) {
                return Result.failure(
                    IllegalArgumentException(
                        "Unsupported WAV sample rate (${spec.sampleRate} Hz). Supported range: 8 kHz – 192 kHz."
                    )
                )
            }

            // Pick a hop size that gives crisp time resolution (~10-12 ms) while remaining fast on long files
            val analysisHopSize = selectFileAnalysisHopSize(spec.sampleRate, spec.totalSourceFrames)
            val engineConfig = PitchEngineConfig(
                sampleRate = spec.sampleRate,
                analysisWindowSize = 0, // Auto-sized power-of-two window inside C++ engine
                hopSize = analysisHopSize,
                yinThreshold = options.yinThreshold,
                silenceThresholdDb = options.silenceThresholdDb,
                a4ReferenceHz = options.a4ReferenceHz
            )

            NativeAutoTuneSession(engineConfig).use { session ->
                if (!session.isReady) {
                    return Result.failure(
                        IllegalStateException(
                            DxrAutoTuneNativeBridge.lastLoadError
                                ?: "Native DXR AutoTune DSP library (libdxr_autotune.so) is unavailable."
                        )
                    )
                }

                val durationMs = (spec.totalSourceFrames * 1000L) / spec.sampleRate.toLong()
                val targetBuckets = min(
                    options.waveformBuckets.coerceIn(32, 2048).toLong(),
                    spec.totalSourceFrames
                ).toInt().coerceAtLeast(1)

                val leftMins = FloatArray(targetBuckets) { Float.POSITIVE_INFINITY }
                val leftMaxs = FloatArray(targetBuckets) { Float.NEGATIVE_INFINITY }
                val rightMins = if (spec.channels == 2) FloatArray(targetBuckets) { Float.POSITIVE_INFINITY } else null
                val rightMaxs = if (spec.channels == 2) FloatArray(targetBuckets) { Float.NEGATIVE_INFINITY } else null

                // Bounded timeline point stride so even a 60-minute WAV stays strictly bounded in RAM
                val maxPoints = options.maxTimelinePoints.coerceIn(64, 4096)
                val estimatedTotalHops = max(1L, spec.totalSourceFrames / analysisHopSize.toLong())
                val pointKeepStrideHops = max(1L, (estimatedTotalHops + maxPoints - 1L) / maxPoints.toLong())
                val timelinePoints = ArrayList<PitchTimelinePoint>(min(estimatedTotalHops, maxPoints.toLong()).toInt())

                // Constant-size streaming I/O & analysis scratch buffers (ZERO per-chunk allocations)
                val rawChunkBytes = ByteArray(STREAM_READ_FRAMES * spec.bytesPerFrame)
                val monoChunkFloats = FloatArray(STREAM_READ_FRAMES)
                val streamingBufferBytes = rawChunkBytes.size.toLong() + (monoChunkFloats.size.toLong() * 4L)

                var remainingDataBytes = spec.dataSizeBytes
                var frameIndex = 0L
                var leftoverBytes = 0
                var lastCapturedHopCount = 0L
                var lastProgressEmitFrames = 0L
                val progressEmitIntervalFrames = max(STREAM_READ_FRAMES.toLong(), spec.totalSourceFrames / 50L)

                var latestResult: PitchDetectionResult? = session.getLatestResult()

                while (remainingDataBytes > 0L && frameIndex < spec.totalSourceFrames) {
                    if (isCancelled()) throw CancellationException("Audio file pitch analysis cancelled")

                    val spaceAvailable = rawChunkBytes.size - leftoverBytes
                    val maxToRead = min(spaceAvailable.toLong(), remainingDataBytes).toInt()
                    if (maxToRead <= 0) break

                    val bytesRead = inputStream.read(rawChunkBytes, leftoverBytes, maxToRead)
                    if (bytesRead <= 0) break

                    remainingDataBytes -= bytesRead.toLong()
                    val totalBuffered = leftoverBytes + bytesRead
                    val completeFrames = min(
                        (totalBuffered / spec.bytesPerFrame).toLong(),
                        spec.totalSourceFrames - frameIndex
                    ).toInt()
                    val bytesConsumed = completeFrames * spec.bytesPerFrame

                    if (completeFrames > 0) {
                        var byteOffset = 0
                        for (f in 0 until completeFrames) {
                            val absFrame = frameIndex + f.toLong()
                            val bucket = ((absFrame * targetBuckets.toLong()) / spec.totalSourceFrames)
                                .toInt()
                                .coerceIn(0, targetBuckets - 1)

                            val sampleL = StreamingWavClipReader.decodeSample(
                                rawChunkBytes,
                                byteOffset,
                                spec.audioFormat,
                                spec.bitDepth
                            )
                            byteOffset += spec.bytesPerSample
                            if (sampleL < leftMins[bucket]) leftMins[bucket] = sampleL
                            if (sampleL > leftMaxs[bucket]) leftMaxs[bucket] = sampleL

                            val monoSample = if (spec.channels == 2 && rightMins != null && rightMaxs != null) {
                                val sampleR = StreamingWavClipReader.decodeSample(
                                    rawChunkBytes,
                                    byteOffset,
                                    spec.audioFormat,
                                    spec.bitDepth
                                )
                                byteOffset += spec.bytesPerSample
                                if (sampleR < rightMins[bucket]) rightMins[bucket] = sampleR
                                if (sampleR > rightMaxs[bucket]) rightMaxs[bucket] = sampleR
                                // Equal-power-safe mono sum preserving stereo balance for pitch estimation
                                (sampleL + sampleR) * 0.5f
                            } else {
                                sampleL
                            }
                            monoChunkFloats[f] = monoSample
                        }

                        // Feed bounded sub-blocks aligned to analysisHopSize into the shared C++ native engine
                        var localOffset = 0
                        while (localOffset < completeFrames) {
                            if (isCancelled()) throw CancellationException("Audio file pitch analysis cancelled")
                            val step = min(analysisHopSize, completeFrames - localOffset)
                            val res = session.processFloatBlock(monoChunkFloats, localOffset, step)
                            if (res != null) {
                                latestResult = res
                                val completedHops = res.analysisHopsCompleted
                                if (completedHops > lastCapturedHopCount) {
                                    // Record timeline point on stride (always record the very first hop)
                                    val shouldRecord = lastCapturedHopCount == 0L ||
                                        ((completedHops - 1L) % pointKeepStrideHops == 0L)
                                    if (shouldRecord && timelinePoints.size < maxPoints) {
                                        val centerFrame = (frameIndex + localOffset + step.toLong() -
                                            (res.algorithmicLatencySamples / 2L)).coerceIn(0L, spec.totalSourceFrames)
                                        val timeMs = (centerFrame * 1000L) / spec.sampleRate.toLong()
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
                                                isVoiced = res.isVoiced
                                            )
                                        )
                                    }
                                    lastCapturedHopCount = completedHops
                                }
                            }
                            localOffset += step
                        }

                        frameIndex += completeFrames.toLong()
                    }

                    leftoverBytes = totalBuffered - bytesConsumed
                    if (leftoverBytes > 0) {
                        System.arraycopy(rawChunkBytes, bytesConsumed, rawChunkBytes, 0, leftoverBytes)
                    }

                    if (frameIndex - lastProgressEmitFrames >= progressEmitIntervalFrames ||
                        frameIndex >= spec.totalSourceFrames
                    ) {
                        lastProgressEmitFrames = frameIndex
                        val progress = (frameIndex.toFloat() / spec.totalSourceFrames.toFloat()).coerceIn(0f, 1f)
                        onProgress(
                            ProgressUpdate(
                                progress = progress,
                                framesProcessed = frameIndex,
                                totalFrames = spec.totalSourceFrames,
                                latestPitch = latestResult
                            )
                        )
                    }
                }

                if (frameIndex <= 0L) {
                    return Result.failure(IllegalArgumentException("WAV data chunk is empty or unreadable."))
                }

                sanitizePeaks(leftMins, leftMaxs)
                if (rightMins != null && rightMaxs != null) {
                    sanitizePeaks(rightMins, rightMaxs)
                }

                val waveform = WaveformPeakData(
                    bucketCount = targetBuckets,
                    channelCount = spec.channels,
                    sampleRate = spec.sampleRate,
                    bitDepth = spec.bitDepth,
                    durationMs = durationMs,
                    totalFrames = frameIndex,
                    left = WaveformChannelPeaks(leftMins, leftMaxs),
                    right = if (rightMins != null && rightMaxs != null) {
                        WaveformChannelPeaks(rightMins, rightMaxs)
                    } else {
                        null
                    }
                )

                val noteSegments = extractNoteSegments(timelinePoints, durationMs)
                val elapsedMs = ((System.nanoTime() - startWallNs) / 1_000_000L).coerceAtLeast(1L)
                val finalNativeResult = latestResult ?: session.getLatestResult() ?: PitchDetectionResult()
                val summary = buildSummary(
                    points = timelinePoints,
                    segments = noteSegments,
                    elapsedMs = elapsedMs,
                    totalHops = finalNativeResult.analysisHopsCompleted,
                    nativeMemoryBytes = finalNativeResult.engineMemoryBytes,
                    streamingBufferBytes = streamingBufferBytes
                )
                val preparation = buildStage2PreparationStatus(spec)

                Result.success(
                    AudioFilePitchAnalysis(
                        projectId = projectId,
                        sourceUri = sourceUri,
                        displayName = displayName.trim().ifEmpty { "Imported.wav" },
                        sampleRate = spec.sampleRate,
                        channels = spec.channels,
                        bitDepth = spec.bitDepth,
                        audioFormat = spec.audioFormat,
                        durationMs = durationMs,
                        totalFrames = frameIndex,
                        hasPersistablePermission = hasPersistablePermission,
                        waveformPeaks = waveform,
                        pitchPoints = timelinePoints,
                        noteSegments = noteSegments,
                        summary = summary,
                        exportPreparation = preparation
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
        var count = 0

        fun flushSegment() {
            if (count <= 0 || segMidi < 0) return
            val finalEnd = min(durationMs.coerceAtLeast(segEndMs), segEndMs + avgStepMs)
            val segDuration = (finalEnd - segStartMs).coerceAtLeast(0L)
            if (segDuration >= MIN_NOTE_SEGMENT_DURATION_MS || count >= 3) {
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
                        pointCount = count
                    )
                )
            }
            count = 0
            segMidi = -1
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
                count = 1
            } else if (pt.midiNote == segMidi && (pt.timeMs - segEndMs) <= max(120L, avgStepMs * 4L)) {
                segEndMs = pt.timeMs
                freqSum += pt.frequencyHz.toDouble()
                centsSum += pt.centsDeviation.toDouble()
                confSum += pt.confidence.toDouble()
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
        var minMidi = Int.MAX_VALUE
        var maxMidi = Int.MIN_VALUE
        var absCentsSum = 0.0
        var confSum = 0.0

        for (pt in points) {
            if (pt.isVoiced && pt.midiNote >= 0) {
                voicedCount++
                if (pt.midiNote < minMidi) minMidi = pt.midiNote
                if (pt.midiNote > maxMidi) maxMidi = pt.midiNote
                absCentsSum += abs(pt.centsDeviation.toDouble())
                confSum += pt.confidence.toDouble()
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
            streamingBufferBytes = streamingBufferBytes
        )
    }

    private fun buildStage2PreparationStatus(spec: WavStreamSpec): AutoTuneExportPreparationStatus {
        val chLabel = if (spec.channels == 1) "Mono" else "Stereo"
        return AutoTuneExportPreparationStatus(
            isSourceAccessible = true,
            isFormatSupportedForProcessing = true,
            channelsPreserved = spec.channels,
            sourceReadOnlyPreserved = true,
            statusLabel = "Ready for Stage 2 Processing",
            detail = "Original file untouched (read-only). $chLabel ${spec.sampleRate} Hz ${spec.bitDepth}-bit contour indexed for future pitch correction & WAV export."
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
