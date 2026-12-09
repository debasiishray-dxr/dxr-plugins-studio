package studio.dxr.pluginstudio

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import android.media.session.PlaybackState
import studio.dxr.pluginstudio.audio.WavAudioPlayerController
import studio.dxr.pluginstudio.audio.WavPlaybackState
import studio.dxr.pluginstudio.audio.WavPlaybackStatus
import studio.dxr.pluginstudio.midi.MidiWorkspaceEngine
import studio.dxr.pluginstudio.midi.MidiWorkspaceState
import studio.dxr.pluginstudio.model.AudioEngineState
import studio.dxr.pluginstudio.model.AudioEngineStatus
import studio.dxr.pluginstudio.model.BuiltInInstruments
import studio.dxr.pluginstudio.model.MidiNoteEvent
import studio.dxr.pluginstudio.model.StudioSettings
import studio.dxr.pluginstudio.playback.DxrPlaybackService
import studio.dxr.pluginstudio.playback.PlaybackSource
import studio.dxr.pluginstudio.playback.StudioPlaybackHost
import studio.dxr.pluginstudio.viewmodel.InstrumentUiState

class BackgroundPlaybackAuditTest {

    @Test
    fun `background playback is enabled by default in StudioSettings`() {
        val defaults = StudioSettings()
        assertFalse(
            "Background playback should be enabled by default (pauseAudioInBackground = false)",
            defaults.pauseAudioInBackground
        )
    }

    @Test
    fun `MIDI workspace engine supports pause and resume without losing step position or notes`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var allNotesOffCount = 0
        val engine = MidiWorkspaceEngine(
            scope = scope,
            onAudioNoteOn = { _, _ -> },
            onAudioNoteOff = { },
            onAudioAllNotesOff = { allNotesOffCount++ },
            onMetronomeTick = { }
        )
        engine.loadSequence(
            projectId = 1L,
            projectName = "Background Groove",
            bpm = 180,
            stepCount = 16,
            notes = listOf(
                MidiNoteEvent(id = "n1", midiNote = 60, startStep = 0, durationSteps = 2, velocity = 100),
                MidiNoteEvent(id = "n2", midiNote = 64, startStep = 2, durationSteps = 2, velocity = 100)
            )
        )

        engine.startPlayback()
        delay(220L)
        assertTrue(engine.state.value.isPlaying)
        assertFalse(engine.state.value.isPaused)

        engine.pausePlayback()
        val pausedState = engine.state.value
        assertFalse(pausedState.isPlaying)
        assertTrue(pausedState.isPaused)
        assertTrue("Paused step should be preserved (>= 0)", pausedState.currentStep >= 0)
        assertEquals(2, pausedState.notes.size)
        assertTrue("Pausing must silence active notes", allNotesOffCount >= 1)

        engine.resumePlayback()
        delay(80L)
        assertTrue(engine.state.value.isPlaying)
        assertFalse(engine.state.value.isPaused)

        engine.stopPlayback()
        val stoppedState = engine.state.value
        assertFalse(stoppedState.isPlaying)
        assertFalse(stoppedState.isPaused)
        assertEquals(-1, stoppedState.currentStep)

