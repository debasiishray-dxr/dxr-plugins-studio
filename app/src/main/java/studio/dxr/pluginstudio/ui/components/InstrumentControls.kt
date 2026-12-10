package studio.dxr.pluginstudio.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import studio.dxr.pluginstudio.model.InstrumentLoadStatus
import studio.dxr.pluginstudio.model.MidiActivitySignal
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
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
import studio.dxr.pluginstudio.ui.theme.StudioNavyElevated
import studio.dxr.pluginstudio.ui.theme.StudioNavySurface
import studio.dxr.pluginstudio.ui.theme.StudioObsidian
import studio.dxr.pluginstudio.ui.theme.StudioTextMuted
import studio.dxr.pluginstudio.ui.theme.StudioTextPrimary
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import studio.dxr.pluginstudio.ui.theme.VividVioletContainer
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class ControlEngineLinkState {
    DSP_LIVE,
    ENGINE_DISCONNECTED,
    AWAITING_ENGINE
}

/**
 * Reusable pill clearly distinguishing live DSP controls from controls disconnected or awaiting engine integration.
 */
@Composable
fun ModuleLinkBadge(
    state: ControlEngineLinkState,
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    val (bg, fg, label) = when (state) {
        ControlEngineLinkState.DSP_LIVE -> Triple(StatusSupportedBg, StatusSupported, "DSP LIVE")
        ControlEngineLinkState.ENGINE_DISCONNECTED -> Triple(StatusUnverifiedBg, StatusUnverified, "ENGINE PAUSED")
        ControlEngineLinkState.AWAITING_ENGINE -> Triple(StudioNavyElevated, StudioTextMuted, "AWAITING ENGINE")
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .border(1.dp, fg.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
            .padding(horizontal = screenConfig.chipHorizontalPadding, vertical = (screenConfig.chipVerticalPadding - 1.dp).coerceAtLeast(1.5.dp)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        if (state == ControlEngineLinkState.AWAITING_ENGINE) {
            Icon(
                imageVector = Icons.Filled.Lock,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(10.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(fg)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            maxLines = 1
        )
    }
}

/**
 * Reusable instrument loading & audio-engine readiness status badge.
 */
@Composable
fun InstrumentLoadStatusPill(
    status: InstrumentLoadStatus,
    detail: String?,
    onStartEngineClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val (bg, fg) = when (status) {
        InstrumentLoadStatus.READY -> StatusSupportedBg to StatusSupported
        InstrumentLoadStatus.LOADING -> ElectricBlueContainer to ElectricBlueBright
        InstrumentLoadStatus.NO_SAMPLE -> StatusUnverifiedBg to StatusUnverified
        InstrumentLoadStatus.ENGINE_PAUSED -> StatusUnverifiedBg to StatusUnverified
        InstrumentLoadStatus.ERROR -> StatusUnsupportedBg to StatusUnsupported
    }

    val clickableMod = if (status == InstrumentLoadStatus.ENGINE_PAUSED && onStartEngineClick != null) {
        Modifier.clickable(onClick = onStartEngineClick)
    } else {
        Modifier
    }

    val screenConfig = LocalStudioScreenConfig.current
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(7.dp))
            .background(bg)
            .border(1.dp, fg.copy(alpha = 0.45f), RoundedCornerShape(7.dp))
            .then(clickableMod)
            .padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding)
            .testTag("instrument_load_status_pill"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing)
    ) {
        when (status) {
            InstrumentLoadStatus.LOADING -> CircularProgressIndicator(
                modifier = Modifier.size(11.dp),
                strokeWidth = 1.8.dp,
                color = fg
            )
            InstrumentLoadStatus.ENGINE_PAUSED -> Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = "Start audio engine",
                tint = fg,
                modifier = Modifier.size(13.dp)
            )
            else -> Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(fg)
            )
        }
        Text(
            text = if (!detail.isNullOrBlank()) "${status.label} · $detail" else status.label,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Reusable real-time MIDI Activity LED + live event readout + polyphonic voice counter.
 */
@Composable
fun MidiActivityIndicator(
    signal: MidiActivitySignal,
    activeVoices: Int,
    maxVoices: Int = 12,
    connectedExternalCount: Int = 0,
    modifier: Modifier = Modifier
) {
    var isFlashing by remember { mutableStateOf(false) }

    LaunchedEffect(signal.timestampMs) {
        if (signal.timestampMs > 0L) {
            isFlashing = true
            delay(220L)
            isFlashing = false
        }
    }

    val ledColor by animateColorAsState(
        targetValue = when {
            isFlashing && signal.isExternal -> VividVioletBright
            isFlashing -> ElectricBlueBright
            activeVoices > 0 -> StatusSupported
            else -> StudioBorderStrong
        },
        animationSpec = tween(durationMillis = 120),
        label = "midi_led_color"
    )

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(StudioObsidian)
            .border(1.dp, if (isFlashing) ledColor.copy(alpha = 0.7f) else StudioBorderSubtle, RoundedCornerShape(8.dp))
            .padding(horizontal = 9.dp, vertical = 5.dp)
            .testTag("midi_activity_indicator"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        // LED dot with soft outer ring when pulsing
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(12.dp)) {
            if (isFlashing || activeVoices > 0) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(ledColor.copy(alpha = 0.28f))
                )
            }
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(ledColor)
            )
        }

        Text(
            text = "MIDI",
            style = MaterialTheme.typography.labelSmall,
            color = if (isFlashing) ledColor else StudioTextSecondary,
            fontWeight = FontWeight.Bold
        )

        Text(
            text = signal.summary,
            style = MaterialTheme.typography.labelSmall,
            color = if (isFlashing) StudioTextPrimary else StudioTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )

        Box(
            modifier = Modifier
                .width(1.dp)
                .height(12.dp)
                .background(StudioBorderSubtle)
        )

        Text(
            text = "VOX $activeVoices/$maxVoices",
            style = MaterialTheme.typography.labelSmall,
            color = if (activeVoices > 0) ElectricBlueBright else StudioTextMuted,
            maxLines = 1
        )

        if (connectedExternalCount > 0) {
            Text(
                text = "USB:$connectedExternalCount",
                style = MaterialTheme.typography.labelSmall,
                color = VividVioletBright,
                maxLines = 1
            )
        }
    }
}

