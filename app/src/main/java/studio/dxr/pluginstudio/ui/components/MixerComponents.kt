package studio.dxr.pluginstudio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.audio.MixerChannelConfig
import studio.dxr.pluginstudio.audio.MixerMeterSnapshot
import studio.dxr.pluginstudio.audio.ParametricEqConfig
import studio.dxr.pluginstudio.audio.ThreeBandParametricEq
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.StatusSupported
import studio.dxr.pluginstudio.ui.theme.StatusSupportedBg
import studio.dxr.pluginstudio.ui.theme.StatusUnsupported
import studio.dxr.pluginstudio.ui.theme.StatusUnsupportedBg
import studio.dxr.pluginstudio.ui.theme.StatusUnverified
import studio.dxr.pluginstudio.ui.theme.StatusUnverifiedBg
import studio.dxr.pluginstudio.ui.theme.StudioBorderStrong
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyContainer
import studio.dxr.pluginstudio.ui.theme.StudioNavyDeep
import studio.dxr.pluginstudio.ui.theme.StudioNavySurface
import studio.dxr.pluginstudio.ui.theme.StudioObsidian
import studio.dxr.pluginstudio.ui.theme.StudioTextMuted
import studio.dxr.pluginstudio.ui.theme.StudioTextPrimary
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow

/**
 * Dual Input (Pre-DSP Bus) & Output (Post-Master) Stereo Meter Rack with latching Peak Clipping indicator.
 */
@Composable
fun InputOutputMeterRack(
    meters: MixerMeterSnapshot,
    isEngineRunning: Boolean,
    onResetClip: () -> Unit,
    modifier: Modifier = Modifier
) {
    val anyClip = meters.clipLatchedLeft || meters.clipLatchedRight
    val maxPeakDb = maxOf(meters.maxHeldDbLeft, meters.maxHeldDbRight)

    StudioPanel(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "INPUT / OUTPUT METERS",
                style = MaterialTheme.typography.labelMedium,
                color = ElectricBlueBright
            )

            // Latching Peak Clipping Indicator (tappable to reset clip latch & peak hold)
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (anyClip) StatusUnsupportedBg else StudioObsidian)
                    .border(
                        1.dp,
                        if (anyClip) StatusUnsupported else StudioBorderSubtle,
                        RoundedCornerShape(8.dp)
                    )
                    .clickable(onClick = onResetClip)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .testTag("mixer_clip_indicator"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (anyClip) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = "Peak clipping detected",
                        tint = StatusUnsupported,
                        modifier = Modifier.size(13.dp)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (isEngineRunning) StatusSupported else StudioBorderStrong)
                    )
                }
                Text(
                    text = if (anyClip) {
                        "CLIP (${meters.clipCount}) · RESET"
                    } else {
                        "PEAK ${formatDb(maxPeakDb)}"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (anyClip) StatusUnsupported else StudioTextSecondary,
                    fontWeight = if (anyClip) FontWeight.Bold else FontWeight.Medium
                )
                Icon(
                    imageVector = Icons.Filled.RestartAlt,
                    contentDescription = "Reset peak hold and clip indicator",
                    tint = if (anyClip) StatusUnsupported else StudioTextMuted,
                    modifier = Modifier.size(13.dp)
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // Input Meter (Pre-Master Bus)
        MeterSectionBlock(
            title = "INPUT BUS (PRE-FX)",
            leftLevel = if (isEngineRunning) meters.inputPeakLeft else 0f,
            rightLevel = if (isEngineRunning) meters.inputPeakRight else 0f,
            leftDb = if (isEngineRunning) meters.inputDbLeft else -60f,
            rightDb = if (isEngineRunning) meters.inputDbRight else -60f,
            clipLeft = false,
            clipRight = false,
            accentColor = ElectricBlueBright
        )

        Spacer(Modifier.height(10.dp))

        // Output Meter (Post-Master DSP)
        MeterSectionBlock(
            title = "MASTER OUTPUT (POST-EQ)",
            leftLevel = if (isEngineRunning) meters.outputPeakLeft else 0f,
            rightLevel = if (isEngineRunning) meters.outputPeakRight else 0f,
            leftDb = if (isEngineRunning) meters.outputDbLeft else -60f,
            rightDb = if (isEngineRunning) meters.outputDbRight else -60f,
            clipLeft = meters.clipLatchedLeft,
            clipRight = meters.clipLatchedRight,
            accentColor = VividVioletBright
        )
    }
}

