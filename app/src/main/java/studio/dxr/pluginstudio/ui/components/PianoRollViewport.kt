package studio.dxr.pluginstudio.ui.components

import studio.dxr.pluginstudio.model.MidiNoteEvent
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure visual viewport state for the FL Studio-style Piano Roll.
 *
 * Strictly represents a camera/projection transform over immutable MIDI note data —
 * zooming and panning NEVER mutate note startStep, durationSteps, midiNote, or velocity.
 */
data class PianoRollViewport(
    val zoomX: Float = 1f,
    val zoomY: Float = 1f,
    val scrollX: Float = 0f,
    val scrollY: Float = 0f
) {
    val zoomXPercent: Int
        get() = (zoomX * 100f).roundToInt()

    val zoomYPercent: Int
        get() = (zoomY * 100f).roundToInt()
}

data class NoteHitResult(
    val note: MidiNoteEvent,
    val isResizeHandle: Boolean
)

data class AxisPinchScales(
    val scaleX: Float,
    val scaleY: Float
)

/**
 * Stateless mathematical projection, focal-point zoom, clamping, fit-pattern, and hit-testing
 * utilities for [PianoRollView]. Fully testable on the JVM without Android runtime dependencies.
 */
object PianoRollViewportMath {
    const val MIN_MIDI_PITCH = 24   // C1
    const val MAX_MIDI_PITCH = 108  // C8
    const val TOTAL_PITCH_ROWS = MAX_MIDI_PITCH - MIN_MIDI_PITCH + 1 // 85 semitones (7 octaves + C8)

    const val BASE_STEP_WIDTH_DP = 36f
    const val BASE_ROW_HEIGHT_DP = 24f

    const val MIN_ZOOM_X = 0.18f    // 18% — bird's-eye overview of 64–128 steps (4–8 bars)
    const val MAX_ZOOM_X = 3.50f    // 350% — high-precision beat & 16th-step editing
    const val MIN_ZOOM_Y = 0.25f    // 25% — compact multi-octave overview (3–4+ octaves)
    const val MAX_ZOOM_Y = 2.60f    // 260% — tall precision piano keys

    const val BUTTON_ZOOM_FACTOR = 1.25f

    fun stepWidthPx(baseStepWidthPx: Float, zoomX: Float): Float {
        return baseStepWidthPx * zoomX.coerceIn(MIN_ZOOM_X, MAX_ZOOM_X)
    }

    fun rowHeightPx(baseRowHeightPx: Float, zoomY: Float): Float {
        return baseRowHeightPx * zoomY.coerceIn(MIN_ZOOM_Y, MAX_ZOOM_Y)
    }

    fun contentWidthPx(stepCount: Int, baseStepWidthPx: Float, zoomX: Float): Float {
        return stepCount.coerceAtLeast(1) * stepWidthPx(baseStepWidthPx, zoomX)
    }

    fun contentHeightPx(baseRowHeightPx: Float, zoomY: Float): Float {
        return TOTAL_PITCH_ROWS * rowHeightPx(baseRowHeightPx, zoomY)
    }

    fun clamp(
        viewport: PianoRollViewport,
        stepCount: Int,
        baseStepWidthPx: Float,
        baseRowHeightPx: Float,
        viewportWidthPx: Float,
        viewportHeightPx: Float
    ): PianoRollViewport {
        val clampedZoomX = viewport.zoomX.coerceIn(MIN_ZOOM_X, MAX_ZOOM_X)
        val clampedZoomY = viewport.zoomY.coerceIn(MIN_ZOOM_Y, MAX_ZOOM_Y)
        val maxScrollX = (contentWidthPx(stepCount, baseStepWidthPx, clampedZoomX) - viewportWidthPx.coerceAtLeast(0f))
            .coerceAtLeast(0f)
        val maxScrollY = (contentHeightPx(baseRowHeightPx, clampedZoomY) - viewportHeightPx.coerceAtLeast(0f))
            .coerceAtLeast(0f)
        return PianoRollViewport(
            zoomX = clampedZoomX,
            zoomY = clampedZoomY,
            scrollX = viewport.scrollX.coerceIn(0f, maxScrollX),
            scrollY = viewport.scrollY.coerceIn(0f, maxScrollY)
        )
    }