/**
 * Desktop synth LCD header bar with prev/next preset stepping, modified badge, browser toggle, and save preset button.
 */
@Composable
fun PresetLcdRackBar(
    instrumentName: String,
    instrumentCategory: String,
    presetName: String,
    isModified: Boolean,
    onPrevPreset: () -> Unit,
    onNextPreset: () -> Unit,
    onOpenBrowser: () -> Unit,
    onSavePreset: () -> Unit,
    onResetPreset: () -> Unit,
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    val rackBtnSize = screenConfig.scaledDp(36f, minDp = 30f, maxDp = 44f)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = StudioNavyDeep,
        border = BorderStroke(1.dp, StudioBorderStrong.copy(alpha = 0.8f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = screenConfig.toolbarHorizontalPadding, vertical = screenConfig.toolbarVerticalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            IconButton(
                onClick = onPrevPreset,
                modifier = Modifier
                    .size(rackBtnSize)
                    .testTag("preset_prev_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.ChevronLeft,
                    contentDescription = "Previous preset",
                    tint = ElectricBlueBright,
                    modifier = Modifier.size(screenConfig.iconSize)
                )
            }

            // Recessed LCD Display Screen
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(StudioObsidian, StudioNavySurface)
                        )
                    )
                    .border(1.dp, ElectricBlue.copy(alpha = 0.38f), RoundedCornerShape(8.dp))
                    .clickable(onClick = onOpenBrowser)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .testTag("preset_lcd_display")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "$instrumentCategory · $instrumentName".uppercase(Locale.US),
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (isModified) {
                        Text(
                            text = "EDITED",
                            style = MaterialTheme.typography.labelSmall,
                            color = StatusUnverified,
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                }
                Text(
                    text = if (isModified) "$presetName *" else presetName,
                    style = MaterialTheme.typography.titleMedium,
                    color = ElectricBlueBright,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(
                onClick = onNextPreset,
                modifier = Modifier
                    .size(rackBtnSize)
                    .testTag("preset_next_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = "Next preset",
                    tint = ElectricBlueBright,
                    modifier = Modifier.size(screenConfig.iconSize)
                )
            }

            if (isModified) {
                IconButton(
                    onClick = onResetPreset,
                    modifier = Modifier
                        .size(rackBtnSize)
                        .testTag("preset_reset_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Revert preset edits",
                        tint = StatusUnverified,
                        modifier = Modifier.size(screenConfig.iconSize)
                    )
                }
            }

            IconButton(
                onClick = onOpenBrowser,
                modifier = Modifier
                    .size(rackBtnSize)
                    .testTag("preset_browser_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.FolderOpen,
                    contentDescription = "Open instrument and preset browser",
                    tint = StudioTextPrimary,
                    modifier = Modifier.size(screenConfig.iconSize)
                )
            }

            IconButton(
                onClick = onSavePreset,
                modifier = Modifier
                    .size(rackBtnSize)
                    .clip(RoundedCornerShape(8.dp))
                    .background(VividVioletContainer)
                    .border(1.dp, VividViolet.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                    .testTag("instruments_save_preset_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Save,
                    contentDescription = "Save current preset",
                    tint = VividVioletBright,
                    modifier = Modifier.size(screenConfig.iconSize)
                )
            }
        }
    }
}

/**
 * Reusable desktop-DAW style rotary encoder knob with vertical drag control,
 * double-tap reset to default, glowing value arc, and clear enabled/disabled states.
 */
@Composable
fun StudioRotaryKnob(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    defaultValue: Float,
    accentColor: Color,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    bipolar: Boolean = false,
    enabled: Boolean = true,
    knobSize: Dp = LocalStudioScreenConfig.current.mixerMasterKnobSize,
    testTag: String = ""
) {
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val normalized = ((value - valueRange.start) / span).coerceIn(0f, 1f)

    val latestValue by rememberUpdatedState(value)
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestEnabled by rememberUpdatedState(enabled)

    Column(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.48f)
            .then(if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(knobSize)
                .pointerInput(valueRange, enabled) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (latestEnabled) latestOnChange(defaultValue)
                        }
                    )
                }
                .pointerInput(valueRange, enabled) {
                    var dragStartNormalized = 0f
                    var dragAccum = 0f
                    detectDragGestures(
                        onDragStart = {
                            dragStartNormalized = ((latestValue - valueRange.start) / span).coerceIn(0f, 1f)
                            dragAccum = 0f
                        },
                        onDrag = { change, dragAmount ->
                            if (!latestEnabled) return@detectDragGestures
                            change.consume()
                            // Vertical drag up increases value; subtle horizontal drag also assists
                            dragAccum += (-dragAmount.y + dragAmount.x * 0.35f) / 180f
                            val nextNorm = (dragStartNormalized + dragAccum).coerceIn(0f, 1f)
                            latestOnChange(valueRange.start + nextNorm * span)
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val strokeW = 4.dp.toPx()
                val arcInset = strokeW / 2f + 2.dp.toPx()
                val arcSize = Size(size.width - arcInset * 2f, size.height - arcInset * 2f)
                val arcTopLeft = Offset(arcInset, arcInset)
                val startAngle = 135f
                val totalSweep = 270f

                // Track background arc
                drawArc(
                    color = StudioBorderSubtle.copy(alpha = 0.7f),
                    startAngle = startAngle,
                    sweepAngle = totalSweep,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = strokeW, cap = StrokeCap.Round)
                )

                // Active glow arc
                val activeColor = if (enabled) accentColor else StudioTextMuted
                if (bipolar) {
                    val centerAngle = 270f
                    val sweep = (normalized - 0.5f) * totalSweep
                    if (kotlin.math.abs(sweep) > 1f) {
                        drawArc(
                            color = activeColor,
                            startAngle = centerAngle,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = arcTopLeft,
                            size = arcSize,
                            style = Stroke(width = strokeW, cap = StrokeCap.Round)
                        )
                    }
                } else {
                    val sweep = normalized * totalSweep
                    if (sweep > 1f) {
                        drawArc(
                            color = activeColor,
                            startAngle = startAngle,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = arcTopLeft,
                            size = arcSize,
                            style = Stroke(width = strokeW, cap = StrokeCap.Round)
                        )
                    }
                }

                // Metallic machined knob cap
                val capRadius = (size.minDimension / 2f) - 9.dp.toPx()
                val center = Offset(size.width / 2f, size.height / 2f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(StudioNavyElevated, StudioNavyDeep, StudioObsidian),
                        center = Offset(center.x - capRadius * 0.25f, center.y - capRadius * 0.25f),
                        radius = capRadius * 1.45f
                    ),
                    radius = capRadius,
                    center = center
                )
                drawCircle(
                    color = if (enabled) StudioBorderStrong else StudioBorderSubtle,
                    radius = capRadius,
                    center = center,
                    style = Stroke(width = 1.2.dp.toPx())
                )

                // Pointer notch line on knob cap
                val angleRad = ((startAngle + normalized * totalSweep) * PI / 180.0)
                val innerR = capRadius * 0.28f
                val outerR = capRadius * 0.86f
                val pStart = Offset(
                    center.x + (cos(angleRad) * innerR).toFloat(),
                    center.y + (sin(angleRad) * innerR).toFloat()
                )
                val pEnd = Offset(
                    center.x + (cos(angleRad) * outerR).toFloat(),
                    center.y + (sin(angleRad) * outerR).toFloat()
                )
                drawLine(
                    color = if (enabled) Color.White else StudioTextMuted,
                    start = pStart,
                    end = pEnd,
                    strokeWidth = 2.4.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }

        Spacer(Modifier.height(2.dp))
        Text(
            text = label.uppercase(Locale.US),
            style = MaterialTheme.typography.labelSmall,
            color = StudioTextSecondary,
            maxLines = 1,
            textAlign = TextAlign.Center
        )
        Text(
            text = valueText,
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) StudioTextPrimary else StudioTextMuted,
            maxLines = 1,
            textAlign = TextAlign.Center
        )
    }
}

