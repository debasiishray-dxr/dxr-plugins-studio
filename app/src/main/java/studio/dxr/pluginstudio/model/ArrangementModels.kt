package studio.dxr.pluginstudio.model

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round
import kotlin.math.roundToInt

enum class ArrangementSnapMode(val label: String, val beatDivision: Double) {
    BAR("1 Bar", 4.0),
    BEAT("1/4", 1.0),
    HALF_BEAT("1/8", 0.5),
    QUARTER_BEAT("1/16", 0.25),
    NONE("Free", 0.0)
}

enum class ArrangementTrackColor(val label: String) {
    ELECTRIC_BLUE("Blue"),
    VIVID_VIOLET("Violet"),
    CYAN("Cyan"),
    EMERALD("Emerald"),
    AMBER("Amber"),
    ROSE("Rose")
}

/**
 * Arrangement track model with stable identity and per-track mixer channel controls
 * (volume fader, trim gain dB, stereo pan, mute, and solo).
 */
data class ArrangementTrack(
    val id: String,
    val number: Int,
    val name: String,
    val isMuted: Boolean = false,
    val isSoloed: Boolean = false,
    val volume: Float = 1.0f,
    val gainDb: Float = 0f,
    val pan: Float = 0f,
    val color: ArrangementTrackColor = ArrangementTrackColor.ELECTRIC_BLUE,
    val outputBusId: String = studio.dxr.pluginstudio.audio.MixerRoutingGraph.MASTER_BUS_ID
)

/**
 * Arrangement audio clip block model with stable identity, source URI, WAV metadata,
 * and accurate beat-space timing.
 *
 * [hasWaveformData] remains false in Phase 3.2 to distinguish placeholder waveform areas
 * from real decoded PCM waveform peaks (future phase).
 */
data class ArrangementClip(
    val id: String,
    val trackId: String,
    val name: String,
    val sourceUri: String? = null,
    val startBeat: Double,
    val durationBeats: Double,
    val durationMs: Long,
    val sampleRate: Int? = null,
    val channels: Int? = null,
    val bitDepth: Int? = null,
    val hasPersistablePermission: Boolean = false,
    val isSourceAccessible: Boolean = true,
    val sourceStatusNote: String? = null,
    val hasWaveformData: Boolean = false
) {
    val endBeat: Double
        get() = startBeat + durationBeats.coerceAtLeast(ArrangementTimelineMath.MIN_CLIP_DURATION_BEATS)

    fun formatMetadataSummary(): String? {
        val sr = sampleRate ?: return null
        val srLabel = if (sr % 1000 == 0) {
            "${sr / 1000} kHz"
        } else {
            String.format(Locale.US, "%.1f kHz", sr / 1000.0)
        }
        val chLabel = when (channels) {
            1 -> "Mono"
            2 -> "Stereo"
            null -> null
            else -> "${channels}ch"
        }
        val bitLabel = bitDepth?.let { "${it}-bit" }
        return listOfNotNull(srLabel, chLabel, bitLabel).joinToString(" · ")
    }
}

/**
 * Validated metadata extracted from a WAV file header prior to placing it as an arrangement clip.
 */
data class ArrangementClipImportSpec(
    val name: String,
    val sourceUri: String,
    val durationMs: Long,
    val sampleRate: Int,
    val channels: Int,
    val bitDepth: Int,
    val hasPersistablePermission: Boolean
)

/**
 * User-visible banner feedback for multi-WAV imports and source accessibility checks.
 */
data class ArrangementImportFeedback(
    val title: String,
    val detail: String? = null,
    val isError: Boolean = false,
    val isWarning: Boolean = false
)

/**
 * Compact normalized min/max peak arrays (`-1f..1f`) for one audio channel across time buckets.
 * Preserves signed positive and negative waveform shapes without storing raw PCM buffers.
 */
class WaveformChannelPeaks(
    val mins: FloatArray,
    val maxs: FloatArray
) {
    val size: Int get() = minOf(mins.size, maxs.size)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WaveformChannelPeaks) return false
        return mins.contentEquals(other.mins) && maxs.contentEquals(other.maxs)
    }

    override fun hashCode(): Int = 31 * mins.contentHashCode() + maxs.contentHashCode()
}

/**
 * Decoded waveform peaks for an audio clip (mono or separate left/right stereo channels).
 */
