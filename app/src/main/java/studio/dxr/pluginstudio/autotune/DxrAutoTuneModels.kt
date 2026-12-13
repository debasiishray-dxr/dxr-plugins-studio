package studio.dxr.pluginstudio.autotune

import studio.dxr.pluginstudio.autotune.decoder.DxrAudioFormat
import studio.dxr.pluginstudio.model.WaveformPeakData
import java.util.Locale

/**
 * Input path selected inside the DXR Custom AutoTune Stage 1 workspace.
 */
enum class AutoTuneInputMode(val label: String) {
    MICROPHONE("Microphone"),
    AUDIO_FILE("Audio File")
}

/**
 * Supported musical scales for the DXR Custom AutoTune Stage 2 Note-Quantization Engine.
 * Native IDs and 12-bit relative interval masks match `dxr_autotune_types.h` / `dxr_note_quantizer.cpp`.
 */
enum class AutoTuneScaleType(
    val nativeId: Int,
    val label: String,
    val shortLabel: String,
    val relativeMask: Int
) {
    CHROMATIC(0, "Chromatic", "Chromatic", 0x0FFF),
    MAJOR(1, "Major", "Major", 0x0AB5),
    NATURAL_MINOR(2, "Natural Minor", "Nat Minor", 0x05AD),
    HARMONIC_MINOR(3, "Harmonic Minor", "Harm Minor", 0x09AD),
    MELODIC_MINOR(4, "Melodic Minor", "Mel Minor", 0x0AAD),
    MAJOR_PENTATONIC(5, "Major Pentatonic", "Maj Pent", 0x0295),
    MINOR_PENTATONIC(6, "Minor Pentatonic", "Min Pent", 0x04A9),
    BLUES(7, "Blues", "Blues", 0x04E9),
    DORIAN(8, "Dorian", "Dorian", 0x06AD),
    MIXOLYDIAN(9, "Mixolydian", "Mixolydian", 0x06B5),
    CUSTOM(10, "Custom Scale", "Custom", 0x0FFF);

    companion object {
        fun fromNameOrDefault(name: String?): AutoTuneScaleType {
            if (name.isNullOrBlank()) return CHROMATIC
            return entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: CHROMATIC
        }

        fun fromNativeId(id: Int): AutoTuneScaleType {
            return entries.firstOrNull { it.nativeId == id } ?: CHROMATIC
        }
    }
}

/**
 * Persistent Key, Scale, Tuning, Octave Range & Stability configuration for Stage 2 Note-Target Quantization.
 */
