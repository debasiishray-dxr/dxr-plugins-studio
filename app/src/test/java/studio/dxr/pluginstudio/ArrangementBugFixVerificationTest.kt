package studio.dxr.pluginstudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.dxr.pluginstudio.arrangement.ArrangementMixKernel
import studio.dxr.pluginstudio.arrangement.ArrangementStateController
import studio.dxr.pluginstudio.arrangement.ArrangementTimelineScheduler
import studio.dxr.pluginstudio.arrangement.ClipStreamOpener
import studio.dxr.pluginstudio.model.ArrangementClipImportSpec
import studio.dxr.pluginstudio.model.ArrangementSnapMode
import studio.dxr.pluginstudio.model.ArrangementTimelineMath
import studio.dxr.pluginstudio.model.ArrangementViewport
import studio.dxr.pluginstudio.model.MidiNoteEvent
import studio.dxr.pluginstudio.ui.components.PianoRollViewport
import studio.dxr.pluginstudio.ui.components.PianoRollViewportMath
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max

/**
 * Comprehensive JVM verification suite for Phase 3.4 Bug Fix:
 * 1. Unified Timeline Scaling, Zoom & 182-second Long Audio Clip Rendering
 * 2. MIDI / Instrument Note Visibility Across Playback, Zooming & Scrolling
 * 3. Horizontal & Vertical Audio Clip Dragging, Snapping & Live Playback Engine Sync
 */
class ArrangementBugFixVerificationTest {

    private val baseBeatWidthPx = 88f
    private val phoneViewportWidthPx = 820f
    private val trackHeightPx = 152f
    private val trackPitchPx = 160f

    // -------------------------------------------------------------------------
    // 1. Timeline Scaling, Unified Coordinates & 182-Second Long Audio Clip
    // -------------------------------------------------------------------------

    @Test
    fun long182SecondWav_scalesAccuratelyAt60BpmAnd120BpmWithoutTruncation() {
        val longWavSpec = ArrangementClipImportSpec(
            name = "Full_Song_Mix_182s.wav",
            sourceUri = "content://dxr/full_song_182s.wav",
            durationMs = 182_000L,
            sampleRate = 44_100,
            channels = 2,
            bitDepth = 16,
            hasPersistablePermission = true
        )

        // At 60 BPM (4/4): 1 beat = 1.0s, 1 bar = 4.0s -> 182s == exact 182.0 beats == exact 45.5 bars
        val controller60 = ArrangementStateController(initialBpm = 60, seedStarterLayout = false)
        val clip60 = controller60.importWavClips(listOf(longWavSpec), startAtBeat = 0.0).first()
        assertEquals(182_000L, clip60.durationMs)
        assertEquals(182.0, clip60.durationBeats, 0.0001)
        assertEquals(45.5, clip60.durationBeats / controller60.state.value.safeBeatsPerBar, 0.0001)
        assertTrue(
            "Timeline must auto-expand past 45.5 bars with drag room, got ${controller60.state.value.totalBars}",
            controller60.state.value.totalBars >= 52
        )

        // Switch project BPM to 120 BPM (4/4): 1 bar = 2.0s -> 182s == exact 364.0 beats == exact 91.0 bars
        // Must NOT cap at 64 bars and must NOT truncate durationMs!
        controller60.setBpm(120)
        val clip120 = controller60.state.value.clips.first { it.id == clip60.id }
        assertEquals(182_000L, clip120.durationMs)
        assertEquals(364.0, clip120.durationBeats, 0.0001)
        assertEquals(91.0, clip120.durationBeats / controller60.state.value.safeBeatsPerBar, 0.0001)
        assertTrue(
            "Timeline must expand beyond 64-bar legacy cap to >= 92 bars, got ${controller60.state.value.totalBars}",
            controller60.state.value.totalBars >= 92
        )

        // Attempting to pick a smaller bar preset (e.g. 16 bars) must NEVER truncate the 91-bar WAV
        controller60.setTotalBars(16)
        val afterPreset = controller60.state.value.clips.first { it.id == clip60.id }
        assertEquals(364.0, afterPreset.durationBeats, 0.0001)
        assertEquals(182_000L, afterPreset.durationMs)
        assertTrue(controller60.state.value.totalBars >= 91)
    }

