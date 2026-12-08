package studio.dxr.pluginstudio.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.model.MidiNoteEvent
import studio.dxr.pluginstudio.model.MidiNoteUtils
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.StatusUnsupported
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyContainer
import studio.dxr.pluginstudio.ui.theme.StudioNavyDeep
import studio.dxr.pluginstudio.ui.theme.StudioNavySurface
import studio.dxr.pluginstudio.ui.theme.StudioObsidian
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import kotlin.math.roundToInt

/**
 * Interactive Piano Roll with tap-to-place notes, drag-to-move pitch/step, and right-edge
 * drag-to-resize note duration. All MIDI edits are dispatched to the dedicated MidiWorkspaceEngine.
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
    modifier: Modifier = Modifier
) {
    // 2 full octaves (24 semitones) visible vertically
    val pitchRows = remember(baseOctave) {
        val low = ((baseOctave + 1) * 12).coerceIn(24, 84)
        val high = (low + 23).coerceAtMost(108)
        (high downTo low).toList()
    }
    val highestMidi = pitchRows.first()
    val lowestMidi = pitchRows.last()

    val stepWidth = 38.dp
    val rowHeight = 26.dp
    val density = LocalDensity.current
    val stepWidthPx = with(density) { stepWidth.toPx() }
    val rowHeightPx = with(density) { rowHeight.toPx() }

    val horizScroll = rememberScrollState()
    val vertScroll = rememberScrollState()

    val currentOnPlaceOrSelect by rememberUpdatedState(onPlaceOrSelectNote)
    val currentOnSelect by rememberUpdatedState(onSelectNote)
    val currentOnMove by rememberUpdatedState(onMoveNote)
    val currentOnResize by rememberUpdatedState(onResizeNote)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(StudioObsidian)
            .testTag("piano_roll_view")
    ) {
        // Step timeline header
        Row(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .width(48.dp)
                    .height(22.dp)
                    .background(StudioNavySurface)
                    .border(0.5.dp, StudioBorderSubtle),
                contentAlignment = Alignment.Center
            ) {
                Text("PITCH", style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary)
            }
            Row(modifier = Modifier.horizontalScroll(horizScroll)) {
                for (step in 0 until stepCount) {
                    val isPlayhead = step == currentStep
                    val isRecordStep = isRecording && currentStep < 0 && step == stepRecordCursor
                    val isBeat = step % 4 == 0
                    Box(
                        modifier = Modifier
                            .width(stepWidth)
                            .height(22.dp)
                            .background(
                                when {
                                    isPlayhead -> ElectricBlue
                                    isRecordStep -> StatusUnsupported.copy(alpha = 0.65f)
                                    isBeat -> StudioNavyContainer
                                    else -> StudioNavyDeep
                                }
                            )
                            .border(0.5.dp, StudioBorderSubtle),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isBeat) "${(step / 4) + 1}.1" else "${step + 1}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isPlayhead || isRecordStep) Color.White else StudioTextSecondary
                        )
                    }
                }
            }
        }

        // Scrollable pitch keys + interactive note grid
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(vertScroll)
        ) {
            // Left pitch column
            Column(modifier = Modifier.width(48.dp)) {
                pitchRows.forEach { midiNote ->
                    val isBlack = MidiNoteUtils.isBlackKey(midiNote)
                    val isC = midiNote % 12 == 0
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(rowHeight)
                            .background(if (isBlack) StudioObsidian else StudioNavyContainer)
                            .border(0.5.dp, StudioBorderSubtle),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = MidiNoteUtils.noteName(midiNote),
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                isC -> ElectricBlueBright
                                isBlack -> StudioTextSecondary
                                else -> MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                }
            }

            // Horizontally scrollable grid canvas + draggable/resizable note blocks
            Box(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(horizScroll)
            ) {
                val totalGridWidth = stepWidth * stepCount
                val totalGridHeight = rowHeight * pitchRows.size

                Box(
                    modifier = Modifier
                        .width(totalGridWidth)
                        .height(totalGridHeight)
                ) {
                    // Grid background canvas + tap-to-place empty cell handler
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(pitchRows, stepCount, stepWidthPx, rowHeightPx) {
                                detectTapGestures { offset ->
                                    val stepIdx = (offset.x / stepWidthPx).toInt().coerceIn(0, stepCount - 1)
                                    val rowIdx = (offset.y / rowHeightPx).toInt().coerceIn(0, pitchRows.lastIndex)
                                    currentOnPlaceOrSelect(pitchRows[rowIdx], stepIdx)
                                }
                            }
                    ) {
                        // Draw horizontal pitch rows
                        pitchRows.forEachIndexed { idx, midiNote ->
                            val y = idx * rowHeightPx
                            val isBlack = MidiNoteUtils.isBlackKey(midiNote)
                            drawRect(
                                color = if (isBlack) StudioObsidian else StudioNavySurface.copy(alpha = 0.55f),
                                topLeft = Offset(0f, y),
                                size = Size(size.width, rowHeightPx)
                            )
                            drawLine(
                                color = StudioBorderSubtle.copy(alpha = if (midiNote % 12 == 0) 0.85f else 0.4f),
                                start = Offset(0f, y + rowHeightPx),
                                end = Offset(size.width, y + rowHeightPx),
                                strokeWidth = if (midiNote % 12 == 0) 1.5f else 0.8f
                            )
                        }

                        // Draw vertical step gridlines & playhead highlight
                        for (step in 0 until stepCount) {
                            val x = step * stepWidthPx
                            val isBeat = step % 4 == 0
                            if (step == currentStep) {
                                drawRect(
                                    color = ElectricBlueContainer.copy(alpha = 0.52f),
                                    topLeft = Offset(x, 0f),
                                    size = Size(stepWidthPx, size.height)
                                )
                            } else if (isRecording && currentStep < 0 && step == stepRecordCursor) {
                                drawRect(
                                    color = StatusUnsupported.copy(alpha = 0.16f),
                                    topLeft = Offset(x, 0f),
                                    size = Size(stepWidthPx, size.height)
                                )
                            }
                            drawLine(
                                color = StudioBorderSubtle.copy(alpha = if (isBeat) 0.9f else 0.45f),
                                start = Offset(x, 0f),
                                end = Offset(x, size.height),
                                strokeWidth = if (isBeat) 1.6f else 0.8f
                            )
                        }
                    }

                    // Positioned draggable & resizable MIDI note blocks
                    val visibleNotes = notes.filter { it.midiNote in lowestMidi..highestMidi }
                    visibleNotes.forEach { note ->
                        val rowIndex = highestMidi - note.midiNote
                        val isSelected = note.id == selectedNoteId
                        val alpha = (0.52f + (note.velocity / 127f) * 0.48f).coerceIn(0.52f, 1f)
                        val blockColor = if (isSelected) VividViolet.copy(alpha = alpha) else ElectricBlue.copy(alpha = alpha)
                        val blockWidthDp = (stepWidth * note.durationSteps.coerceAtLeast(1)).coerceAtLeast(stepWidth)

                        val currentNote by rememberUpdatedState(note)

                        Box(
                            modifier = Modifier
                                .offset(x = stepWidth * note.startStep, y = rowHeight * rowIndex)
                                .width(blockWidthDp)
                                .height(rowHeight)
                                .padding(1.5.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(blockColor)
                                .border(
                                    width = if (isSelected) 1.5.dp else 0.8.dp,
                                    color = if (isSelected) Color.White else ElectricBlueBright.copy(alpha = 0.85f),
                                    shape = RoundedCornerShape(5.dp)
                                )
                                .testTag("piano_roll_note_${note.id}")
                        ) {
                            // Main note body: tap to select/remove, drag to move pitch & step
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(end = 11.dp)
                                    .pointerInput(note.id, stepWidthPx, rowHeightPx) {
                                        detectTapGestures(
                                            onTap = { currentOnSelect(currentNote.id) }
                                        )
                                    }
                                    .pointerInput(note.id, stepWidthPx, rowHeightPx) {
                                        var originStep = currentNote.startStep
                                        var originPitch = currentNote.midiNote
                                        var totalDragX = 0f
                                        var totalDragY = 0f
                                        detectDragGestures(
                                            onDragStart = {
                                                originStep = currentNote.startStep
                                                originPitch = currentNote.midiNote
                                                totalDragX = 0f
                                                totalDragY = 0f
                                                currentOnSelect(currentNote.id)
                                            },
                                            onDrag = { change, dragAmount ->
                                                change.consume()
                                                totalDragX += dragAmount.x
                                                totalDragY += dragAmount.y
                                                val deltaSteps = (totalDragX / stepWidthPx).roundToInt()
                                                val deltaPitch = -(totalDragY / rowHeightPx).roundToInt()
                                                currentOnMove(
                                                    currentNote.id,
                                                    originPitch + deltaPitch,
                                                    originStep + deltaSteps
                                                )
                                            }
                                        )
                                    },
                                contentAlignment = Alignment.CenterStart
                            ) {
                                Text(
                                    text = MidiNoteUtils.noteName(note.midiNote),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                    maxLines = 1,
                                    modifier = Modifier.padding(start = 4.dp)
                                )
                            }

                            // Right-edge resize drag handle
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .width(12.dp)
                                    .fillMaxHeight()
                                    .background(
                                        if (isSelected) Color.White.copy(alpha = 0.28f)
                                        else Color.White.copy(alpha = 0.14f)
                                    )
                                    .pointerInput(note.id, stepWidthPx) {
                                        var originDuration = currentNote.durationSteps
                                        var totalResizeX = 0f
                                        detectHorizontalDragGestures(
                                            onDragStart = {
                                                originDuration = currentNote.durationSteps
                                                totalResizeX = 0f
                                                currentOnSelect(currentNote.id)
                                            },
                                            onHorizontalDrag = { change, dragAmount ->
                                                change.consume()
                                                totalResizeX += dragAmount
                                                val deltaSteps = (totalResizeX / stepWidthPx).roundToInt()
                                                currentOnResize(
                                                    currentNote.id,
                                                    (originDuration + deltaSteps).coerceIn(1, 16)
                                                )
                                            }
                                        )
                                    }
                                    .testTag("piano_roll_resize_${note.id}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(2.dp)
                                        .height(10.dp)
                                        .clip(RoundedCornerShape(1.dp))
                                        .background(if (isSelected) Color.White else VividVioletBright)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