    fun panBy(
        viewport: PianoRollViewport,
        deltaScreenX: Float,
        deltaScreenY: Float,
        stepCount: Int,
        baseStepWidthPx: Float,
        baseRowHeightPx: Float,
        viewportWidthPx: Float,
        viewportHeightPx: Float
    ): PianoRollViewport {
        return clamp(
            viewport = viewport.copy(
                scrollX = viewport.scrollX - deltaScreenX,
                scrollY = viewport.scrollY - deltaScreenY
            ),
            stepCount = stepCount,
            baseStepWidthPx = baseStepWidthPx,
            baseRowHeightPx = baseRowHeightPx,
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = viewportHeightPx
        )
    }

    /**
     * Zooms horizontally and/or vertically around [focalScreenX]/[focalScreenY] while keeping
     * the exact underlying MIDI step & pitch pinned beneath the focal point.
     */
    fun zoomAroundFocalPoint(
        viewport: PianoRollViewport,
        scaleX: Float,
        scaleY: Float,
        focalScreenX: Float,
        focalScreenY: Float,
        stepCount: Int,
        baseStepWidthPx: Float,
        baseRowHeightPx: Float,
        viewportWidthPx: Float,
        viewportHeightPx: Float
    ): PianoRollViewport {
        return zoomAndPanAroundFocalPoint(
            viewport = viewport,
            scaleX = scaleX,
            scaleY = scaleY,
            prevFocalX = focalScreenX,
            prevFocalY = focalScreenY,
            currFocalX = focalScreenX,
            currFocalY = focalScreenY,
            stepCount = stepCount,
            baseStepWidthPx = baseStepWidthPx,
            baseRowHeightPx = baseRowHeightPx,
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = viewportHeightPx
        )
    }

    /**
     * Atomically applies independent two-axis pinch scaling and simultaneous centroid panning.
     * The content coordinate under (prevFocalX, prevFocalY) is mapped directly to (currFocalX, currFocalY).
     */
    fun zoomAndPanAroundFocalPoint(
        viewport: PianoRollViewport,
        scaleX: Float,
        scaleY: Float,
        prevFocalX: Float,
        prevFocalY: Float,
        currFocalX: Float,
        currFocalY: Float,
        stepCount: Int,
        baseStepWidthPx: Float,
        baseRowHeightPx: Float,
        viewportWidthPx: Float,
        viewportHeightPx: Float
    ): PianoRollViewport {
        val oldZoomX = viewport.zoomX.coerceIn(MIN_ZOOM_X, MAX_ZOOM_X)
        val oldZoomY = viewport.zoomY.coerceIn(MIN_ZOOM_Y, MAX_ZOOM_Y)
        val newZoomX = (oldZoomX * scaleX).coerceIn(MIN_ZOOM_X, MAX_ZOOM_X)
        val newZoomY = (oldZoomY * scaleY).coerceIn(MIN_ZOOM_Y, MAX_ZOOM_Y)

        val ratioX = newZoomX / oldZoomX
        val ratioY = newZoomY / oldZoomY

        val newScrollX = (viewport.scrollX + prevFocalX) * ratioX - currFocalX
        val newScrollY = (viewport.scrollY + prevFocalY) * ratioY - currFocalY

        return clamp(
            viewport = PianoRollViewport(
                zoomX = newZoomX,
                zoomY = newZoomY,
                scrollX = newScrollX,
                scrollY = newScrollY
            ),
            stepCount = stepCount,
            baseStepWidthPx = baseStepWidthPx,
            baseRowHeightPx = baseRowHeightPx,
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = viewportHeightPx
        )
    }

