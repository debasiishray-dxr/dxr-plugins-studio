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
import studio.dxr.pluginstudio.audio.WavPlaybackState
import studio.dxr.pluginstudio.audio.WavPlaybackStatus
import studio.dxr.pluginstudio.midi.MidiWorkspaceEngine
import studio.dxr.pluginstudio.midi.MidiWorkspaceState
import studio.dxr.pluginstudio.model.AudioEngineState
import studio.dxr.pluginstudio.model.AudioEngineStatus
import studio.dxr.pluginstudio.model.BuiltInInstruments
import studio.dxr.pluginstudio.model.MidiNoteEvent
import studio.dxr.pluginstudio.model.StudioSettings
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
    }
}