        scope.cancel()
    }

    @Test
    fun `playback session state tracks WAV, MIDI, live instrument, paused, and stopped states accurately`() {
        val inst = InstrumentUiState(selectedInstrument = BuiltInInstruments.byId("dxr_grand_ep"))
        val runningEngine = AudioEngineState(status = AudioEngineStatus.RUNNING, sampleRate = 44100)
        val pausedEngine = AudioEngineState(status = AudioEngineStatus.PAUSED, sampleRate = 44100)

        // 1. Active WAV playback
        val wavPlaying = StudioPlaybackHost.computePlaybackSessionState(
            wav = WavPlaybackState(
                status = WavPlaybackStatus.PLAYING,
                trackName = "DXR_Warm_Rhodes_C4.wav",
                uriString = "file:///rhodes.wav",
                sampleRate = 44100,
                channels = 2,
                positionMs = 1200L,
                durationMs = 5000L
            ),
            midi = MidiWorkspaceState(),
            engine = pausedEngine,
            inst = inst,
            flags = StudioPlaybackHost.HostControlFlags(
                lastActiveSource = PlaybackSource.WAV,
                isForegroundServiceRunning = true
            )
        )
        assertEquals(PlaybackSource.WAV, wavPlaying.activeSource)
        assertTrue(wavPlaying.isPlaying)
        assertTrue(wavPlaying.isSessionActive)
        assertEquals("DXR_Warm_Rhodes_C4.wav", wavPlaying.title)
        assertEquals(1200L, wavPlaying.positionMs)
        assertEquals(5000L, wavPlaying.durationMs)

        // 2. Active MIDI sequencer playback
        val midiPlaying = StudioPlaybackHost.computePlaybackSessionState(
            wav = WavPlaybackState(),
            midi = MidiWorkspaceState(
                projectName = "Midnight Arp Sketch",
                bpm = 124,
                isPlaying = true
            ),
            engine = runningEngine,
            inst = inst,
            flags = StudioPlaybackHost.HostControlFlags(
                lastActiveSource = PlaybackSource.MIDI_SEQUENCER,
                isForegroundServiceRunning = true
            )
        )
        assertEquals(PlaybackSource.MIDI_SEQUENCER, midiPlaying.activeSource)
        assertTrue(midiPlaying.isPlaying)
        assertTrue(midiPlaying.isSessionActive)
        assertEquals("Midnight Arp Sketch", midiPlaying.title)
        assertTrue(midiPlaying.subtitle.contains("124 BPM"))

        // 3. Paused MIDI playback remains resumable in MediaSession
        val midiPaused = StudioPlaybackHost.computePlaybackSessionState(
            wav = WavPlaybackState(),
            midi = MidiWorkspaceState(
                projectName = "Midnight Arp Sketch",
                bpm = 124,
                isPlaying = false,
                isPaused = true
            ),
            engine = pausedEngine,
            inst = inst,
            flags = StudioPlaybackHost.HostControlFlags(
                lastActiveSource = PlaybackSource.MIDI_SEQUENCER,
                isForegroundServiceRunning = false,
                explicitlyStopped = false
            )
        )
        assertEquals(PlaybackSource.MIDI_SEQUENCER, midiPaused.activeSource)
        assertFalse(midiPaused.isPlaying)
        assertTrue(midiPaused.isPaused)
        assertTrue(midiPaused.isSessionActive)

        // 4. Live Instrument Engine session
        val liveInstrument = StudioPlaybackHost.computePlaybackSessionState(
            wav = WavPlaybackState(),
            midi = MidiWorkspaceState(),
            engine = runningEngine,
            inst = inst,
            flags = StudioPlaybackHost.HostControlFlags(
                lastActiveSource = PlaybackSource.INSTRUMENT_ENGINE,
                instrumentSessionRequested = true,
                isForegroundServiceRunning = true
            )
        )
        assertEquals(PlaybackSource.INSTRUMENT_ENGINE, liveInstrument.activeSource)
        assertTrue(liveInstrument.isPlaying)
        assertTrue(liveInstrument.isSessionActive)
        assertEquals("DXR Electric Grand", liveInstrument.title)

        // 5. Explicit user Stop terminates session cleanly
        val stopped = StudioPlaybackHost.computePlaybackSessionState(
            wav = WavPlaybackState(status = WavPlaybackStatus.STOPPED, uriString = "file:///rhodes.wav"),
            midi = MidiWorkspaceState(isPlaying = false, isPaused = false),
            engine = pausedEngine,
            inst = inst,
            flags = StudioPlaybackHost.HostControlFlags(
                lastActiveSource = PlaybackSource.NONE,
                instrumentSessionRequested = false,
                explicitlyStopped = true,
                isForegroundServiceRunning = false
            )
        )
        assertEquals(PlaybackSource.NONE, stopped.activeSource)
        assertFalse(stopped.isPlaying)
        assertFalse(stopped.isSessionActive)
        assertFalse(stopped.isSeekable)
    }

    @Test
    fun `WAV seek position clamping enforces 0 to durationMs bounds`() {
        assertEquals(0L, WavAudioPlayerController.clampSeekPositionMs(-500L, 10_000L))
        assertEquals(0L, WavAudioPlayerController.clampSeekPositionMs(0L, 10_000L))
        assertEquals(4_250L, WavAudioPlayerController.clampSeekPositionMs(4_250L, 10_000L))
        assertEquals(10_000L, WavAudioPlayerController.clampSeekPositionMs(10_000L, 10_000L))
        assertEquals(10_000L, WavAudioPlayerController.clampSeekPositionMs(25_000L, 10_000L))
        assertEquals(0L, WavAudioPlayerController.clampSeekPositionMs(1_000L, 0L))
        assertEquals(0L, WavAudioPlayerController.clampSeekPositionMs(1_000L, -100L))
    }

    @Test
    fun `WAV seek frame index and PCM16 byte offsets stay strictly frame-aligned for mono and stereo`() {
        val sampleRate = 44_100
        val totalFrames = 441_000L // 10 seconds

        // Beginning (0 ms)
        val startFrame = WavAudioPlayerController.msToFrameIndex(0L, sampleRate, totalFrames)
        assertEquals(0L, startFrame)
        assertEquals(0L, WavAudioPlayerController.frameToDataByteOffset(startFrame, bytesPerFrame = 4))

        // Mid-track (2500 ms -> 110,250 frames)
        val midFrame = WavAudioPlayerController.msToFrameIndex(2_500L, sampleRate, totalFrames)
        assertEquals(110_250L, midFrame)
        // Stereo PCM16 = 4 bytes/frame
        val stereoOffset = WavAudioPlayerController.frameToDataByteOffset(midFrame, bytesPerFrame = 4)
        assertEquals(441_000L, stereoOffset)
        assertEquals(0L, stereoOffset % 4L)
        // Mono PCM16 = 2 bytes/frame
        val monoOffset = WavAudioPlayerController.frameToDataByteOffset(midFrame, bytesPerFrame = 2)
        assertEquals(220_500L, monoOffset)
        assertEquals(0L, monoOffset % 2L)

        // Beyond end clamps cleanly to totalFrames
        val endFrame = WavAudioPlayerController.msToFrameIndex(99_999L, sampleRate, totalFrames)
        assertEquals(totalFrames, endFrame)
    }

    @Test
    fun `absolute playback frame calculation handles monotonic and zero-resetting AudioTrack HALs across flushes`() {
        val totalFrames = 441_000L

        // Monotonic HAL: head was 50_000 at flush baseline, now advanced to 61_025 (+11_025 frames) after seeking to 220_500
        val monotonicAbs = WavAudioPlayerController.computeAbsolutePlaybackFrame(
            seekBaseFrames = 220_500L,
            currentHeadFrames = 61_025L,
            headBaselineFrames = 50_000L,
            totalFrames = totalFrames
        )
        assertEquals(231_525L, monotonicAbs)

        // Zero-resetting HAL: baseline normalized to 0 after flush, head is 22_050 after seeking to 88_200
        val resetAbs = WavAudioPlayerController.computeAbsolutePlaybackFrame(
            seekBaseFrames = 88_200L,
            currentHeadFrames = 22_050L,
            headBaselineFrames = 0L,
            totalFrames = totalFrames
        )
        assertEquals(110_250L, resetAbs)

        // Never exceeds totalFrames
        val clampedEnd = WavAudioPlayerController.computeAbsolutePlaybackFrame(
            seekBaseFrames = 440_000L,
            currentHeadFrames = 10_000L,
            headBaselineFrames = 0L,
            totalFrames = totalFrames
        )
        assertEquals(totalFrames, clampedEnd)
    }

    @Test
    fun `isSeekable and MediaSession ACTION_SEEK_TO are enabled only for seekable WAV tracks`() {
        val inst = InstrumentUiState(selectedInstrument = BuiltInInstruments.byId("dxr_grand_ep"))
        val runningEngine = AudioEngineState(status = AudioEngineStatus.RUNNING, sampleRate = 44100)
        val pausedEngine = AudioEngineState(status = AudioEngineStatus.PAUSED, sampleRate = 44100)

        // Playing WAV with duration -> seekable
        val wavPlaying = StudioPlaybackHost.computePlaybackSessionState(
            wav = WavPlaybackState(
                status = WavPlaybackStatus.PLAYING,
                trackName = "LeadLoop.wav",
                uriString = "file:///lead.wav",
                positionMs = 3_000L,
                durationMs = 12_000L
            ),
            midi = MidiWorkspaceState(),
            engine = pausedEngine,
            inst = inst,
            flags = StudioPlaybackHost.HostControlFlags(lastActiveSource = PlaybackSource.WAV, isForegroundServiceRunning = true)
        )
        assertTrue(wavPlaying.isSeekable)
        assertEquals(3_000L, wavPlaying.positionMs)
        assertEquals(12_000L, wavPlaying.durationMs)
        val wavActions = DxrPlaybackService.computeMediaSessionActions(isSeekable = wavPlaying.isSeekable)
        assertTrue((wavActions and PlaybackState.ACTION_SEEK_TO) != 0L)

        // Paused WAV with duration -> still seekable
        val wavPaused = StudioPlaybackHost.computePlaybackSessionState(
            wav = WavPlaybackState(
                status = WavPlaybackStatus.PAUSED,
                trackName = "LeadLoop.wav",
                uriString = "file:///lead.wav",
                positionMs = 6_500L,
                durationMs = 12_000L
            ),
            midi = MidiWorkspaceState(),
            engine = pausedEngine,
            inst = inst,
            flags = StudioPlaybackHost.HostControlFlags(lastActiveSource = PlaybackSource.WAV)
        )
        assertTrue(wavPaused.isSeekable)
        assertEquals(6_500L, wavPaused.positionMs)

        // MIDI sequencer -> NOT seekable, no fake duration, no ACTION_SEEK_TO
        val midiPlaying = StudioPlaybackHost.computePlaybackSessionState(
            wav = WavPlaybackState(),
            midi = MidiWorkspaceState(projectName = "Synth Pattern", bpm = 120, isPlaying = true),
            engine = runningEngine,
            inst = inst,
            flags = StudioPlaybackHost.HostControlFlags(lastActiveSource = PlaybackSource.MIDI_SEQUENCER)
        )
        assertFalse(midiPlaying.isSeekable)
        assertEquals(0L, midiPlaying.durationMs)
        val midiActions = DxrPlaybackService.computeMediaSessionActions(isSeekable = midiPlaying.isSeekable)
        assertEquals(0L, midiActions and PlaybackState.ACTION_SEEK_TO)

        // Live instrument -> NOT seekable
        val liveInst = StudioPlaybackHost.computePlaybackSessionState(
            wav = WavPlaybackState(),
            midi = MidiWorkspaceState(),
            engine = runningEngine,
            inst = inst,
            flags = StudioPlaybackHost.HostControlFlags(
                lastActiveSource = PlaybackSource.INSTRUMENT_ENGINE,
                instrumentSessionRequested = true
            )
        )
        assertFalse(liveInst.isSeekable)
    }

    @Test
    fun `MediaSession PlaybackState publishing skips redundant 25Hz ticks but immediately publishes seeks`() {
        // Normal 40 ms advance while playing -> do not spam MediaSession
        val normalTick = DxrPlaybackService.shouldPublishPlaybackState(
            force = false,
            isPlaying = true,
            isPaused = false,
            isSeekable = true,
            positionMs = 1_040L,
            lastIsPlaying = true,
            lastIsPaused = false,
            lastIsSeekable = true,
            lastPositionMs = 1_000L,
            elapsedSinceLastPublishMs = 40L
        )
        assertFalse("Steady 40ms playback tick should rely on OS interpolation", normalTick)

        // User seeks +5000 ms while playing -> publish immediately
        val seekWhilePlaying = DxrPlaybackService.shouldPublishPlaybackState(
            force = false,
            isPlaying = true,
            isPaused = false,
            isSeekable = true,
            positionMs = 6_040L,
            lastIsPlaying = true,
            lastIsPaused = false,
            lastIsSeekable = true,
            lastPositionMs = 1_000L,
            elapsedSinceLastPublishMs = 40L
        )
        assertTrue("Seek jump >350ms must immediately update MediaSession PlaybackState", seekWhilePlaying)

        // User seeks while paused -> publish immediately
        val seekWhilePaused = DxrPlaybackService.shouldPublishPlaybackState(
            force = false,
            isPlaying = false,
            isPaused = true,
            isSeekable = true,
            positionMs = 4_200L,
            lastIsPlaying = false,
            lastIsPaused = true,
            lastIsSeekable = true,
            lastPositionMs = 1_000L,
            elapsedSinceLastPublishMs = 40L
        )
        assertTrue("Seeking while paused must immediately update MediaSession PlaybackState", seekWhilePaused)

        // Periodic 1-second gentle resync while playing -> publish
        val periodicResync = DxrPlaybackService.shouldPublishPlaybackState(
            force = false,
            isPlaying = true,
            isPaused = false,
            isSeekable = true,
            positionMs = 2_000L,
            lastIsPlaying = true,
            lastIsPaused = false,
            lastIsSeekable = true,
            lastPositionMs = 1_000L,
            elapsedSinceLastPublishMs = 1_000L
        )
        assertTrue("Periodic 1s resync should refresh MediaSession anchor", periodicResync)
    }
}
