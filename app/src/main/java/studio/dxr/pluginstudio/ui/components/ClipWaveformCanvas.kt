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
    clipScreenX: Float,
    viewportWidthPx: Float,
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

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
    ) {
        val w = size.width
        val h = size.height
        if (w <= 1f || h <= 2f || peaks.bucketCount <= 0) return@Canvas

        // Determine visible horizontal pixel slice within this clip to skip off-screen drawing
        val visStart = if (viewportWidthPx > 0f) {
            (-clipScreenX).coerceIn(0f, w)
        } else {
            0f
        }
        val visEnd = if (viewportWidthPx > 0f) {
            (viewportWidthPx - clipScreenX).coerceIn(0f, w)
        } else {
            w
        }
        if (visEnd <= visStart) return@Canvas

        val rightPeaks = peaks.right
        if (peaks.isStereo && rightPeaks != null) {
            val midDividerY = h * 0.5f
            val leftCenterY = h * 0.25f
            val rightCenterY = h * 0.75f
            val halfLaneAmp = (h * 0.22f).coerceAtLeast(2f)

            // Center divider & per-channel zero-dB baselines
            drawLine(
                color = dividerColor,
                start = Offset(visStart, midDividerY),
                end = Offset(visEnd, midDividerY),
                strokeWidth = 0.8f
            )
            drawLine(
                color = baselineColor,
                start = Offset(visStart, leftCenterY),
                end = Offset(visEnd, leftCenterY),
                strokeWidth = 0.8f
            )
            drawLine(
                color = baselineColor,
                start = Offset(visStart, rightCenterY),
                end = Offset(visEnd, rightCenterY),
                strokeWidth = 0.8f
            )

            drawChannelPeaks(
                channel = peaks.left,
                totalClipWidth = w,
                visStartX = visStart,
                visEndX = visEnd,
                centerY = leftCenterY,
                halfAmplitudePx = halfLaneAmp,
                color = waveColor
            )
            drawChannelPeaks(
                channel = rightPeaks,
                totalClipWidth = w,
                visStartX = visStart,
                visEndX = visEnd,
                centerY = rightCenterY,
                halfAmplitudePx = halfLaneAmp,
                color = waveColor.copy(alpha = if (isSelected) 0.86f else 0.78f)
            )
        } else {
            val centerY = h * 0.5f
            val halfAmp = (h * 0.44f).coerceAtLeast(3f)

            drawLine(
                color = baselineColor,
                start = Offset(visStart, centerY),
                end = Offset(visEnd, centerY),
                strokeWidth = 0.9f
            )

            drawChannelPeaks(
                channel = peaks.left,
                totalClipWidth = w,
                visStartX = visStart,
                visEndX = visEnd,
                centerY = centerY,
                halfAmplitudePx = halfAmp,
                color = waveColor
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawChannelPeaks(
    channel: WaveformChannelPeaks,
    totalClipWidth: Float,
    visStartX: Float,
    visEndX: Float,
    centerY: Float,
    halfAmplitudePx: Float,
    color: Color
) {
    val count = channel.size
    if (count <= 0 || totalClipWidth <= 0f) return

    val mins = channel.mins
    val maxs = channel.maxs

    // Use a 2 px column step for crisp DAW-grade bars with low draw-call overhead
    val columnStepPx = 2f
    val strokeW = 1.6f
    val startCol = (floor(visStartX / columnStepPx) * columnStepPx).coerceAtLeast(0f)

    var x = startCol
    while (x <= visEndX) {
        val fracStart = (x / totalClipWidth).coerceIn(0f, 1f)
        val fracEnd = ((x + columnStepPx) / totalClipWidth).coerceIn(0f, 1f)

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
            // Guarantee faint non-zero audio (e.g. near-silence) remains subtly visible (1px)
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