    /**
     * Computes independent horizontal and vertical pinch scale factors from two touch points.
     * - Primarily horizontal finger spread zooms X only.
     * - Primarily vertical finger spread zooms Y only.
     * - Diagonal spread zooms both X and Y independently.
     * Clamps per-frame spikes to [0.75f, 1.35f] for jitter-free Android touchscreen behavior.
     */
    fun computeAxisPinchScales(
        prevDx: Float,
        prevDy: Float,
        currDx: Float,
        currDy: Float,
        minAxisSpanPx: Float
    ): AxisPinchScales {
        val absPrevDx = abs(prevDx)
        val absPrevDy = abs(prevDy)
        val absCurrDx = abs(currDx)
        val absCurrDy = abs(currDy)

        val validX = absPrevDx >= minAxisSpanPx && absCurrDx >= minAxisSpanPx
        val validY = absPrevDy >= minAxisSpanPx && absCurrDy >= minAxisSpanPx

        val rawScaleX = if (validX) (absCurrDx / absPrevDx).coerceIn(0.75f, 1.35f) else 1f
        val rawScaleY = if (validY) (absCurrDy / absPrevDy).coerceIn(0.75f, 1.35f) else 1f

        val dominantHorizontal = absCurrDx > absCurrDy * 1.35f && absPrevDx > absPrevDy * 1.35f
        val dominantVertical = absCurrDy > absCurrDx * 1.35f && absPrevDy > absPrevDx * 1.35f

        return when {
            dominantHorizontal -> AxisPinchScales(scaleX = rawScaleX, scaleY = 1f)
            dominantVertical -> AxisPinchScales(scaleX = 1f, scaleY = rawScaleY)
            else -> AxisPinchScales(scaleX = rawScaleX, scaleY = rawScaleY)
        }
    }

    // --- Pure Visual Coordinate Projections ---

    fun stepToScreenX(step: Float, viewport: PianoRollViewport, baseStepWidthPx: Float): Float {
        return step * stepWidthPx(baseStepWidthPx, viewport.zoomX) - viewport.scrollX
    }

    fun pitchToRowIndex(midiNote: Int): Int {
        return MAX_MIDI_PITCH - midiNote.coerceIn(MIN_MIDI_PITCH, MAX_MIDI_PITCH)
    }

    fun rowIndexToPitch(rowIndex: Int): Int {
        return (MAX_MIDI_PITCH - rowIndex).coerceIn(MIN_MIDI_PITCH, MAX_MIDI_PITCH)
    }

    fun pitchToScreenY(midiNote: Int, viewport: PianoRollViewport, baseRowHeightPx: Float): Float {
        return pitchToRowIndex(midiNote) * rowHeightPx(baseRowHeightPx, viewport.zoomY) - viewport.scrollY
    }

    fun screenXToStep(
        screenX: Float,
        viewport: PianoRollViewport,
        stepCount: Int,
        baseStepWidthPx: Float
    ): Int {
        val sw = stepWidthPx(baseStepWidthPx, viewport.zoomX)
        if (sw <= 0f) return 0
        return floor((screenX + viewport.scrollX) / sw).toInt().coerceIn(0, (stepCount - 1).coerceAtLeast(0))
    }

    fun screenYToMidiPitch(
        screenY: Float,
        viewport: PianoRollViewport,
        baseRowHeightPx: Float
    ): Int {
        val rh = rowHeightPx(baseRowHeightPx, viewport.zoomY)
        if (rh <= 0f) return 60
        val row = floor((screenY + viewport.scrollY) / rh).toInt()
        return rowIndexToPitch(row)
    }

    fun scrollYForOctave(
        baseOctave: Int,
        baseRowHeightPx: Float,
        zoomY: Float,
        viewportHeightPx: Float
    ): Float {
        // Center on C{baseOctave}..C{baseOctave+1} (e.g. baseOctave=4 -> center near F#4 / MIDI 66)
        val centerMidi = ((baseOctave + 1) * 12 + 6).coerceIn(MIN_MIDI_PITCH, MAX_MIDI_PITCH)
        val centerRow = pitchToRowIndex(centerMidi)
        val rh = rowHeightPx(baseRowHeightPx, zoomY)
        val targetScrollY = (centerRow + 0.5f) * rh - viewportHeightPx / 2f
        val maxScrollY = (contentHeightPx(baseRowHeightPx, zoomY) - viewportHeightPx.coerceAtLeast(0f)).coerceAtLeast(0f)
        return targetScrollY.coerceIn(0f, maxScrollY)
    }

