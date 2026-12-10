package studio.dxr.pluginstudio.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.dxr.pluginstudio.model.MidiNoteEvent
import studio.dxr.pluginstudio.model.MidiNoteUtils
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.StatusUnsupported
import studio.dxr.pluginstudio.ui.theme.StudioBorderStrong
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyContainer
import studio.dxr.pluginstudio.ui.theme.StudioNavyDeep
import studio.dxr.pluginstudio.ui.theme.StudioNavySurface
import studio.dxr.pluginstudio.ui.theme.StudioObsidian
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

private enum class GridGestureMode {
    PENDING_SINGLE,
    SINGLE_PAN,
    MOVE_NOTE,
    RESIZE_NOTE,
    MULTI_TOUCH_NAV
}

/**
 * FL Studio-inspired zoomable & pannable MIDI Piano Roll.
 *
 * - Independent horizontal (time) & vertical (pitch/key height) zoom via two-finger pinch
 *   around the gesture focal point or via the compact [PianoRollZoomBar].
 * - Two-finger panning and empty-grid drag scrolling across 64–128+ steps and 7 full octaves (C1..C8).
 * - Multi-touch gesture lock guarantees zero accidental note creation, deletion, or edits during navigation.
 * - Hardware-accelerated Canvas rendering with view-frustum culling for smooth mid-range phone performance.
 * - All zoom/pan transforms are strictly visual projections; MIDI note data is never mutated by navigation.
 */