data class WaveformPeakData(
    val bucketCount: Int,
    val channelCount: Int,
    val sampleRate: Int,
    val bitDepth: Int,
    val durationMs: Long,
    val totalFrames: Long,
    val left: WaveformChannelPeaks,
    val right: WaveformChannelPeaks? = null
) {
    val isStereo: Boolean get() = channelCount >= 2 && right != null
}

/**
 * Cache identity combining source URI with file size, last-modified timestamp, WAV format
 * metadata, and target bucket resolution so stale entries automatically invalidate when a
 * source file is replaced or modified.
 */
data class WaveformCacheKey(
    val sourceUri: String,
    val fileSizeBytes: Long,
    val lastModifiedMs: Long,
    val durationMs: Long,
    val sampleRate: Int,
    val channels: Int,
    val bitDepth: Int,
    val bucketCount: Int
)

/**
 * Per-source waveform generation lifecycle state rendered by Arrangement clips.
 */
sealed interface ClipWaveformState {
    data object Idle : ClipWaveformState
    data object Loading : ClipWaveformState
    data class Ready(val peaks: WaveformPeakData) : ClipWaveformState
    data class Error(val reason: String) : ClipWaveformState
}

/**
 * Independent horizontal viewport camera state for the Audio Arrangement timeline.
 * Pure visual transform; zooming and scrolling never mutate [ArrangementClip] timing.
 */
data class ArrangementViewport(
    val zoomX: Float = 1f,
    val scrollX: Float = 0f
) {
    val zoomXPercent: Int
        get() = (zoomX * 100f).roundToInt().coerceAtLeast(1)
}

data class ArrangementState(
    val projectId: String? = null,
    val projectName: String = "DXR Arrangement",
    val createdAtMs: Long = 0L,
    val lastModifiedAtMs: Long = 0L,
    val bpm: Int = 120,
    val beatsPerBar: Int = 4,
    val beatUnit: Int = 4,
    val totalBars: Int = 16,
    val tracks: List<ArrangementTrack> = emptyList(),
    val clips: List<ArrangementClip> = emptyList(),
    val selectedTrackId: String? = null,
    val selectedClipId: String? = null,
    val playheadBeat: Double = 0.0,
    val snapMode: ArrangementSnapMode = ArrangementSnapMode.BEAT,
    val viewport: ArrangementViewport = ArrangementViewport(),
    val isImportingWavs: Boolean = false,
    val importFeedback: ArrangementImportFeedback? = null,
    val waveformsByUri: Map<String, ClipWaveformState> = emptyMap()
) {
    val safeBeatsPerBar: Int
        get() = beatsPerBar.coerceIn(2, 12)

    val timeSignatureLabel: String
        get() = "$safeBeatsPerBar/$beatUnit"

    val totalBeats: Double
        get() = totalBars.coerceAtLeast(4) * safeBeatsPerBar.toDouble()

    val secondsPerBeat: Double
        get() = ArrangementTimelineMath.secondsPerBeat(bpm)

    val secondsPerBar: Double
        get() = ArrangementTimelineMath.secondsPerBar(bpm, safeBeatsPerBar)

    val hasAnySoloedTrack: Boolean
        get() = tracks.any { it.isSoloed }

    val missingSourceClipCount: Int
        get() = clips.count { it.sourceUri != null && !it.isSourceAccessible }

    fun isTrackAudible(track: ArrangementTrack): Boolean {
        if (track.isMuted) return false
        return if (hasAnySoloedTrack) track.isSoloed else true
    }
}

/**
 * Viewport-clipped screen projection of an [ArrangementClip].
 *
 * Guarantees `screenWidthPx <= viewportWidthPx` so arbitrarily long audio clips (e.g., 182s WAV
 * spanning 45.5–91+ bars) are NEVER silently clamped by bounded Compose parent constraints, NEVER
 * exceed GPU max texture sizes, and NEVER vanish when scrolled past the left viewport edge.
 */
data class ClipViewportSlice(
    val fullLeftPx: Double,
    val fullRightPx: Double,
    val fullWidthPx: Double,
    val screenLeftPx: Float,
    val screenRightPx: Float,
    val screenWidthPx: Float,
    val visibleStartFrac: Float,
    val visibleEndFrac: Float,
    val clippedLeft: Boolean,
    val clippedRight: Boolean
)