@Composable
private fun MeterSectionBlock(
    title: String,
    leftLevel: Float,
    rightLevel: Float,
    leftDb: Float,
    rightDb: Float,
    clipLeft: Boolean,
    clipRight: Boolean,
    accentColor: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = title, style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary)
            Text(
                text = "L ${formatDb(leftDb)}  |  R ${formatDb(rightDb)}",
                style = MaterialTheme.typography.labelSmall,
                color = if (clipLeft || clipRight) StatusUnsupported else accentColor
            )
        }
        SegmentedMeterRow(channel = "L", level = leftLevel, isClipped = clipLeft)
        SegmentedMeterRow(channel = "R", level = rightLevel, isClipped = clipRight)
    }
}

@Composable
private fun SegmentedMeterRow(
    channel: String,
    level: Float,
    isClipped: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = channel,
            style = MaterialTheme.typography.labelSmall,
            color = StudioTextSecondary,
            modifier = Modifier.width(12.dp)
        )
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(9.dp)
        ) {
            val segments = 28
            val gap = 2.dp.toPx()
            val segW = (size.width - gap * (segments - 1)) / segments
            val lit = (level.coerceIn(0f, 1f) * segments).toInt()

            for (i in 0 until segments) {
                val x = i * (segW + gap)
                val activeColor = when {
                    i >= 25 -> StatusUnsupported
                    i >= 21 -> StatusUnverified
                    i >= 15 -> VividVioletBright
                    else -> ElectricBlueBright
                }
                val color = if (i < lit) activeColor else StudioBorderSubtle.copy(alpha = 0.42f)
                drawRoundRect(
                    color = color,
                    topLeft = Offset(x, 0f),
                    size = Size(segW, size.height),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                )
            }
        }
        // Per-channel red clip LED
        Box(
            modifier = Modifier
                .size(9.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(if (isClipped) StatusUnsupported else StudioObsidian)
                .border(1.dp, if (isClipped) StatusUnsupported else StudioBorderSubtle, RoundedCornerShape(2.dp))
        )
    }
}

/**
 * Real-time mathematical frequency-response visualizer for the 3-Band RBJ Biquad Parametric EQ.
 */