data class AutoTuneQuantizerConfig(
    val rootNote: Int = 0,                                       // 0=C .. 11=B
    val scaleType: AutoTuneScaleType = AutoTuneScaleType.CHROMATIC,
    val customScaleMask: Int = 0x0FFF,                           // 12-bit relative interval mask (bit 0 = root)
    val a4ReferenceHz: Float = 440.0f,
    val minOctave: Int = 1,
    val maxOctave: Int = 6,
    val minConfidence: Float = 0.72f,
    val hysteresisCents: Float = 18.0f,
    val stabilityHoldHops: Int = 2
) {
    val rootNoteName: String
        get() = PitchDetectionResult.NOTE_NAMES[((rootNote % 12) + 12) % 12]

    val displayKeyScaleLabel: String
        get() = if (scaleType == AutoTuneScaleType.CHROMATIC) {
            "Chromatic (All 12 Notes)"
        } else {
            "$rootNoteName ${scaleType.label}"
        }

    val compactKeyScaleLabel: String
        get() = if (scaleType == AutoTuneScaleType.CHROMATIC) {
            "Chromatic"
        } else {
            "$rootNoteName ${scaleType.shortLabel}"
        }

    fun activeRelativeMask(): Int {
        val raw = if (scaleType == AutoTuneScaleType.CUSTOM) {
            customScaleMask and 0x0FFF
        } else {
            scaleType.relativeMask
        }
        return if (raw == 0) 0x0001 else raw
    }

    fun isRelativeIntervalEnabled(semitoneOffset: Int): Boolean {
        val idx = ((semitoneOffset % 12) + 12) % 12
        return (activeRelativeMask() and (1 shl idx)) != 0
    }

    fun isAbsoluteNoteClassInScale(noteClass: Int): Boolean {
        val normRoot = ((rootNote % 12) + 12) % 12
        val rel = ((noteClass - normRoot) % 12 + 12) % 12
        return isRelativeIntervalEnabled(rel)
    }

    fun activeNoteNamesInKey(): List<String> {
        val normRoot = ((rootNote % 12) + 12) % 12
        val mask = activeRelativeMask()
        return buildList {
            for (semi in 0..11) {
                if ((mask and (1 shl semi)) != 0) {
                    add(PitchDetectionResult.NOTE_NAMES[(normRoot + semi) % 12])
                }
            }
        }
    }

    fun sanitized(): AutoTuneQuantizerConfig {
        val cleanRoot = ((rootNote % 12) + 12) % 12
        val cleanMinOct = minOctave.coerceIn(0, 8)
        val cleanMaxOct = maxOctave.coerceIn(cleanMinOct, 8)
        val rawMask = customScaleMask and 0x0FFF
        val cleanMask = if (rawMask == 0) 0x0001 else rawMask
        val cleanA4 = if (a4ReferenceHz.isFinite()) a4ReferenceHz.coerceIn(400.0f, 480.0f) else 440.0f
        val cleanConf = if (minConfidence.isFinite()) minConfidence.coerceIn(0.20f, 0.98f) else 0.72f
        val cleanHyst = if (hysteresisCents.isFinite()) hysteresisCents.coerceIn(0.0f, 45.0f) else 18.0f
        val cleanHold = stabilityHoldHops.coerceIn(1, 8)
        return copy(
            rootNote = cleanRoot,
            customScaleMask = cleanMask,
            a4ReferenceHz = cleanA4,
            minOctave = cleanMinOct,
            maxOctave = cleanMaxOct,
            minConfidence = cleanConf,
            hysteresisCents = cleanHyst,
            stabilityHoldHops = cleanHold
        )
    }
}

/**
 * Configuration for the native DXR Custom AutoTune Stage 1 Pitch Detection Engine.
 */
data class PitchEngineConfig(
    val sampleRate: Int = 48_000,
    val analysisWindowSize: Int = 0,      // 0 = auto-sized bounded power-of-two per sampleRate
    val hopSize: Int = 0,                 // 0 = auto-sized hop per sampleRate
    val minFrequencyHz: Float = 65.0f,    // ~C2
    val maxFrequencyHz: Float = 1200.0f,  // ~D6
    val yinThreshold: Float = 0.15f,
    val silenceThresholdDb: Float = -52.0f,
    val a4ReferenceHz: Float = 440.0f
)

/**
 * Immutable pitch analysis & Stage 2 note-target quantization snapshot returned from the native C++ DSP engine.
 * Original detected pitch fields and quantized target pitch fields are strictly separated.
 */
