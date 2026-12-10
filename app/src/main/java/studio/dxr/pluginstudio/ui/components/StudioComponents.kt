package studio.dxr.pluginstudio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.model.AdsrParameters
import studio.dxr.pluginstudio.model.AudioEngineStatus
import studio.dxr.pluginstudio.model.CompatibilityStatus
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.StatusSupported
import studio.dxr.pluginstudio.ui.theme.StatusSupportedBg
import studio.dxr.pluginstudio.ui.theme.StatusUnsupported
import studio.dxr.pluginstudio.ui.theme.StatusUnsupportedBg
import studio.dxr.pluginstudio.ui.theme.StatusUnverified
import studio.dxr.pluginstudio.ui.theme.StatusUnverifiedBg
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavySurface
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright

@Composable
fun StudioPanel(
    modifier: Modifier = Modifier,
    containerColor: Color = StudioNavySurface,
    borderColor: Color = StudioBorderSubtle,
    content: @Composable ColumnScope.() -> Unit
) {
    val screenConfig = LocalStudioScreenConfig.current
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = 2.dp
    ) {
        Column(
            modifier = Modifier.padding(screenConfig.panelPadding),
            content = content
        )
    }
}

@Composable
fun CompatibilityBadge(status: CompatibilityStatus, modifier: Modifier = Modifier) {
    val screenConfig = LocalStudioScreenConfig.current
    val (bg, fg) = when (status) {
        CompatibilityStatus.SUPPORTED -> StatusSupportedBg to StatusSupported
        CompatibilityStatus.RECOGNIZED -> StatusUnverifiedBg to StatusUnverified
        CompatibilityStatus.UNSUPPORTED -> StatusUnsupportedBg to StatusUnsupported
        CompatibilityStatus.NOT_TESTED -> VividViolet.copy(alpha = 0.18f) to VividVioletBright
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .border(1.dp, fg.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
            .padding(
                horizontal = screenConfig.chipHorizontalPadding,
                vertical = screenConfig.chipVerticalPadding
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(screenConfig.scaledDp(6f, minDp = 4f, maxDp = 8f))
                .clip(CircleShape)
                .background(fg)
        )
        Spacer(Modifier.width(screenConfig.scaledDp(5f, minDp = 3f, maxDp = 8f)))
        Text(
            text = status.label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            maxLines = 1
        )
    }
}

@Composable
fun EngineStatusPill(status: AudioEngineStatus, modifier: Modifier = Modifier) {
    val screenConfig = LocalStudioScreenConfig.current
    val (bg, fg) = when (status) {
        AudioEngineStatus.RUNNING -> StatusSupportedBg to StatusSupported
        AudioEngineStatus.STANDBY, AudioEngineStatus.PAUSED -> StatusUnverifiedBg to StatusUnverified
        AudioEngineStatus.FOCUS_LOST, AudioEngineStatus.ERROR -> StatusUnsupportedBg to StatusUnsupported
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .border(1.dp, fg.copy(alpha = 0.4f), RoundedCornerShape(50))
            .padding(
                horizontal = screenConfig.chipHorizontalPadding + 1.dp,
                vertical = screenConfig.chipVerticalPadding
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(screenConfig.scaledDp(6.5f, minDp = 4.5f, maxDp = 9f))
                .clip(CircleShape)
                .background(fg)
        )
        Spacer(Modifier.width(screenConfig.scaledDp(5f, minDp = 3f, maxDp = 8f)))
        Text(
            text = status.displayName.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            maxLines = 1
        )
    }
}

@Composable
fun StereoLevelMeter(
    leftLevel: Float,
    rightLevel: Float,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        MeterChannelRow(label = "L", level = leftLevel)
        MeterChannelRow(label = "R", level = rightLevel)
    }
}

@Composable
private fun MeterChannelRow(label: String, level: Float) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = StudioTextSecondary,
            modifier = Modifier.width(14.dp)
        )
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(8.dp)
        ) {
            val segments = 24
            val gap = 2.dp.toPx()
            val segWidth = (size.width - gap * (segments - 1)) / segments
            val litSegments = (level.coerceIn(0f, 1f) * segments).toInt()

            for (i in 0 until segments) {
                val x = i * (segWidth + gap)
                val activeColor = when {
                    i >= 21 -> StatusUnsupported
                    i >= 16 -> VividVioletBright
                    else -> ElectricBlueBright
                }
                val color = if (i < litSegments) activeColor else StudioBorderSubtle.copy(alpha = 0.45f)
                drawRoundRect(
                    color = color,
                    topLeft = Offset(x, 0f),
                    size = Size(segWidth, size.height),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                )
            }
        }
    }
}

@Composable
fun AdsrEnvelopeVisualizer(
    adsr: AdsrParameters,
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(screenConfig.scaledDp(68f, minDp = 42f, maxDp = 96f))
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .border(1.dp, StudioBorderSubtle, RoundedCornerShape(8.dp))
            .padding(screenConfig.scaledDp(8f, minDp = 5f, maxDp = 12f))
    ) {
        val w = size.width
        val h = size.height

        // Subtle horizontal reference grid
        for (i in 1..3) {
            val y = h * (i / 4f)
            drawLine(
                color = StudioBorderSubtle.copy(alpha = 0.35f),
                start = Offset(0f, y),
                end = Offset(w, y),
                strokeWidth = 1f
            )
        }

        val aFrac = (adsr.attackMs / 1000f).coerceIn(0.04f, 0.32f)
        val dFrac = (adsr.decayMs / 1500f).coerceIn(0.06f, 0.28f)
        val sHoldFrac = 0.22f
        val rFrac = (adsr.releaseMs / 2000f).coerceIn(0.06f, 0.32f)
        val total = aFrac + dFrac + sHoldFrac + rFrac

        val xA = (aFrac / total) * w
        val xD = ((aFrac + dFrac) / total) * w
        val xS = ((aFrac + dFrac + sHoldFrac) / total) * w
        val xR = w
        val yS = h * (1f - adsr.sustainLevel.coerceIn(0.05f, 1f))

        val fillPath = Path().apply {
            moveTo(0f, h)
            lineTo(xA, 2f)
            lineTo(xD, yS)
            lineTo(xS, yS)
            lineTo(xR, h)
            close()
        }

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(
                    VividViolet.copy(alpha = 0.42f),
                    ElectricBlue.copy(alpha = 0.08f)
                )
            )
        )

        val strokePath = Path().apply {
            moveTo(0f, h)
            lineTo(xA, 2f)
            lineTo(xD, yS)
            lineTo(xS, yS)
            lineTo(xR, h)
        }

        drawPath(
            path = strokePath,
            brush = Brush.horizontalGradient(listOf(ElectricBlueBright, VividVioletBright)),
            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
        )

        // Envelope nodes
        listOf(
            Offset(xA, 2f),
            Offset(xD, yS),
            Offset(xS, yS)
        ).forEach { pt ->
            drawCircle(color = Color.White, radius = 3.5.dp.toPx(), center = pt)
            drawCircle(color = ElectricBlue, radius = 2.dp.toPx(), center = pt)
        }
    }
}