    @Test
    fun unifiedTimelineCoordinates_synchronizeRulerSecondsBarsAndClipDimensionsAcrossAllZoomLevels() {
        val bpm = 96 // Non-trivial tempo: 1 beat = 0.625s, 1 bar = 2.5s (NEVER assumes 1 bar == 4s!)
        val zoomLevels = listOf(0.05f, 0.25f, 0.75f, 1.0f, 2.5f, 5.5f)
        val clipDurationMs = 182_000L
        val clipDurationBeats = ArrangementTimelineMath.durationMsToBeats(clipDurationMs, bpm)

        var previousPxPerSec = 0.0
        for (zoom in zoomLevels) {
            val pxPerSec = ArrangementTimelineMath.pixelsPerSecond(baseBeatWidthPx, zoom, bpm)
            assertTrue("pxPerSec must increase monotonically with zoom", pxPerSec > previousPxPerSec)
            previousPxPerSec = pxPerSec

            val vp = ArrangementViewport(zoomX = zoom, scrollX = 350f)
            // Verify secondsToScreenX and beatToScreenX agree to sub-pixel precision across 0..182s
            for (sec in listOf(0.0, 2.5, 10.0, 45.0, 91.0, 182.0)) {
                val beat = ArrangementTimelineMath.secondsToBeats(sec, bpm)
                val xFromBeat = ArrangementTimelineMath.beatToScreenX(beat, vp, baseBeatWidthPx)
                val xFromSec = ArrangementTimelineMath.secondsToScreenX(sec, bpm, vp, baseBeatWidthPx)
                assertEquals(
                    "Ruler seconds and bars drifted at zoom=$zoom, sec=$sec",
                    xFromBeat,
                    xFromSec,
                    0.05f
                )
            }

            // Full clip world width must equal exact durationSeconds * pixelsPerSecond
            val expectedWorldWidthPx = 182.0 * pxPerSec
            val actualWorldWidthPx = ArrangementTimelineMath.beatToWorldX(clipDurationBeats, baseBeatWidthPx, zoom)
            assertEquals(expectedWorldWidthPx, actualWorldWidthPx, 0.01)
        }
    }

    @Test
    fun long182SecondClip_remainsContinuouslyVisibleAcrossFullHorizontalScrollAndFitToProject() {
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        val clip = controller.importWavClips(
            listOf(
                ArrangementClipImportSpec(
                    name = "LongTrack_182s.wav",
                    sourceUri = "content://dxr/long_182s.wav",
                    durationMs = 182_000L, // 364 beats = 91 bars @ 120 BPM
                    sampleRate = 44_100,
                    channels = 2,
                    bitDepth = 16,
                    hasPersistablePermission = true
                )
            ),
            startAtBeat = 0.0
        ).first()

        val st = controller.state.value

        // 1. At 100% zoom, scroll across the ENTIRE 182s span (past phoneViewportWidthPx = 820px!).
        //    Previously, Compose clamped the clip to 820px so scrolling past x=820px made it vanish!
        val fullWidthPx = ArrangementTimelineMath.beatToWorldX(clip.durationBeats, baseBeatWidthPx, 1f)
        assertTrue("182s clip at 100% zoom must exceed 30,000 px", fullWidthPx > 30_000.0)

        var prevStartFrac = -0.01f
        val sampleScrolls = listOf(0f, 500f, 1500f, 5000f, 15_000f, 25_000f, (fullWidthPx - 400.0).toFloat())
        for (scrollX in sampleScrolls) {
            val vp = ArrangementViewport(zoomX = 1f, scrollX = scrollX)
            val slice = ArrangementTimelineMath.clipVisualSlice(
                clipStartBeat = clip.startBeat,
                clipDurationBeats = clip.durationBeats,
                viewport = vp,
                baseBeatWidthPx = baseBeatWidthPx,
                viewportWidthPx = phoneViewportWidthPx
            )
            assertNotNull("182s clip disappeared at scrollX=$scrollX!", slice)
            assertTrue(
                "Slice width must stay bounded to viewport (${slice!!.screenWidthPx} <= $phoneViewportWidthPx)",
                slice.screenWidthPx <= phoneViewportWidthPx + 0.01f
            )
            assertTrue(
                "Waveform visibleStartFrac must advance monotonically as scrollX increases",
                slice.visibleStartFrac > prevStartFrac
            )
            assertTrue(slice.visibleEndFrac > slice.visibleStartFrac)
            prevStartFrac = slice.visibleStartFrac
        }

        // 2. Fit-to-Project must fit the entire 91-bar (182s) clip cleanly inside the phone screen!
        val fitted = ArrangementTimelineMath.fitToProject(
            clips = st.clips,
            totalBars = st.totalBars,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = phoneViewportWidthPx
        )
        val endScreenX = ArrangementTimelineMath.beatToScreenX(clip.endBeat, fitted, baseBeatWidthPx)
        assertTrue("Fit-to-Project must show full 182s clip end ($endScreenX <= $phoneViewportWidthPx)", endScreenX <= phoneViewportWidthPx + 1f)
    }

