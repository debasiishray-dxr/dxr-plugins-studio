package studio.dxr.pluginstudio.autotune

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
 * Immutable pitch analysis & telemetry snapshot returned from the native C++ DSP engine.
 */
data class PitchDetectionResult(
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
    val engineMemoryBytes: Long = 0L
) {
    val noteName: String
        get() = if (isVoiced && noteClass in 0..11) NOTE_NAMES[noteClass] else "--"

    val noteWithOctave: String
        get() = if (isVoiced && noteClass in 0..11 && octave >= -1) {
            "${NOTE_NAMES[noteClass]}$octave"
        } else {
            "--"
        }

    companion object {
        val NOTE_NAMES: List<String> = listOf(
            "C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"
        )

        const val PACKED_FIELD_COUNT = 16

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
                engineMemoryBytes = packed[15].toLong().coerceAtLeast(0L)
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
    val latestResult: PitchDetectionResult = PitchDetectionResult(),
    val statusMessage: String = "Stage 1 Native YIN Pitch Detector ready. Tap Start to analyze microphone input."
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
    val isVoiced: Boolean
) {
    val noteName: String
        get() = if (isVoiced && noteClass in 0..11) PitchDetectionResult.NOTE_NAMES[noteClass] else "--"

    val noteWithOctave: String
        get() = if (isVoiced && noteClass in 0..11 && octave >= -1) {
            "${PitchDetectionResult.NOTE_NAMES[noteClass]}$octave"
        } else {
            "--"
        }
}

/**
 * Contiguous voiced musical note region detected across the audio file timeline,
 * making note transitions and per-note pitch deviations scannable and seekable.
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
    val pointCount: Int
) {
    val noteWithOctave: String
        get() = "$noteName$octave"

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
    val streamingBufferBytes: Long = 0L
) {
    val minNoteLabel: String
        get() = PitchDetectionResult.midiToNoteWithOctave(minMidiNote)

    val maxNoteLabel: String
        get() = PitchDetectionResult.midiToNoteWithOctave(maxMidiNote)
}

/**
 * Stage 1 preparation & export-pipeline readiness indicator for future Stage 2+ pitch correction.
 * Does NOT perform pitch correction or modify the source audio file.
 */
data class AutoTuneExportPreparationStatus(
    val isSourceAccessible: Boolean = false,
    val isFormatSupportedForProcessing: Boolean = false,
    val channelsPreserved: Int = 0,
    val sourceReadOnlyPreserved: Boolean = true,
    val statusLabel: String = "Not Prepared",
    val detail: String = "Import a supported WAV file to prepare pitch contour data for Stage 2 correction & export."
)

/**
 * Complete immutable analysis result for an imported or previously recorded WAV audio file,
 * associated with its source URI and active project ID.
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
    val analyzedAtMs: Long = System.currentTimeMillis()
) {
    val channelLabel: String
        get() = when (channels) {
            1 -> "Mono"
            2 -> "Stereo"
            else -> "${channels}ch"
        }

    val encodingLabel: String
        get() = when {
            audioFormat == 3 && bitDepth == 32 -> "32-bit Float"
            else -> "${bitDepth}-bit PCM"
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
 * UI state published by [DxrAutoTuneFileController] for Path 2 (Audio File Analysis & Preview).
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
    val statusMessage: String = "Select a WAV vocal or audio file via SAF or your project library to run native pitch analysis.",
    val errorMessage: String? = null
)