/**
 * Single authoritative coordinate system shared by the arrangement timeline ruler, grid,
 * audio clips, waveform renderer, playhead, and clip drag hit-testing.
 *
 * All time <-> musical beat <-> pixel conversions use `Double` precision internally to prevent
 * rounding drift across multi-minute / multi-hundred-bar projects.
 */
object ArrangementTimelineMath {
    const val BEATS_PER_BAR = 4.0
    const val MIN_CLIP_DURATION_BEATS = 0.25
    const val MAX_TOTAL_BARS = 1024

    const val BASE_BEAT_WIDTH_DP = 44f
    const val TRACK_HEIGHT_DP = 76f
    const val TRACK_SPACING_DP = 4f
    const val TRACK_HEADER_WIDTH_DP = 132f
    const val RULER_HEIGHT_DP = 40f

    const val MIN_ZOOM_X = 0.01f
    const val MAX_ZOOM_X = 6.0f
    const val BUTTON_ZOOM_FACTOR = 1.25f

    fun secondsPerBeat(bpm: Int): Double {
        return 60.0 / bpm.coerceIn(40, 240).toDouble()
    }

    fun secondsPerBar(bpm: Int, beatsPerBar: Int = 4): Double {
        return secondsPerBeat(bpm) * beatsPerBar.coerceIn(2, 12).toDouble()
    }

    fun beatWidthPxDouble(baseBeatWidthPx: Float, zoomX: Float): Double {
        return baseBeatWidthPx.toDouble() * zoomX.coerceIn(MIN_ZOOM_X, MAX_ZOOM_X).toDouble()
    }

    fun beatWidthPx(baseBeatWidthPx: Float, zoomX: Float): Float {
        return beatWidthPxDouble(baseBeatWidthPx, zoomX).toFloat()
    }

    fun pixelsPerSecond(baseBeatWidthPx: Float, zoomX: Float, bpm: Int): Double {
        return beatWidthPxDouble(baseBeatWidthPx, zoomX) / secondsPerBeat(bpm)
    }

    fun contentWidthPxDouble(
        totalBars: Int,
        baseBeatWidthPx: Float,
        zoomX: Float,
        beatsPerBar: Int = 4
    ): Double {
        val totalBeats = totalBars.coerceAtLeast(4) * beatsPerBar.coerceIn(2, 12).toDouble()
        return totalBeats * beatWidthPxDouble(baseBeatWidthPx, zoomX)
    }

    fun contentWidthPx(
        totalBars: Int,
        baseBeatWidthPx: Float,
        zoomX: Float,
        beatsPerBar: Int = 4
    ): Float {
        return contentWidthPxDouble(totalBars, baseBeatWidthPx, zoomX, beatsPerBar).toFloat()
    }

    fun clampViewport(
        viewport: ArrangementViewport,
        totalBars: Int,
        baseBeatWidthPx: Float,
        viewportWidthPx: Float,
        beatsPerBar: Int = 4
    ): ArrangementViewport {
        val clampedZoom = viewport.zoomX.coerceIn(MIN_ZOOM_X, MAX_ZOOM_X)
        val maxScroll = (contentWidthPxDouble(totalBars, baseBeatWidthPx, clampedZoom, beatsPerBar) -
            viewportWidthPx.coerceAtLeast(0f).toDouble()).coerceAtLeast(0.0).toFloat()
        return ArrangementViewport(
            zoomX = clampedZoom,
            scrollX = viewport.scrollX.coerceIn(0f, maxScroll)
        )
    }

    fun panHorizontal(
        viewport: ArrangementViewport,
        deltaScreenX: Float,
        totalBars: Int,
        baseBeatWidthPx: Float,
        viewportWidthPx: Float,
        beatsPerBar: Int = 4
    ): ArrangementViewport {
        return clampViewport(
            viewport = viewport.copy(scrollX = viewport.scrollX - deltaScreenX),
            totalBars = totalBars,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx,
            beatsPerBar = beatsPerBar
        )
    }