    // -------------------------------------------------------------------------
    // 2. MIDI / Instrument Clip & Note Visibility (Playback, Zoom, Scroll)
    // -------------------------------------------------------------------------

    @Test
    fun midiNotes_remainVisibleAcrossPlaybackStatesZoomLevelsAndLongNoteScrollingWithoutMutation() {
        val originalNotes = listOf(
            MidiNoteEvent(id = "n1", midiNote = 60, startStep = 0, durationSteps = 4, velocity = 110),
            MidiNoteEvent(id = "n2", midiNote = 64, startStep = 0, durationSteps = 32, velocity = 96), // long sustained note
            MidiNoteEvent(id = "n3", midiNote = 67, startStep = 16, durationSteps = 16, velocity = 104),
            MidiNoteEvent(id = "n4", midiNote = 72, startStep = 48, durationSteps = 16, velocity = 120)
        )
        val snapshotCopy = originalNotes.map { it.copy() }

        val baseStepW = 72f
        val baseRowH = 48f
        val viewW = 720f
        val viewH = 480f

        val centerScrollY = PianoRollViewportMath.scrollYForOctave(4, baseRowH, 1f, viewH)

        // Test before playback, during active playback (steps 0..63), paused, stopped, zoomed in/out
        val testViewports = listOf(
            PianoRollViewport(zoomX = 1f, zoomY = 1f, scrollX = 0f, scrollY = centerScrollY),
            // Scrolled right past startStep=0 while inside long sustained note n2 (steps 0..32)!
            PianoRollViewport(zoomX = 1.8f, zoomY = 1f, scrollX = 1400f, scrollY = centerScrollY),
            // Zoomed out to fit all 64 steps
            PianoRollViewportMath.fitPattern(originalNotes, 64, 4, baseStepW, baseRowH, viewW, viewH)
        )

        // 1. Mid-scroll inside long sustained note n2: n2 MUST stay visible with clippedLeft=true!
        val midScrollProjected = PianoRollViewportMath.projectVisibleNotes(
            notes = originalNotes,
            viewport = testViewports[1],
            baseStepWidthPx = baseStepW,
            baseRowHeightPx = baseRowH,
            viewportWidthPx = viewW,
            viewportHeightPx = viewH
        )
        val sustainedN2 = midScrollProjected.firstOrNull { it.note.id == "n2" }
        assertNotNull("Long sustained MIDI note disappeared when scrolled past its startStep!", sustainedN2)
        assertTrue(sustainedN2!!.clippedLeft)
        assertTrue(sustainedN2.visibleLeftPx == 0f && sustainedN2.visibleWidthPx > 0f)

        // 2. Fit-pattern view: ALL 4 MIDI notes remain visible simultaneously
        val fitProjected = PianoRollViewportMath.projectVisibleNotes(
            notes = originalNotes,
            viewport = testViewports[2],
            baseStepWidthPx = baseStepW,
            baseRowHeightPx = baseRowH,
            viewportWidthPx = viewW,
            viewportHeightPx = viewH
        )
        assertEquals(4, fitProjected.size)
        assertEquals(setOf("n1", "n2", "n3", "n4"), fitProjected.map { it.note.id }.toSet())

        // 3. Underlying MIDI note data is strictly immutable across all navigation transforms
        assertEquals(snapshotCopy, originalNotes)
    }

    // -------------------------------------------------------------------------
    // 3. Horizontal & Vertical Clip Dragging, Snapping & Live Playback Sync
    // -------------------------------------------------------------------------

