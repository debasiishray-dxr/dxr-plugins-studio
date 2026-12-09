package studio.dxr.pluginstudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.dxr.pluginstudio.arrangement.ArrangementStateController
import studio.dxr.pluginstudio.model.ArrangementSnapMode
import studio.dxr.pluginstudio.model.ArrangementTimelineMath
import studio.dxr.pluginstudio.model.ArrangementViewport

/**
 * Pure JVM unit tests for DXR Plugin Studio — Phase 3.1 Audio Arrangement Timeline UI.
 *
 * Verifies track lifecycle (create, select, mute/solo audibility, empty-only removal),
 * clip placement/selection/movement/deletion/boundary clamping, horizontal focal-point zoom,
 * scrolling, Fit-to-Project, snap-to-grid accuracy, and honest placeholder waveform flags.
 */
class ArrangementTimelineTest {

    private val baseBeatWidthPx = 88f
    private val viewportWidthPx = 960f

    @Test
    fun starterState_hasStableIdsAndHonestPlaceholderWaveforms() {
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = true)
        val st = controller.state.value

        assertEquals(4, st.tracks.size)
        assertEquals(2, st.clips.size)
        assertEquals(st.tracks.size, st.tracks.map { it.id }.distinct().size)
        assertEquals(st.clips.size, st.clips.map { it.id }.distinct().size)
        assertTrue(st.clips.all { !it.hasWaveformData })
        assertEquals(16, st.totalBars)
        assertEquals(64.0, st.totalBeats, 0.0001)
    }

    @Test
    fun trackCreateSelectMuteSoloAndRemoveEmptyOnly() {
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = true)

        // Cannot remove a track containing a clip
        assertFalse(controller.removeEmptyTrack("trk_drums"))
        assertEquals(4, controller.state.value.tracks.size)

        // Can remove an empty track (Bass has no starter clip)
        assertTrue(controller.removeEmptyTrack("trk_bass"))
        assertEquals(3, controller.state.value.tracks.size)
        // Remaining track numbers re-index cleanly
        assertEquals(listOf(1, 2, 3), controller.state.value.tracks.map { it.number })

        // Add a new track and verify auto-selection
        val added = controller.addTrack("Lead Vox")
        assertEquals(4, controller.state.value.tracks.size)
        assertEquals("Lead Vox", added.name)
        assertEquals(added.id, controller.state.value.selectedTrackId)

        // Mute & Solo audibility rules
        controller.toggleTrackMute(added.id)
        val mutedState = controller.state.value
        assertFalse(mutedState.isTrackAudible(mutedState.tracks.first { it.id == added.id }))
        controller.toggleTrackMute(added.id) // unmute

        controller.toggleTrackSolo("trk_drums")
        val soloedState = controller.state.value
        assertTrue(soloedState.hasAnySoloedTrack)
        assertTrue(soloedState.isTrackAudible(soloedState.tracks.first { it.id == "trk_drums" }))
        assertFalse(soloedState.isTrackAudible(soloedState.tracks.first { it.id == added.id }))

        // Cannot remove the final remaining track even when empty
        val minimal = ArrangementStateController(seedStarterLayout = false)
        while (minimal.state.value.tracks.size > 1) {
            assertTrue(minimal.removeEmptyTrack(minimal.state.value.tracks.last().id))
        }
        assertEquals(1, minimal.state.value.tracks.size)
        assertFalse(minimal.removeEmptyTrack(minimal.state.value.tracks.first().id))
    }

    @Test
    fun clipMove_respectsSnapAndStrictTimelineBounds() {
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = true)
        controller.setSnapMode(ArrangementSnapMode.BEAT)

        val clip = controller.state.value.clips.first() // duration = 8 beats, totalBeats = 64
        // Move to negative beat -> clamped to 0.0
        controller.moveClip(clip.id, targetTrackId = "trk_bass", rawStartBeat = -5.4)
        val movedNeg = controller.state.value.clips.first { it.id == clip.id }
        assertEquals(0.0, movedNeg.startBeat, 0.0001)
        assertEquals("trk_bass", movedNeg.trackId)

        // Move beyond timeline end with fixed bounds -> clamped to totalBeats - durationBeats (56.0)
        controller.moveClip(
            clip.id,
            targetTrackId = "trk_bass",
            rawStartBeat = 90.0,
            autoExpandTimeline = false
        )
        val movedFixedEnd = controller.state.value.clips.first { it.id == clip.id }
        assertEquals(56.0, movedFixedEnd.startBeat, 0.0001)
        assertEquals(64.0, movedFixedEnd.endBeat, 0.0001)

        // Move beyond timeline end with default auto-expand -> expands totalBars cleanly without blocking drag
        controller.moveClip(clip.id, targetTrackId = "trk_bass", rawStartBeat = 90.0)
        val movedExpanded = controller.state.value.clips.first { it.id == clip.id }
        assertEquals(90.0, movedExpanded.startBeat, 0.0001)
        assertTrue(movedExpanded.endBeat <= controller.state.value.totalBeats)

        // Snap modes: BAR (4.0), HALF_BEAT (0.5), QUARTER_BEAT (0.25), NONE
        controller.setSnapMode(ArrangementSnapMode.BAR)
        controller.moveClip(clip.id, rawStartBeat = 6.3)
        assertEquals(8.0, controller.state.value.clips.first { it.id == clip.id }.startBeat, 0.0001)

        controller.setSnapMode(ArrangementSnapMode.HALF_BEAT)
        controller.moveClip(clip.id, rawStartBeat = 3.35)
        assertEquals(3.5, controller.state.value.clips.first { it.id == clip.id }.startBeat, 0.0001)

        controller.setSnapMode(ArrangementSnapMode.QUARTER_BEAT)
        controller.moveClip(clip.id, rawStartBeat = 2.66)
        assertEquals(2.75, controller.state.value.clips.first { it.id == clip.id }.startBeat, 0.0001)

        controller.setSnapMode(ArrangementSnapMode.NONE)
        controller.moveClip(clip.id, rawStartBeat = 5.17)
        assertEquals(5.17, controller.state.value.clips.first { it.id == clip.id }.startBeat, 0.0001)
    }

    @Test
    fun clipAddSelectNudgeAndDelete() {
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.BEAT)
        controller.setPlayheadBeat(4.0)

        val added = controller.addClip(
            trackId = "trk_audio",
            name = "Guitar Stem",
            durationBeats = 4.0,
            sourceUri = "content://dxr/guitar.wav"
        )
        assertNotNull(added)
        assertEquals("trk_audio", added!!.trackId)
        assertEquals(4.0, added.startBeat, 0.0001)
        assertFalse(added.hasWaveformData)
        assertEquals(added.id, controller.state.value.selectedClipId)

        // Nudge selected clip right by 1 beat
        controller.nudgeSelectedClip(1.0)
        assertEquals(5.0, controller.state.value.clips.first { it.id == added.id }.startBeat, 0.0001)

        // Delete selected clip
        assertTrue(controller.deleteSelectedClip())
        assertTrue(controller.state.value.clips.isEmpty())
        assertNull(controller.state.value.selectedClipId)
    }

    @Test
    fun horizontalFocalZoom_pinsExactBeatAndDoesNotMutateClips() {
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = true)
        val originalClips = controller.state.value.clips

        val initialViewport = ArrangementViewport(zoomX = 1f, scrollX = 400f)
        val focalX = 320f
        val beatBefore = ArrangementTimelineMath.screenXToBeat(
            screenX = focalX,
            viewport = initialViewport,
            totalBeats = 64.0,
            baseBeatWidthPx = baseBeatWidthPx
        )

        val zoomed = ArrangementTimelineMath.zoomHorizontalAroundFocal(
            viewport = initialViewport,
            scaleX = 1.6f,
            prevFocalX = focalX,
            currFocalX = focalX,
            totalBars = 16,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx
        )

        val beatAfter = ArrangementTimelineMath.screenXToBeat(
            screenX = focalX,
            viewport = zoomed,
            totalBeats = 64.0,
            baseBeatWidthPx = baseBeatWidthPx
        )

        assertEquals(1.6f, zoomed.zoomX, 0.001f)
        assertEquals(beatBefore, beatAfter, 0.01)

        // Apply viewport update to controller and ensure clips are untouched
        controller.updateViewport { zoomed }
        assertEquals(originalClips, controller.state.value.clips)

        // Zoom clamping bounds
        val zoomedMax = ArrangementTimelineMath.zoomHorizontalAroundFocal(
            viewport = zoomed,
            scaleX = 50f,
            prevFocalX = focalX,
            currFocalX = focalX,
            totalBars = 16,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx
        )
        assertEquals(ArrangementTimelineMath.MAX_ZOOM_X, zoomedMax.zoomX, 0.0001f)

        val zoomedMin = ArrangementTimelineMath.zoomHorizontalAroundFocal(
            viewport = zoomed,
            scaleX = 0.001f,
            prevFocalX = focalX,
            currFocalX = focalX,
            totalBars = 16,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx
        )
        assertEquals(ArrangementTimelineMath.MIN_ZOOM_X, zoomedMin.zoomX, 0.0001f)
    }

    @Test
    fun fitToProject_andHorizontalPanClamp_keepAllClipsAndPlayheadAligned() {
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = true)
        val st = controller.state.value

        val fitted = ArrangementTimelineMath.fitToProject(
            clips = st.clips,
            totalBars = st.totalBars,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx
        )
        assertEquals(0f, fitted.scrollX, 0.001f)
        assertTrue(fitted.zoomX in ArrangementTimelineMath.MIN_ZOOM_X..ArrangementTimelineMath.MAX_ZOOM_X)

        // All starter clips fit inside the visible viewport width after Fit-to-Project
        st.clips.forEach { clip ->
            val endX = ArrangementTimelineMath.beatToScreenX(clip.endBeat, fitted, baseBeatWidthPx)
            assertTrue("Expected clip ${clip.name} endX=$endX <= $viewportWidthPx", endX <= viewportWidthPx + 1f)
        }

        // Panning past left edge clamps at 0; panning far right clamps cleanly at maxScroll
        val pannedLeft = ArrangementTimelineMath.panHorizontal(
            viewport = fitted,
            deltaScreenX = 5000f,
            totalBars = st.totalBars,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx
        )
        assertEquals(0f, pannedLeft.scrollX, 0.001f)

        val pannedRight = ArrangementTimelineMath.panHorizontal(
            viewport = ArrangementViewport(zoomX = 2f, scrollX = 0f),
            deltaScreenX = -99_999f,
            totalBars = st.totalBars,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx
        )
        val expectedMaxScroll = (ArrangementTimelineMath.contentWidthPx(16, baseBeatWidthPx, 2f) - viewportWidthPx)
            .coerceAtLeast(0f)
        assertEquals(expectedMaxScroll, pannedRight.scrollX, 0.1f)
    }

    @Test
    fun shrinkingTotalBars_clampsClipsAndPlayheadSafely() {
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setTotalBars(32) // 128 beats
        controller.setPlayheadBeat(100.0)
        val lateClip = controller.addClip(
            trackId = "trk_drums",
            name = "Outro FX",
            startBeat = 100.0,
            durationBeats = 8.0
        )!!
        assertEquals(100.0, lateClip.startBeat, 0.0001)

        // Shrink project to 8 bars (32 beats)
        controller.setTotalBars(8)
        val st = controller.state.value
        assertEquals(8, st.totalBars)
        assertEquals(32.0, st.playheadBeat, 0.0001)
        val clampedClip = st.clips.first { it.id == lateClip.id }
        assertEquals(24.0, clampedClip.startBeat, 0.0001)
        assertEquals(32.0, clampedClip.endBeat, 0.0001)
    }
}