    /**
     * Zooms horizontally around a screen-space focal X coordinate while simultaneously supporting
     * two-finger centroid panning, keeping the exact timeline beat pinned under the user's fingers.
     */
    fun zoomHorizontalAroundFocal(
        viewport: ArrangementViewport,
        scaleX: Float,
        prevFocalX: Float,
        currFocalX: Float,
        totalBars: Int,
        baseBeatWidthPx: Float,
        viewportWidthPx: Float,
        beatsPerBar: Int = 4
    ): ArrangementViewport {
        val oldZoom = viewport.zoomX.coerceIn(MIN_ZOOM_X, MAX_ZOOM_X)
        val newZoom = (oldZoom * scaleX).coerceIn(MIN_ZOOM_X, MAX_ZOOM_X)
        val ratio = newZoom.toDouble() / oldZoom.toDouble()
        val newScrollX = ((viewport.scrollX.toDouble() + prevFocalX.toDouble()) * ratio - currFocalX.toDouble()).toFloat()
        return clampViewport(
            viewport = ArrangementViewport(zoomX = newZoom, scrollX = newScrollX),
            totalBars = totalBars,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx,
            beatsPerBar = beatsPerBar
        )
    }

    fun fitToProject(
        clips: List<ArrangementClip>,
        totalBars: Int,
        baseBeatWidthPx: Float,
        viewportWidthPx: Float,
        beatsPerBar: Int = 4
    ): ArrangementViewport {
        if (viewportWidthPx <= 0f || baseBeatWidthPx <= 0f) {
            return ArrangementViewport(zoomX = 1f, scrollX = 0f)
        }
        val bpb = beatsPerBar.coerceIn(2, 12).toDouble()
        val projectBeats = totalBars.coerceAtLeast(4) * bpb
        val spanBeats = if (clips.isNotEmpty()) {
            val maxEnd = clips.maxOf { it.endBeat }
            val paddedBars = max(4, kotlin.math.ceil(maxEnd / bpb).toInt() + 1)
            (paddedBars * bpb).coerceAtMost(projectBeats)
        } else {
            projectBeats
        }
        val targetZoom = (viewportWidthPx.toDouble() / (spanBeats * baseBeatWidthPx.toDouble()))
            .toFloat()
            .coerceIn(MIN_ZOOM_X, MAX_ZOOM_X)
        return clampViewport(
            viewport = ArrangementViewport(zoomX = targetZoom, scrollX = 0f),
            totalBars = totalBars,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx,
            beatsPerBar = beatsPerBar
        )
    }

    fun resetZoom(
        totalBars: Int,
        baseBeatWidthPx: Float,
        viewportWidthPx: Float,
        beatsPerBar: Int = 4
    ): ArrangementViewport {
        return clampViewport(
            viewport = ArrangementViewport(zoomX = 1f, scrollX = 0f),
            totalBars = totalBars,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx,
            beatsPerBar = beatsPerBar
        )
    }

    fun snapBeat(rawBeat: Double, snapMode: ArrangementSnapMode, beatsPerBar: Int = 4): Double {
        val safeRaw = rawBeat.coerceAtLeast(0.0)
        val div = when (snapMode) {
            ArrangementSnapMode.BAR -> beatsPerBar.coerceIn(2, 12).toDouble()
            else -> snapMode.beatDivision
        }
        if (div <= 0.0) {
            return round(safeRaw * 100.0) / 100.0
        }
        return round(safeRaw / div) * div
    }

    fun clampClipStartBeat(
        rawStartBeat: Double,
        clipDurationBeats: Double,
        totalBeats: Double
    ): Double {
        val dur = clipDurationBeats.coerceAtLeast(MIN_CLIP_DURATION_BEATS)
        val maxStart = (totalBeats - dur).coerceAtLeast(0.0)
        return rawStartBeat.coerceIn(0.0, maxStart)
    }

    fun beatToWorldX(beat: Double, baseBeatWidthPx: Float, zoomX: Float): Double {
        return beat * beatWidthPxDouble(baseBeatWidthPx, zoomX)
    }

    fun secondsToWorldX(seconds: Double, bpm: Int, baseBeatWidthPx: Float, zoomX: Float): Double {
        return seconds * pixelsPerSecond(baseBeatWidthPx, zoomX, bpm)
    }

    fun beatToScreenX(beat: Double, viewport: ArrangementViewport, baseBeatWidthPx: Float): Float {
        return (beatToWorldX(beat, baseBeatWidthPx, viewport.zoomX) - viewport.scrollX.toDouble()).toFloat()
    }

    fun secondsToScreenX(
        seconds: Double,
        bpm: Int,
        viewport: ArrangementViewport,
        baseBeatWidthPx: Float
    ): Float {
        return (secondsToWorldX(seconds, bpm, baseBeatWidthPx, viewport.zoomX) - viewport.scrollX.toDouble()).toFloat()
    }