    fun resetZoom(
        baseOctave: Int,
        stepCount: Int,
        baseStepWidthPx: Float,
        baseRowHeightPx: Float,
        viewportWidthPx: Float,
        viewportHeightPx: Float
    ): PianoRollViewport {
        val scrollY = scrollYForOctave(baseOctave, baseRowHeightPx, 1f, viewportHeightPx)
        return clamp(
            viewport = PianoRollViewport(zoomX = 1f, zoomY = 1f, scrollX = 0f, scrollY = scrollY),
            stepCount = stepCount,
            baseStepWidthPx = baseStepWidthPx,
            baseRowHeightPx = baseRowHeightPx,
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = viewportHeightPx
        )
    }

    fun fitPattern(
        notes: List<MidiNoteEvent>,
        stepCount: Int,
        baseOctave: Int,
        baseStepWidthPx: Float,
        baseRowHeightPx: Float,
        viewportWidthPx: Float,
        viewportHeightPx: Float
    ): PianoRollViewport {
        val safeSteps = max(
            stepCount.coerceAtLeast(16),
            notes.maxOfOrNull { it.startStep + it.durationSteps.coerceAtLeast(1) } ?: stepCount
        )
        val fitZoomX = if (viewportWidthPx > 0f && baseStepWidthPx > 0f) {
            (viewportWidthPx / (safeSteps * baseStepWidthPx)).coerceIn(MIN_ZOOM_X, MAX_ZOOM_X)
        } else {
            1f
        }

        val (fitZoomY, fitScrollY) = if (notes.isNotEmpty() && viewportHeightPx > 0f && baseRowHeightPx > 0f) {
            val minPitch = notes.minOf { it.midiNote }.coerceIn(MIN_MIDI_PITCH, MAX_MIDI_PITCH)
            val maxPitch = notes.maxOf { it.midiNote }.coerceIn(MIN_MIDI_PITCH, MAX_MIDI_PITCH)
            val paddedMin = (minPitch - 2).coerceAtLeast(MIN_MIDI_PITCH)
            val paddedMax = (maxPitch + 2).coerceAtMost(MAX_MIDI_PITCH)
            val spanRows = (paddedMax - paddedMin + 1).coerceAtLeast(10)
            val targetZoomY = (viewportHeightPx / (spanRows * baseRowHeightPx)).coerceIn(MIN_ZOOM_Y, MAX_ZOOM_Y)
            val centerMidi = (paddedMin + paddedMax) / 2f
            val centerRow = MAX_MIDI_PITCH - centerMidi
            val rh = rowHeightPx(baseRowHeightPx, targetZoomY)
            val targetScrollY = (centerRow + 0.5f) * rh - viewportHeightPx / 2f
            targetZoomY to targetScrollY
        } else {
            1f to scrollYForOctave(baseOctave, baseRowHeightPx, 1f, viewportHeightPx)
        }

        return clamp(
            viewport = PianoRollViewport(
                zoomX = fitZoomX,
                zoomY = fitZoomY,
                scrollX = 0f,
                scrollY = fitScrollY
            ),
            stepCount = stepCount,
            baseStepWidthPx = baseStepWidthPx,
            baseRowHeightPx = baseRowHeightPx,
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = viewportHeightPx
        )
    }