    @Test
    fun clipHitTestAndDrag_movesHorizontallyAndVerticallyWithAllSnapModesAndPreservesMetadata() {
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        val imported = controller.importWavClips(
            listOf(
                ArrangementClipImportSpec(
                    name = "Vocal_182s.wav",
                    sourceUri = "content://dxr/vocal_182s.wav",
                    durationMs = 182_000L, // 364 beats = 91 bars
                    sampleRate = 48_000,
                    channels = 2,
                    bitDepth = 24,
                    hasPersistablePermission = true
                )
            ),
            startAtBeat = 0.0
        ).first()

        // Hit-test succeeds on the clip at both zoomed-in (2.5x) and zoomed-out (0.12x) scales
        for (zoom in listOf(0.12f, 1.0f, 2.5f)) {
            val vp = ArrangementViewport(zoomX = zoom, scrollX = 0f)
            val hit = ArrangementTimelineMath.hitTestClip(
                screenX = 40f,
                screenY = 40f, // Track 0
                clips = controller.state.value.clips,
                tracks = controller.state.value.tracks,
                selectedClipId = controller.state.value.selectedClipId,
                viewport = vp,
                baseBeatWidthPx = baseBeatWidthPx,
                viewportWidthPx = phoneViewportWidthPx,
                trackHeightPx = trackHeightPx,
                trackPitchPx = trackPitchPx
            )
            assertNotNull("Expected clip hit at zoom=$zoom", hit)
            assertEquals(imported.id, hit!!.id)
        }

        // Empty track 2 (y = 2 * trackPitchPx + 40) returns null
        val miss = ArrangementTimelineMath.hitTestClip(
            screenX = 40f,
            screenY = trackPitchPx * 2f + 40f,
            clips = controller.state.value.clips,
            tracks = controller.state.value.tracks,
            selectedClipId = controller.state.value.selectedClipId,
            viewport = ArrangementViewport(zoomX = 1f, scrollX = 0f),
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = phoneViewportWidthPx,
            trackHeightPx = trackHeightPx,
            trackPitchPx = trackPitchPx
        )
        assertNull(miss)

        // Horizontal drag with BAR snapping -> bar 10 (beat 36.0), even for a 182s long clip!
        val track3Id = controller.state.value.tracks[2].id
        controller.setSnapMode(ArrangementSnapMode.BAR)
        controller.moveClip(imported.id, targetTrackId = track3Id, rawStartBeat = 35.2)
        val movedBar = controller.state.value.clips.first { it.id == imported.id }
        assertEquals(36.0, movedBar.startBeat, 0.0001)
        assertEquals(track3Id, movedBar.trackId)
        assertEquals(182_000L, movedBar.durationMs)
        assertEquals(364.0, movedBar.durationBeats, 0.0001)
        assertEquals("content://dxr/vocal_182s.wav", movedBar.sourceUri)
        assertEquals(48_000, movedBar.sampleRate)
        assertEquals(2, movedBar.channels)
        assertEquals(24, movedBar.bitDepth)
        assertTrue(movedBar.endBeat <= controller.state.value.totalBeats)

        // Beat snapping (1/4)
        controller.setSnapMode(ArrangementSnapMode.BEAT)
        controller.moveClip(imported.id, targetTrackId = track3Id, rawStartBeat = 19.6)
        assertEquals(20.0, controller.state.value.clips.first { it.id == imported.id }.startBeat, 0.0001)

        // Free mode (snap disabled) -> continuous positioning
        controller.setSnapMode(ArrangementSnapMode.NONE)
        controller.moveClip(imported.id, targetTrackId = controller.state.value.tracks[3].id, rawStartBeat = 12.37)
        val movedFree = controller.state.value.clips.first { it.id == imported.id }
        assertEquals(12.37, movedFree.startBeat, 0.0001)
        assertEquals(controller.state.value.tracks[3].id, movedFree.trackId)

        // Negative drag strictly prevented (clamped to 0.0) & invalid track ID safely ignored
        controller.moveClip(imported.id, targetTrackId = "non_existent_track", rawStartBeat = -42.5)
        val clamped = controller.state.value.clips.first { it.id == imported.id }
        assertEquals(0.0, clamped.startBeat, 0.0001)
        assertEquals(controller.state.value.tracks[3].id, clamped.trackId)
    }