    fun screenXToBeatUnclamped(
        screenX: Float,
        viewport: ArrangementViewport,
        baseBeatWidthPx: Float
    ): Double {
        val bw = beatWidthPxDouble(baseBeatWidthPx, viewport.zoomX)
        if (bw <= 0.0) return 0.0
        return (screenX.toDouble() + viewport.scrollX.toDouble()) / bw
    }

    fun screenXToBeat(
        screenX: Float,
        viewport: ArrangementViewport,
        totalBeats: Double,
        baseBeatWidthPx: Float
    ): Double {
        return screenXToBeatUnclamped(screenX, viewport, baseBeatWidthPx).coerceIn(0.0, totalBeats)
    }

    /**
     * Computes the exact viewport-clipped screen slice of a clip along with the normalized
     * `[visibleStartFrac .. visibleEndFrac]` fraction of the clip's audio/waveform currently
     * inside `[0 .. viewportWidthPx]`.
     *
     * Returns `null` ONLY when the clip lies completely outside the horizontal viewport.
     */
    fun clipVisualSlice(
        clipStartBeat: Double,
        clipDurationBeats: Double,
        viewport: ArrangementViewport,
        baseBeatWidthPx: Float,
        viewportWidthPx: Float
    ): ClipViewportSlice? {
        if (viewportWidthPx <= 0f || baseBeatWidthPx <= 0f) return null
        val safeDur = clipDurationBeats.coerceAtLeast(MIN_CLIP_DURATION_BEATS)
        val bw = beatWidthPxDouble(baseBeatWidthPx, viewport.zoomX)
        val scroll = viewport.scrollX.toDouble()

        val fullLeft = clipStartBeat * bw - scroll
        val fullWidth = safeDur * bw
        val fullRight = fullLeft + fullWidth
        val viewW = viewportWidthPx.toDouble()

        if (fullRight <= 0.0 || fullLeft >= viewW) return null

        val visLeft = fullLeft.coerceIn(0.0, viewW)
        val visRight = fullRight.coerceIn(visLeft, viewW)
        val visWidth = (visRight - visLeft).coerceAtLeast(0.0)
        if (visWidth <= 0.0) return null

        val startFrac = if (fullWidth > 0.0) {
            ((visLeft - fullLeft) / fullWidth).coerceIn(0.0, 1.0)
        } else 0.0
        val endFrac = if (fullWidth > 0.0) {
            ((visRight - fullLeft) / fullWidth).coerceIn(startFrac, 1.0)
        } else 1.0

        return ClipViewportSlice(
            fullLeftPx = fullLeft,
            fullRightPx = fullRight,
            fullWidthPx = fullWidth,
            screenLeftPx = visLeft.toFloat(),
            screenRightPx = visRight.toFloat(),
            screenWidthPx = visWidth.toFloat(),
            visibleStartFrac = startFrac.toFloat(),
            visibleEndFrac = endFrac.toFloat(),
            clippedLeft = fullLeft < -0.5,
            clippedRight = fullRight > viewW + 0.5
        )
    }

    /**
     * Pure, JVM-testable hit-test matching the exact rendered track lanes and clip screen rects.
     * Ensures even heavily zoomed-out short clips remain easy to grab on touchscreens while
     * preferring the currently selected clip if clips overlap on the same track.
     */
    fun hitTestClip(
        screenX: Float,
        screenY: Float,
        clips: List<ArrangementClip>,
        tracks: List<ArrangementTrack>,
        selectedClipId: String?,
        viewport: ArrangementViewport,
        baseBeatWidthPx: Float,
        viewportWidthPx: Float,
        trackHeightPx: Float,
        trackPitchPx: Float,
        minTouchWidthPx: Float = 28f
    ): ArrangementClip? {
        if (tracks.isEmpty() || trackPitchPx <= 0f || screenY < 0f) return null
        val trackIdx = (screenY / trackPitchPx).toInt()
        if (trackIdx !in tracks.indices) return null
        val localY = screenY - trackIdx * trackPitchPx
        if (localY < 0f || localY > trackHeightPx) return null

        val trackId = tracks[trackIdx].id
        val candidates = clips.filter { it.trackId == trackId }
        if (candidates.isEmpty()) return null

        // Check selected clip first, then reverse Z-order (topmost rendered clip wins)
        val ordered = buildList {
            candidates.firstOrNull { it.id == selectedClipId }?.let { add(it) }
            candidates.asReversed().forEach { if (it.id != selectedClipId) add(it) }
        }

        for (clip in ordered) {
            val slice = clipVisualSlice(
                clipStartBeat = clip.startBeat,
                clipDurationBeats = clip.durationBeats,
                viewport = viewport,
                baseBeatWidthPx = baseBeatWidthPx,
                viewportWidthPx = viewportWidthPx
            ) ?: continue

            val halfPad = ((minTouchWidthPx - slice.screenWidthPx).coerceAtLeast(0f)) / 2f
            if (screenX >= slice.screenLeftPx - halfPad && screenX <= slice.screenRightPx + halfPad) {
                return clip
            }
        }
        return null
    }

