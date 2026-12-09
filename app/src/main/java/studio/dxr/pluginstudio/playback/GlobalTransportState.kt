package studio.dxr.pluginstudio.playback

import studio.dxr.pluginstudio.arrangement.ArrangementPlaybackState
import studio.dxr.pluginstudio.arrangement.ArrangementPlaybackStatus
import studio.dxr.pluginstudio.audio.WavPlaybackState
import studio.dxr.pluginstudio.audio.WavPlaybackStatus
import studio.dxr.pluginstudio.midi.MidiWorkspaceState
import studio.dxr.pluginstudio.model.ArrangementClip
import studio.dxr.pluginstudio.model.ArrangementState
import studio.dxr.pluginstudio.model.ArrangementTimelineMath
import studio.dxr.pluginstudio.model.ArrangementViewport
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max

enum class GlobalTransportStatus {
    IDLE,
    PLAYING,
    PAUSED,
    STOPPED,
    COMPLETED,
    ERROR
}

/**
 * Single authoritative global transport snapshot projected from the active playback engines
 * inside [StudioPlaybackHost]. All studio screens (Arrangement, MIDI Studio, Mixer, Home,
 * Instruments, Plugins, Settings) and [DxrPlaybackService] observe this unified transport state
 * rather than maintaining independent playback clocks or screen-local playhead timers.
 */
