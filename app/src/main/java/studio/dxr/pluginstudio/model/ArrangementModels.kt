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
 * Arrangement track model with stable identity.
 * Strictly UI/arrangement state in Phase 3.1; ready for future multi-track audio routing.
 */
data class ArrangementTrack(
    val id: String,
    val number: Int,
    val name: String,
    val isMuted: Boolean = false,
    val isSoloed: Boolean = false,
    val color: ArrangementTrackColor = ArrangementTrackColor.ELECTRIC_BLUE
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
        get() = (zoomX * 100f).roundToInt()
}

data class ArrangementState(
    val projectName: String = "DXR Arrangement",
    val bpm: Int = 120,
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
    val totalBeats: Double
        get() = totalBars.coerceAtLeast(4) * ArrangementTimelineMath.BEATS_PER_BAR

    val hasAnySoloedTrack: Boolean
        get() = tracks.any { it.isSoloed }

    fun isTrackAudible(track: ArrangementTrack): Boolean {
        if (track.isMuted) return false
        return if (hasAnySoloedTrack) track.isSoloed else true
    }
}

/**
 * Pure, JVM-testable horizontal zoom, scrolling, snapping, boundary clamping, and coordinate
 * projection utilities for the Phase 3.1 Audio Arrangement timeline.
 */
object ArrangementTimelineMath {
    const val BEATS_PER_BAR = 4.0
    const val MIN_CLIP_DURATION_BEATS = 0.25

    const val BASE_BEAT_WIDTH_DP = 44f
    const val TRACK_HEIGHT_DP = 76f
    const val TRACK_SPACING_DP = 4f
    const val TRACK_HEADER_WIDTH_DP = 132f
    const val RULER_HEIGHT_DP = 28f

    const val MIN_ZOOM_X = 0.25f
    const val MAX_ZOOM_X = 4.0f
    const val BUTTON_ZOOM_FACTOR = 1.25f

    fun beatWidthPx(baseBeatWidthPx: Float, zoomX: Float): Float {
        return baseBeatWidthPx * zoomX.coerceIn(MIN_ZOOM_X, MAX_ZOOM_X)
    }

    fun contentWidthPx(totalBars: Int, baseBeatWidthPx: Float, zoomX: Float): Float {
        val totalBeats = totalBars.coerceAtLeast(4) * BEATS_PER_BAR
        return (totalBeats * beatWidthPx(baseBeatWidthPx, zoomX)).toFloat()
    }