/**
 * Reusable Pitch Bend (spring-return ±2 semitones) & Modulation Wheel (CC#1 latching 0..100%)
 * inspired by hardware synthesizers and desktop DAW virtual instruments.
 */
@Composable
fun PitchModWheelRack(
    pitchBend: Float,
    modWheel: Float,
    enabled: Boolean,
    onPitchBendChange: (Float) -> Unit,
    onModWheelChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    wheelHeight: Dp = 128.dp
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(StudioNavyDeep)
            .border(1.dp, StudioBorderSubtle, RoundedCornerShape(10.dp))
            .padding(horizontal = 6.dp, vertical = 6.dp)
            .alpha(if (enabled) 1f else 0.55f),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SynthWheelControl(
            label = "PITCH",
            valueText = String.format(Locale.US, "%+.1fst", pitchBend * 2f),
            normalizedPosition = ((pitchBend + 1f) / 2f).coerceIn(0f, 1f),
            isSpringCenter = true,
            accentColor = ElectricBlueBright,
            enabled = enabled,
            wheelHeight = wheelHeight,
            onNormalizedChange = { norm -> onPitchBendChange((norm * 2f - 1f).coerceIn(-1f, 1f)) },
            onRelease = { onPitchBendChange(0f) },
            testTag = "instrument_pitch_wheel"
        )
        SynthWheelControl(
            label = "MOD",
            valueText = "${(modWheel * 100).toInt()}%",
            normalizedPosition = modWheel.coerceIn(0f, 1f),
            isSpringCenter = false,
            accentColor = VividVioletBright,
            enabled = enabled,
            wheelHeight = wheelHeight,
            onNormalizedChange = { norm -> onModWheelChange(norm.coerceIn(0f, 1f)) },
            onRelease = null,
            testTag = "instrument_mod_wheel"
        )
    }
}

