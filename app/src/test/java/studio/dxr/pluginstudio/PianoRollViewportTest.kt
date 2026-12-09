package studio.dxr.pluginstudio

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.dxr.pluginstudio.midi.MidiFileCodec
import studio.dxr.pluginstudio.midi.MidiWorkspaceEngine
import studio.dxr.pluginstudio.model.MidiNoteEvent
import studio.dxr.pluginstudio.ui.components.PianoRollViewport
import studio.dxr.pluginstudio.ui.components.PianoRollViewportMath
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class PianoRollViewportTest {

    private val baseStepPx = 108f   // 36dp at 3x density
    private val baseRowPx = 72f     // 24dp at 3x density
    private val viewportW = 900f
    private val viewportH = 720f

    @Test
    fun `horizontal zoom scales step width around focal point without altering vertical zoom or scrollY`() {
        val initial = PianoRollViewport(zoomX = 1.0f, zoomY = 1.2f, scrollX = 400f, scrollY = 1200f)
        val focalX = 320f
        val focalY = 260f

        // Compute exact fractional step directly under focalX before zoom
        val stepBefore = (initial.scrollX + focalX) / PianoRollViewportMath.stepWidthPx(baseStepPx, initial.zoomX)

        val zoomedIn = PianoRollViewportMath.zoomAroundFocalPoint(
            viewport = initial,
            scaleX = 1.6f,
            scaleY = 1.0f,
            focalScreenX = focalX,
            focalScreenY = focalY,
            stepCount = 64,
            baseStepWidthPx = baseStepPx,
            baseRowHeightPx = baseRowPx,
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH
        )

        assertEquals(1.6f, zoomedIn.zoomX, 0.0001f)
        assertEquals("Vertical zoom must remain untouched during horizontal zoom", 1.2f, zoomedIn.zoomY, 0.0001f)
        assertEquals("Vertical scroll must remain untouched during horizontal zoom", 1200f, zoomedIn.scrollY, 0.0001f)

        // Verify the exact same step remains pinned beneath focalX after zooming in
        val screenXAfter = PianoRollViewportMath.stepToScreenX(stepBefore, zoomedIn, baseStepPx)
        assertEquals("Focal step must stay pinned to focalX", focalX, screenXAfter, 0.01f)

        // Zoom out and clamp to MIN_ZOOM_X
        val zoomedOut = PianoRollViewportMath.zoomAroundFocalPoint(
            viewport = zoomedIn,
            scaleX = 0.05f,
            scaleY = 1.0f,
            focalScreenX = focalX,
            focalScreenY = focalY,
            stepCount = 64,
            baseStepWidthPx = baseStepPx,
            baseRowHeightPx = baseRowPx,
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH
        )
        assertEquals(PianoRollViewportMath.MIN_ZOOM_X, zoomedOut.zoomX, 0.0001f)
    }

    @Test
    fun `vertical zoom scales key height around focal point independently and changes visible octave count`() {
        val initial = PianoRollViewport(zoomX = 1.5f, zoomY = 1.0f, scrollX = 500f, scrollY = 2160f)
        val focalX = 400f
        val focalY = 300f

        val rowBefore = (initial.scrollY + focalY) / PianoRollViewportMath.rowHeightPx(baseRowPx, initial.zoomY)
        val octavesBefore = PianoRollViewportMath.visibleOctaves(viewportH, baseRowPx, initial.zoomY)

        val zoomedOutY = PianoRollViewportMath.zoomAroundFocalPoint(
            viewport = initial,
            scaleX = 1.0f,
            scaleY = 0.5f,
            focalScreenX = focalX,
            focalScreenY = focalY,
            stepCount = 64,
            baseStepWidthPx = baseStepPx,
            baseRowHeightPx = baseRowPx,
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH
        )

        assertEquals(0.5f, zoomedOutY.zoomY, 0.0001f)
        assertEquals("Horizontal zoom must remain untouched during vertical zoom", 1.5f, zoomedOutY.zoomX, 0.0001f)
        assertEquals("Horizontal scroll must remain untouched during vertical zoom", 500f, zoomedOutY.scrollX, 0.0001f)

        val octavesAfter = PianoRollViewportMath.visibleOctaves(viewportH, baseRowPx, zoomedOutY.zoomY)
        assertTrue("Zooming out vertically should show more octaves", octavesAfter > octavesBefore * 1.9f)

        val rowAfter = (zoomedOutY.scrollY + focalY) / PianoRollViewportMath.rowHeightPx(baseRowPx, zoomedOutY.zoomY)
        assertEquals("Focal pitch row must remain pinned to focalY", rowBefore, rowAfter, 0.01f)
    }

    @Test
    fun `axis pinch classifier separates horizontal vertical and diagonal pinch gestures`() {
        // Primarily horizontal finger spread -> zoom X only
        val horiz = PianoRollViewportMath.computeAxisPinchScales(
            prevDx = 200f, prevDy = 40f,
            currDx = 250f, currDy = 44f,
            minAxisSpanPx = 70f
        )
        assertEquals(1.25f, horiz.scaleX, 0.001f)
        assertEquals(1.0f, horiz.scaleY, 0.001f)

        // Primarily vertical finger spread -> zoom Y only
        val vert = PianoRollViewportMath.computeAxisPinchScales(
            prevDx = 35f, prevDy = 200f,
            currDx = 38f, currDy = 160f,
            minAxisSpanPx = 70f
        )
        assertEquals(1.0f, vert.scaleX, 0.001f)
        assertEquals(0.8f, vert.scaleY, 0.001f)

        // Diagonal spread -> scales both axes independently
        val diag = PianoRollViewportMath.computeAxisPinchScales(
            prevDx = 150f, prevDy = 150f,
            currDx = 180f, currDy = 165f,
            minAxisSpanPx = 70f
        )
        assertEquals(1.20f, diag.scaleX, 0.001f)
        assertEquals(1.10f, diag.scaleY, 0.001f)
    }

    @Test
    fun `simultaneous two-finger zoom and pan keeps focal content anchored to moving centroid`() {
        val initial = PianoRollViewport(zoomX = 1.0f, zoomY = 1.0f, scrollX = 600f, scrollY = 2000f)
        val prevFocalX = 300f
        val prevFocalY = 250f
        val currFocalX = 360f // panned right by +60px
        val currFocalY = 210f // panned up by -40px

        val stepUnderPrev = (initial.scrollX + prevFocalX) / PianoRollViewportMath.stepWidthPx(baseStepPx, initial.zoomX)
        val rowUnderPrev = (initial.scrollY + prevFocalY) / PianoRollViewportMath.rowHeightPx(baseRowPx, initial.zoomY)

        val updated = PianoRollViewportMath.zoomAndPanAroundFocalPoint(
            viewport = initial,
            scaleX = 1.25f,
            scaleY = 1.15f,
            prevFocalX = prevFocalX,
            prevFocalY = prevFocalY,
            currFocalX = currFocalX,
            currFocalY = currFocalY,
            stepCount = 64,
            baseStepWidthPx = baseStepPx,
            baseRowHeightPx = baseRowPx,
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH
        )

        val screenX = PianoRollViewportMath.stepToScreenX(stepUnderPrev, updated, baseStepPx)
        val screenY = rowUnderPrev * PianoRollViewportMath.rowHeightPx(baseRowPx, updated.zoomY) - updated.scrollY
        assertEquals(currFocalX, screenX, 0.05f)
        assertEquals(currFocalY, screenY, 0.05f)
    }

    @Test
    fun `hit-testing and coordinate inversion stay exact after arbitrary zooming and panning`() {
        val note = MidiNoteEvent(id = "n_mid", midiNote = 67, startStep = 28, durationSteps = 4, velocity = 110)
        val notes = listOf(note)

        val zoomedPanned = PianoRollViewportMath.clamp(
            viewport = PianoRollViewport(zoomX = 2.2f, zoomY = 1.6f, scrollX = 6200f, scrollY = 4400f),
            stepCount = 64,
            baseStepWidthPx = baseStepPx,
            baseRowHeightPx = baseRowPx,
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH
        )

        // Project note into screen coordinates
        val leftX = PianoRollViewportMath.stepToScreenX(note.startStep.toFloat(), zoomedPanned, baseStepPx)
        val noteW = note.durationSteps * PianoRollViewportMath.stepWidthPx(baseStepPx, zoomedPanned.zoomX)
        val topY = PianoRollViewportMath.pitchToScreenY(note.midiNote, zoomedPanned, baseRowPx)
        val noteH = PianoRollViewportMath.rowHeightPx(baseRowPx, zoomedPanned.zoomY)

        // Tap inside note body -> hits note body (not resize handle)
        val bodyHit = PianoRollViewportMath.hitTestNote(
            screenX = leftX + noteW * 0.35f,
            screenY = topY + noteH * 0.5f,
            notes = notes,
            selectedNoteId = null,
            viewport = zoomedPanned,
            baseStepWidthPx = baseStepPx,
            baseRowHeightPx = baseRowPx,
            resizeHandlePx = 42f
        )
        assertNotNull(bodyHit)
        assertEquals(note.id, bodyHit!!.note.id)
        assertFalse(bodyHit.isResizeHandle)

        // Tap on right resize handle -> hits resize handle
        val resizeHit = PianoRollViewportMath.hitTestNote(
            screenX = leftX + noteW - 8f,
            screenY = topY + noteH * 0.5f,
            notes = notes,
            selectedNoteId = note.id,
            viewport = zoomedPanned,
            baseStepWidthPx = baseStepPx,
            baseRowHeightPx = baseRowPx,
            resizeHandlePx = 42f
        )
        assertNotNull(resizeHit)
        assertEquals(note.id, resizeHit!!.note.id)
        assertTrue(resizeHit.isResizeHandle)

        // Tap empty cell 1 semitone above and 1 step earlier -> exact pitch & step inversion
        val emptyX = PianoRollViewportMath.stepToScreenX(27.5f, zoomedPanned, baseStepPx)
        val emptyY = PianoRollViewportMath.pitchToScreenY(68, zoomedPanned, baseRowPx) + noteH * 0.5f
        val miss = PianoRollViewportMath.hitTestNote(emptyX, emptyY, notes, null, zoomedPanned, baseStepPx, baseRowPx, 42f)
        assertNull(miss)
        assertEquals(27, PianoRollViewportMath.screenXToStep(emptyX, zoomedPanned, 64, baseStepPx))
        assertEquals(68, PianoRollViewportMath.screenYToMidiPitch(emptyY, zoomedPanned, baseRowPx))

        // Verify original MIDI note data is completely immutable across all viewport transforms
        assertEquals(67, note.midiNote)
        assertEquals(28, note.startStep)
        assertEquals(4, note.durationSteps)
        assertEquals(110, note.velocity)
    }

    @Test
    fun `fitPattern frames 64-step multi-octave pattern and resetZoom restores 100 percent`() {
        val wideNotes = listOf(
            MidiNoteEvent(id = "low", midiNote = 48, startStep = 0, durationSteps = 4, velocity = 96),
            MidiNoteEvent(id = "high", midiNote = 76, startStep = 60, durationSteps = 4, velocity = 112)
        )

        val fitted = PianoRollViewportMath.fitPattern(
            notes = wideNotes,
            stepCount = 64,
            baseOctave = 4,
            baseStepWidthPx = baseStepPx,
            baseRowHeightPx = baseRowPx,
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH
        )
        assertTrue("Fit pattern should zoom out horizontally for 64 steps", fitted.zoomX < 0.5f)
        assertTrue("Fit pattern should zoom out vertically for 28+ semitone span", fitted.zoomY < 0.8f)
        assertEquals(0f, fitted.scrollX, 0.01f)

        // Both lowest and highest notes must project inside vertical viewport bounds
        val lowY = PianoRollViewportMath.pitchToScreenY(48, fitted, baseRowPx)
        val highY = PianoRollViewportMath.pitchToScreenY(76, fitted, baseRowPx)
        assertTrue("Highest note should be visible inside viewport", highY >= 0f && highY <= viewportH)
        assertTrue("Lowest note should be visible inside viewport", lowY >= 0f && lowY <= viewportH)

        val reset = PianoRollViewportMath.resetZoom(
            baseOctave = 4,
            stepCount = 64,
            baseStepWidthPx = baseStepPx,
            baseRowHeightPx = baseRowPx,
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH
        )
        assertEquals(100, reset.zoomXPercent)
        assertEquals(100, reset.zoomYPercent)
        assertEquals(0f, reset.scrollX, 0.01f)
    }

    @Test
    fun `64-step and 128-step MIDI workspace editing playback and SMF round-trip preserve exact note data`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val triggered = mutableListOf<Int>()
        val engine = MidiWorkspaceEngine(
            scope = scope,
            onAudioNoteOn = { note, _ -> synchronized(triggered) { triggered.add(note) } },
            onAudioNoteOff = {},
            onAudioAllNotesOff = {},
            onMetronomeTick = {}
        )

        engine.setStepCount(64)
        assertEquals(64, engine.state.value.stepCount)

        engine.placeOrSelectNote(midiNote = 60, step = 0)
        engine.placeOrSelectNote(midiNote = 72, step = 60)
        val notes64 = engine.state.value.notes
        assertEquals(2, notes64.size)
        val lateNote = notes64.first { it.startStep == 60 }
        assertEquals(72, lateNote.midiNote)

        // Move and resize note past step 32
        engine.moveNote(lateNote.id, targetMidiNote = 74, targetStartStep = 58)
        engine.resizeNote(lateNote.id, targetDurationSteps = 6)
        val edited = engine.state.value.notes.first { it.id == lateNote.id }
        assertEquals(74, edited.midiNote)
        assertEquals(58, edited.startStep)
        assertEquals(6, edited.durationSteps)

        // Verify SMF export & import round-trips 64-step pattern without truncation
        val bos = ByteArrayOutputStream()
        MidiFileCodec.exportMidi(bos, bpm = 140, notes = engine.state.value.notes, trackName = "64StepPattern")
        val imported = MidiFileCodec.importMidi(ByteArrayInputStream(bos.toByteArray())).getOrThrow()
        assertEquals(64, imported.stepCount)
        assertEquals(2, imported.notes.size)
        assertTrue(imported.notes.any { it.midiNote == 74 && it.startStep == 58 && it.durationSteps == 6 })

        // Verify 128-step mode & playback starting near step 58 triggers note
        engine.setStepCount(128)
        assertEquals(128, engine.state.value.stepCount)
        engine.setBpm(240)
        engine.startPlayback(startAtStep = 58)
        delay(150L)
        engine.stopPlayback()
        assertTrue("Playback at step 58 should trigger note 74", synchronized(triggered) { 74 in triggered })

        scope.cancel()
    }
}
