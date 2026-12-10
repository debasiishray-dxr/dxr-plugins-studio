package studio.dxr.pluginstudio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.model.MidiNoteUtils
import studio.dxr.pluginstudio.model.VelocityMode
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.PianoBlackKey
import studio.dxr.pluginstudio.ui.theme.PianoBlackKeyPressed
import studio.dxr.pluginstudio.ui.theme.PianoWhiteKey
import studio.dxr.pluginstudio.ui.theme.PianoWhiteKeyPressed
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyContainer
import studio.dxr.pluginstudio.ui.theme.StudioObsidian
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import studio.dxr.pluginstudio.ui.theme.VividVioletContainer
import kotlin.math.max

/**
 * Responsive multi-touch virtual piano keyboard supporting 2 to 5 octaves, octave shifting,
 * touch-position velocity sensitivity or configurable fixed velocity, and zero-conflict panning
 * across wide multi-octave spans on compact phone screens.
 */
@Composable
fun VirtualPianoKeyboard(
    baseOctave: Int,
    activeNotes: Set<Int>,
    showLabels: Boolean,
    onNoteOn: (midiNote: Int, velocity: Int) -> Unit,
    onNoteOff: (midiNote: Int) -> Unit,
    onOctaveShift: (delta: Int) -> Unit,
    modifier: Modifier = Modifier,
    keyHeight: Dp = 152.dp,
    octaveCount: Int = 2,
    onOctaveCountChange: ((Int) -> Unit)? = null,
    velocityMode: VelocityMode = VelocityMode.TOUCH_POSITION,
    fixedVelocity: Int = 104,
    onVelocityModeChange: ((VelocityMode) -> Unit)? = null,
    onFixedVelocityChange: ((Int) -> Unit)? = null,
    compactHeader: Boolean = false
) {
    val clampedOctaves = octaveCount.coerceIn(2, 5)
    val startMidi = ((baseOctave + 1) * 12).coerceIn(24, 96)
    val totalWhiteKeys = clampedOctaves * 7

    // Build all white & black keys across the full 2..5 octave span
    val whiteNotes = remember(startMidi, totalWhiteKeys) {
        val list = mutableListOf<Int>()
        var note = startMidi
        while (list.size < totalWhiteKeys && note <= 120) {
            if (!MidiNoteUtils.isBlackKey(note)) list.add(note)
            note++
        }
        list
    }

    val blackNotesWithIndex = remember(whiteNotes) {
        val list = mutableListOf<Pair<Int, Int>>() // (midiNote, leftWhiteIndex)
        for (i in 0 until whiteNotes.size - 1) {
            val candidate = whiteNotes[i] + 1
            if (MidiNoteUtils.isBlackKey(candidate)) {
                list.add(candidate to i)
            }
        }
        list
    }

    val currentOnNoteOn by rememberUpdatedState(onNoteOn)
    val currentOnNoteOff by rememberUpdatedState(onNoteOff)
    val currentVelocityMode by rememberUpdatedState(velocityMode)
    val currentFixedVelocity by rememberUpdatedState(fixedVelocity)

    val pointerNoteMap = remember { mutableMapOf<PointerId, Int>() }
    var lastTriggeredLabel by remember { mutableStateOf<String?>(null) }
    var panFraction by remember(clampedOctaves) { mutableFloatStateOf(0f) }

    DisposableEffect(startMidi, clampedOctaves) {
        onDispose {
            pointerNoteMap.values.toSet().forEach { currentOnNoteOff(it) }
            pointerNoteMap.clear()
        }
    }

    val endOctave = baseOctave + clampedOctaves - 1

    val screenConfig = LocalStudioScreenConfig.current
    val outerPad = if (compactHeader || screenConfig.isCompactDensity) {
        screenConfig.scaledDp(4f, minDp = 3f, maxDp = 8f)
    } else {
        screenConfig.scaledDp(7f, minDp = 4f, maxDp = 12f)
    }
    val cornerRadius = if (compactHeader || screenConfig.isUltraCompactDensity) 8.dp else 12.dp
    val octaveBtnSize = screenConfig.scaledDp(28f, minDp = 24f, maxDp = 38f)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(cornerRadius))
            .background(StudioNavyContainer)
            .border(1.dp, StudioBorderSubtle, RoundedCornerShape(cornerRadius))
            .padding(outerPad)
    ) {
        // Keyboard Toolbar: Range, Octave Count (2-5), Velocity Mode, Octave Shift
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(bottom = if (compactHeader || screenConfig.isCompactDensity) 2.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing)
            ) {
                Text(
                    text = "C$baseOctave–B$endOctave",
                    style = MaterialTheme.typography.labelMedium,
                    color = ElectricBlueBright
                )
                if (onOctaveCountChange != null) {
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                val next = if (clampedOctaves >= 5) 2 else clampedOctaves + 1
                                onOctaveCountChange(next)
                            }
                            .testTag("keyboard_octave_span_button"),
                        color = ElectricBlueContainer,
                        border = BorderStroke(1.dp, ElectricBlue.copy(alpha = 0.6f)),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "${clampedOctaves} OCT",
                            style = MaterialTheme.typography.labelSmall,
                            color = ElectricBlueBright,
                            modifier = Modifier.padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding)
                        )
                    }
                }
                if (onVelocityModeChange != null) {
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                val next = if (velocityMode == VelocityMode.TOUCH_POSITION) {
                                    VelocityMode.FIXED
                                } else {
                                    VelocityMode.TOUCH_POSITION
                                }
                                onVelocityModeChange(next)
                            }
                            .testTag("keyboard_velocity_mode_button"),
                        color = if (velocityMode == VelocityMode.FIXED) VividVioletContainer else StudioObsidian,
                        border = BorderStroke(
                            1.dp,
                            if (velocityMode == VelocityMode.FIXED) VividVioletBright else StudioBorderSubtle
                        ),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = if (velocityMode == VelocityMode.TOUCH_POSITION) "VEL:TOUCH" else "VEL:$fixedVelocity",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (velocityMode == VelocityMode.FIXED) VividVioletBright else StudioTextSecondary,
                            modifier = Modifier.padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding)
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                lastTriggeredLabel?.let { label ->
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = VividVioletBright,
                        modifier = Modifier.padding(end = 5.dp)
                    )
                }
                IconButton(
                    onClick = { onOctaveShift(-1) },
                    enabled = baseOctave > 1,
                    modifier = Modifier
                        .size(octaveBtnSize)
                        .testTag("keyboard_octave_down")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = "Octave down",
                        modifier = Modifier.size(screenConfig.smallIconSize + 2.dp)
                    )
                }
                Text(
                    text = "OCT",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextSecondary
                )
                IconButton(
                    onClick = { onOctaveShift(1) },
                    enabled = (baseOctave + clampedOctaves) <= 7,
                    modifier = Modifier
                        .size(octaveBtnSize)
                        .testTag("keyboard_octave_up")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "Octave up",
                        modifier = Modifier.size(screenConfig.smallIconSize + 2.dp)
                    )
                }
            }
        }

        // Configurable Fixed Velocity Slider (visible when VelocityMode.FIXED is active)
        if (velocityMode == VelocityMode.FIXED && onFixedVelocityChange != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "FIXED VEL",
                    style = MaterialTheme.typography.labelSmall,
                    color = VividVioletBright,
                    modifier = Modifier.width(screenConfig.scaledDp(62f, minDp = 48f, maxDp = 78f))
                )
                Slider(
                    value = fixedVelocity.toFloat(),
                    onValueChange = { onFixedVelocityChange(it.toInt()) },
                    valueRange = 1f..127f,
                    modifier = Modifier
                        .weight(1f)
                        .height(screenConfig.scaledDp(22f, minDp = 18f, maxDp = 30f))
                        .testTag("keyboard_fixed_velocity_slider"),
                    colors = SliderDefaults.colors(
                        thumbColor = VividVioletBright,
                        activeTrackColor = VividViolet,
                        inactiveTrackColor = StudioBorderSubtle
                    )
                )
                Text(
                    text = "$fixedVelocity",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricBlueBright,
                    modifier = Modifier.width(26.dp)
                )
            }
        }

        // Responsive Keybed with automatic full-fit on wide screens & conflict-free pan slider on phones
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val density = LocalDensity.current
            val viewportWidthDp = maxWidth
            val minComfortableKeyWidth = 28.dp
            val fitKeyWidth = viewportWidthDp / whiteNotes.size.coerceAtLeast(1)
            val whiteKeyWidthDp = if (fitKeyWidth >= minComfortableKeyWidth) fitKeyWidth else minComfortableKeyWidth
            val totalKeybedWidthDp = whiteKeyWidthDp * whiteNotes.size
            val overflowDp = (totalKeybedWidthDp - viewportWidthDp).coerceAtLeast(0.dp)
            val needsPan = overflowDp > 2.dp
            val scrollOffsetDp = if (needsPan) overflowDp * panFraction.coerceIn(0f, 1f) else 0.dp
            val scrollOffsetPx = with(density) { scrollOffsetDp.toPx() }
            val whiteKeyWidthPx = with(density) { whiteKeyWidthDp.toPx() }
            val currentScrollOffsetPx by rememberUpdatedState(scrollOffsetPx)

            Column(modifier = Modifier.fillMaxWidth()) {
                if (needsPan) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "PAN",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextSecondary,
                            modifier = Modifier.width(30.dp)
                        )
                        Slider(
                            value = panFraction,
                            onValueChange = { panFraction = it },
                            valueRange = 0f..1f,
                            modifier = Modifier
                                .weight(1f)
                                .height(24.dp)
                                .testTag("keyboard_pan_slider"),
                            colors = SliderDefaults.colors(
                                thumbColor = ElectricBlueBright,
                                activeTrackColor = ElectricBlue,
                                inactiveTrackColor = StudioBorderSubtle
                            )
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(keyHeight)
                        .clip(RoundedCornerShape(10.dp))
                        .clipToBounds()
                        .background(StudioObsidian)
                        .testTag("virtual_piano_keyboard")
                        .pointerInput(whiteNotes, blackNotesWithIndex, whiteKeyWidthPx) {
                            awaitEachGesture {
                                val totalH = size.height.toFloat().coerceAtLeast(1f)
                                val whiteW = max(1f, whiteKeyWidthPx)
                                val blackW = whiteW * 0.64f
                                val blackH = totalH * 0.60f

                                fun hitTestNote(viewX: Float, y: Float): Int? {
                                    if (y < 0f || y > totalH) return null
                                    val x = viewX + currentScrollOffsetPx
                                    if (x < 0f || x > whiteW * whiteNotes.size) return null
                                    if (y <= blackH) {
                                        for ((midi, whiteIdx) in blackNotesWithIndex) {
                                            val centerX = (whiteIdx + 1) * whiteW
                                            val left = centerX - blackW / 2f
                                            val right = centerX + blackW / 2f
                                            if (x in left..right) return midi
                                        }
                                    }
                                    val idx = (x / whiteW).toInt().coerceIn(0, whiteNotes.lastIndex)
                                    return whiteNotes[idx]
                                }

                                fun computeVelocity(y: Float): Int {
                                    return if (currentVelocityMode == VelocityMode.FIXED) {
                                        currentFixedVelocity.coerceIn(1, 127)
                                    } else {
                                        val norm = (y / totalH).coerceIn(0.15f, 1f)
                                        (32 + norm * 95).toInt().coerceIn(28, 127)
                                    }
                                }

                                val firstDown = awaitFirstDown(requireUnconsumed = false)
                                val firstNote = hitTestNote(firstDown.position.x, firstDown.position.y)
                                if (firstNote != null) {
                                    val vel = computeVelocity(firstDown.position.y)
                                    pointerNoteMap[firstDown.id] = firstNote
                                    lastTriggeredLabel = "${MidiNoteUtils.noteName(firstNote)}·V$vel"
                                    currentOnNoteOn(firstNote, vel)
                                }

                                do {
                                    val event = awaitPointerEvent()
                                    for (change in event.changes) {
                                        if (!change.pressed) {
                                            val prev = pointerNoteMap.remove(change.id)
                                            if (prev != null && !pointerNoteMap.values.contains(prev)) {
                                                currentOnNoteOff(prev)
                                            }
                                        } else {
                                            val newNote = hitTestNote(change.position.x, change.position.y)
                                            val oldNote = pointerNoteMap[change.id]
                                            if (newNote != oldNote) {
                                                if (oldNote != null) {
                                                    pointerNoteMap.remove(change.id)
                                                    if (!pointerNoteMap.values.contains(oldNote)) {
                                                        currentOnNoteOff(oldNote)
                                                    }
                                                }
                                                if (newNote != null) {
                                                    val vel = computeVelocity(change.position.y)
                                                    pointerNoteMap[change.id] = newNote
                                                    lastTriggeredLabel = "${MidiNoteUtils.noteName(newNote)}·V$vel"
                                                    currentOnNoteOn(newNote, vel)
                                                }
                                            }
                                        }
                                        change.consume()
                                    }
                                } while (event.changes.any { it.pressed })

                                val remaining = pointerNoteMap.values.toSet()
                                pointerNoteMap.clear()
                                remaining.forEach { currentOnNoteOff(it) }
                            }
                        }
                ) {
                    val blackWidthDp = whiteKeyWidthDp * 0.64f
                    val blackHeightDp = keyHeight * 0.60f

                    // Full keybed translated by pan offset
                    Box(
                        modifier = Modifier
                            .offset(x = -scrollOffsetDp)
                            .width(totalKeybedWidthDp)
                            .fillMaxHeight()
                    ) {
                        // White keys
                        Row(modifier = Modifier.fillMaxSize()) {
                            whiteNotes.forEach { midiNote ->
                                val isPressed = activeNotes.contains(midiNote)
                                val bgBrush = if (isPressed) {
                                    Brush.verticalGradient(listOf(ElectricBlue, PianoWhiteKeyPressed))
                                } else {
                                    Brush.verticalGradient(listOf(Color(0xFFD5DFEE), PianoWhiteKey))
                                }
                                Box(
                                    modifier = Modifier
                                        .width(whiteKeyWidthDp)
                                        .fillMaxHeight()
                                        .padding(horizontal = 0.8.dp, vertical = 1.dp)
                                        .clip(RoundedCornerShape(bottomStart = 5.dp, bottomEnd = 5.dp))
                                        .background(bgBrush),
                                    contentAlignment = Alignment.BottomCenter
                                ) {
                                    val isC = midiNote % 12 == 0
                                    if (showLabels && (whiteKeyWidthDp >= 26.dp || isC)) {
                                        Text(
                                            text = MidiNoteUtils.noteName(midiNote),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isPressed) Color.White else if (isC) ElectricBlue else Color(0xFF1E293B),
                                            maxLines = 1,
                                            modifier = Modifier.padding(bottom = 5.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Black keys overlay
                        blackNotesWithIndex.forEach { (midiNote, whiteIndexLeft) ->
                            val isPressed = activeNotes.contains(midiNote)
                            val xOffset = whiteKeyWidthDp * (whiteIndexLeft + 1) - (blackWidthDp / 2)
                            Box(
                                modifier = Modifier
                                    .offset(x = xOffset)
                                    .width(blackWidthDp)
                                    .height(blackHeightDp)
                                    .clip(RoundedCornerShape(bottomStart = 4.dp, bottomEnd = 4.dp))
                                    .background(
                                        if (isPressed) {
                                            Brush.verticalGradient(listOf(PianoBlackKeyPressed, VividVioletBright))
                                        } else {
                                            Brush.verticalGradient(listOf(Color(0xFF1E2638), PianoBlackKey))
                                        }
                                    )
                                    .border(
                                        width = 1.dp,
                                        color = if (isPressed) VividVioletBright else StudioBorderSubtle,
                                        shape = RoundedCornerShape(bottomStart = 4.dp, bottomEnd = 4.dp)
                                    )
                            )
                        }
                    }
                }
            }
        }
    }
}