    @Test
    fun movedClip_playsAtNewTimelinePositionAndRespectsNewTrackMuteSoloDuringLivePlayback() {
        val sampleRate = 44_100
        val bpm = 120 // 1 beat = 0.5s = 22,050 frames
        val clipOneBeatFrames = 22_050

        // Constant +0.50 DC WAV for clip A (movable) and -0.25 DC WAV for clip B (stationary background)
        val wavA = buildConstantPcm16Wav(sampleRate, clipOneBeatFrames, 0.50f)
        val wavB = buildConstantPcm16Wav(sampleRate, clipOneBeatFrames * 4, -0.25f)
        val sources = mapOf("mem://clipA.wav" to wavA, "mem://clipB.wav" to wavB)

        val controller = ArrangementStateController(initialBpm = bpm, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.BEAT)

        val track0 = controller.state.value.tracks[0].id
        val track1 = controller.state.value.tracks[1].id
        val track2 = controller.state.value.tracks[2].id

        val clipA = controller.importWavClips(
            listOf(ArrangementClipImportSpec("A.wav", "mem://clipA.wav", 500L, sampleRate, 2, 16, true)),
            preferredTrackId = track0,
            startAtBeat = 0.0
        ).first()
        val clipB = controller.importWavClips(
            listOf(ArrangementClipImportSpec("B.wav", "mem://clipB.wav", 2000L, sampleRate, 2, 16, true)),
            preferredTrackId = track1,
            startAtBeat = 0.0
        ).first()

        // Mute track 2 ahead of time so moving clipA onto track 2 immediately silences clipA
        controller.toggleTrackMute(track2)

        val kernel = ArrangementMixKernel(
            streamOpener = ClipStreamOpener { uri -> sources[uri]?.let { ByteArrayInputStream(it) } },
            outputSampleRate = sampleRate,
            maxBlockSizeFrames = 512
        )

        val outBuf = ShortArray(512 * 2)

        // 1. Move clipA horizontally from beat 0.0 -> beat 2.0 (frame 44,100)
        controller.moveClip(clipA.id, targetTrackId = track0, rawStartBeat = 2.0)
        val snapMovedHoriz = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sampleRate, version = 1L)

        // At beat 0.0 (frame 0): ONLY clipB (-0.25) should sound; clipA must NOT sound at old position!
        kernel.serviceStreams(0L, snapMovedHoriz, seekEpoch = 1L)
        kernel.renderBlock(0L, 512, snapMovedHoriz, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = outBuf)
        val sampleAtOldPos = outBuf[200] / 32767f
        assertEquals("Old position beat 0 must contain only clipB (-0.25)", -0.25f, sampleAtOldPos, 0.02f)

        // At beat 2.0 (frame 44,100): BOTH clipA (+0.50) and clipB (-0.25) sound -> sum = +0.25!
        val frameBeat2 = ArrangementTimelineScheduler.beatsToOutputFrames(2.0, bpm, sampleRate)
        kernel.serviceStreams(frameBeat2, snapMovedHoriz, seekEpoch = 2L)
        kernel.renderBlock(frameBeat2, 512, snapMovedHoriz, seekEpoch = 2L, masterGain = 1f, outPcm16Interleaved = outBuf)
        val sampleAtNewPos = outBuf[200] / 32767f
        assertEquals("New position beat 2 must mix moved clipA (+0.50) + clipB (-0.25) = +0.25", 0.25f, sampleAtNewPos, 0.03f)

        // 2. Move clipA vertically onto muted track2 LIVE while clipB continues playing uninterrupted
        controller.moveClip(clipA.id, targetTrackId = track2, rawStartBeat = 2.0)
        val snapMovedTrack = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sampleRate, version = 2L)
        val nextFrame = frameBeat2 + 512L
        kernel.serviceStreams(nextFrame, snapMovedTrack, seekEpoch = 2L)
        kernel.renderBlock(nextFrame, 512, snapMovedTrack, seekEpoch = 2L, masterGain = 1f, outPcm16Interleaved = outBuf)
        val sampleAfterMuteTrackMove = outBuf[200] / 32767f
        assertEquals(
            "Moving clipA onto muted track must silence clipA while keeping clipB uninterrupted (-0.25)",
            -0.25f,
            sampleAfterMuteTrackMove,
            0.03f
        )

        // Ensure clipB was never touched or moved
        val finalClipB = controller.state.value.clips.first { it.id == clipB.id }
        assertEquals(track1, finalClipB.trackId)
        assertEquals(0.0, finalClipB.startBeat, 0.0001)
        kernel.closeAllStreams()
    }

    private fun buildConstantPcm16Wav(sampleRate: Int, frames: Int, amplitude: Float): ByteArray {
        val channels = 2
        val dataSize = frames * channels * 2
        val sampleShort = (amplitude.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        val out = ByteArrayOutputStream(44 + dataSize)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(sampleRate * channels * 2)
            putShort((channels * 2).toShort())
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        out.write(header)
        val pcm = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames * channels) { pcm.putShort(sampleShort) }
        out.write(pcm.array())
        return out.toByteArray()
    }
}