@Composable
fun ParametricEqResponseCanvas(
    config: ParametricEqConfig,
    sampleRate: Int,
    modifier: Modifier = Modifier
) {
    // Precompute 64 log-spaced points from 20 Hz to 20 kHz using exact biquad magnitude response
    val curveDb = remember(config, sampleRate) {
        val points = 64
        val minLog = ln(20.0)
        val maxLog = ln(20000.0)
        FloatArray(points) { i ->
            val t = i.toDouble() / (points - 1)
            val freq = kotlin.math.exp(minLog + t * (maxLog - minLog))
            ThreeBandParametricEq.computeCurveDb(config, freq, sampleRate).coerceIn(-14f, 14f)
        }
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(96.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(StudioObsidian)
            .border(1.dp, if (config.enabled) ElectricBlue.copy(alpha = 0.45f) else StudioBorderSubtle, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 8.dp)
            .testTag("mixer_eq_curve_canvas")
    ) {
        val w = size.width
        val h = size.height
        val midY = h / 2f

        // Horizontal dB grid (+6, 0, -6 dB)
        listOf(0.25f, 0.5f, 0.75f).forEachIndexed { idx, frac ->
            val y = h * frac
            drawLine(
                color = if (idx == 1) StudioBorderStrong else StudioBorderSubtle.copy(alpha = 0.4f),
                start = Offset(0f, y),
                end = Offset(w, y),
                strokeWidth = if (idx == 1) 1.2.dp.toPx() else 1f
            )
        }

        // Logarithmic vertical frequency guides (100Hz, 1kHz, 10kHz)
        val minLog = ln(20.0)
        val maxLog = ln(20000.0)
        listOf(100.0, 1000.0, 10000.0).forEach { freq ->
            val x = (((ln(freq) - minLog) / (maxLog - minLog)) * w).toFloat()
            drawLine(
                color = StudioBorderSubtle.copy(alpha = 0.35f),
                start = Offset(x, 0f),
                end = Offset(x, h),
                strokeWidth = 1f
            )
        }

        val strokePath = Path()
        val fillPath = Path()
        val maxDbRange = 14f

        for (i in curveDb.indices) {
            val x = (i.toFloat() / (curveDb.size - 1)) * w
            val y = midY - (curveDb[i] / maxDbRange) * (h * 0.46f)
            if (i == 0) {
                strokePath.moveTo(x, y)
                fillPath.moveTo(x, midY)
                fillPath.lineTo(x, y)
            } else {
                strokePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(w, midY)
        fillPath.close()

        if (config.enabled) {
            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        VividViolet.copy(alpha = 0.34f),
                        ElectricBlue.copy(alpha = 0.14f)
                    )
                )
            )
            drawPath(
                path = strokePath,
                brush = Brush.horizontalGradient(listOf(ElectricBlueBright, VividVioletBright)),
                style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
            )
        } else {
            drawPath(
                path = strokePath,
                color = StudioTextMuted.copy(alpha = 0.55f),
                style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
            )
        }

        // Band center frequency handles (Low, Mid, High)
        val bands = listOf(
            config.lowBand to ElectricBlueBright,
            config.midBand to VividVioletBright,
            config.highBand to ElectricBlue
        )
        bands.forEach { (band, color) ->
            val bx = (((ln(band.frequencyHz.toDouble().coerceIn(20.0, 20000.0)) - minLog) / (maxLog - minLog)) * w).toFloat()
            val by = if (config.enabled) {
                midY - (band.gainDb.coerceIn(-12f, 12f) / maxDbRange) * (h * 0.46f)
            } else {
                midY
            }
            val dotColor = if (config.enabled) color else StudioTextMuted
            drawCircle(color = Color.White, radius = 4.dp.toPx(), center = Offset(bx, by))
            drawCircle(color = dotColor, radius = 2.5.dp.toPx(), center = Offset(bx, by))
        }
    }
}

/**
 * Reusable Mixer Channel Strip supporting Volume, Digital Gain (dB), Stereo Balance, Mute, Solo,
 * live channel peak meter, and clear DSP connection state.
 */
