package studio.dxr.pluginstudio.arrangement

import studio.dxr.pluginstudio.model.ArrangementState
import studio.dxr.pluginstudio.model.ArrangementTimelineMath
import kotlin.math.max
import kotlin.math.roundToLong

enum class ArrangementPlaybackStatus {
    IDLE,
    PLAYING,
    PAUSED,
    STOPPED,
    COMPLETED,
    ERROR
}

/**
 * Observable transport and health snapshot published by [ArrangementPlaybackEngine].
 */
data class ArrangementPlaybackState(
    val status: ArrangementPlaybackStatus = ArrangementPlaybackStatus.IDLE,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val positionBeat: Double = 0.0,
    val activeClipCount: Int = 0,
    val totalScheduledClips: Int = 0,
    val outputSampleRate: Int = ArrangementTimelineScheduler.DEFAULT_OUTPUT_SAMPLE_RATE,
    val isDucked: Boolean = false,
    val underrunCount: Long = 0L,
    val peakLevel: Float = 0f,
    val statusNote: String? = null,
    val errorMessage: String? = null
) {
    val isPlaying: Boolean get() = status == ArrangementPlaybackStatus.PLAYING
    val isPaused: Boolean get() = status == ArrangementPlaybackStatus.PAUSED
    val isActiveOrPaused: Boolean
        get() = status == ArrangementPlaybackStatus.PLAYING || status == ArrangementPlaybackStatus.PAUSED
}

/**
 * Immutable, frame-accurate description of a single WAV clip scheduled onto the shared timeline.
 */
data class ScheduledClipSnapshot(
    val clipId: String,
    val trackId: String,
    val sourceUri: String,
    val name: String,
    val startOutputFrame: Long,
    val durationOutputFrames: Long,
    val isAudible: Boolean
) {
    val endOutputFrame: Long
        get() = startOutputFrame + durationOutputFrames
}

/**
 * Immutable atomic snapshot consumed lock-free by both the async WAV I/O feeder and the real-time
 * stereo float mix kernel. Swapping this reference via `AtomicReference` makes live mute/solo
 * toggles, clip moves, duplicates, and deletions completely thread-safe with zero audio-thread locks.
 */
data class ArrangementPlaybackSnapshot(
    val version: Long = 0L,
    val bpm: Int = 120,
    val outputSampleRate: Int = ArrangementTimelineScheduler.DEFAULT_OUTPUT_SAMPLE_RATE,
    val totalDurationFrames: Long = 0L,
    val totalDurationMs: Long = 0L,
    val clips: List<ScheduledClipSnapshot> = emptyList(),
    val trackIds: List<String> = emptyList()
)

/**
 * Pure, JVM-testable timeline scheduling math bridging Arrangement beats/milliseconds and the
 * shared output PCM clock.
 */
object ArrangementTimelineScheduler {
    const val DEFAULT_OUTPUT_SAMPLE_RATE = 44_100

    fun beatsToOutputFrames(beats: Double, bpm: Int, outputSampleRate: Int): Long {
        val safeBeats = beats.coerceAtLeast(0.0)
        val safeBpm = bpm.coerceIn(40, 240)
        val safeRate = outputSampleRate.coerceIn(8_000, 192_000)
        val seconds = (safeBeats * 60.0) / safeBpm.toDouble()
        return (seconds * safeRate.toDouble()).roundToLong().coerceAtLeast(0L)
    }

    fun outputFramesToBeats(frames: Long, bpm: Int, outputSampleRate: Int): Double {
        val safeFrames = frames.coerceAtLeast(0L)
        val safeBpm = bpm.coerceIn(40, 240)
        val safeRate = outputSampleRate.coerceIn(8_000, 192_000)
        val seconds = safeFrames.toDouble() / safeRate.toDouble()
        return (seconds * safeBpm.toDouble()) / 60.0
    }

    fun outputFramesToMs(frames: Long, outputSampleRate: Int): Long {
        val safeFrames = frames.coerceAtLeast(0L)
        val safeRate = outputSampleRate.coerceIn(8_000, 192_000)
        return ((safeFrames * 1000.0) / safeRate.toDouble()).roundToLong()
    }

    fun msToOutputFrames(ms: Long, outputSampleRate: Int): Long {
        val safeMs = ms.coerceAtLeast(0L)
        val safeRate = outputSampleRate.coerceIn(8_000, 192_000)
        return ((safeMs.toDouble() * safeRate.toDouble()) / 1000.0).roundToLong().coerceAtLeast(0L)
    }

    /**
     * Converts the current [ArrangementState] into an immutable, frame-accurate scheduling snapshot.
     *
     * Track Mute/Solo priority:
     * - Muted tracks are NEVER audible, even if soloed.
     * - If one or more tracks are soloed, only non-muted soloed tracks are audible.
     * - Otherwise all non-muted tracks are audible.
     */
    fun buildSnapshot(
        state: ArrangementState,
        outputSampleRate: Int = DEFAULT_OUTPUT_SAMPLE_RATE,
        version: Long = 0L
    ): ArrangementPlaybackSnapshot {
        val safeRate = outputSampleRate.coerceIn(8_000, 192_000)
        val tracksById = state.tracks.associateBy { it.id }

        val scheduledClips = state.clips.mapNotNull { clip ->
            val uri = clip.sourceUri?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (!clip.isSourceAccessible) return@mapNotNull null
            val track = tracksById[clip.trackId] ?: return@mapNotNull null

            val startFrame = beatsToOutputFrames(clip.startBeat, state.bpm, safeRate)
            val durationFrames = if (clip.durationMs > 0L) {
                msToOutputFrames(clip.durationMs, safeRate)
            } else {
                beatsToOutputFrames(clip.durationBeats, state.bpm, safeRate)
            }.coerceAtLeast(1L)

            ScheduledClipSnapshot(
                clipId = clip.id,
                trackId = clip.trackId,
                sourceUri = uri,
                name = clip.name,
                startOutputFrame = startFrame,
                durationOutputFrames = durationFrames,
                isAudible = state.isTrackAudible(track)
            )
        }

        val timelineFrames = beatsToOutputFrames(
            beats = state.totalBars.coerceAtLeast(4) * state.safeBeatsPerBar.toDouble(),
            bpm = state.bpm,
            outputSampleRate = safeRate
        )
        val maxClipEndFrame = scheduledClips.maxOfOrNull { it.endOutputFrame } ?: 0L
        val totalFrames = max(timelineFrames, maxClipEndFrame).coerceAtLeast(1L)
        val totalMs = outputFramesToMs(totalFrames, safeRate)

        return ArrangementPlaybackSnapshot(
            version = version,
            bpm = state.bpm,
            outputSampleRate = safeRate,
            totalDurationFrames = totalFrames,
            totalDurationMs = totalMs,
            clips = scheduledClips,
            trackIds = state.tracks.map { it.id }
        )
    }
}