@Composable
private fun SynthWheelControl(
    label: String,
    valueText: String,
    normalizedPosition: Float,
    isSpringCenter: Boolean,
    accentColor: Color,
    enabled: Boolean,
    wheelHeight: Dp,
    onNormalizedChange: (Float) -> Unit,
    onRelease: (() -> Unit)?,
    testTag: String
) {
    val latestOnChange by rememberUpdatedState(onNormalizedChange)
    val latestOnRelease by rememberUpdatedState(onRelease)
    val latestEnabled by rememberUpdatedState(enabled)

    var isDragging by remember { mutableStateOf(false) }
    var targetPos by remember { mutableFloatStateOf(normalizedPosition) }
    LaunchedEffect(normalizedPosition, isDragging) {
        if (!isDragging) targetPos = normalizedPosition
    }

    val animatedPos by animateFloatAsState(
        targetValue = if (isDragging) normalizedPosition else targetPos,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 500f),
        label = "wheel_spring_$label"
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(46.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = StudioTextSecondary,
            maxLines = 1
        )
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .width(34.dp)
                .height(wheelHeight)
                .clip(RoundedCornerShape(8.dp))
                .background(StudioObsidian)
                .border(1.dp, StudioBorderStrong, RoundedCornerShape(8.dp))
                .testTag(testTag)
                .pointerInput(enabled) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            if (!latestEnabled) return@detectDragGestures
                            isDragging = true
                            val norm = (1f - (offset.y / size.height.coerceAtLeast(1))).coerceIn(0f, 1f)
                            targetPos = norm
                            latestOnChange(norm)
                        },
                        onDragEnd = {
                            isDragging = false
                            if (latestOnRelease != null) {
                                targetPos = 0.5f
                                latestOnRelease?.invoke()
                            }
                        },
                        onDragCancel = {
                            isDragging = false
                            if (latestOnRelease != null) {
                                targetPos = 0.5f
                                latestOnRelease?.invoke()
                            }
                        },
                        onDrag = { change, _ ->
                            if (!latestEnabled) return@detectDragGestures
                            change.consume()
                            val norm = (1f - (change.position.y / size.height.coerceAtLeast(1))).coerceIn(0f, 1f)
                            targetPos = norm
                            latestOnChange(norm)
                        }
                    )
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize().padding(3.dp)) {
                val w = size.width
                val h = size.height

                // Wheel cylinder shading
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            StudioObsidian,
                            StudioNavyElevated,
                            StudioNavyContainer,
                            StudioNavyElevated,
                            StudioObsidian
                        )
                    ),
                    cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx())
                )

                // Subtle knurled grip ribs
                val ribCount = 11
                for (i in 1 until ribCount) {
                    val y = h * (i.toFloat() / ribCount)
                    drawLine(
                        color = StudioBorderSubtle.copy(alpha = 0.45f),
                        start = Offset(4.dp.toPx(), y),
                        end = Offset(w - 4.dp.toPx(), y),
                        strokeWidth = 1.dp.toPx()
                    )
                }

                // Active illumination track along the wheel
                val thumbY = (1f - animatedPos.coerceIn(0f, 1f)) * (h - 14.dp.toPx()) + 7.dp.toPx()
                if (isSpringCenter) {
                    val midY = h / 2f
                    val topY = minOf(midY, thumbY)
                    val barH = kotlin.math.abs(thumbY - midY)
                    if (barH > 1f) {
                        drawRoundRect(
                            color = accentColor.copy(alpha = 0.45f),
                            topLeft = Offset(2.dp.toPx(), topY),
                            size = Size(w - 4.dp.toPx(), barH),
                            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                        )
                    }
                    // Center detent tick
                    drawLine(
                        color = StudioTextMuted.copy(alpha = 0.6f),
                        start = Offset(1.dp.toPx(), midY),
                        end = Offset(w - 1.dp.toPx(), midY),
                        strokeWidth = 1.dp.toPx()
                    )
                } else {
                    val fillH = (h - thumbY).coerceAtLeast(0f)
                    if (fillH > 1f) {
                        drawRoundRect(
                            color = accentColor.copy(alpha = 0.42f),
                            topLeft = Offset(2.dp.toPx(), thumbY),
                            size = Size(w - 4.dp.toPx(), fillH),
                            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                        )
                    }
                }

                // Glowing thumb notch bar
                drawRoundRect(
                    color = if (enabled) accentColor else StudioTextMuted,
                    topLeft = Offset(2.dp.toPx(), thumbY - 4.dp.toPx()),
                    size = Size(w - 4.dp.toPx(), 8.dp.toPx()),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                )
                drawLine(
                    color = Color.White.copy(alpha = if (enabled) 0.9f else 0.3f),
                    start = Offset(5.dp.toPx(), thumbY),
                    end = Offset(w - 5.dp.toPx(), thumbY),
                    strokeWidth = 1.5.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text = valueText,
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) accentColor else StudioTextMuted,
            maxLines = 1
        )
    }
}