data class GlobalTransportState(
    val activeSource: PlaybackSource = PlaybackSource.NONE,
    val status: GlobalTransportStatus = GlobalTransportStatus.IDLE,
    val isPlaying: Boolean = false,
    val isPaused: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val contentDurationMs: Long = 0L,
    val positionBeat: Double = 0.0,
    val totalBeats: Double = 64.0,
    val bpm: Int = 120,
    val beatsPerBar: Int = 4,
    val activeClipCount: Int = 0,
    val totalClipCount: Int = 0,
    val hasArrangementClips: Boolean = false,
    val isSeekable: Boolean = false,
    val peakLevel: Float = 0f,
    val isDucked: Boolean = false,
    val outputSampleRate: Int = 44_100,
    val title: String = "Audio Arrangement",
    val subtitle: String = "Ready",
    val statusNote: String? = null,
    val errorMessage: String? = null,
    val isForegroundServiceRunning: Boolean = false
) {
    val progressFraction: Float
        get() = if (durationMs > 0L) {
            (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

    val positionBarBeat: String
        get() = ArrangementTimelineMath.formatBarBeat(positionBeat, beatsPerBar)

    val positionTimeLabel: String
        get() = GlobalTransportMath.formatTimeShort(positionMs)

    val durationTimeLabel: String
        get() = GlobalTransportMath.formatTimeShort(durationMs)

    val positionTimeTenthsLabel: String
        get() = GlobalTransportMath.formatTimeTenths(positionMs)

    val durationTimeTenthsLabel: String
        get() = GlobalTransportMath.formatTimeTenths(durationMs)
}

/**
 * Pure, JVM-testable math and state projection utilities for Phase 3.5 Global Transport
 * and Arrangement Synchronization.
 */
object GlobalTransportMath {

    const val DEFAULT_AUTO_FOLLOW_RIGHT_MARGIN = 0.85f
    const val DEFAULT_AUTO_FOLLOW_LEFT_ANCHOR = 0.20f

    fun formatTimeShort(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val totalSec = safe / 1000L
        val sec = totalSec % 60L
        val min = totalSec / 60L
        return String.format(Locale.US, "%02d:%02d", min, sec)
    }

    fun formatTimeTenths(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val totalTenths = safe / 100L
        val tenths = totalTenths % 10L
        val totalSec = totalTenths / 10L
        val sec = totalSec % 60L
        val min = totalSec / 60L
        return String.format(Locale.US, "%02d:%02d.%d", min, sec, tenths)
    }

    /**
     * Computes the end timestamp of the latest audio clip in the arrangement (0 ms if empty).
     * Properly handles clips starting after beat 0 and overlapping clips.
     */
    fun computeArrangementContentDurationMs(
        clips: List<ArrangementClip>,
        bpm: Int
    ): Long {
        if (clips.isEmpty()) return 0L
        val safeBpm = bpm.coerceAtLeast(1)
        var maxEndMs = 0L
        for (clip in clips) {
            val startMs = ArrangementTimelineMath.beatsToDurationMs(clip.startBeat.coerceAtLeast(0.0), safeBpm)
            val clipLenMs = if (clip.durationMs > 0L) {
                clip.durationMs
            } else {
                ArrangementTimelineMath.beatsToDurationMs(clip.durationBeats.coerceAtLeast(0.0), safeBpm)
            }
            val endMs = startMs + clipLenMs
            if (endMs > maxEndMs) {
                maxEndMs = endMs
            }
        }
        return maxEndMs
    }

    /**
     * Computes the authoritative total arrangement duration in milliseconds:
     * max(configured timeline length in bars, latest clip end timestamp).
     * Preserves empty timeline gaps before, between, and after clips.
     */
    fun computeArrangementTotalDurationMs(
        clips: List<ArrangementClip>,
        totalBars: Int,
        bpm: Int,
        beatsPerBar: Int = 4
    ): Long {
        val safeBpm = bpm.coerceAtLeast(1)
        val safeBeatsPerBar = beatsPerBar.coerceAtLeast(1)
        val safeBars = totalBars.coerceAtLeast(1)
        val timelineBeats = safeBars * safeBeatsPerBar.toDouble()
        val timelineMs = ArrangementTimelineMath.beatsToDurationMs(timelineBeats, safeBpm)
        val contentMs = computeArrangementContentDurationMs(clips, safeBpm)
        return max(timelineMs, contentMs).coerceAtLeast(0L)
    }

    /**
     * Clamps any seek request safely to [0 .. durationMs].
     */
    fun clampSeekPositionMs(targetMs: Long, durationMs: Long): Long {
        val safeDuration = durationMs.coerceAtLeast(0L)
        return targetMs.coerceIn(0L, safeDuration)
    }

    /**
     * Computes the new horizontal scrollX for smooth playhead auto-follow during playback.
     *
     * Behavior:
     * - If the playhead is comfortably inside [0 .. viewportWidthPx * rightMarginFraction],
     *   returns the existing [viewport.scrollX] unchanged (no jitter).
     * - If the playhead passes the right follow threshold OR jumps behind the left edge
     *   (for example after Restart or Seek), repositions scrollX so the playhead sits near
     *   [targetAnchorFraction] of the viewport width, clamped to the valid scroll bounds.
     * - Never mutates zoom or playhead position.
     */
    fun computeAutoFollowScrollX(
        playheadBeat: Double,
        viewport: ArrangementViewport,
        totalBars: Int,
        baseBeatWidthPx: Float,
        viewportWidthPx: Float,
        beatsPerBar: Int = 4,
        rightMarginFraction: Float = DEFAULT_AUTO_FOLLOW_RIGHT_MARGIN,
        targetAnchorFraction: Float = DEFAULT_AUTO_FOLLOW_LEFT_ANCHOR
    ): Float {
        if (viewportWidthPx <= 0f || baseBeatWidthPx <= 0f) return viewport.scrollX
        val clampedZoom = viewport.zoomX.coerceIn(
            ArrangementTimelineMath.MIN_ZOOM_X,
            ArrangementTimelineMath.MAX_ZOOM_X
        )
        val beatWidthPx = baseBeatWidthPx * clampedZoom
        val playheadContentX = (playheadBeat.coerceAtLeast(0.0) * beatWidthPx).toFloat()
        val playheadScreenX = playheadContentX - viewport.scrollX

        val rightThreshold = viewportWidthPx * rightMarginFraction.coerceIn(0.5f, 0.98f)
        val needsFollow = playheadScreenX > rightThreshold || playheadScreenX < 0f
        if (!needsFollow) return viewport.scrollX

        val anchorOffset = viewportWidthPx * targetAnchorFraction.coerceIn(0.05f, 0.5f)
        val desiredScrollX = (playheadContentX - anchorOffset).coerceAtLeast(0f)
        val clamped = ArrangementTimelineMath.clampViewport(
            viewport = viewport.copy(scrollX = desiredScrollX),
            totalBars = totalBars,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx,
            beatsPerBar = beatsPerBar
        )
        return clamped.scrollX
    }

    /**
     * Maps an arrangement timeline beat (quarter-note) to the corresponding 16th-note step index
     * for synchronized musical bar/step display in the MIDI workspace.
     */
    fun arrangementBeatToMidiStep(beat: Double, stepCount: Int): Int {
        val safeSteps = stepCount.coerceAtLeast(1)
        val rawStep = floor(beat.coerceAtLeast(0.0) * 4.0).toInt()
        return ((rawStep % safeSteps) + safeSteps) % safeSteps
    }

    /**
     * Projects the single authoritative [GlobalTransportState] from live playback engine states.
     * Never invents an independent clock — every position and duration comes directly from the
     * active audio/sequencer engine.
     */
    fun projectGlobalTransportState(
        arrangementPlayback: ArrangementPlaybackState,
        arrangementState: ArrangementState,
        wavState: WavPlaybackState,
        midiState: MidiWorkspaceState,
        sessionState: BackgroundPlaybackState
    ): GlobalTransportState {
        val safeBpm = arrangementState.bpm.coerceAtLeast(1)
        val safeBeatsPerBar = arrangementState.safeBeatsPerBar
        val computedDurationMs = max(
            arrangementPlayback.durationMs,
            computeArrangementTotalDurationMs(
                clips = arrangementState.clips,
                totalBars = arrangementState.totalBars,
                bpm = safeBpm,
                beatsPerBar = safeBeatsPerBar
            )
        )
        val contentDurationMs = computeArrangementContentDurationMs(arrangementState.clips, safeBpm)
        val totalBeats = max(
            arrangementState.totalBeats,
            ArrangementTimelineMath.msToExactBeats(computedDurationMs, safeBpm)
        )
        val hasClips = arrangementState.clips.isNotEmpty()

        // 1. Active or paused Arrangement playback
        val arrangementAuthoritative =
            sessionState.activeSource == PlaybackSource.ARRANGEMENT ||
                arrangementPlayback.isPlaying ||
                arrangementPlayback.isPaused

        if (arrangementAuthoritative) {
            val status = when (arrangementPlayback.status) {
                ArrangementPlaybackStatus.PLAYING -> GlobalTransportStatus.PLAYING
                ArrangementPlaybackStatus.PAUSED -> GlobalTransportStatus.PAUSED
                ArrangementPlaybackStatus.STOPPED -> GlobalTransportStatus.STOPPED
                ArrangementPlaybackStatus.COMPLETED -> GlobalTransportStatus.COMPLETED
                ArrangementPlaybackStatus.ERROR -> GlobalTransportStatus.ERROR
                ArrangementPlaybackStatus.IDLE -> GlobalTransportStatus.IDLE
            }
            val posMs = arrangementPlayback.positionMs.coerceIn(0L, computedDurationMs.coerceAtLeast(0L))
            val posBeat = if (arrangementPlayback.positionMs > 0L || arrangementPlayback.isPlaying || arrangementPlayback.isPaused) {
                arrangementPlayback.positionBeat
            } else {
                arrangementState.playheadBeat.coerceAtLeast(0.0)
            }
            val subtitle = when {
                arrangementPlayback.errorMessage != null -> arrangementPlayback.errorMessage
                status == GlobalTransportStatus.PLAYING && arrangementPlayback.activeClipCount == 0 ->
                    "Empty gap · ${ArrangementTimelineMath.formatBarBeat(posBeat, safeBeatsPerBar)}"
                status == GlobalTransportStatus.PLAYING ->
                    "${arrangementPlayback.activeClipCount}/${arrangementState.clips.size} clips active · $safeBpm BPM"
                status == GlobalTransportStatus.PAUSED ->
                    "Paused · ${ArrangementTimelineMath.formatBarBeat(posBeat, safeBeatsPerBar)}"
                else -> "${arrangementState.clips.size} clips · $safeBpm BPM"
            }
            return GlobalTransportState(
                activeSource = PlaybackSource.ARRANGEMENT,
                status = status,
                isPlaying = status == GlobalTransportStatus.PLAYING,
                isPaused = status == GlobalTransportStatus.PAUSED,
                positionMs = posMs,
                durationMs = computedDurationMs,
                contentDurationMs = contentDurationMs,
                positionBeat = posBeat,
                totalBeats = totalBeats,
                bpm = safeBpm,
                beatsPerBar = safeBeatsPerBar,
                activeClipCount = arrangementPlayback.activeClipCount,
                totalClipCount = arrangementState.clips.size,
                hasArrangementClips = hasClips,
                isSeekable = computedDurationMs > 0L,
                peakLevel = arrangementPlayback.peakLevel,
                isDucked = arrangementPlayback.isDucked,
                outputSampleRate = arrangementPlayback.outputSampleRate,
                title = "Audio Arrangement",
                subtitle = subtitle,
                statusNote = sessionState.lastControlMessage,
                errorMessage = arrangementPlayback.errorMessage,
                isForegroundServiceRunning = sessionState.isForegroundServiceRunning
            )
        }

        // 2. Active or paused single-file WAV preview player
        val wavPlaying = wavState.status == WavPlaybackStatus.PLAYING
        val wavPaused = wavState.status == WavPlaybackStatus.PAUSED
        val wavAuthoritative =
            sessionState.activeSource == PlaybackSource.WAV ||
                wavPlaying ||
                (wavPaused && wavState.uriString != null)

        if (wavAuthoritative) {
            val status = when (wavState.status) {
                WavPlaybackStatus.PLAYING -> GlobalTransportStatus.PLAYING
                WavPlaybackStatus.PAUSED -> GlobalTransportStatus.PAUSED
                WavPlaybackStatus.COMPLETED -> GlobalTransportStatus.COMPLETED
                WavPlaybackStatus.ERROR -> GlobalTransportStatus.ERROR
                WavPlaybackStatus.STOPPED -> GlobalTransportStatus.STOPPED
                WavPlaybackStatus.IDLE, WavPlaybackStatus.LOADING -> GlobalTransportStatus.IDLE
            }
            val posMs = wavState.positionMs.coerceIn(0L, wavState.durationMs.coerceAtLeast(0L))
            val posBeat = ArrangementTimelineMath.msToExactBeats(posMs, safeBpm)
            return GlobalTransportState(
                activeSource = PlaybackSource.WAV,
                status = status,
                isPlaying = wavPlaying,
                isPaused = wavPaused,
                positionMs = posMs,
                durationMs = wavState.durationMs.coerceAtLeast(0L),
                contentDurationMs = wavState.durationMs.coerceAtLeast(0L),
                positionBeat = posBeat,
                totalBeats = ArrangementTimelineMath.msToExactBeats(wavState.durationMs.coerceAtLeast(0L), safeBpm),
                bpm = safeBpm,
                beatsPerBar = safeBeatsPerBar,
                activeClipCount = if (wavPlaying) 1 else 0,
                totalClipCount = arrangementState.clips.size,
                hasArrangementClips = hasClips,
                isSeekable = wavState.durationMs > 0L && wavState.status != WavPlaybackStatus.LOADING,
                peakLevel = if (wavPlaying) 0.5f else 0f,
                isDucked = wavState.isDucked,
                outputSampleRate = wavState.sampleRate.takeIf { it > 0 } ?: 44_100,
                title = wavState.trackName ?: "WAV Preview",
                subtitle = if (wavPlaying) "WAV Preview · Playing" else "WAV Preview · ${wavState.status.label}",
                statusNote = wavState.statusNote ?: sessionState.lastControlMessage,
                errorMessage = wavState.errorMessage,
                isForegroundServiceRunning = sessionState.isForegroundServiceRunning
            )
        }

        // 3. Active MIDI workspace sequencer (separate synth audio path coordinated via StudioPlaybackHost)
        if (sessionState.activeSource == PlaybackSource.MIDI_SEQUENCER || midiState.isPlaying) {
            val midiBeat = (midiState.currentStep.coerceAtLeast(0)) / 4.0
            val midiTotalBeats = (midiState.stepCount.coerceAtLeast(1)) / 4.0
            val midiBpm = midiState.bpm.coerceAtLeast(1)
            val midiPosMs = ArrangementTimelineMath.beatsToDurationMs(midiBeat, midiBpm)
            val midiDurMs = ArrangementTimelineMath.beatsToDurationMs(midiTotalBeats, midiBpm)
            return GlobalTransportState(
                activeSource = PlaybackSource.MIDI_SEQUENCER,
                status = GlobalTransportStatus.PLAYING,
                isPlaying = true,
                isPaused = false,
                positionMs = midiPosMs,
                durationMs = midiDurMs,
                contentDurationMs = midiDurMs,
                positionBeat = midiBeat,
                totalBeats = midiTotalBeats,
                bpm = midiBpm,
                beatsPerBar = safeBeatsPerBar,
                activeClipCount = 0,
                totalClipCount = arrangementState.clips.size,
                hasArrangementClips = hasClips,
                isSeekable = false,
                peakLevel = 0f,
                isDucked = false,
                outputSampleRate = arrangementPlayback.outputSampleRate,
                title = "MIDI: ${midiState.projectName}",
                subtitle = "MIDI Synth · Step ${midiState.currentStep.coerceAtLeast(0) + 1}/${midiState.stepCount} · $midiBpm BPM",
                statusNote = sessionState.lastControlMessage,
                errorMessage = null,
                isForegroundServiceRunning = sessionState.isForegroundServiceRunning
            )
        }

        // 4. Idle / Stopped — default to Arrangement timeline state (authoritative playhead & duration)
        val idleStatus = when (arrangementPlayback.status) {
            ArrangementPlaybackStatus.COMPLETED -> GlobalTransportStatus.COMPLETED
            ArrangementPlaybackStatus.STOPPED -> GlobalTransportStatus.STOPPED
            ArrangementPlaybackStatus.ERROR -> GlobalTransportStatus.ERROR
            else -> GlobalTransportStatus.IDLE
        }
        val idlePosBeat = arrangementState.playheadBeat.coerceIn(0.0, totalBeats.coerceAtLeast(0.0))
        val idlePosMs = ArrangementTimelineMath.beatsToDurationMs(idlePosBeat, safeBpm)
            .coerceIn(0L, computedDurationMs.coerceAtLeast(0L))
        return GlobalTransportState(
            activeSource = if (hasClips) PlaybackSource.ARRANGEMENT else PlaybackSource.NONE,
            status = idleStatus,
            isPlaying = false,
            isPaused = false,
            positionMs = idlePosMs,
            durationMs = computedDurationMs,
            contentDurationMs = contentDurationMs,
            positionBeat = idlePosBeat,
            totalBeats = totalBeats,
            bpm = safeBpm,
            beatsPerBar = safeBeatsPerBar,
            activeClipCount = 0,
            totalClipCount = arrangementState.clips.size,
            hasArrangementClips = hasClips,
            isSeekable = computedDurationMs > 0L,
            peakLevel = 0f,
            isDucked = false,
            outputSampleRate = arrangementPlayback.outputSampleRate,
            title = "Audio Arrangement",
            subtitle = if (hasClips) {
                "${arrangementState.clips.size} clips ready · $safeBpm BPM"
            } else {
                "Timeline ready · $safeBpm BPM"
            },
            statusNote = sessionState.lastControlMessage,
            errorMessage = arrangementPlayback.errorMessage,
            isForegroundServiceRunning = sessionState.isForegroundServiceRunning
        )
    }
}