data class PitchDetectionResult(
    // ---- Stage 1: Original Pitch Detection & Level Telemetry ----
    val frequencyHz: Float = 0f,
    val midiNote: Int = -1,
    val noteClass: Int = -1,
    val octave: Int = -1,
    val centsDeviation: Float = 0f,
    val confidence: Float = 0f,
    val rmsLevel: Float = 0f,
    val peakLevel: Float = 0f,
    val levelDb: Float = -96f,
    val isVoiced: Boolean = false,
    val algorithmicLatencySamples: Int = 2048,
    val algorithmicLatencyMs: Float = 42.67f,
    val lastAnalysisTimeUs: Double = 0.0,
    val totalFramesProcessed: Long = 0L,
    val analysisHopsCompleted: Long = 0L,
    val engineMemoryBytes: Long = 0L,
    // ---- Stage 2: Musical Key/Scale Note-Target Quantization ----
    val targetMidiNote: Int = -1,
    val targetNoteClass: Int = -1,
    val targetOctave: Int = -1,
    val targetFrequencyHz: Float = 0f,
    val correctionCents: Float = 0f,
    val isTargetValid: Boolean = false,
    val isTargetTransition: Boolean = false,
    val naturalTuneWeight: Float = 0f,
    val isHardTuneReady: Boolean = false
) {
    val noteName: String
        get() = if (isVoiced && noteClass in 0..11) NOTE_NAMES[noteClass] else "--"

    val noteWithOctave: String
        get() = if (isVoiced && noteClass in 0..11 && octave >= -1) {
            "${NOTE_NAMES[noteClass]}$octave"
        } else {
            "--"
        }

    val targetNoteName: String
        get() = if (isTargetValid && targetNoteClass in 0..11) NOTE_NAMES[targetNoteClass] else "--"

    val targetNoteWithOctave: String
        get() = if (isTargetValid && targetNoteClass in 0..11 && targetOctave >= -1) {
            "${NOTE_NAMES[targetNoteClass]}$targetOctave"
        } else {
            "--"
        }

    companion object {
        val NOTE_NAMES: List<String> = listOf(
            "C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"
        )

        const val PACKED_FIELD_COUNT = 25
        const val QUANTIZED_POINT_FIELD_COUNT = 13

        fun midiToNoteWithOctave(midiNote: Int): String {
            if (midiNote < 0 || midiNote > 127) return "--"
            val cls = ((midiNote % 12) + 12) % 12
            val oct = (midiNote / 12) - 1
            return "${NOTE_NAMES[cls]}$oct"
        }

        fun fromPackedDoubles(packed: DoubleArray): PitchDetectionResult {
            if (packed.size < PACKED_FIELD_COUNT) return PitchDetectionResult()
            return PitchDetectionResult(
                frequencyHz = packed[0].toFloat(),
                midiNote = packed[1].toInt(),
                noteClass = packed[2].toInt(),
                octave = packed[3].toInt(),
                centsDeviation = packed[4].toFloat(),
                confidence = packed[5].toFloat().coerceIn(0f, 1f),
                rmsLevel = packed[6].toFloat().coerceIn(0f, 1f),
                peakLevel = packed[7].toFloat().coerceIn(0f, 1f),
                levelDb = packed[8].toFloat().coerceIn(-96f, 0f),
                isVoiced = packed[9] >= 0.5,
                algorithmicLatencySamples = packed[10].toInt().coerceAtLeast(0),
                algorithmicLatencyMs = packed[11].toFloat().coerceAtLeast(0f),
                lastAnalysisTimeUs = packed[12].coerceAtLeast(0.0),
                totalFramesProcessed = packed[13].toLong().coerceAtLeast(0L),
                analysisHopsCompleted = packed[14].toLong().coerceAtLeast(0L),
                engineMemoryBytes = packed[15].toLong().coerceAtLeast(0L),
                targetMidiNote = packed[16].toInt(),
                targetNoteClass = packed[17].toInt(),
                targetOctave = packed[18].toInt(),
                targetFrequencyHz = packed[19].toFloat().coerceAtLeast(0f),
                correctionCents = packed[20].toFloat(),
                isTargetValid = packed[21] >= 0.5,
                isTargetTransition = packed[22] >= 0.5,
                naturalTuneWeight = packed[23].toFloat().coerceIn(0f, 1f),
                isHardTuneReady = packed[24] >= 0.5
            )
        }
    }
}

enum class AutoTuneTunerStatus(val label: String) {
    IDLE("Standby"),
    LISTENING("Listening"),
    PERMISSION_REQUIRED("Mic Permission Required"),
    NATIVE_UNAVAILABLE("Native DSP Unavailable"),
    ERROR("Input Error")
}

/**
 * UI state published by [DxrAutoTuneTunerController] for Path 1 (Live Microphone).
 */
data class AutoTuneTunerUiState(
    val status: AutoTuneTunerStatus = AutoTuneTunerStatus.IDLE,
    val isRunning: Boolean = false,
    val isNativeLoaded: Boolean = false,
    val sampleRate: Int = 48_000,
    val captureBlockFrames: Int = 512,
    val a4ReferenceHz: Float = 440.0f,
    val quantizerConfig: AutoTuneQuantizerConfig = AutoTuneQuantizerConfig(),
    val latestResult: PitchDetectionResult = PitchDetectionResult(),
    val statusMessage: String = "Native YIN Pitch Detector & Stage 2 Note Quantizer ready. Tap Start to analyze microphone input."
)

// ---- Path 2: Imported & Previously Recorded Audio File Pitch Analysis Models ----