@Composable
fun MixerChannelStripCard(
    channel: MixerChannelConfig,
    peakLevel: Float,
    anySoloActive: Boolean,
    isEngineRunning: Boolean,
    subtitle: String,
    onVolumeChange: (Float) -> Unit,
    onGainDbChange: (Float) -> Unit,
    onBalanceChange: (Float) -> Unit,
    onToggleMute: () -> Unit,
    onToggleSolo: () -> Unit,
    modifier: Modifier = Modifier
) {
    val functional = channel.isConnectedToDsp && isEngineRunning
    val isSilencedByOtherSolo = anySoloActive && !channel.soloed

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (channel.isConnectedToDsp) 1f else 0.62f)
            .testTag("mixer_strip_${channel.id}"),
        shape = RoundedCornerShape(12.dp),
        color = StudioNavyContainer,
        border = BorderStroke(
            1.dp,
            when {
                !channel.isConnectedToDsp -> StudioBorderSubtle
                channel.soloed -> StatusUnverified.copy(alpha = 0.8f)
                channel.muted -> StatusUnsupported.copy(alpha = 0.6f)
                else -> StudioBorderStrong.copy(alpha = 0.7f)
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = channel.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = StudioTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                ModuleLinkBadge(
                    state = when {
                        !channel.isConnectedToDsp -> ControlEngineLinkState.AWAITING_ENGINE
                        isEngineRunning -> ControlEngineLinkState.DSP_LIVE
                        else -> ControlEngineLinkState.ENGINE_DISCONNECTED
                    }
                )
            }

            // Channel Meter + Mute / Solo Hardware Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Live channel level bar
                Canvas(
                    modifier = Modifier
                        .weight(1f)
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(StudioObsidian)
                ) {
                    val litW = size.width * (if (functional) peakLevel.coerceIn(0f, 1f) else 0f)
                    if (litW > 1f) {
                        drawRoundRect(
                            brush = Brush.horizontalGradient(listOf(ElectricBlue, ElectricBlueBright, VividVioletBright)),
                            size = Size(litW, size.height),
                            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                        )
                    }
                }

                // Mute button
                ChannelToggleButton(
                    label = "M",
                    active = channel.muted,
                    enabled = channel.isConnectedToDsp,
                    activeBg = StatusUnsupportedBg,
                    activeFg = StatusUnsupported,
                    onClick = onToggleMute,
                    testTag = "mixer_mute_${channel.id}"
                )

                // Solo button
                ChannelToggleButton(
                    label = "S",
                    active = channel.soloed,
                    enabled = channel.isConnectedToDsp,
                    activeBg = StatusUnverifiedBg,
                    activeFg = StatusUnverified,
                    onClick = onToggleSolo,
                    testTag = "mixer_solo_${channel.id}"
                )
            }

            if (channel.isConnectedToDsp && (channel.muted || isSilencedByOtherSolo)) {
                Text(
                    text = if (channel.muted) "Muted in DSP bus" else "Silenced by Solo on another bus",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (channel.muted) StatusUnsupported else StatusUnverified
                )
            }

            // Digital Trim Gain + Stereo Balance + Fader
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                StudioRotaryKnob(
                    label = "Gain",
                    valueText = String.format(Locale.US, "%+.1fdB", channel.gainDb),
                    value = channel.gainDb,
                    valueRange = -24f..12f,
                    defaultValue = 0f,
                    accentColor = VividVioletBright,
                    onValueChange = onGainDbChange,
                    bipolar = true,
                    enabled = functional,
                    knobSize = 46.dp,
                    testTag = "mixer_gain_${channel.id}"
                )
                val balText = when {
                    channel.balance < -0.04f -> "L ${(-channel.balance * 100).toInt()}"
                    channel.balance > 0.04f -> "R ${(channel.balance * 100).toInt()}"
                    else -> "C"
                }
                StudioRotaryKnob(
                    label = "Balance",
                    valueText = balText,
                    value = channel.balance,
                    valueRange = -1f..1f,
                    defaultValue = 0f,
                    accentColor = ElectricBlueBright,
                    onValueChange = onBalanceChange,
                    bipolar = true,
                    enabled = functional,
                    knobSize = 46.dp,
                    testTag = "mixer_balance_${channel.id}"
                )
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("FADER", style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary)
                        Text(
                            text = "${(channel.volume * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (functional) ElectricBlueBright else StudioTextMuted
                        )
                    }
                    Slider(
                        value = channel.volume,
                        onValueChange = onVolumeChange,
                        enabled = functional,
                        valueRange = 0f..1f,
                        modifier = Modifier.testTag("mixer_fader_${channel.id}"),
                        colors = SliderDefaults.colors(
                            thumbColor = ElectricBlueBright,
                            activeTrackColor = ElectricBlue,
                            inactiveTrackColor = StudioBorderSubtle
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun ChannelToggleButton(
    label: String,
    active: Boolean,
    enabled: Boolean,
    activeBg: Color,
    activeFg: Color,
    onClick: () -> Unit,
    testTag: String
) {
    Surface(
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(testTag),
        shape = RoundedCornerShape(8.dp),
        color = if (active) activeBg else StudioNavySurface,
        border = BorderStroke(1.dp, if (active) activeFg else StudioBorderSubtle)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (active) activeFg else StudioTextSecondary,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

fun formatDb(db: Float): String {
    return if (db <= -59.5f) "-∞ dB" else String.format(Locale.US, "%+.1f dB", db)
}