    /**
     * Hit-tests screen coordinates against projected MIDI notes using the exact active viewport.
     * Checks in reverse order so top-most/selected notes take priority.
     */
    fun hitTestNote(
        screenX: Float,
        screenY: Float,
        notes: List<MidiNoteEvent>,
        selectedNoteId: String?,
        viewport: PianoRollViewport,
        baseStepWidthPx: Float,
        baseRowHeightPx: Float,
        resizeHandlePx: Float
    ): NoteHitResult? {
        val sw = stepWidthPx(baseStepWidthPx, viewport.zoomX)
        val rh = rowHeightPx(baseRowHeightPx, viewport.zoomY)
        if (sw <= 0f || rh <= 0f) return null

        // Check selected note first for crisp re-editing, then reverse draw order
        val ordered = if (selectedNoteId != null) {
            val sel = notes.firstOrNull { it.id == selectedNoteId }
            if (sel != null) listOf(sel) + notes.asReversed().filterNot { it.id == selectedNoteId }
            else notes.asReversed()
        } else {
            notes.asReversed()
        }

        for (note in ordered) {
            if (note.midiNote !in MIN_MIDI_PITCH..MAX_MIDI_PITCH) continue
            val left = note.startStep * sw - viewport.scrollX
            val width = note.durationSteps.coerceAtLeast(1) * sw
            val right = left + width
            val top = pitchToRowIndex(note.midiNote) * rh - viewport.scrollY
            val bottom = top + rh

            if (screenX in left..right && screenY in top..bottom) {
                val handleWidth = min(max(resizeHandlePx, width * 0.25f), width * 0.42f)
                val isResize = screenX >= (right - handleWidth) && width >= 12f
                return NoteHitResult(note = note, isResizeHandle = isResize)
            }
        }
        return null
    }

    /**
     * Pure viewport projection of a MIDI note block. Guarantees that any note intersecting the
     * visible viewport (including long sustained chords whose startStep scrolled off the left
     * edge) remains visible and cleanly bounded without mutating the underlying [MidiNoteEvent].
     */
    data class ProjectedMidiNote(
        val note: MidiNoteEvent,
        val fullLeftPx: Float,
        val fullRightPx: Float,
        val visibleLeftPx: Float,
        val visibleRightPx: Float,
        val topPx: Float,
        val bottomPx: Float,
        val clippedLeft: Boolean,
        val clippedRight: Boolean
    ) {
        val visibleWidthPx: Float get() = (visibleRightPx - visibleLeftPx).coerceAtLeast(0f)
        val heightPx: Float get() = (bottomPx - topPx).coerceAtLeast(0f)
    }

    fun projectVisibleNotes(
        notes: List<MidiNoteEvent>,
        viewport: PianoRollViewport,
        baseStepWidthPx: Float,
        baseRowHeightPx: Float,
        viewportWidthPx: Float,
        viewportHeightPx: Float
    ): List<ProjectedMidiNote> {
        if (viewportWidthPx <= 0f || viewportHeightPx <= 0f) return emptyList()
        val sw = stepWidthPx(baseStepWidthPx, viewport.zoomX)
        val rh = rowHeightPx(baseRowHeightPx, viewport.zoomY)
        if (sw <= 0f || rh <= 0f) return emptyList()

        return buildList(notes.size) {
            for (note in notes) {
                val rowIdx = pitchToRowIndex(note.midiNote)
                val top = rowIdx * rh - viewport.scrollY
                val bottom = top + rh
                if (bottom <= 0f || top >= viewportHeightPx) continue

                val fullLeft = note.startStep * sw - viewport.scrollX
                val fullWidth = note.durationSteps.coerceAtLeast(1) * sw
                val fullRight = fullLeft + fullWidth
                if (fullRight <= 0f || fullLeft >= viewportWidthPx) continue

                val visLeft = fullLeft.coerceIn(0f, viewportWidthPx)
                val visRight = fullRight.coerceIn(visLeft, viewportWidthPx)
                if (visRight <= visLeft) continue

                add(
                    ProjectedMidiNote(
                        note = note,
                        fullLeftPx = fullLeft,
                        fullRightPx = fullRight,
                        visibleLeftPx = visLeft,
                        visibleRightPx = visRight,
                        topPx = top,
                        bottomPx = bottom,
                        clippedLeft = fullLeft < -0.5f,
                        clippedRight = fullRight > viewportWidthPx + 0.5f
                    )
                )
            }
        }
    }

    /**
     * Calculates how many octaves are currently visible vertically for HUD telemetry.
     */
    fun visibleOctaves(viewportHeightPx: Float, baseRowHeightPx: Float, zoomY: Float): Float {
        val rh = rowHeightPx(baseRowHeightPx, zoomY)
        if (rh <= 0f || viewportHeightPx <= 0f) return 2f
        return (viewportHeightPx / (rh * 12f))
    }
}
