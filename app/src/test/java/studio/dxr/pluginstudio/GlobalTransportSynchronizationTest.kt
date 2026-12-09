package studio.dxr.pluginstudio

import android.media.session.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import studio.dxr.pluginstudio.arrangement.ArrangementMixKernel
import studio.dxr.pluginstudio.arrangement.ArrangementPlaybackState
import studio.dxr.pluginstudio.arrangement.ArrangementPlaybackStatus
import studio.dxr.pluginstudio.arrangement.ArrangementStateController
import studio.dxr.pluginstudio.arrangement.ArrangementTimelineScheduler
import studio.dxr.pluginstudio.arrangement.ClipStreamOpener
import studio.dxr.pluginstudio.audio.WavPlaybackState
import studio.dxr.pluginstudio.audio.WavPlaybackStatus
import studio.dxr.pluginstudio.midi.MidiWorkspaceState
import studio.dxr.pluginstudio.model.ArrangementSnapMode
import studio.dxr.pluginstudio.model.ArrangementTimelineMath
import studio.dxr.pluginstudio.model.ArrangementViewport
import studio.dxr.pluginstudio.model.AudioEngineState
import studio.dxr.pluginstudio.playback.BackgroundPlaybackState
import studio.dxr.pluginstudio.playback.DxrPlaybackService
import studio.dxr.pluginstudio.playback.GlobalTransportMath
import studio.dxr.pluginstudio.playback.GlobalTransportStatus
import studio.dxr.pluginstudio.playback.PlaybackSource
import studio.dxr.pluginstudio.playback.StudioPlaybackHost
import studio.dxr.pluginstudio.viewmodel.InstrumentUiState
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Phase 3.5 Global Transport & Arrangement Synchronization Test Suite.
 *
 * Verifies authoritative transport state projection, play/pause/stop/restart/seek
 * semantics, cross-screen consistency, playhead auto-follow without zoom drift,
 * empty-gap playback continuity, live editing during playback (move, mute/solo, delete),
 * long multi-clip arrangement duration calculation, MediaSession action projection,
 * and BPM synchronization between MIDI and Arrangement.
 */
class GlobalTransportSynchronizationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fileOpener = ClipStreamOpener { uriString ->
        val file = File(uriString)
        if (file.exists() && file.canRead()) FileInputStream(file) else null
    }

    @Test
    fun scenario01_02_playAndPausePreservesExactPositionAcrossScreens() {
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        val track = controller.state.value.tracks.first()
        controller.addClip(
            trackId = track.id,
            name = "Drums.wav",
            startBeat = 0.0,
            durationBeats = 32.0,
            durationMs = 16_000L,
            sourceUri = "content://dxr/drums.wav",
            sampleRate = 44_100,
            channels = 2,
            bitDepth = 16
        )

        val arrState = controller.state.value
        val playingEngine = ArrangementPlaybackState(
            status = ArrangementPlaybackStatus.PLAYING,
            positionMs = 6_500L,
            durationMs = 32_000L,
            positionBeat = 13.0,
            activeClipCount = 1,
            totalScheduledClips = 1
        )
        val sessionPlaying = StudioPlaybackHost.computePlaybackSessionState(
            wav = WavPlaybackState(),
            midi = MidiWorkspaceState(),
            engine = AudioEngineState(),
            inst = InstrumentUiState(),
            flags = StudioPlaybackHost.HostControlFlags(lastActiveSource = PlaybackSource.ARRANGEMENT),
            arrangement = playingEngine,
            arrangementTitle = arrState.projectName,
            arrangementBpm = arrState.bpm
        )

        // Screen A (Arrangement) and Screen B (Mixer/MIDI/Home) both read the exact same GlobalTransportState
        val playingGlobal = GlobalTransportMath.projectGlobalTransportState(
            arrangementPlayback = playingEngine,
            arrangementState = arrState,
            wavState = WavPlaybackState(),
            midiState = MidiWorkspaceState(),
            sessionState = sessionPlaying
        )
        assertEquals(PlaybackSource.ARRANGEMENT, playingGlobal.activeSource)
        assertEquals(GlobalTransportStatus.PLAYING, playingGlobal.status)
        assertTrue(playingGlobal.isPlaying)
        assertEquals(6_500L, playingGlobal.positionMs)
        assertEquals(13.0, playingGlobal.positionBeat, 0.0001)
        assertTrue(playingGlobal.isSeekable)

        // Pause from another screen preserves exact position & transitions cleanly to PAUSED
        val pausedEngine = playingEngine.copy(status = ArrangementPlaybackStatus.PAUSED, activeClipCount = 0)
        val sessionPaused = StudioPlaybackHost.computePlaybackSessionState(
            wav = WavPlaybackState(),
            midi = MidiWorkspaceState(),
            engine = AudioEngineState(),
            inst = InstrumentUiState(),
            flags = StudioPlaybackHost.HostControlFlags(lastActiveSource = PlaybackSource.ARRANGEMENT),
            arrangement = pausedEngine,
            arrangementTitle = arrState.projectName,
            arrangementBpm = arrState.bpm
        )
        val pausedGlobal = GlobalTransportMath.projectGlobalTransportState(
            arrangementPlayback = pausedEngine,
            arrangementState = arrState,
            wavState = WavPlaybackState(),
            midiState = MidiWorkspaceState(),
            sessionState = sessionPaused
        )
        assertEquals(GlobalTransportStatus.PAUSED, pausedGlobal.status)
        assertFalse(pausedGlobal.isPlaying)
        assertTrue(pausedGlobal.isPaused)
        assertEquals(6_500L, pausedGlobal.positionMs)
        assertEquals(13.0, pausedGlobal.positionBeat, 0.0001)
    }

    @Test
    fun scenario03_04_returningToArrangementMatchesAuthoritativePlayheadExactly() {
        val controller = ArrangementStateController(initialBpm = 128, seedStarterLayout = false)
        // Simulate playback progressing while user is viewing Mixer / MIDI Studio
        val engineBeat = 47.25
        val engineMs = ArrangementTimelineMath.beatsToDurationMs(engineBeat, 128)
        controller.setPlayheadBeat(engineBeat, applySnap = false)

        val arrState = controller.state.value
        val arrPlayback = ArrangementPlaybackState(
            status = ArrangementPlaybackStatus.PLAYING,
            positionMs = engineMs,
            durationMs = 96_000L,
            positionBeat = engineBeat,
            activeClipCount = 2,
            totalScheduledClips = 3
        )
        val global = GlobalTransportMath.projectGlobalTransportState(
            arrangementPlayback = arrPlayback,
            arrangementState = arrState,
            wavState = WavPlaybackState(),
            midiState = MidiWorkspaceState(bpm = 128),
            sessionState = BackgroundPlaybackState(
                activeSource = PlaybackSource.ARRANGEMENT,
                isPlaying = true,
                isSessionActive = true,
                positionMs = engineMs,
                durationMs = 96_000L,
                isSeekable = true
            )
        )

        // Arrangement playhead beat matches global transport beat identically (no second clock)
        assertEquals(arrState.playheadBeat, global.positionBeat, 0.0001)
        assertEquals(engineMs, global.positionMs)
        assertEquals("Bar 12 · 4.25", global.positionBarBeat)
        // MIDI step timing stays synchronized to project beat
        val syncedMidiStep = GlobalTransportMath.arrangementBeatToMidiStep(global.positionBeat, stepCount = 16)
        assertEquals(13, syncedMidiStep) // 47.25 * 4 = 189; 189 % 16 = 13
    }

    @Test
    fun scenario05_06_07_seekWhilePlayingPausedAndRestartStopClamping() {
        val durationMs = 182_400L
        // Seek beyond end clamps cleanly to duration; negative clamps to 0
        assertEquals(durationMs, GlobalTransportMath.clampSeekPositionMs(250_000L, durationMs))
        assertEquals(0L, GlobalTransportMath.clampSeekPositionMs(-5_000L, durationMs))
        assertEquals(91_200L, GlobalTransportMath.clampSeekPositionMs(91_200L, durationMs))

        // Verify frame-accurate kernel seek while playing and while paused
        val sampleRate = 44_100
        val clipFile = writeConstantPcm16Wav("seek_track.wav", sampleRate, channels = 2, frames = sampleRate * 4, leftVal = 0.5f, rightVal = 0.25f)
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val track = controller.state.value.tracks.first()
        controller.addClip(
            trackId = track.id,
            name = "Pad.wav",
            startBeat = 2.0, // starts at 1.0 s = 44,100 frames
            durationBeats = 8.0, // 4.0 s
            durationMs = 4_000L,
            sourceUri = clipFile.absolutePath,
            sampleRate = sampleRate,
            channels = 2,
            bitDepth = 16
        )

        val snapshot = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sampleRate)
        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sampleRate, maxBlockSizeFrames = 512)
        val out = ShortArray(512 * 2)

        // Seek into middle of clip (2.5s = 110,250 frames)
        val targetFrame = ArrangementTimelineScheduler.msToOutputFrames(2_500L, sampleRate)
        kernel.serviceStreams(targetFrame, snapshot, seekEpoch = 1L)
        val soughtRes = kernel.renderBlock(targetFrame, 512, snapshot, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(1, soughtRes.activeAudibleClipCount)
        assertNearInt((0.5f * 32767f).roundToInt(), out[0].toInt(), 30)
        assertNearInt((0.25f * 32767f).roundToInt(), out[1].toInt(), 30)

        // Stop / Restart back to 0 (before clip start at 1.0s) produces exact silence with zero stale tail
        kernel.serviceStreams(0L, snapshot, seekEpoch = 2L)
        val restartRes = kernel.renderBlock(0L, 512, snapshot, seekEpoch = 2L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(0, restartRes.activeAudibleClipCount)
        assertTrue(out.all { it == 0.toShort() })
        kernel.closeAllStreams()
    }

    @Test
    fun scenario08_emptyTimelineGapKeepsTransportActiveAndTriggersLaterClipAccurately() {
        val sampleRate = 44_100
        val clipA = writeConstantPcm16Wav("clipA.wav", sampleRate, channels = 1, frames = 22_050, leftVal = 0.3f, rightVal = 0.3f)
        val clipB = writeConstantPcm16Wav("clipB.wav", sampleRate, channels = 1, frames = 22_050, leftVal = 0.6f, rightVal = 0.6f)

        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val track = controller.state.value.tracks.first()
        // Clip A at beat 0..1 (0..22,050), EMPTY GAP at beat 1..4 (22,050..88,200), Clip B at beat 4..5 (88,200..110,250)
        controller.addClip(track.id, "A", 0.0, 1.0, 500L, clipA.absolutePath, sampleRate, 1, 16)
        controller.addClip(track.id, "B", 4.0, 1.0, 500L, clipB.absolutePath, sampleRate, 1, 16)

        val snapshot = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sampleRate)
        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sampleRate, maxBlockSizeFrames = 512)
        val out = ShortArray(512 * 2)

        // Inside Clip A
        kernel.serviceStreams(0L, snapshot, seekEpoch = 1L)
        val resA = kernel.renderBlock(0L, 512, snapshot, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(1, resA.activeAudibleClipCount)

        // Inside empty gap at frame 44,100 (beat 2.0): silence, 0 active clips, transport stays valid
        kernel.serviceStreams(44_100L, snapshot, seekEpoch = 1L)
        val resGap = kernel.renderBlock(44_100L, 512, snapshot, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(0, resGap.activeAudibleClipCount)
        assertTrue(out.all { it == 0.toShort() })

        // GlobalTransportState reports empty gap cleanly without resetting playhead or stopping
        val gapGlobal = GlobalTransportMath.projectGlobalTransportState(
            arrangementPlayback = ArrangementPlaybackState(
                status = ArrangementPlaybackStatus.PLAYING,
                positionMs = 1_000L,
                durationMs = snapshot.totalDurationMs,
                positionBeat = 2.0,
                activeClipCount = 0,
                totalScheduledClips = 2
            ),
            arrangementState = controller.state.value,
            wavState = WavPlaybackState(),
            midiState = MidiWorkspaceState(),
            sessionState = BackgroundPlaybackState(activeSource = PlaybackSource.ARRANGEMENT, isPlaying = true)
        )
        assertTrue(gapGlobal.isPlaying)
        assertEquals(2.0, gapGlobal.positionBeat, 0.0001)
        assertTrue(gapGlobal.subtitle.contains("Empty gap"))

        // Clip B triggers accurately at beat 4.0 (frame 88,200)
        kernel.serviceStreams(88_200L, snapshot, seekEpoch = 1L)
        val resB = kernel.renderBlock(88_200L, 512, snapshot, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(1, resB.activeAudibleClipCount)
        assertNearInt((0.6f * 32767f).roundToInt(), out[0].toInt(), 30)
        kernel.closeAllStreams()
    }

    @Test
    fun scenario09_10_11_liveEditingDuringPlaybackMoveMuteSoloAndDeleteWithoutCorruption() {
        val sampleRate = 44_100
        val clip1File = writeConstantPcm16Wav("live1.wav", sampleRate, channels = 1, frames = 44_100, leftVal = 0.25f, rightVal = 0.25f)
        val clip2File = writeConstantPcm16Wav("live2.wav", sampleRate, channels = 1, frames = 44_100, leftVal = 0.35f, rightVal = 0.35f)

        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val track1 = controller.state.value.tracks[0]
        val track2 = controller.state.value.tracks[1]

        val clip1 = controller.addClip(track1.id, "Bass", 0.0, 2.0, 1_000L, clip1File.absolutePath, sampleRate, 1, 16)!!
        val clip2 = controller.addClip(track2.id, "Lead", 0.0, 2.0, 1_000L, clip2File.absolutePath, sampleRate, 1, 16)!!

        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sampleRate, maxBlockSizeFrames = 512)
        val out = ShortArray(512 * 2)

        // Both playing at frame 0 -> sum = 0.60
        val snapBoth = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sampleRate, version = 1L)
        kernel.serviceStreams(0L, snapBoth, seekEpoch = 1L)
        val resBoth = kernel.renderBlock(0L, 512, snapBoth, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(2, resBoth.activeAudibleClipCount)
        assertNearInt((0.60f * 32767f).roundToInt(), out[0].toInt(), 45)

        // Live Mute track 2 during playback -> only clip1 (0.25) audible immediately
        controller.toggleTrackMute(track2.id)
        val snapMuted = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sampleRate, version = 2L)
        kernel.serviceStreams(512L, snapMuted, seekEpoch = 1L)
        val resMuted = kernel.renderBlock(512L, 512, snapMuted, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(1, resMuted.activeAudibleClipCount)
        assertNearInt((0.25f * 32767f).roundToInt(), out[0].toInt(), 35)

        // Live Solo track 2 -> overrides mute on track 2? Wait: mute + solo on track2: unmute track2 and solo track2
        controller.toggleTrackMute(track2.id) // unmute track2
        controller.toggleTrackSolo(track2.id) // solo track2 -> only clip2 (0.35) audible
        val snapSolo = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sampleRate, version = 3L)
        kernel.serviceStreams(1024L, snapSolo, seekEpoch = 1L)
        val resSolo = kernel.renderBlock(1024L, 512, snapSolo, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(1, resSolo.activeAudibleClipCount)
        assertNearInt((0.35f * 32767f).roundToInt(), out[0].toInt(), 35)

        // Clear solo, then LIVE MOVE clip2 forward to beat 4.0 during playback -> clip2 stops at frame 1536, clip1 keeps playing cleanly
        controller.toggleTrackSolo(track2.id)
        controller.moveClip(clip2.id, track2.id, rawStartBeat = 4.0)
        val snapMoved = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sampleRate, version = 4L)
        kernel.serviceStreams(1536L, snapMoved, seekEpoch = 1L)
        val resMoved = kernel.renderBlock(1536L, 512, snapMoved, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(1, resMoved.activeAudibleClipCount)
        assertNearInt((0.25f * 32767f).roundToInt(), out[0].toInt(), 35)

        // LIVE DELETE clip1 during playback -> immediate clean silence, zero crash, zero stale buffer data
        controller.selectClip(clip1.id)
        controller.deleteSelectedClip()
        val snapDeleted = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sampleRate, version = 5L)
        kernel.serviceStreams(2048L, snapDeleted, seekEpoch = 1L)
        val resDeleted = kernel.renderBlock(2048L, 512, snapDeleted, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(0, resDeleted.activeAudibleClipCount)
        assertTrue(out.all { it == 0.toShort() })
        kernel.closeAllStreams()
    }

    @Test
    fun scenario12_13_mediaSessionActionsAndBackgroundSessionSync() {
        val arrPlayback = ArrangementPlaybackState(
            status = ArrangementPlaybackStatus.PLAYING,
            positionMs = 42_000L,
            durationMs = 182_000L,
            positionBeat = 84.0,
            activeClipCount = 2,
            totalScheduledClips = 2
        )
        val session = StudioPlaybackHost.computePlaybackSessionState(
            wav = WavPlaybackState(),
            midi = MidiWorkspaceState(),
            engine = AudioEngineState(),
            inst = InstrumentUiState(),
            flags = StudioPlaybackHost.HostControlFlags(
                lastActiveSource = PlaybackSource.ARRANGEMENT,
                isForegroundServiceRunning = true
            ),
            arrangement = arrPlayback,
            arrangementTitle = "Main Arrangement",
            arrangementBpm = 120
        )

        assertTrue(session.isPlaying)
        assertTrue(session.isSeekable)
        assertTrue(session.isForegroundServiceRunning)
        assertEquals(42_000L, session.positionMs)
        assertEquals(182_000L, session.durationMs)

        // MediaSession actions MUST expose ACTION_SEEK_TO, ACTION_PLAY, ACTION_PAUSE, ACTION_STOP
        val actions = DxrPlaybackService.computeMediaSessionActions(session.isSeekable)
        assertTrue((actions and PlaybackState.ACTION_SEEK_TO) != 0L)
        assertTrue((actions and PlaybackState.ACTION_PLAY) != 0L)
        assertTrue((actions and PlaybackState.ACTION_PAUSE) != 0L)
        assertTrue((actions and PlaybackState.ACTION_STOP) != 0L)

        // Seek jump > 350 ms forces immediate MediaSession update (zero stale scrubber)
        val shouldPublish = DxrPlaybackService.shouldPublishPlaybackState(
            force = false,
            isPlaying = true,
            isPaused = false,
            isSeekable = true,
            positionMs = 95_000L,
            lastIsPlaying = true,
            lastIsPaused = false,
            lastIsSeekable = true,
            lastPositionMs = 42_000L,
            elapsedSinceLastPublishMs = 100L
        )
        assertTrue("Seek jump must immediately publish to MediaSession", shouldPublish)
    }

    @Test
    fun scenario14_long182sArrangementDurationAutoFollowAndNoZoomJump() {
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val track1 = controller.state.value.tracks[0]
        val track2 = controller.state.value.tracks[1]

        // 182s WAV starting at beat 8 (4.0s) -> ends at 186.0s; plus overlapping 20s clip at beat 0
        controller.addClip(track1.id, "FullTrack_182s.wav", 8.0, 364.0, 182_000L, "content://dxr/long.wav", 44_100, 2, 16)
        controller.addClip(track2.id, "Intro_20s.wav", 0.0, 40.0, 20_000L, "content://dxr/intro.wav", 44_100, 2, 16)

        val state = controller.state.value
        val contentMs = GlobalTransportMath.computeArrangementContentDurationMs(state.clips, state.bpm)
        val totalMs = GlobalTransportMath.computeArrangementTotalDurationMs(state.clips, state.totalBars, state.bpm)
        assertEquals(186_000L, contentMs)
        assertTrue("Total arrangement duration must cover full 186s content", totalMs >= 186_000L)

        // Verify playhead auto-follow math keeps playhead visible on long timeline without mutating zoom
        val viewportWidthPx = 900f
        val baseBeatWidthPx = 44f
        var viewport = ArrangementViewport(zoomX = 1.0f, scrollX = 0f)

        // Playhead at beat 4 (screenX = 176px < 85% of 900px) -> no scroll change
        val stayScroll = GlobalTransportMath.computeAutoFollowScrollX(
            playheadBeat = 4.0,
            viewport = viewport,
            totalBars = state.totalBars,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx
        )
        assertEquals(0f, stayScroll, 0.01f)

        // Playhead advances past right follow threshold (beat 20 -> contentX = 880px > 765px) -> smoothly follows!
        val followScroll = GlobalTransportMath.computeAutoFollowScrollX(
            playheadBeat = 20.0,
            viewport = viewport,
            totalBars = state.totalBars,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx
        )
        assertTrue("Auto-follow must scroll right when playhead passes 85% threshold", followScroll > 500f)
        viewport = viewport.copy(scrollX = followScroll)
        val playheadScreenX = ArrangementTimelineMath.beatToScreenX(20.0, viewport, baseBeatWidthPx)
        assertTrue("Playhead must land cleanly inside visible viewport after follow", playheadScreenX in 100f..260f)

        // Restart jumps playhead back to beat 0 (behind left edge) -> auto-follow scrolls back to 0!
        val resetScroll = GlobalTransportMath.computeAutoFollowScrollX(
            playheadBeat = 0.0,
            viewport = viewport,
            totalBars = state.totalBars,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx
        )
        assertEquals(0f, resetScroll, 0.01f)

        // Zooming around focal point preserves playhead beat position exactly (zero playhead drift)
        val playheadBeat = 42.5
        val zoomedVp = ArrangementTimelineMath.zoomHorizontalAroundFocal(
            viewport = viewport,
            scaleX = 2.0f,
            prevFocalX = 450f,
            currFocalX = 450f,
            totalBars = state.totalBars,
            baseBeatWidthPx = baseBeatWidthPx,
            viewportWidthPx = viewportWidthPx
        )
        val roundTrippedBeat = ArrangementTimelineMath.screenXToBeat(
            screenX = ArrangementTimelineMath.beatToScreenX(playheadBeat, zoomedVp, baseBeatWidthPx),
            viewport = zoomedVp,
            totalBeats = state.totalBeats,
            baseBeatWidthPx = baseBeatWidthPx
        )
        assertEquals(playheadBeat, roundTrippedBeat, 0.001)
    }

    @Test
    fun wavAndMidiFallbackProjectionRemainsHonestAndAccurate() {
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        val wavPlaying = WavPlaybackState(
            status = WavPlaybackStatus.PLAYING,
            trackName = "PreviewSample.wav",
            uriString = "content://dxr/preview.wav",
            sampleRate = 48_000,
            channels = 2,
            bitDepth = 16,
            positionMs = 3_200L,
            durationMs = 12_000L
        )
        val wavGlobal = GlobalTransportMath.projectGlobalTransportState(
            arrangementPlayback = ArrangementPlaybackState(),
            arrangementState = controller.state.value,
            wavState = wavPlaying,
            midiState = MidiWorkspaceState(),
            sessionState = BackgroundPlaybackState(activeSource = PlaybackSource.WAV, isPlaying = true)
        )
        assertEquals(PlaybackSource.WAV, wavGlobal.activeSource)
        assertEquals("PreviewSample.wav", wavGlobal.title)
        assertEquals(3_200L, wavGlobal.positionMs)
        assertTrue(wavGlobal.isSeekable)

        val midiPlaying = MidiWorkspaceState(
            projectName = "Acid Lead",
            bpm = 135,
            stepCount = 16,
            currentStep = 4,
            isPlaying = true
        )
        val midiGlobal = GlobalTransportMath.projectGlobalTransportState(
            arrangementPlayback = ArrangementPlaybackState(),
            arrangementState = controller.state.value,
            wavState = WavPlaybackState(),
            midiState = midiPlaying,
            sessionState = BackgroundPlaybackState(activeSource = PlaybackSource.MIDI_SEQUENCER, isPlaying = true)
        )
        assertEquals(PlaybackSource.MIDI_SEQUENCER, midiGlobal.activeSource)
        assertEquals("MIDI: Acid Lead", midiGlobal.title)
        assertFalse("MIDI step loop is honestly marked non-seekable", midiGlobal.isSeekable)
        assertEquals(135, midiGlobal.bpm)
    }

    // --- Test Helpers ---

    private fun writeConstantPcm16Wav(
        fileName: String,
        sampleRate: Int,
        channels: Int,
        frames: Int,
        leftVal: Float,
        rightVal: Float
    ): File {
        val file = tempFolder.newFile(fileName)
        val dataBytes = frames * channels * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataBytes)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1) // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(sampleRate * channels * 2)
            putShort((channels * 2).toShort())
            putShort(16)
            put("data".toByteArray())
            putInt(dataBytes)
        }.array()

        val pcm = ByteArrayOutputStream(dataBytes)
        val lShort = (leftVal.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
        val rShort = (rightVal.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
        val frameBuf = ByteBuffer.allocate(channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            frameBuf.clear()
            frameBuf.putShort(lShort)
            if (channels == 2) frameBuf.putShort(rShort)
            pcm.write(frameBuf.array())
        }
        file.outputStream().use { out ->
            out.write(header)
            out.write(pcm.toByteArray())
        }
        return file
    }

    private fun assertNearInt(expected: Int, actual: Int, tolerance: Int) {
        assertTrue(
            "Expected ~$expected (±$tolerance), got $actual",
            abs(expected - actual) <= tolerance
        )
    }
}