    /**
     * Exact audio duration (ms) -> musical beats conversion derived strictly from project [bpm].
     * Never truncates or coarsely rounds long audio files (e.g., 182,000 ms @ 60 BPM = 182.0 beats
     * = 45.5 bars; @ 120 BPM = 364.0 beats = 91.0 bars).
     */
    fun msToExactBeats(durationMs: Long, bpm: Int): Double {
        if (durationMs <= 0L) return 0.0
        return (durationMs.toDouble() / 1000.0) / secondsPerBeat(bpm)
    }

    fun durationMsToBeats(durationMs: Long, bpm: Int): Double {
        if (durationMs <= 0L) return BEATS_PER_BAR
        return msToExactBeats(durationMs, bpm).coerceAtLeast(MIN_CLIP_DURATION_BEATS)
    }

    fun beatsToSeconds(beats: Double, bpm: Int): Double {
        return beats.coerceAtLeast(0.0) * secondsPerBeat(bpm)
    }

    fun secondsToBeats(seconds: Double, bpm: Int): Double {
        return seconds.coerceAtLeast(0.0) / secondsPerBeat(bpm)
    }

    fun beatsToDurationMs(beats: Double, bpm: Int): Long {
        val safeBpm = bpm.coerceIn(40, 240)
        return ((beats.coerceAtLeast(0.0) * 60_000.0) / safeBpm.toDouble()).toLong()
    }

    fun formatBarBeat(beat: Double, beatsPerBar: Int = 4): String {
        val safe = beat.coerceAtLeast(0.0)
        val bpb = beatsPerBar.coerceIn(2, 12).toDouble()
        val bar = (safe / bpb).toInt() + 1
        val beatInBar = (safe % bpb) + 1.0
        val whole = beatInBar.toInt()
        val frac = abs(beatInBar - whole)
        return if (frac < 0.05) {
            "Bar $bar · $whole"
        } else {
            String.format(Locale.US, "Bar %d · %.2f", bar, beatInBar)
        }
    }

    fun formatTimeSeconds(seconds: Double, showTenths: Boolean = false): String {
        val safe = seconds.coerceAtLeast(0.0)
        val totalSecondsInt = safe.toInt()
        val mins = totalSecondsInt / 60
        val secs = totalSecondsInt % 60
        return if (showTenths) {
            val remSec = safe - mins * 60.0
            String.format(Locale.US, "%d:%04.1f", mins, remSec)
        } else {
            String.format(Locale.US, "%d:%02d", mins, secs)
        }
    }

    fun formatClipDuration(durationMs: Long, durationBeats: Double, beatsPerBar: Int = 4): String {
        val sec = (durationMs.coerceAtLeast(0L) / 1000.0)
        val bpb = beatsPerBar.coerceIn(2, 12).toDouble()
        val bars = durationBeats / bpb
        val timePart = if (sec >= 60.0) {
            formatTimeSeconds(sec)
        } else {
            String.format(Locale.US, "%.1fs", sec)
        }
        val musicalPart = if (bars >= 4.0) {
            if (abs(bars - bars.roundToInt()) < 0.05) {
                "${bars.roundToInt()} bars"
            } else {
                String.format(Locale.US, "%.1f bars", bars)
            }
        } else if (abs(durationBeats - durationBeats.roundToInt()) < 0.05) {
            "${durationBeats.roundToInt()}b"
        } else {
            String.format(Locale.US, "%.1fb", durationBeats)
        }
        return "$musicalPart · $timePart"
    }
}
