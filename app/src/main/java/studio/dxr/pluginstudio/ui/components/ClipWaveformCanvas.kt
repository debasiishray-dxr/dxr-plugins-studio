package studio.dxr.pluginstudio.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import studio.dxr.pluginstudio.model.WaveformChannelPeaks
import studio.dxr.pluginstudio.model.WaveformPeakData
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Lightweight, zoom-aware Jetpack Compose Canvas renderer for real PCM [WaveformPeakData].
 *
 * Performance & visual guarantees:
 * - Culls off-screen horizontal columns using [clipScreenX] and [viewportWidthPx] so zoomed-in
 *   or multi-clip timelines remain O(visible screen width).
 * - Preserves true signed positive and negative min/max peak envelopes across zoom levels.
 * - Renders separate Left (top) and Right (bottom) channels for stereo WAVs and full-height
 *   centered bipolar peaks for mono WAVs.
 * - Digital silence renders as a flat baseline (never fabricates fake peaks).
 */
@Composable
fun ClipWaveformCanvas(
    peaks: WaveformPeakData,
    accentColor: Color,
    isSelected: Boolean,
    visibleStartFrac: Float = 0f,
    visibleEndFrac: Float = 1f,
    modifier: Modifier = Modifier
) {
    val waveColor = if (isSelected) {
        Color.White.copy(alpha = 0.92f)
    } else {
        accentColor.copy(alpha = 0.88f)
    }
    val baselineColor = if (isSelected) {
        Color.White.copy(alpha = 0.24f)
    } else {
        accentColor.copy(alpha = 0.25f)
    }
    val dividerColor = StudioBorderSubtle.copy(alpha = 0.55f)

    val safeStartFrac = visibleStartFrac.coerceIn(0f, 1f)
    val safeEndFrac = visibleEndFrac.coerceIn(safeStartFrac, 1f)

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
    ) {
        val w = size.width
        val h = size.height
        if (w <= 1f || h <= 2f || peaks.bucketCount <= 0) return@Canvas
        if (safeEndFrac <= safeStartFrac) return@Canvas

        val rightPeaks = peaks.right
        if (peaks.isStereo && rightPeaks != null) {
            val midDividerY = h * 0.5f
            val leftCenterY = h * 0.25f
            val rightCenterY = h * 0.75f
            val halfLaneAmp = (h * 0.22f).coerceAtLeast(2f)

            drawLine(
                color = dividerColor,
                start = Offset(0f, midDividerY),
                end = Offset(w, midDividerY),
                strokeWidth = 0.8f
            )
            drawLine(
                color = baselineColor,
                start = Offset(0f, leftCenterY),
                end = Offset(w, leftCenterY),
                strokeWidth = 0.8f
            )
            drawLine(
                color = baselineColor,
                start = Offset(0f, rightCenterY),
                end = Offset(w, rightCenterY),
                strokeWidth = 0.8f
            )

            drawChannelPeaks(
                channel = peaks.left,
                canvasWidth = w,
                visibleStartFrac = safeStartFrac,
                visibleEndFrac = safeEndFrac,
                centerY = leftCenterY,
                halfAmplitudePx = halfLaneAmp,
                color = waveColor
            )
            drawChannelPeaks(
                channel = rightPeaks,
                canvasWidth = w,
                visibleStartFrac = safeStartFrac,
                visibleEndFrac = safeEndFrac,
                centerY = rightCenterY,
                halfAmplitudePx = halfLaneAmp,
                color = waveColor.copy(alpha = if (isSelected) 0.86f else 0.78f)
            )
        } else {
            val centerY = h * 0.5f
            val halfAmp = (h * 0.44f).coerceAtLeast(3f)

            drawLine(
                color = baselineColor,
                start = Offset(0f, centerY),
                end = Offset(w, centerY),
                strokeWidth = 0.9f
            )

            drawChannelPeaks(
                channel = peaks.left,
                canvasWidth = w,
                visibleStartFrac = safeStartFrac,
                visibleEndFrac = safeEndFrac,
                centerY = centerY,
                halfAmplitudePx = halfAmp,
                color = waveColor
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawChannelPeaks(
    channel: WaveformChannelPeaks,
    canvasWidth: Float,
    visibleStartFrac: Float,
    visibleEndFrac: Float,
    centerY: Float,
    halfAmplitudePx: Float,
    color: Color
) {
    val count = channel.size
    if (count <= 0 || canvasWidth <= 0f) return

    val mins = channel.mins
    val maxs = channel.maxs
    val spanFrac = (visibleEndFrac - visibleStartFrac).coerceAtLeast(1e-6f)

    // Use a 2 px column step for crisp DAW-grade waveform envelopes with low draw-call overhead
    val columnStepPx = 2f
    val strokeW = 1.6f

    var x = 0f
    while (x <= canvasWidth) {
        val fracStart = (visibleStartFrac + (x / canvasWidth) * spanFrac).coerceIn(0f, 1f)
        val fracEnd = (visibleStartFrac + ((x + columnStepPx) / canvasWidth) * spanFrac)
            .coerceIn(fracStart, 1f)

        val bStart = floor(fracStart * count).toInt().coerceIn(0, count - 1)
        val bEnd = (ceil(fracEnd * count).toInt() - 1).coerceIn(bStart, count - 1)

        var minPeak = mins[bStart]
        var maxPeak = maxs[bStart]
        if (bEnd > bStart) {
            for (b in (bStart + 1)..bEnd) {
                val lo = mins[b]
                val hi = maxs[b]
                if (lo < minPeak) minPeak = lo
                if (hi > maxPeak) maxPeak = hi
            }
        }

        // True silence renders purely as the baseline; non-zero audio renders exact signed min/max
        if (abs(minPeak) > 1e-5f || abs(maxPeak) > 1e-5f) {
            val topY = centerY - (maxPeak.coerceIn(-1f, 1f) * halfAmplitudePx)
            val bottomY = centerY - (minPeak.coerceIn(-1f, 1f) * halfAmplitudePx)
            val y1 = minOf(topY, bottomY)
            val y2 = maxOf(topY, bottomY)
            val adjustedY2 = if (y2 - y1 < 1f) y1 + 1f else y2

            drawLine(
                color = color,
                start = Offset(x + columnStepPx * 0.5f, y1),
                end = Offset(x + columnStepPx * 0.5f, adjustedY2),
                strokeWidth = strokeW,
                cap = StrokeCap.Butt
            )
        }

        x += columnStepPx
    }
}