@Composable
fun PianoRollView(
    notes: List<MidiNoteEvent>,
    selectedNoteId: String?,
    stepCount: Int,
    baseOctave: Int,
    currentStep: Int,
    isRecording: Boolean,
    stepRecordCursor: Int,
    onPlaceOrSelectNote: (midiNote: Int, step: Int) -> Unit,
    onSelectNote: (String) -> Unit,
    onMoveNote: (noteId: String, targetMidiNote: Int, targetStartStep: Int) -> Unit,
    onResizeNote: (noteId: String, targetDurationSteps: Int) -> Unit,
    modifier: Modifier = Modifier,
    activeNotes: Set<Int> = emptySet(),
    onAuditionPitch: ((Int) -> Unit)? = null
) {
    val density = LocalDensity.current
    val screenConfig = LocalStudioScreenConfig.current
    val baseStepWidthPx = with(density) { screenConfig.pianoRollBaseStepWidthDp.dp.toPx() }
    val baseRowHeightPx = with(density) { screenConfig.pianoRollBaseRowHeightDp.dp.toPx() }
    val resizeHandleMinPx = with(density) { 14.dp.toPx() }
    val minAxisSpanPx = with(density) { 26.dp.toPx() }
    val pianoKeyColumnWidth = screenConfig.pianoRollKeyColumnWidth
    val timelineHeight = screenConfig.pianoRollRulerHeight

    val viewportSaver = remember {
        listSaver<PianoRollViewport, Float>(
            save = { listOf(it.zoomX, it.zoomY, it.scrollX, it.scrollY) },
            restore = {
                PianoRollViewport(
                    zoomX = it.getOrElse(0) { 1f },
                    zoomY = it.getOrElse(1) { 1f },
                    scrollX = it.getOrElse(2) { 0f },
                    scrollY = it.getOrElse(3) { 0f }
                )
            }
        )
    }
    var gridSize by remember { mutableStateOf(IntSize.Zero) }
    var hasInitializedViewport by rememberSaveable { mutableStateOf(false) }
    var lastAppliedBaseOctave by rememberSaveable { mutableIntStateOf(baseOctave) }
    var viewport by rememberSaveable(stateSaver = viewportSaver) { mutableStateOf(PianoRollViewport()) }

    val gridWidthPx = gridSize.width.toFloat()
    val gridHeightPx = gridSize.height.toFloat()

    // Initialize viewport centered on baseOctave once measured; preserve user zoom/scroll across layout & density changes
    LaunchedEffect(gridSize, baseStepWidthPx, baseRowHeightPx) {
        if (gridWidthPx > 0f && gridHeightPx > 0f) {
            viewport = if (!hasInitializedViewport) {
                hasInitializedViewport = true
                lastAppliedBaseOctave = baseOctave
                PianoRollViewportMath.resetZoom(
                    baseOctave = baseOctave,
                    stepCount = stepCount,
                    baseStepWidthPx = baseStepWidthPx,
                    baseRowHeightPx = baseRowHeightPx,
                    viewportWidthPx = gridWidthPx,
                    viewportHeightPx = gridHeightPx
                )
            } else {
                PianoRollViewportMath.clamp(
                    viewport = viewport,
                    stepCount = stepCount,
                    baseStepWidthPx = baseStepWidthPx,
                    baseRowHeightPx = baseRowHeightPx,
                    viewportWidthPx = gridWidthPx,
                    viewportHeightPx = gridHeightPx
                )
            }
        }
    }

    // Re-clamp when pattern stepCount changes (e.g., 16 -> 64 -> 128 -> 32)
    LaunchedEffect(stepCount) {
        if (hasInitializedViewport && gridWidthPx > 0f && gridHeightPx > 0f) {
            viewport = PianoRollViewportMath.clamp(
                viewport = viewport,
                stepCount = stepCount,
                baseStepWidthPx = baseStepWidthPx,
                baseRowHeightPx = baseRowHeightPx,
                viewportWidthPx = gridWidthPx,
                viewportHeightPx = gridHeightPx
            )
        }
    }

    // Only shift vertical scroll when baseOctave explicitly changes (never during playback or tab re-entry)
    LaunchedEffect(baseOctave) {
        if (hasInitializedViewport && gridHeightPx > 0f && baseOctave != lastAppliedBaseOctave) {
            lastAppliedBaseOctave = baseOctave
            val targetY = PianoRollViewportMath.scrollYForOctave(
                baseOctave = baseOctave,
                baseRowHeightPx = baseRowHeightPx,
                zoomY = viewport.zoomY,
                viewportHeightPx = gridHeightPx
            )
            viewport = viewport.copy(scrollY = targetY)
        }
    }

    val currentNotes by rememberUpdatedState(notes)
    val currentSelectedId by rememberUpdatedState(selectedNoteId)
    val currentStepCount by rememberUpdatedState(stepCount)
    val currentBaseOctave by rememberUpdatedState(baseOctave)
    val currentGridSize by rememberUpdatedState(gridSize)
    val currentOnPlaceOrSelect by rememberUpdatedState(onPlaceOrSelectNote)
    val currentOnSelect by rememberUpdatedState(onSelectNote)
    val currentOnMove by rememberUpdatedState(onMoveNote)
    val currentOnResize by rememberUpdatedState(onResizeNote)
    val currentOnAuditionPitch by rememberUpdatedState(onAuditionPitch)

    val textMeasurer = rememberTextMeasurer()
    val scaledLabelSp = (9.5f * screenConfig.fontScaleFactor).coerceIn(7.5f, 13.5f).sp
    val rulerLabelStyle = remember(scaledLabelSp) {
        TextStyle(fontSize = scaledLabelSp, fontWeight = FontWeight.Medium)
    }
    val keyLabelStyle = remember(scaledLabelSp) {
        TextStyle(fontSize = scaledLabelSp, fontWeight = FontWeight.SemiBold)
    }
    val noteLabelStyle = remember(scaledLabelSp) {
        TextStyle(fontSize = scaledLabelSp, fontWeight = FontWeight.SemiBold, color = Color.White)
    }

    fun applyCenteredZoom(scaleX: Float, scaleY: Float) {
        val w = gridSize.width.toFloat().coerceAtLeast(1f)
        val h = gridSize.height.toFloat().coerceAtLeast(1f)
        viewport = PianoRollViewportMath.zoomAroundFocalPoint(
            viewport = viewport,
            scaleX = scaleX,
            scaleY = scaleY,
            focalScreenX = w / 2f,
            focalScreenY = h / 2f,
            stepCount = stepCount,
            baseStepWidthPx = baseStepWidthPx,
            baseRowHeightPx = baseRowHeightPx,
            viewportWidthPx = w,
            viewportHeightPx = h
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(StudioObsidian)
            .testTag("piano_roll_view")
    ) {
        // Compact Independent Horizontal & Vertical Zoom + Fit / Reset Toolbar
        PianoRollZoomBar(
            viewport = viewport,
            stepCount = stepCount,
            onZoomXIn = { applyCenteredZoom(scaleX = PianoRollViewportMath.BUTTON_ZOOM_FACTOR, scaleY = 1f) },
            onZoomXOut = { applyCenteredZoom(scaleX = 1f / PianoRollViewportMath.BUTTON_ZOOM_FACTOR, scaleY = 1f) },
            onZoomYIn = { applyCenteredZoom(scaleX = 1f, scaleY = PianoRollViewportMath.BUTTON_ZOOM_FACTOR) },
            onZoomYOut = { applyCenteredZoom(scaleX = 1f, scaleY = 1f / PianoRollViewportMath.BUTTON_ZOOM_FACTOR) },
            onFitPattern = {
                viewport = PianoRollViewportMath.fitPattern(
                    notes = notes,
                    stepCount = stepCount,
                    baseOctave = baseOctave,
                    baseStepWidthPx = baseStepWidthPx,
                    baseRowHeightPx = baseRowHeightPx,
                    viewportWidthPx = gridWidthPx.coerceAtLeast(1f),
                    viewportHeightPx = gridHeightPx.coerceAtLeast(1f)
                )
            },
            onResetZoom = {
                viewport = PianoRollViewportMath.resetZoom(
                    baseOctave = baseOctave,
                    stepCount = stepCount,
                    baseStepWidthPx = baseStepWidthPx,
                    baseRowHeightPx = baseRowHeightPx,
                    viewportWidthPx = gridWidthPx.coerceAtLeast(1f),
                    viewportHeightPx = gridHeightPx.coerceAtLeast(1f)
                )
            }
        )

        // Top Timeline Bar / Beat / Subdivision Ruler (Synced with scrollX & zoomX)
        Row(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .width(pianoKeyColumnWidth)
                    .height(timelineHeight)
                    .background(StudioNavySurface)
                    .border(0.5.dp, StudioBorderSubtle),
                contentAlignment = Alignment.Center
            ) {
                Text("PITCH", style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary)
            }

            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .height(timelineHeight)
                    .clipToBounds()
                    .background(StudioNavyDeep)
                    .pointerInput(baseStepWidthPx, baseRowHeightPx) {
                        // Horizontal drag & horizontal pinch directly on the timeline ruler
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var prevCentroidX: Float? = null
                            var prevSpanX: Float? = null

                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break

                                val w = currentGridSize.width.toFloat().coerceAtLeast(1f)
                                val h = currentGridSize.height.toFloat().coerceAtLeast(1f)

                                if (pressed.size >= 2) {
                                    val p0 = pressed[0].position
                                    val p1 = pressed[1].position
                                    val currCentroidX = (p0.x + p1.x) / 2f
                                    val currSpanX = abs(p1.x - p0.x)
                                    val oldCentroid = prevCentroidX
                                    val oldSpan = prevSpanX
                                    if (oldCentroid != null && oldSpan != null) {
                                        val scaleX = if (oldSpan >= minAxisSpanPx && currSpanX >= minAxisSpanPx) {
                                            (currSpanX / oldSpan).coerceIn(0.75f, 1.35f)
                                        } else 1f
                                        viewport = PianoRollViewportMath.zoomAndPanAroundFocalPoint(
                                            viewport = viewport,
                                            scaleX = scaleX,
                                            scaleY = 1f,
                                            prevFocalX = oldCentroid,
                                            prevFocalY = h / 2f,
                                            currFocalX = currCentroidX,
                                            currFocalY = h / 2f,
                                            stepCount = currentStepCount,
                                            baseStepWidthPx = baseStepWidthPx,
                                            baseRowHeightPx = baseRowHeightPx,
                                            viewportWidthPx = w,
                                            viewportHeightPx = h
                                        )
                                    }
                                    prevCentroidX = currCentroidX
                                    prevSpanX = currSpanX
                                    pressed.forEach { if (it.positionChanged()) it.consume() }
                                } else {
                                    val currX = pressed[0].position.x
                                    val oldX = prevCentroidX
                                    if (oldX != null && prevSpanX == null) {
                                        val dx = currX - oldX
                                        if (abs(dx) > 0.5f) {
                                            viewport = PianoRollViewportMath.panBy(
                                                viewport = viewport,
                                                deltaScreenX = dx,
                                                deltaScreenY = 0f,
                                                stepCount = currentStepCount,
                                                baseStepWidthPx = baseStepWidthPx,
                                                baseRowHeightPx = baseRowHeightPx,
                                                viewportWidthPx = w,
                                                viewportHeightPx = h
                                            )
                                            pressed[0].consume()
                                        }
                                    }
                                    prevCentroidX = currX
                                    prevSpanX = null
                                }
                            }
                        }
                    }
                    .testTag("piano_roll_timeline_ruler")
            ) {
                val sw = PianoRollViewportMath.stepWidthPx(baseStepWidthPx, viewport.zoomX)
                val firstStep = floor(viewport.scrollX / sw).toInt().coerceIn(0, stepCount - 1)
                val lastStep = ceil((viewport.scrollX + size.width) / sw).toInt().coerceIn(0, stepCount - 1)

                val stepWidthDp = sw / density.density
                val showSubdivisions = stepWidthDp >= 40f
                val showBeats = stepWidthDp >= 18f
                val barStride = if (stepWidthDp < 7f) 2 else 1

                for (step in firstStep..lastStep) {
                    val x = step * sw - viewport.scrollX
                    val isBar = step % 16 == 0
                    val isBeat = step % 4 == 0
                    val isPlayhead = step == currentStep
                    val isRecordStep = isRecording && currentStep < 0 && step == stepRecordCursor

                    if (isPlayhead) {
                        drawRect(
                            color = ElectricBlue,
                            topLeft = Offset(x, 0f),
                            size = Size(sw, size.height)
                        )
                    } else if (isRecordStep) {
                        drawRect(
                            color = StatusUnsupported.copy(alpha = 0.65f),
                            topLeft = Offset(x, 0f),
                            size = Size(sw, size.height)
                        )
                    } else if (isBar) {
                        drawRect(
                            color = StudioNavyContainer,
                            topLeft = Offset(x, 0f),
                            size = Size(sw, size.height)
                        )
                    }

                    // Tick marks: full height for bar, 60% for beat, 30% for 16th
                    val tickTop = when {
                        isBar -> 0f
                        isBeat -> size.height * 0.42f
                        else -> size.height * 0.68f
                    }
                    drawLine(
                        color = when {
                            isBar -> ElectricBlueBright.copy(alpha = 0.7f)
                            isBeat -> StudioBorderStrong
                            else -> StudioBorderSubtle.copy(alpha = 0.6f)
                        },
                        start = Offset(x, tickTop),
                        end = Offset(x, size.height),
                        strokeWidth = if (isBar) 1.6f else 1f
                    )

                    val barNum = (step / 16) + 1
                    val beatNum = ((step % 16) / 4) + 1
                    val subNum = (step % 4) + 1

                    val label: String? = when {
                        isBar && ((barNum - 1) % barStride == 0) -> "$barNum"
                        isBeat && showBeats -> "$barNum.$beatNum"
                        !isBeat && showSubdivisions -> ".$subNum"
                        else -> null
                    }

                    if (label != null) {
                        val color = when {
                            isPlayhead || isRecordStep -> Color.White
                            isBar -> ElectricBlueBright
                            isBeat -> Color.White.copy(alpha = 0.85f)
                            else -> StudioTextSecondary
                        }
                        val measured = textMeasurer.measure(
                            text = label,
                            style = rulerLabelStyle.copy(
                                color = color,
                                fontWeight = if (isBar) FontWeight.Bold else FontWeight.Medium
                            )
                        )
                        val textY = ((size.height - measured.size.height) / 2f).coerceAtLeast(0f)
                        drawText(measured, topLeft = Offset(x + 4f, textY))
                    }
                }

                // Bottom separator border
                drawLine(
                    color = StudioBorderStrong,
                    start = Offset(0f, size.height - 0.5f),
                    end = Offset(size.width, size.height - 0.5f),
                    strokeWidth = 1f
                )

                // Playhead triangle marker
                if (currentStep in 0 until stepCount) {
                    val px = currentStep * sw - viewport.scrollX
                    val triSize = 6.dp.toPx()
                    val path = Path().apply {
                        moveTo(px, size.height)
                        lineTo(px - triSize * 0.6f, size.height - triSize)
                        lineTo(px + triSize * 0.6f, size.height - triSize)
                        close()
                    }
                    drawPath(path, color = Color.White)
                }
            }
        }

        // Main Workspace: Synchronized Piano Keys (Left) + Zoomable Note Grid (Right)
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            // Left Piano Keyboard Strip (Synced with scrollY & zoomY; supports V-scroll, V-pinch, tap-audition)
            Canvas(
                modifier = Modifier
                    .width(pianoKeyColumnWidth)
                    .fillMaxHeight()
                    .clipToBounds()
                    .background(StudioNavyDeep)
                    .pointerInput(baseStepWidthPx, baseRowHeightPx) {
                        awaitEachGesture {
                            val firstDown = awaitFirstDown(requireUnconsumed = false)
                            val downPos = firstDown.position
                            var prevCentroidY: Float? = downPos.y
                            var prevSpanY: Float? = null
                            var movedBeyondSlop = false
                            var hadMultiTouch = false
                            val touchSlop = viewConfiguration.touchSlop

                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break

                                val w = currentGridSize.width.toFloat().coerceAtLeast(1f)
                                val h = currentGridSize.height.toFloat().coerceAtLeast(1f)

                                if (pressed.size >= 2) {
                                    hadMultiTouch = true
                                    movedBeyondSlop = true
                                    val p0 = pressed[0].position
                                    val p1 = pressed[1].position
                                    val currCentroidY = (p0.y + p1.y) / 2f
                                    val currSpanY = abs(p1.y - p0.y)
                                    val oldCentroid = prevCentroidY
                                    val oldSpan = prevSpanY
                                    if (oldCentroid != null && oldSpan != null) {
                                        val scaleY = if (oldSpan >= minAxisSpanPx && currSpanY >= minAxisSpanPx) {
                                            (currSpanY / oldSpan).coerceIn(0.75f, 1.35f)
                                        } else 1f
                                        viewport = PianoRollViewportMath.zoomAndPanAroundFocalPoint(
                                            viewport = viewport,
                                            scaleX = 1f,
                                            scaleY = scaleY,
                                            prevFocalX = w / 2f,
                                            prevFocalY = oldCentroid,
                                            currFocalX = w / 2f,
                                            currFocalY = currCentroidY,
                                            stepCount = currentStepCount,
                                            baseStepWidthPx = baseStepWidthPx,
                                            baseRowHeightPx = baseRowHeightPx,
                                            viewportWidthPx = w,
                                            viewportHeightPx = h
                                        )
                                    }
                                    prevCentroidY = currCentroidY
                                    prevSpanY = currSpanY
                                    pressed.forEach { if (it.positionChanged()) it.consume() }
                                } else {
                                    val curr = pressed[0].position
                                    if (!movedBeyondSlop && hypot(curr.x - downPos.x, curr.y - downPos.y) > touchSlop) {
                                        movedBeyondSlop = true
                                    }
                                    if (movedBeyondSlop && prevSpanY == null && prevCentroidY != null) {
                                        val dy = curr.y - prevCentroidY
                                        if (abs(dy) > 0.5f) {
                                            viewport = PianoRollViewportMath.panBy(
                                                viewport = viewport,
                                                deltaScreenX = 0f,
                                                deltaScreenY = dy,
                                                stepCount = currentStepCount,
                                                baseStepWidthPx = baseStepWidthPx,
                                                baseRowHeightPx = baseRowHeightPx,
                                                viewportWidthPx = w,
                                                viewportHeightPx = h
                                            )
                                            pressed[0].consume()
                                        }
                                    }
                                    prevCentroidY = curr.y
                                    prevSpanY = null
                                }
                            }

                            if (!movedBeyondSlop && !hadMultiTouch) {
                                val pitch = PianoRollViewportMath.screenYToMidiPitch(
                                    screenY = downPos.y,
                                    viewport = viewport,
                                    baseRowHeightPx = baseRowHeightPx
                                )
                                currentOnAuditionPitch?.invoke(pitch)
                            }
                        }
                    }
                    .testTag("piano_roll_keys_strip")
            ) {
                val rh = PianoRollViewportMath.rowHeightPx(baseRowHeightPx, viewport.zoomY)
                val firstRow = floor(viewport.scrollY / rh).toInt()
                    .coerceIn(0, PianoRollViewportMath.TOTAL_PITCH_ROWS - 1)
                val lastRow = ceil((viewport.scrollY + size.height) / rh).toInt()
                    .coerceIn(0, PianoRollViewportMath.TOTAL_PITCH_ROWS - 1)
                val rowHeightDp = rh / density.density

                for (row in firstRow..lastRow) {
                    val midiNote = PianoRollViewportMath.rowIndexToPitch(row)
                    val y = row * rh - viewport.scrollY
                    val isBlack = MidiNoteUtils.isBlackKey(midiNote)
                    val isC = midiNote % 12 == 0
                    val isActive = midiNote in activeNotes

                    val keyBg = when {
                        isActive -> ElectricBlue
                        isBlack -> StudioObsidian
                        isC -> StudioNavyContainer.copy(alpha = 0.95f)
                        else -> StudioNavySurface
                    }
                    drawRect(
                        color = keyBg,
                        topLeft = Offset(0f, y),
                        size = Size(size.width, rh)
                    )

                    // FL Studio-style black-key inset pill on left side
                    if (isBlack && !isActive) {
                        drawRect(
                            color = Color(0xFF060912),
                            topLeft = Offset(0f, y + 1f),
                            size = Size(size.width * 0.66f, (rh - 2f).coerceAtLeast(1f))
                        )
                    }

                    // Bottom row separator (stronger under C / octave boundary)
                    drawLine(
                        color = if (isC) ElectricBlue.copy(alpha = 0.6f) else StudioBorderSubtle.copy(alpha = 0.65f),
                        start = Offset(0f, y + rh),
                        end = Offset(size.width, y + rh),
                        strokeWidth = if (isC) 1.4f else 0.8f
                    )

                    // Show all note names when tall enough, otherwise C notes (and F notes at mid zoom)
                    val showLabel = when {
                        rowHeightDp >= 16f -> true
                        rowHeightDp >= 11f -> isC || (midiNote % 12 == 5)
                        else -> isC
                    }
                    if (showLabel && rh >= 8f) {
                        val labelColor = when {
                            isActive -> Color.White
                            isC -> ElectricBlueBright
                            isBlack -> StudioTextSecondary
                            else -> Color.White.copy(alpha = 0.85f)
                        }
                        val measured = textMeasurer.measure(
                            text = MidiNoteUtils.noteName(midiNote),
                            style = keyLabelStyle.copy(
                                fontSize = if (rowHeightDp < 14f) (8f * screenConfig.fontScaleFactor).coerceIn(7f, 10.5f).sp else scaledLabelSp,
                                color = labelColor
                            )
                        )
                        val textX = (size.width - measured.size.width - 5f).coerceAtLeast(2f)
                        val textY = y + (rh - measured.size.height) / 2f
                        drawText(measured, topLeft = Offset(textX, textY))
                    }
                }

                // Right vertical divider separating keys from grid
                drawLine(
                    color = StudioBorderStrong,
                    start = Offset(size.width - 0.5f, 0f),
                    end = Offset(size.width - 0.5f, size.height),
                    strokeWidth = 1.2f
                )
            }

            // Main Interactive Note Grid Canvas
            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clipToBounds()
                    .onSizeChanged { gridSize = it }
                    .pointerInput(baseStepWidthPx, baseRowHeightPx) {
                        awaitEachGesture {
                            val firstDown = awaitFirstDown(requireUnconsumed = false)
                            val downPos = firstDown.position
                            val touchSlop = viewConfiguration.touchSlop

                            val initialHit = PianoRollViewportMath.hitTestNote(
                                screenX = downPos.x,
                                screenY = downPos.y,
                                notes = currentNotes,
                                selectedNoteId = currentSelectedId,
                                viewport = viewport,
                                baseStepWidthPx = baseStepWidthPx,
                                baseRowHeightPx = baseRowHeightPx,
                                resizeHandlePx = resizeHandleMinPx
                            )

                            var mode = GridGestureMode.PENDING_SINGLE
                            var hadMultiTouch = false
                            var prevSinglePos = downPos
                            var prevMultiCentroid: Offset? = null
                            var prevMultiDx: Float? = null
                            var prevMultiDy: Float? = null

                            // Origin values for MOVE_NOTE / RESIZE_NOTE
                            var activeNoteId: String? = initialHit?.note?.id
                            var originStartStep = initialHit?.note?.startStep ?: 0
                            var originMidiNote = initialHit?.note?.midiNote ?: 60
                            var originDuration = initialHit?.note?.durationSteps ?: 1
                            var totalDragX = 0f
                            var totalDragY = 0f

                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break

                                val w = currentGridSize.width.toFloat().coerceAtLeast(1f)
                                val h = currentGridSize.height.toFloat().coerceAtLeast(1f)

                                // Transition IMMEDIATELY to multi-touch navigation if 2+ fingers are down
                                if (pressed.size >= 2) {
                                    if (mode != GridGestureMode.MULTI_TOUCH_NAV) {
                                        mode = GridGestureMode.MULTI_TOUCH_NAV
                                        hadMultiTouch = true
                                        prevMultiCentroid = null
                                        prevMultiDx = null
                                        prevMultiDy = null
                                    }

                                    val p0 = pressed[0].position
                                    val p1 = pressed[1].position
                                    val currCentroid = Offset((p0.x + p1.x) / 2f, (p0.y + p1.y) / 2f)
                                    val currDx = abs(p1.x - p0.x)
                                    val currDy = abs(p1.y - p0.y)

                                    val oldCentroid = prevMultiCentroid
                                    val oldDx = prevMultiDx
                                    val oldDy = prevMultiDy

                                    if (oldCentroid != null && oldDx != null && oldDy != null) {
                                        val scales = PianoRollViewportMath.computeAxisPinchScales(
                                            prevDx = oldDx,
                                            prevDy = oldDy,
                                            currDx = currDx,
                                            currDy = currDy,
                                            minAxisSpanPx = minAxisSpanPx
                                        )
                                        viewport = PianoRollViewportMath.zoomAndPanAroundFocalPoint(
                                            viewport = viewport,
                                            scaleX = scales.scaleX,
                                            scaleY = scales.scaleY,
                                            prevFocalX = oldCentroid.x,
                                            prevFocalY = oldCentroid.y,
                                            currFocalX = currCentroid.x,
                                            currFocalY = currCentroid.y,
                                            stepCount = currentStepCount,
                                            baseStepWidthPx = baseStepWidthPx,
                                            baseRowHeightPx = baseRowHeightPx,
                                            viewportWidthPx = w,
                                            viewportHeightPx = h
                                        )
                                    }

                                    prevMultiCentroid = currCentroid
                                    prevMultiDx = currDx
                                    prevMultiDy = currDy
                                    pressed.forEach { if (it.positionChanged()) it.consume() }
                                    continue
                                }

                                // Single pointer remaining:
                                // CRITICAL SAFETY: If multi-touch already occurred in this gesture,
                                // stay locked in navigation (allow gentle pan finish, NEVER place/move/delete notes!)
                                val ptr = pressed[0]
                                val pos = ptr.position

                                if (hadMultiTouch) {
                                    // Reset multi-touch anchors so lifting 1 finger never jumps
                                    prevMultiCentroid = null
                                    prevMultiDx = null
                                    prevMultiDy = null
                                    if (ptr.positionChanged()) ptr.consume()
                                    continue
                                }

                                if (mode == GridGestureMode.PENDING_SINGLE) {
                                    val dist = hypot(pos.x - downPos.x, pos.y - downPos.y)
                                    if (dist > touchSlop) {
                                        mode = when {
                                            initialHit != null && initialHit.isResizeHandle -> {
                                                currentOnSelect(initialHit.note.id)
                                                GridGestureMode.RESIZE_NOTE
                                            }
                                            initialHit != null -> {
                                                currentOnSelect(initialHit.note.id)
                                                GridGestureMode.MOVE_NOTE
                                            }
                                            else -> GridGestureMode.SINGLE_PAN
                                        }
                                        prevSinglePos = pos
                                        totalDragX = pos.x - downPos.x
                                        totalDragY = pos.y - downPos.y
                                    }
                                }

                                val dx = pos.x - prevSinglePos.x
                                val dy = pos.y - prevSinglePos.y
                                prevSinglePos = pos

                                when (mode) {
                                    GridGestureMode.SINGLE_PAN -> {
                                        if (abs(dx) > 0.25f || abs(dy) > 0.25f) {
                                            viewport = PianoRollViewportMath.panBy(
                                                viewport = viewport,
                                                deltaScreenX = dx,
                                                deltaScreenY = dy,
                                                stepCount = currentStepCount,
                                                baseStepWidthPx = baseStepWidthPx,
                                                baseRowHeightPx = baseRowHeightPx,
                                                viewportWidthPx = w,
                                                viewportHeightPx = h
                                            )
                                            ptr.consume()
                                        }
                                    }
                                    GridGestureMode.MOVE_NOTE -> {
                                        val noteId = activeNoteId
                                        if (noteId != null && (abs(dx) > 0.25f || abs(dy) > 0.25f)) {
                                            totalDragX += dx
                                            totalDragY += dy
                                            val sw = PianoRollViewportMath.stepWidthPx(baseStepWidthPx, viewport.zoomX)
                                            val rh = PianoRollViewportMath.rowHeightPx(baseRowHeightPx, viewport.zoomY)
                                            val deltaSteps = (totalDragX / sw).roundToInt()
                                            val deltaPitch = -(totalDragY / rh).roundToInt()
                                            currentOnMove(
                                                noteId,
                                                originMidiNote + deltaPitch,
                                                originStartStep + deltaSteps
                                            )
                                            ptr.consume()
                                        }
                                    }
                                    GridGestureMode.RESIZE_NOTE -> {
                                        val noteId = activeNoteId
                                        if (noteId != null && abs(dx) > 0.25f) {
                                            totalDragX += dx
                                            val sw = PianoRollViewportMath.stepWidthPx(baseStepWidthPx, viewport.zoomX)
                                            val deltaSteps = (totalDragX / sw).roundToInt()
                                            currentOnResize(
                                                noteId,
                                                (originDuration + deltaSteps).coerceIn(1, 16)
                                            )
                                            ptr.consume()
                                        }
                                    }
                                    GridGestureMode.PENDING_SINGLE,
                                    GridGestureMode.MULTI_TOUCH_NAV -> Unit
                                }
                            }

                            // Clean intentional single-finger tap ONLY (never fired after pinch or pan!)
                            if (mode == GridGestureMode.PENDING_SINGLE && !hadMultiTouch) {
                                if (initialHit != null) {
                                    currentOnSelect(initialHit.note.id)
                                } else {
                                    val stepIdx = PianoRollViewportMath.screenXToStep(
                                        screenX = downPos.x,
                                        viewport = viewport,
                                        stepCount = currentStepCount,
                                        baseStepWidthPx = baseStepWidthPx
                                    )
                                    val midiPitch = PianoRollViewportMath.screenYToMidiPitch(
                                        screenY = downPos.y,
                                        viewport = viewport,
                                        baseRowHeightPx = baseRowHeightPx
                                    )
                                    currentOnPlaceOrSelect(midiPitch, stepIdx)
                                }
                            }
                        }
                    }
                    .testTag("piano_roll_grid_canvas")
            ) {
                val sw = PianoRollViewportMath.stepWidthPx(baseStepWidthPx, viewport.zoomX)
                val rh = PianoRollViewportMath.rowHeightPx(baseRowHeightPx, viewport.zoomY)

                val firstRow = floor(viewport.scrollY / rh).toInt()
                    .coerceIn(0, PianoRollViewportMath.TOTAL_PITCH_ROWS - 1)
                val lastRow = ceil((viewport.scrollY + size.height) / rh).toInt()
                    .coerceIn(0, PianoRollViewportMath.TOTAL_PITCH_ROWS - 1)
                val firstStep = floor(viewport.scrollX / sw).toInt().coerceIn(0, stepCount - 1)
                val lastStep = ceil((viewport.scrollX + size.width) / sw).toInt().coerceIn(0, stepCount - 1)

                val contentEndX = (stepCount * sw - viewport.scrollX).coerceAtMost(size.width)

                // 1. Alternating bar background shading (FL Studio-style bar contrast)
                val firstBar = firstStep / 16
                val lastBar = lastStep / 16
                for (bar in firstBar..lastBar) {
                    if (bar % 2 == 1) {
                        val barLeft = (bar * 16 * sw - viewport.scrollX).coerceAtLeast(0f)
                        val barRight = ((bar + 1) * 16 * sw - viewport.scrollX).coerceAtMost(contentEndX)
                        if (barRight > barLeft) {
                            drawRect(
                                color = Color(0xFF0E162A).copy(alpha = 0.55f),
                                topLeft = Offset(barLeft, 0f),
                                size = Size(barRight - barLeft, size.height)
                            )
                        }
                    }
                }

                // 2. Visible horizontal pitch rows (black/white key lanes + octave dividers)
                for (row in firstRow..lastRow) {
                    val midiNote = PianoRollViewportMath.rowIndexToPitch(row)
                    val y = row * rh - viewport.scrollY
                    val isBlack = MidiNoteUtils.isBlackKey(midiNote)
                    val isC = midiNote % 12 == 0

                    drawRect(
                        color = if (isBlack) {
                            StudioObsidian.copy(alpha = 0.58f)
                        } else {
                            StudioNavySurface.copy(alpha = 0.36f)
                        },
                        topLeft = Offset(0f, y),
                        size = Size(contentEndX.coerceAtLeast(0f), rh)
                    )
                    drawLine(
                        color = if (isC) {
                            ElectricBlue.copy(alpha = 0.55f)
                        } else {
                            StudioBorderSubtle.copy(alpha = 0.38f)
                        },
                        start = Offset(0f, y + rh),
                        end = Offset(contentEndX.coerceAtLeast(0f), y + rh),
                        strokeWidth = if (isC) 1.5f else 0.75f
                    )
                }

                // 3. Visible vertical step gridlines (bar / beat / 16th) + playhead column highlight
                val showSubdivisionLines = (sw / density.density) >= 12f
                for (step in firstStep..lastStep) {
                    val x = step * sw - viewport.scrollX
                    val isBar = step % 16 == 0
                    val isBeat = step % 4 == 0

                    if (step == currentStep) {
                        drawRect(
                            color = ElectricBlueContainer.copy(alpha = 0.48f),
                            topLeft = Offset(x, 0f),
                            size = Size(sw, size.height)
                        )
                    } else if (isRecording && currentStep < 0 && step == stepRecordCursor) {
                        drawRect(
                            color = StatusUnsupported.copy(alpha = 0.16f),
                            topLeft = Offset(x, 0f),
                            size = Size(sw, size.height)
                        )
                    }

                    if (isBar || isBeat || showSubdivisionLines) {
                        drawLine(
                            color = when {
                                isBar -> ElectricBlueBright.copy(alpha = 0.52f)
                                isBeat -> StudioBorderStrong.copy(alpha = 0.85f)
                                else -> StudioBorderSubtle.copy(alpha = 0.40f)
                            },
                            start = Offset(x, 0f),
                            end = Offset(x, size.height),
                            strokeWidth = when {
                                isBar -> 1.8f
                                isBeat -> 1.3f
                                else -> 0.75f
                            }
                        )
                    }
                }

                // Right boundary line at pattern end
                if (contentEndX <= size.width) {
                    drawLine(
                        color = ElectricBlueBright.copy(alpha = 0.75f),
                        start = Offset(contentEndX, 0f),
                        end = Offset(contentEndX, size.height),
                        strokeWidth = 2f
                    )
                }

                // 4. Visible MIDI Note Blocks (pure visual projection of immutable MidiNoteEvent data;
                //    viewport-sliced horizontally so long notes stay visible & labeled during scroll/playback)
                val inset = 1.5.dp.toPx().coerceAtMost(rh * 0.12f)
                val corner = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                val visibleProjectedNotes = PianoRollViewportMath.projectVisibleNotes(
                    notes = notes,
                    viewport = viewport,
                    baseStepWidthPx = baseStepWidthPx,
                    baseRowHeightPx = baseRowHeightPx,
                    viewportWidthPx = size.width,
                    viewportHeightPx = size.height
                )

                for (projected in visibleProjectedNotes) {
                    val note = projected.note
                    val isSelected = note.id == selectedNoteId
                    val velAlpha = (0.55f + (note.velocity / 127f) * 0.45f).coerceIn(0.55f, 1f)
                    val fillColor = if (isSelected) {
                        VividViolet.copy(alpha = velAlpha)
                    } else {
                        ElectricBlue.copy(alpha = velAlpha)
                    }

                    val leftInset = if (projected.clippedLeft) 0f else inset
                    val rightInset = if (projected.clippedRight) 0f else inset
                    val blockLeft = projected.visibleLeftPx + leftInset
                    val blockTop = projected.topPx + inset
                    val blockW = (projected.visibleWidthPx - leftInset - rightInset).coerceAtLeast(3f)
                    val blockH = (rh - inset * 2f).coerceAtLeast(3f)

                    // Note body fill
                    drawRoundRect(
                        color = fillColor,
                        topLeft = Offset(blockLeft, blockTop),
                        size = Size(blockW, blockH),
                        cornerRadius = corner
                    )

                    // Bottom velocity bar accent inside note
                    val velBarHeight = 2.dp.toPx().coerceAtMost(blockH * 0.25f)
                    val velBarWidth = (blockW * (note.velocity / 127f)).coerceIn(2f, blockW)
                    drawRect(
                        color = if (isSelected) Color.White.copy(alpha = 0.65f) else ElectricBlueBright.copy(alpha = 0.75f),
                        topLeft = Offset(blockLeft, blockTop + blockH - velBarHeight),
                        size = Size(velBarWidth, velBarHeight)
                    )

                    // Right-edge resize grip indicator (only when true right end is visible)
                    if (!projected.clippedRight && blockW >= 14f) {
                        val gripWidth = (8.dp.toPx()).coerceAtMost(blockW * 0.3f)
                        val gripLeft = blockLeft + blockW - gripWidth
                        drawRect(
                            color = Color.White.copy(alpha = if (isSelected) 0.28f else 0.16f),
                            topLeft = Offset(gripLeft, blockTop),
                            size = Size(gripWidth, blockH)
                        )
                        val barH = (blockH * 0.48f).coerceAtLeast(3f)
                        drawLine(
                            color = if (isSelected) Color.White else VividVioletBright,
                            start = Offset(gripLeft + gripWidth * 0.5f, blockTop + (blockH - barH) / 2f),
                            end = Offset(gripLeft + gripWidth * 0.5f, blockTop + (blockH + barH) / 2f),
                            strokeWidth = 1.6f
                        )
                    }

                    // Crisp note outline
                    drawRoundRect(
                        color = if (isSelected) Color.White else ElectricBlueBright.copy(alpha = 0.9f),
                        topLeft = Offset(blockLeft, blockTop),
                        size = Size(blockW, blockH),
                        cornerRadius = corner,
                        style = Stroke(width = if (isSelected) 1.8f else 1f)
                    )

                    // Draw pitch label pinned inside the visible slice so long notes remain legible
                    if (blockW >= 26.dp.toPx() && blockH >= 13.dp.toPx()) {
                        val measured = textMeasurer.measure(
                            text = MidiNoteUtils.noteName(note.midiNote),
                            style = noteLabelStyle
                        )
                        if (measured.size.width + 6f < blockW - 6f) {
                            drawText(
                                textLayoutResult = measured,
                                topLeft = Offset(
                                    blockLeft + 4.dp.toPx(),
                                    blockTop + (blockH - measured.size.height) / 2f
                                )
                            )
                        }
                    }
                }

                // 5. Crisp Playhead Vertical Line over notes (always aligned with timeline)
                if (currentStep in 0 until stepCount) {
                    val playheadX = currentStep * sw - viewport.scrollX
                    if (playheadX in -2f..(size.width + 2f)) {
                        drawLine(
                            color = Color.White.copy(alpha = 0.92f),
                            start = Offset(playheadX, 0f),
                            end = Offset(playheadX, size.height),
                            strokeWidth = 2f
                        )
                    }
                }
            }
        }
    }
}