enum class AutoTuneFileAnalysisStatus(val label: String) {
    IDLE("No File Loaded"),
    VALIDATING("Inspecting Header"),
    ANALYZING("Analyzing Pitch"),
    READY("Analysis Ready"),
    CANCELLED("Cancelled"),
    ERROR("File Error")
}

/**
 * One bounded pitch-contour sample along an audio file's timeline.
 * Original detected pitch fields and Stage 2 quantized target fields are kept strictly separate.
 */
data class PitchTimelinePoint(
    val timeMs: Long,
    val frameIndex: Long,
    val frequencyHz: Float,
    val midiNote: Int,
    val noteClass: Int,
    val octave: Int,
    val centsDeviation: Float,
    val confidence: Float,
    val levelDb: Float,
    val isVoiced: Boolean,
    // ---- Stage 2: Quantized Target Fields ----
    val targetMidiNote: Int = -1,
    val targetNoteClass: Int = -1,
    val targetOctave: Int = -1,
    val targetFrequencyHz: Float = 0f,
    val correctionCents: Float = 0f,
    val isTargetValid: Boolean = false,
    val isTargetTransition: Boolean = false,
    val naturalTuneWeight: Float = 0f,
    val isHardTuneReady: Boolean = false
) {
    val noteName: String
        get() = if (isVoiced && noteClass in 0..11) PitchDetectionResult.NOTE_NAMES[noteClass] else "--"

    val noteWithOctave: String
        get() = if (isVoiced && noteClass in 0..11 && octave >= -1) {
            "${PitchDetectionResult.NOTE_NAMES[noteClass]}$octave"
        } else {
            "--"
        }

    val targetNoteName: String
        get() = if (isTargetValid && targetNoteClass in 0..11) {
            PitchDetectionResult.NOTE_NAMES[targetNoteClass]
        } else {
            "--"
        }

    val targetNoteWithOctave: String
        get() = if (isTargetValid && targetNoteClass in 0..11 && targetOctave >= -1) {
            "${PitchDetectionResult.NOTE_NAMES[targetNoteClass]}$targetOctave"
        } else {
            "--"
        }
}

/**
 * Contiguous voiced musical note region detected across the audio file timeline,
 * preserving original detected note alongside the dominant Stage 2 quantized target.
 */
data class DetectedNoteSegment(
    val startTimeMs: Long,
    val endTimeMs: Long,
    val midiNote: Int,
    val noteName: String,
    val octave: Int,
    val averageFrequencyHz: Float,
    val averageCentsDeviation: Float,
    val averageConfidence: Float,
    val pointCount: Int,
    val dominantTargetMidiNote: Int = -1,
    val averageCorrectionCents: Float = 0f
) {
    val noteWithOctave: String
        get() = "$noteName$octave"

    val targetNoteWithOctave: String
        get() = PitchDetectionResult.midiToNoteWithOctave(dominantTargetMidiNote)

    val durationMs: Long
        get() = (endTimeMs - startTimeMs).coerceAtLeast(0L)
}

/**
 * Aggregate metrics & memory/performance measurements for a completed file analysis.
 */
data class AudioFilePitchSummary(
    val voicedPointCount: Int = 0,
    val totalPointCount: Int = 0,
    val voicedRatio: Float = 0f,
    val minMidiNote: Int = -1,
    val maxMidiNote: Int = -1,
    val averageAbsCents: Float = 0f,
    val averageConfidence: Float = 0f,
    val noteTransitionCount: Int = 0,
    val analysisElapsedMs: Long = 0L,
    val totalHopsAnalyzed: Long = 0L,
    val nativeEngineMemoryBytes: Long = 0L,
    val streamingBufferBytes: Long = 0L,
    val quantizedPointCount: Int = 0,
    val averageAbsCorrectionCents: Float = 0f,
    val targetTransitionCount: Int = 0
) {
    val minNoteLabel: String
        get() = PitchDetectionResult.midiToNoteWithOctave(minMidiNote)

    val maxNoteLabel: String
        get() = PitchDetectionResult.midiToNoteWithOctave(maxMidiNote)
}

/**
 * Stage 2 preparation & export-pipeline readiness indicator for future Stage 3+ pitch correction.
 * Does NOT perform pitch correction or modify the source audio file.
 */