    fun clampViewport(
        viewport: ArrangementViewport,
        totalBars: Int,
        baseBeatWidthPx: Float,
        viewportWidthPx: Float
    ): ArrangementViewport {
        val clampedZoom = viewport.zoomX.coerceIn(MIN_ZOOM_X, MAX_ZOOM_X)
        val maxScroll = (contentWidthPx(totalBars, baseBeatWidthPx, clampedZoom) - viewportWidthPx.coerceAtLeast(0f))
            .coerceAtLeast(0f)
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
        viewportWidthPx: Float
    ): ArrangementViewport {
        return clampViewport(
            viewport = viewport.copy(scrollX = viewport.scrollX - deltaScreenX),
            totalBars = totalBars,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx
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
        viewportWidthPx: Float
    ): ArrangementViewport {
        val oldZoom = viewport.zoomX.coerceIn(MIN_ZOOM_X, MAX_ZOOM_X)
        val newZoom = (oldZoom * scaleX).coerceIn(MIN_ZOOM_X, MAX_ZOOM_X)
        val ratio = newZoom / oldZoom
        val newScrollX = (viewport.scrollX + prevFocalX) * ratio - currFocalX
        return clampViewport(
            viewport = ArrangementViewport(zoomX = newZoom, scrollX = newScrollX),
            totalBars = totalBars,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx
        )
    }

    fun fitToProject(
        clips: List<ArrangementClip>,
        totalBars: Int,
        baseBeatWidthPx: Float,
        viewportWidthPx: Float
    ): ArrangementViewport {
        if (viewportWidthPx <= 0f || baseBeatWidthPx <= 0f) {
            return ArrangementViewport(zoomX = 1f, scrollX = 0f)
        }
        val projectBeats = totalBars.coerceAtLeast(4) * BEATS_PER_BAR
        val spanBeats = if (clips.isNotEmpty()) {
            val maxEnd = clips.maxOf { it.endBeat }
            // Round up to next full bar with a minimum 4-bar view, capped at projectBeats
            val paddedBars = max(4, ((maxEnd / BEATS_PER_BAR).toInt() + 1))
            (paddedBars * BEATS_PER_BAR).coerceAtMost(projectBeats)
        } else {
            projectBeats
        }
        val targetZoom = (viewportWidthPx / (spanBeats * baseBeatWidthPx).toFloat())
            .coerceIn(MIN_ZOOM_X, MAX_ZOOM_X)
        return clampViewport(
            viewport = ArrangementViewport(zoomX = targetZoom, scrollX = 0f),
            totalBars = totalBars,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx
        )
    }

    fun resetZoom(
        totalBars: Int,
        baseBeatWidthPx: Float,
        viewportWidthPx: Float
    ): ArrangementViewport {
        return clampViewport(
            viewport = ArrangementViewport(zoomX = 1f, scrollX = 0f),
            totalBars = totalBars,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx
        )
    }

    fun snapBeat(rawBeat: Double, snapMode: ArrangementSnapMode): Double {
        val safeRaw = rawBeat.coerceAtLeast(0.0)
        val div = snapMode.beatDivision
        if (div <= 0.0) {
            // Keep sub-millisecond precision clean to 1/100 beat in Free mode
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

    fun beatToScreenX(beat: Double, viewport: ArrangementViewport, baseBeatWidthPx: Float): Float {
        return (beat * beatWidthPx(baseBeatWidthPx, viewport.zoomX) - viewport.scrollX).toFloat()
    }

    fun screenXToBeat(
        screenX: Float,
        viewport: ArrangementViewport,
        totalBeats: Double,
        baseBeatWidthPx: Float
    ): Double {
        val bw = beatWidthPx(baseBeatWidthPx, viewport.zoomX)
        if (bw <= 0f) return 0.0
        return ((screenX + viewport.scrollX) / bw).toDouble().coerceIn(0.0, totalBeats)
    }

    fun durationMsToBeats(durationMs: Long, bpm: Int): Double {
        val safeBpm = bpm.coerceIn(40, 240)
        if (durationMs <= 0L) return BEATS_PER_BAR
        val rawBeats = (durationMs.toDouble() * safeBpm.toDouble()) / 60_000.0
        // Quantize lightly to 1/16th beat for clean timeline representation, minimum 0.5 beats
        return (round(rawBeats * 4.0) / 4.0).coerceAtLeast(0.5)
    }

    fun beatsToDurationMs(beats: Double, bpm: Int): Long {
        val safeBpm = bpm.coerceIn(40, 240)
        return ((beats.coerceAtLeast(0.0) * 60_000.0) / safeBpm.toDouble()).toLong()
    }

    fun formatBarBeat(beat: Double): String {
        val safe = beat.coerceAtLeast(0.0)
        val bar = (safe / BEATS_PER_BAR).toInt() + 1
        val beatInBar = (safe % BEATS_PER_BAR) + 1.0
        val whole = beatInBar.toInt()
        val frac = abs(beatInBar - whole)
        return if (frac < 0.05) {
            "Bar $bar · $whole"
        } else {
            String.format(Locale.US, "Bar %d · %.2f", bar, beatInBar)
        }
    }

    fun formatClipDuration(durationMs: Long, durationBeats: Double): String {
        val sec = (durationMs.coerceAtLeast(0L) / 1000.0)
        val beatsStr = if (abs(durationBeats - durationBeats.roundToInt()) < 0.05) {
            "${durationBeats.roundToInt()}b"
        } else {
            String.format(Locale.US, "%.1fb", durationBeats)
        }
        return String.format(Locale.US, "%s · %.1fs", beatsStr, sec)
    }
}