data class AutoTuneExportPreparationStatus(
    val isSourceAccessible: Boolean = false,
    val isFormatSupportedForProcessing: Boolean = false,
    val channelsPreserved: Int = 0,
    val sourceReadOnlyPreserved: Boolean = true,
    val statusLabel: String = "Not Prepared",
    val detail: String = "Import a WAV, MP3, or FLAC file to compute pitch contour & Stage 2 quantized target notes."
)

/**
 * Complete immutable analysis result for an imported or previously recorded WAV, MP3, or FLAC
 * audio file, associated with its source URI, active project ID, and Stage 2 [quantizerConfig].
 */
data class AudioFilePitchAnalysis(
    val projectId: String?,
    val sourceUri: String,
    val displayName: String,
    val sampleRate: Int,
    val channels: Int,
    val bitDepth: Int,
    val audioFormat: Int,
    val durationMs: Long,
    val totalFrames: Long,
    val hasPersistablePermission: Boolean,
    val waveformPeaks: WaveformPeakData,
    val pitchPoints: List<PitchTimelinePoint>,
    val noteSegments: List<DetectedNoteSegment>,
    val summary: AudioFilePitchSummary,
    val exportPreparation: AutoTuneExportPreparationStatus,
    val quantizerConfig: AutoTuneQuantizerConfig = AutoTuneQuantizerConfig(),
    val analyzedAtMs: Long = System.currentTimeMillis(),
    val sourceFormat: DxrAudioFormat = DxrAudioFormat.WAV,
    val encodingSummary: String? = null
) {
    val channelLabel: String
        get() = when (channels) {
            1 -> "Mono"
            2 -> "Stereo"
            else -> "${channels}ch"
        }

    val encodingLabel: String
        get() = encodingSummary ?: when (sourceFormat) {
            DxrAudioFormat.MP3 -> "MP3"
            DxrAudioFormat.FLAC -> "FLAC ${bitDepth}-bit"
            DxrAudioFormat.WAV -> when {
                audioFormat == 3 && bitDepth == 32 -> "32-bit Float"
                else -> "${bitDepth}-bit PCM"
            }
            DxrAudioFormat.UNSUPPORTED -> "Unsupported"
        }

    fun formatMetadataSummary(): String {
        val srLabel = if (sampleRate % 1000 == 0) {
            "${sampleRate / 1000} kHz"
        } else {
            String.format(Locale.US, "%.1f kHz", sampleRate / 1000.0)
        }
        return "$srLabel · $channelLabel · $encodingLabel"
    }

    /**
     * Binary-searches the nearest [PitchTimelinePoint] to [timeMs] in O(log N).
     */
    fun findPitchPointAt(timeMs: Long): PitchTimelinePoint? {
        if (pitchPoints.isEmpty()) return null
        val target = timeMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
        var lo = 0
        var hi = pitchPoints.lastIndex
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (pitchPoints[mid].timeMs < target) {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        val curr = pitchPoints[lo]
        if (lo > 0) {
            val prev = pitchPoints[lo - 1]
            if (kotlin.math.abs(prev.timeMs - target) <= kotlin.math.abs(curr.timeMs - target)) {
                return prev
            }
        }
        return curr
    }

    /**
     * Finds the [DetectedNoteSegment] containing [timeMs], if any.
     */
    fun findNoteSegmentAt(timeMs: Long): DetectedNoteSegment? {
        if (noteSegments.isEmpty()) return null
        return noteSegments.firstOrNull { timeMs in it.startTimeMs..it.endTimeMs }
    }
}

/**
 * Lightweight descriptor allowing users to load an existing project arrangement clip or
 * previously imported/bundled WAV directly into AutoTune Audio File mode.
 */
data class AutoTuneQuickPickFile(
    val sourceUri: String,
    val displayName: String,
    val originLabel: String,
    val durationMs: Long? = null,
    val sampleRate: Int? = null,
    val channels: Int? = null,
    val bitDepth: Int? = null
)

/**
 * Active A-B audition source for Path 2 (Audio File Mode).
 */
enum class AutoTunePreviewSource(val label: String) {
    ORIGINAL("Original"),
    CORRECTED("Corrected")
}

/**
 * Status of Stage 3 offline native pitch correction rendering.
 */
enum class AutoTuneCorrectionStatus(val label: String) {
    IDLE("Not Processed"),
    PROCESSING("Processing"),
    READY("Corrected Ready"),
    STALE("Key Changed"),
    CANCELLED("Cancelled"),
    ERROR("Error")
}

/**
 * Status of Stage 3 SAF Corrected WAV export.
 */
enum class AutoTuneExportStatus {
    IDLE,
    EXPORTING,
    SUCCESS,
    ERROR
}

/**
 * Immutable summary of a completed Stage 3 offline native pitch-correction render.
 * Points to a non-destructive cached WAV file (never overwrites the imported source).
 */
data class AutoTuneCorrectionResult(
    val sourceUri: String,
    val sourceDisplayName: String,
    val sourceFormat: DxrAudioFormat,
    val correctedFileUri: String,
    val correctedFilePath: String,
    val sampleRate: Int,
    val channels: Int,
    val bitDepth: Int = 16,
    val inputFrames: Long,
    val outputFrames: Long,
    val durationMs: Long,
    val elapsedMs: Long,
    val voicedFramesShifted: Long,
    val bypassedFrames: Long,
    val peakLinear: Float,
    val peakDb: Float,
    val clippedSamples: Long,
    val nativeMemoryBytes: Long,
    val streamingBufferBytes: Long,
    val bytesWritten: Long,
    val quantizerConfig: AutoTuneQuantizerConfig,
    val usedStreamingLookahead: Boolean = false
) {
    val voicedShiftedPercent: Int
        get() {
            val total = voicedFramesShifted + bypassedFrames
            return if (total > 0L) ((voicedFramesShifted * 100L) / total).toInt().coerceIn(0, 100) else 0
        }

    val channelLabel: String
        get() = if (channels == 1) "Mono" else "Stereo"

    fun suggestedExportFileName(): String {
        val base = sourceDisplayName
            .substringBeforeLast('.')
            .replace(Regex("[^A-Za-z0-9_\\-]+"), "_")
            .trim('_')
            .ifBlank { "dxr_vocal" }
        val scaleTag = quantizerConfig.compactKeyScaleLabel
            .replace(Regex("[^A-Za-z0-9#]+"), "_")
            .replace("#", "sharp")
            .trim('_')
        return "${base}_autotuned_${scaleTag}.wav"
    }
}

/**
 * UI state published by [DxrAutoTuneFileController] for Path 2 (Audio File Analysis, Stage 3
 * Offline Pitch Correction, A-B Preview, and SAF Corrected WAV Export).
 */
data class AutoTuneFileUiState(
    val activeProjectId: String? = null,
    val activeProjectName: String = "",
    val status: AutoTuneFileAnalysisStatus = AutoTuneFileAnalysisStatus.IDLE,
    val selectedSourceUri: String? = null,
    val selectedFileName: String? = null,
    val progress: Float = 0f,
    val framesProcessed: Long = 0L,
    val totalFrames: Long = 0L,
    val liveDetectedPitch: PitchDetectionResult? = null,
    val analysis: AudioFilePitchAnalysis? = null,
    val previewPositionMs: Long = 0L,
    val isPreviewPlaying: Boolean = false,
    val isPreviewPaused: Boolean = false,
    val statusMessage: String = "Select a WAV, MP3, or FLAC audio file via SAF or your project library to run native pitch analysis.",
    val errorMessage: String? = null,
    // ---- Stage 3: Offline Pitch Correction, A-B Preview & SAF WAV Export ----
    val previewSource: AutoTunePreviewSource = AutoTunePreviewSource.ORIGINAL,
    val correctionStatus: AutoTuneCorrectionStatus = AutoTuneCorrectionStatus.IDLE,
    val correctionProgress: Float = 0f,
    val correctionFramesProcessed: Long = 0L,
    val correctionTotalFrames: Long = 0L,
    val correctionResult: AutoTuneCorrectionResult? = null,
    val correctionMessage: String = "Analyze an audio file, then tap Process Pitch Correction to render a corrected preview & WAV export.",
    val correctionError: String? = null,
    val exportStatus: AutoTuneExportStatus = AutoTuneExportStatus.IDLE,
    val exportMessage: String? = null
)
