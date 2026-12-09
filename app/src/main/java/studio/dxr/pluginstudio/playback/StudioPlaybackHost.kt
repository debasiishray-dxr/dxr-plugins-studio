package studio.dxr.pluginstudio.playback

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import studio.dxr.pluginstudio.arrangement.ArrangementPlaybackEngine
import studio.dxr.pluginstudio.arrangement.ArrangementPlaybackState
import studio.dxr.pluginstudio.arrangement.ArrangementPlaybackStatus
import studio.dxr.pluginstudio.arrangement.ArrangementStateController
import studio.dxr.pluginstudio.audio.DspAudioEngine
import studio.dxr.pluginstudio.audio.DspFocusEvent
import studio.dxr.pluginstudio.audio.WavAudioPlayerController
import studio.dxr.pluginstudio.audio.WavPlaybackState
import studio.dxr.pluginstudio.audio.WavPlaybackStatus
import studio.dxr.pluginstudio.midi.MidiDeviceController
import studio.dxr.pluginstudio.midi.MidiWorkspaceEngine
import studio.dxr.pluginstudio.midi.MidiWorkspaceState
import studio.dxr.pluginstudio.model.AudioEngineState
import studio.dxr.pluginstudio.model.AudioEngineStatus
import studio.dxr.pluginstudio.model.MidiActivitySignal
import studio.dxr.pluginstudio.model.MidiNoteUtils
import studio.dxr.pluginstudio.viewmodel.InstrumentUiState

enum class PlaybackSource {
    NONE,
    WAV,
    MIDI_SEQUENCER,
    INSTRUMENT_ENGINE,
    ARRANGEMENT
}

data class BackgroundPlaybackState(
    val activeSource: PlaybackSource = PlaybackSource.NONE,
    val isPlaying: Boolean = false,
    val isPaused: Boolean = false,
    val isSessionActive: Boolean = false,
    val title: String = "DXR Plugin Studio",
    val subtitle: String = "Standby",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isSeekable: Boolean = false,
    val isForegroundServiceRunning: Boolean = false,
    val backgroundPlaybackEnabled: Boolean = true,
    val lastControlMessage: String? = null
)

/**
 * Process-scoped playback coordinator owning the single authoritative instances of:
 * - [DspAudioEngine] (instrument synth, WAV sampler, mixer DSP)
 * - [WavAudioPlayerController] (16-bit PCM WAV streaming player)
 * - [MidiWorkspaceEngine] (sequencer & MIDI event routing on process-scoped coroutine scope)
 * - [MidiDeviceController] (external USB/Bluetooth MIDI input)
 *
 * Lives independently of Activity and ViewModel lifecycles so playback survives Home,
 * app switching, screen lock, configuration changes, and Activity destruction.
 */
class StudioPlaybackHost private constructor(private val appContext: Context) {

    val hostScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val audioEngine: DspAudioEngine = DspAudioEngine(appContext)
    val wavPlayer: WavAudioPlayerController = WavAudioPlayerController(appContext)
    val arrangementPlaybackEngine: ArrangementPlaybackEngine = ArrangementPlaybackEngine(appContext)

    val instrumentState: MutableStateFlow<InstrumentUiState> = MutableStateFlow(InstrumentUiState())

    // One-time initialization flags stored at process scope so Activity recreation restores live state
    @Volatile var hasInitializedProjects: Boolean = false
    @Volatile var hasInitializedArrangementProject: Boolean = false
    @Volatile var hasInitializedDefaultWav: Boolean = false
    @Volatile var hasAppliedPersistedOctave: Boolean = false

    @Volatile var sampleRate: Int = 44100
    @Volatile var bufferFrames: Int = 512
    @Volatile var metronomeVolume: Float = 0.65f
    @Volatile var pauseAudioInBackground: Boolean = false

    @Volatile private var explicitlyStoppedOrPausedByUser: Boolean = false
    @Volatile private var pausedByLifecycleBackground: Boolean = false
    @Volatile private var midiPausedByFocusLoss: Boolean = false
    @Volatile private var instrumentSessionRequested: Boolean = false

    private val touchNotesLock = Any()
    private val touchHeldNotes = mutableSetOf<Int>()

    internal data class HostControlFlags(
        val lastActiveSource: PlaybackSource = PlaybackSource.NONE,
        val isForegroundServiceRunning: Boolean = false,
        val backgroundPlaybackEnabled: Boolean = true,
        val instrumentSessionRequested: Boolean = false,
        val explicitlyStopped: Boolean = false,
        val lastControlMessage: String? = null
    )

    private val _controlFlags = MutableStateFlow(HostControlFlags())

    private val _controlNotification = MutableStateFlow<String?>(null)
    val controlNotification: StateFlow<String?> = _controlNotification.asStateFlow()

    val midiWorkspaceEngine: MidiWorkspaceEngine = MidiWorkspaceEngine(
        scope = hostScope,
        onAudioNoteOn = { note, vel ->
            if (audioEngine.engineState.value.status == AudioEngineStatus.RUNNING) {
                audioEngine.noteOn(note, vel)
            }
        },
        onAudioNoteOff = { note ->
            audioEngine.noteOff(note)
        },
        onAudioAllNotesOff = {
            audioEngine.allNotesOff()
        },
        onMetronomeTick = { accent ->
            if (audioEngine.engineState.value.status == AudioEngineStatus.RUNNING) {
                audioEngine.triggerMetronomeClick(accent, metronomeVolume)
            }
        }
    )

    val midiController: MidiDeviceController = MidiDeviceController(
        context = appContext,
        onNoteOn = { note, vel, _, source ->
            recordMidiActivity(
                summary = "ON ${MidiNoteUtils.noteName(note)} · V$vel",
                source = source,
                isExternal = true
            )
            if (audioEngine.engineState.value.status == AudioEngineStatus.RUNNING) {
                instrumentSessionRequested = true
                _controlFlags.update {
                    it.copy(
                        instrumentSessionRequested = true,
                        explicitlyStopped = false,
                        lastActiveSource = if (midiWorkspaceEngine.state.value.isPlaying) {
                            PlaybackSource.MIDI_SEQUENCER
                        } else {
                            PlaybackSource.INSTRUMENT_ENGINE
                        }
                    )
                }
            }
            midiWorkspaceEngine.processNoteOn(note, vel, source = source, allowRecording = true)
        },
        onNoteOff = { note, _, source ->
            recordMidiActivity(
                summary = "OFF ${MidiNoteUtils.noteName(note)}",
                source = source,
                isExternal = true
            )
            midiWorkspaceEngine.processNoteOff(note, source = source)
        },
        onPitchBend = { bend, _, source ->
            updatePitchBend(bend, source = source, isExternal = true)
        },
        onControlChange = { cc, value, _, source ->
            when (cc) {
                1 -> updateModWheel(value / 127f, source = source, isExternal = true)
                123 -> {
                    audioEngine.allNotesOff()
                    recordMidiActivity("CC#123 ALL OFF", source = source, isExternal = true)
                }
                else -> recordMidiActivity("CC#$cc = $value", source = source, isExternal = true)
            }
        }
    )

    val arrangementController: ArrangementStateController = ArrangementStateController(
        initialBpm = midiWorkspaceEngine.state.value.bpm,
        seedStarterLayout = false
    )

    private val corePlaybackSessionFlow = combine(
        wavPlayer.playbackState,
        midiWorkspaceEngine.state,
        audioEngine.engineState,
        instrumentState,
        _controlFlags
    ) { wav, midi, engine, inst, flags ->
        CoreSessionInputs(wav, midi, engine, inst, flags)
    }

    private data class CoreSessionInputs(
        val wav: WavPlaybackState,
        val midi: MidiWorkspaceState,
        val engine: AudioEngineState,
        val inst: InstrumentUiState,
        val flags: HostControlFlags
    )

    val playbackSessionState: StateFlow<BackgroundPlaybackState> = combine(
        corePlaybackSessionFlow,
        arrangementPlaybackEngine.playbackState,
        arrangementController.state
    ) { core, arrPlayback, arrState ->
        computePlaybackSessionState(
            wav = core.wav,
            midi = core.midi,
            engine = core.engine,
            inst = core.inst,
            flags = core.flags,
            arrangement = arrPlayback,
            arrangementTitle = arrState.projectName,
            arrangementBpm = arrState.bpm
        )
    }.stateIn(
        scope = hostScope,
        started = SharingStarted.Eagerly,
        initialValue = BackgroundPlaybackState()
    )

    val globalTransportState: StateFlow<GlobalTransportState> = combine(
        arrangementPlaybackEngine.playbackState,
        arrangementController.state,
        wavPlayer.playbackState,
        midiWorkspaceEngine.state,
        playbackSessionState
    ) { arrPlayback, arrState, wav, midi, session ->
        GlobalTransportMath.projectGlobalTransportState(
            arrangementPlayback = arrPlayback,
            arrangementState = arrState,
            wavState = wav,
            midiState = midi,
            sessionState = session
        )
    }.stateIn(
        scope = hostScope,
        started = SharingStarted.Eagerly,
        initialValue = GlobalTransportState()
    )

    init {
        midiController.start()
        syncInstrumentToEngine()

        // Continuously publish atomic Arrangement snapshots (clips, track mute/solo, BPM, bars)
        // to the multi-clip engine, deduplicating high-frequency playhead-only UI updates.
        hostScope.launch {
            arrangementController.state
                .distinctUntilChanged { old, new ->
                    old.bpm == new.bpm &&
                        old.beatsPerBar == new.beatsPerBar &&
                        old.totalBars == new.totalBars &&
                        old.tracks == new.tracks &&
                        old.clips == new.clips
                }
                .collect { arrState ->
                    arrangementPlaybackEngine.updateSnapshot(arrState)
                }
        }

        // Sync authoritative audio playback clock back to the Arrangement timeline playhead
        // across all engine transitions (playing, paused, stopped, completed, external seek)
        hostScope.launch {
            arrangementPlaybackEngine.playbackState.collect { st ->
                when (st.status) {
                    ArrangementPlaybackStatus.PLAYING,
                    ArrangementPlaybackStatus.PAUSED,
                    ArrangementPlaybackStatus.STOPPED,
                    ArrangementPlaybackStatus.COMPLETED -> {
                        arrangementController.setPlayheadBeat(st.positionBeat, applySnap = false)
                    }
                    ArrangementPlaybackStatus.IDLE,
                    ArrangementPlaybackStatus.ERROR -> Unit
                }
            }
        }

        audioEngine.onFocusEvent = { event ->
            when (event) {
                DspFocusEvent.LOST -> {
                    midiPausedByFocusLoss = false
                    if (midiWorkspaceEngine.state.value.isPlaying) {
                        midiWorkspaceEngine.pausePlayback()
                        emitControlMessage("Paused: audio focus lost")
                    }
                }
                DspFocusEvent.LOST_TRANSIENT -> {
                    if (midiWorkspaceEngine.state.value.isPlaying) {
                        midiPausedByFocusLoss = true
                        midiWorkspaceEngine.pausePlayback()
                        emitControlMessage("Paused: temporary audio interruption")
                    }
                }
                DspFocusEvent.GAINED -> {
                    if (midiPausedByFocusLoss) {
                        midiPausedByFocusLoss = false
                        midiWorkspaceEngine.resumePlayback()
                    }
                }
            }
        }
    }

    fun updateBackgroundPolicy(pauseInBackground: Boolean) {
        pauseAudioInBackground = pauseInBackground
        _controlFlags.update { it.copy(backgroundPlaybackEnabled = !pauseInBackground) }
    }

    fun updateEngineSettings(sampleRate: Int, bufferFrames: Int, metronomeVol: Float) {
        this.sampleRate = sampleRate
        this.bufferFrames = bufferFrames
        this.metronomeVolume = metronomeVol
    }

    fun setForegroundServiceRunning(running: Boolean) {
        _controlFlags.update { it.copy(isForegroundServiceRunning = running) }
    }

    fun clearControlNotification() {
        _controlNotification.value = null
    }

    private fun emitControlMessage(message: String) {
        _controlFlags.update { it.copy(lastControlMessage = message) }
        _controlNotification.value = message
    }

    fun syncInstrumentToEngine() {
        val st = instrumentState.value
        audioEngine.setInstrumentParameters(
            engineType = st.selectedInstrument.engineType,
            volume = st.volume,
            pan = st.pan,
            adsrParams = st.adsr
        )
        audioEngine.setPitchBend(st.pitchBend)
        audioEngine.setModWheel(st.modWheel)
    }

    fun recordMidiActivity(summary: String, source: String, isExternal: Boolean) {
        instrumentState.update {
            it.copy(
                midiActivity = MidiActivitySignal(
                    timestampMs = System.currentTimeMillis(),
                    summary = summary,
                    source = source,
                    isExternal = isExternal
                )
            )
        }
    }

    fun updatePitchBend(normalizedBend: Float, source: String = "Wheel", isExternal: Boolean = false) {
        val clamped = normalizedBend.coerceIn(-1f, 1f)
        instrumentState.update { it.copy(pitchBend = clamped) }
        if (audioEngine.engineState.value.status == AudioEngineStatus.RUNNING) {
            audioEngine.setPitchBend(clamped)
        }
        if (kotlin.math.abs(clamped) > 0.02f || isExternal) {
            recordMidiActivity(
                summary = "PB ${String.format(java.util.Locale.US, "%+.1fst", clamped * 2f)}",
                source = source,
                isExternal = isExternal
            )
        }
    }

    fun updateModWheel(normalizedMod: Float, source: String = "Wheel", isExternal: Boolean = false) {
        val clamped = normalizedMod.coerceIn(0f, 1f)
        instrumentState.update { it.copy(modWheel = clamped) }
        if (audioEngine.engineState.value.status == AudioEngineStatus.RUNNING) {
            audioEngine.setModWheel(clamped)
        }
        recordMidiActivity(
            summary = "MOD ${(clamped * 100).toInt()}%",
            source = source,
            isExternal = isExternal
        )
    }

    // --- User-Initiated Foreground Playback Actions ---

    fun startAudioEngineFromUser(rate: Int = sampleRate, frames: Int = bufferFrames) {
        explicitlyStoppedOrPausedByUser = false
        pausedByLifecycleBackground = false
        audioEngine.startEngine(rate, frames)
        syncInstrumentToEngine()
    }

    fun pauseAudioEngineFromUser() {
        explicitlyStoppedOrPausedByUser = true
        instrumentSessionRequested = false
        midiWorkspaceEngine.stopPlayback()
        audioEngine.pauseEngine()
        val otherPlaying = wavPlayer.playbackState.value.status == WavPlaybackStatus.PLAYING ||
            arrangementPlaybackEngine.playbackState.value.isPlaying
        _controlFlags.update {
            it.copy(
                instrumentSessionRequested = false,
                explicitlyStopped = !otherPlaying
            )
        }
        if (!otherPlaying) {
            DxrPlaybackService.stopIfIdle(appContext)
        }
    }

    fun triggerNoteOnFromUi(midiNote: Int, velocity: Int = 104, allowMidiRecord: Boolean = false) {
        val source = if (allowMidiRecord) "MIDI Keyboard" else "Touch Keyboard"
        recordMidiActivity(
            summary = "ON ${MidiNoteUtils.noteName(midiNote)} · V$velocity",
            source = source,
            isExternal = false
        )
        synchronized(touchNotesLock) {
            touchHeldNotes.add(midiNote.coerceIn(0, 127))
        }
        if (audioEngine.engineState.value.status == AudioEngineStatus.RUNNING) {
            explicitlyStoppedOrPausedByUser = false
            instrumentSessionRequested = true
            _controlFlags.update {
                it.copy(
                    instrumentSessionRequested = true,
                    explicitlyStopped = false,
                    lastActiveSource = if (midiWorkspaceEngine.state.value.isPlaying) {
                        PlaybackSource.MIDI_SEQUENCER
                    } else {
                        PlaybackSource.INSTRUMENT_ENGINE
                    }
                )
            }
            if (!pauseAudioInBackground) {
                DxrPlaybackService.startForPlayback(appContext)
            }
        }
        midiWorkspaceEngine.processNoteOn(
            midiNote = midiNote,
            velocity = velocity,
            source = source,
            allowRecording = allowMidiRecord
        )
    }

    fun triggerNoteOffFromUi(midiNote: Int) {
        synchronized(touchNotesLock) {
            touchHeldNotes.remove(midiNote.coerceIn(0, 127))
        }
        recordMidiActivity(
            summary = "OFF ${MidiNoteUtils.noteName(midiNote)}",
            source = "Touch Keyboard",
            isExternal = false
        )
        midiWorkspaceEngine.processNoteOff(midiNote, source = "Touch Keyboard")
    }

    fun playWavFromUi(uriString: String, displayName: String) {
        explicitlyStoppedOrPausedByUser = false
        pausedByLifecycleBackground = false
        // Pause MIDI sequencer & Arrangement mix if running so WAV playback owns focus cleanly
        if (midiWorkspaceEngine.state.value.isPlaying) {
            midiWorkspaceEngine.pausePlayback()
        }
        if (arrangementPlaybackEngine.playbackState.value.isPlaying) {
            arrangementPlaybackEngine.pause("Paused for WAV preview")
        }
        _controlFlags.update {
            it.copy(
                lastActiveSource = PlaybackSource.WAV,
                explicitlyStopped = false,
                lastControlMessage = null
            )
        }
        DxrPlaybackService.startForPlayback(appContext)
        wavPlayer.play(uriString, displayName)
    }

    fun pauseWavFromUi() {
        wavPlayer.pause()
    }

    fun resumeWavFromUi() {
        explicitlyStoppedOrPausedByUser = false
        pausedByLifecycleBackground = false
        if (midiWorkspaceEngine.state.value.isPlaying) {
            midiWorkspaceEngine.pausePlayback()
        }
        if (arrangementPlaybackEngine.playbackState.value.isPlaying) {
            arrangementPlaybackEngine.pause("Paused for WAV preview")
        }
        _controlFlags.update {
            it.copy(
                lastActiveSource = PlaybackSource.WAV,
                explicitlyStopped = false,
                lastControlMessage = null
            )
        }
        DxrPlaybackService.startForPlayback(appContext)
        wavPlayer.resume()
    }

    fun toggleWavPlayPauseFromUi() {
        when (wavPlayer.playbackState.value.status) {
            WavPlaybackStatus.PLAYING -> pauseWavFromUi()
            WavPlaybackStatus.PAUSED,
            WavPlaybackStatus.STOPPED,
            WavPlaybackStatus.COMPLETED,
            WavPlaybackStatus.ERROR -> resumeWavFromUi()
            else -> Unit
        }
    }

    fun stopWavFromUi() {
        wavPlayer.stop()
        if (!midiWorkspaceEngine.state.value.isPlaying &&
            !arrangementPlaybackEngine.playbackState.value.isPlaying &&
            !instrumentSessionRequested
        ) {
            _controlFlags.update { it.copy(lastActiveSource = PlaybackSource.NONE) }
            DxrPlaybackService.stopIfIdle(appContext)
        }
    }

    // --- Phase 3.4 Multi-Clip Arrangement Transport Controls ---

    fun playArrangementFromUi() {
        explicitlyStoppedOrPausedByUser = false
        pausedByLifecycleBackground = false
        if (wavPlayer.playbackState.value.status == WavPlaybackStatus.PLAYING) {
            wavPlayer.pause(reason = "Paused for Arrangement playback")
        }
        if (midiWorkspaceEngine.state.value.isPlaying) {
            midiWorkspaceEngine.pausePlayback()
        }
        // Sync latest state & start from current timeline playhead if idle/stopped
        val currentArr = arrangementController.state.value
        arrangementPlaybackEngine.updateSnapshot(currentArr)
        val status = arrangementPlaybackEngine.playbackState.value.status
        if (status == ArrangementPlaybackStatus.IDLE || status == ArrangementPlaybackStatus.STOPPED) {
            arrangementPlaybackEngine.seekToBeat(currentArr.playheadBeat)
        }
        _controlFlags.update {
            it.copy(
                lastActiveSource = PlaybackSource.ARRANGEMENT,
                explicitlyStopped = false,
                lastControlMessage = null
            )
        }
        DxrPlaybackService.startForPlayback(appContext)
        arrangementPlaybackEngine.play()
    }

    fun pauseArrangementFromUi() {
        arrangementPlaybackEngine.pause()
    }

    fun toggleArrangementPlayPauseFromUi() {
        if (arrangementPlaybackEngine.playbackState.value.isPlaying) {
            pauseArrangementFromUi()
        } else {
            playArrangementFromUi()
        }
    }

    fun stopArrangementFromUi() {
        arrangementPlaybackEngine.stop()
        arrangementController.setPlayheadBeat(0.0, applySnap = false)
        if (wavPlayer.playbackState.value.status != WavPlaybackStatus.PLAYING &&
            !midiWorkspaceEngine.state.value.isPlaying &&
            !instrumentSessionRequested
        ) {
            _controlFlags.update { it.copy(lastActiveSource = PlaybackSource.NONE) }
            DxrPlaybackService.stopIfIdle(appContext)
        }
    }

    fun restartArrangementFromUi() {
        explicitlyStoppedOrPausedByUser = false
        pausedByLifecycleBackground = false
        if (wavPlayer.playbackState.value.status == WavPlaybackStatus.PLAYING) {
            wavPlayer.pause(reason = "Paused for Arrangement playback")
        }
        if (midiWorkspaceEngine.state.value.isPlaying) {
            midiWorkspaceEngine.pausePlayback()
        }
        arrangementPlaybackEngine.updateSnapshot(arrangementController.state.value)
        arrangementController.setPlayheadBeat(0.0, applySnap = false)
        _controlFlags.update {
            it.copy(
                lastActiveSource = PlaybackSource.ARRANGEMENT,
                explicitlyStopped = false,
                lastControlMessage = null
            )
        }
        DxrPlaybackService.startForPlayback(appContext)
        arrangementPlaybackEngine.restart()
    }

    fun seekArrangementToBeat(rawBeat: Double, applySnap: Boolean = true) {
        arrangementController.setPlayheadBeat(rawBeat, applySnap = applySnap)
        val clampedBeat = arrangementController.state.value.playheadBeat
        arrangementPlaybackEngine.seekToBeat(clampedBeat)
    }

    /**
     * Synchronizes project tempo across both the MIDI workspace and the Audio Arrangement
     * timeline so both views share identical musical timing.
     */
    fun syncProjectBpm(bpm: Int) {
        val clamped = bpm.coerceIn(40, 240)
        midiWorkspaceEngine.setBpm(clamped)
        arrangementController.setBpm(clamped)
    }

    // --- Phase 3.5 Unified Global Transport Actions (Shared Across All Screens & Service) ---

    fun toggleGlobalTransportPlayPause() {
        val current = globalTransportState.value
        when {
            current.activeSource == PlaybackSource.WAV && (current.isPlaying || current.isPaused) -> {
                if (current.isPlaying) {
                    wavPlayer.pause(reason = "Paused from transport")
                } else {
                    resumeWavFromUi()
                }
            }
            current.activeSource == PlaybackSource.MIDI_SEQUENCER && current.isPlaying -> {
                toggleMidiPlaybackFromUi()
            }
            else -> {
                toggleArrangementPlayPauseFromUi()
            }
        }
    }

    fun playGlobalTransport() {
        val current = globalTransportState.value
        when {
            current.activeSource == PlaybackSource.WAV && current.isPaused -> resumeWavFromUi()
            current.activeSource == PlaybackSource.WAV && current.isPlaying -> Unit
            current.activeSource == PlaybackSource.MIDI_SEQUENCER && current.isPlaying -> Unit
            else -> playArrangementFromUi()
        }
    }

    fun pauseGlobalTransport() {
        val current = globalTransportState.value
        when (current.activeSource) {
            PlaybackSource.ARRANGEMENT -> pauseArrangementFromUi()
            PlaybackSource.WAV -> wavPlayer.pause(reason = "Paused from transport")
            PlaybackSource.MIDI_SEQUENCER -> midiWorkspaceEngine.pausePlayback()
            else -> pauseArrangementFromUi()
        }
    }

    fun stopGlobalTransport() {
        val current = globalTransportState.value
        when (current.activeSource) {
            PlaybackSource.WAV -> stopWavFromUi()
            PlaybackSource.MIDI_SEQUENCER -> {
                midiWorkspaceEngine.stopPlayback()
                if (!arrangementPlaybackEngine.playbackState.value.isPlaying &&
                    wavPlayer.playbackState.value.status != WavPlaybackStatus.PLAYING &&
                    !instrumentSessionRequested
                ) {
                    _controlFlags.update { it.copy(lastActiveSource = PlaybackSource.NONE) }
                    DxrPlaybackService.stopIfIdle(appContext)
                }
            }
            else -> stopArrangementFromUi()
        }
    }

    fun restartGlobalTransport() {
        val current = globalTransportState.value
        when {
            current.activeSource == PlaybackSource.WAV && wavPlayer.playbackState.value.uriString != null -> {
                wavPlayer.seekTo(0L)
                if (wavPlayer.playbackState.value.status != WavPlaybackStatus.PLAYING) {
                    resumeWavFromUi()
                }
            }
            else -> restartArrangementFromUi()
        }
    }

    /**
     * Centralized seek entrypoint shared by all studio screens and Android MediaSession.
     * Routes cleanly to either [ArrangementPlaybackEngine] or [WavAudioPlayerController]
     * without creating duplicate engines or restarting the foreground service.
     */
    fun seekTo(positionMs: Long) {
        val activeSource = playbackSessionState.value.activeSource
        val arr = arrangementPlaybackEngine.playbackState.value
        val wav = wavPlayer.playbackState.value
        val wavIsActiveOrPaused = wav.status == WavPlaybackStatus.PLAYING ||
            (wav.status == WavPlaybackStatus.PAUSED && wav.uriString != null)

        val routeToArrangement = activeSource == PlaybackSource.ARRANGEMENT ||
            arr.isActiveOrPaused ||
            (!wavIsActiveOrPaused && arr.durationMs > 0L)

        if (routeToArrangement) {
            if (arr.durationMs <= 0L) return
            val clamped = GlobalTransportMath.clampSeekPositionMs(positionMs, arr.durationMs)
            arrangementPlaybackEngine.seekToMs(clamped)
            val newBeat = arrangementPlaybackEngine.playbackState.value.positionBeat
            arrangementController.setPlayheadBeat(newBeat, applySnap = false)
            return
        }

        if (wav.uriString == null || wav.durationMs <= 0L) return
        if (wav.status == WavPlaybackStatus.LOADING || wav.status == WavPlaybackStatus.ERROR) return
        val clamped = GlobalTransportMath.clampSeekPositionMs(positionMs, wav.durationMs)
        wavPlayer.seekTo(clamped)
    }

    fun toggleMidiPlaybackFromUi() {
        if (midiWorkspaceEngine.state.value.isPlaying) {
            midiWorkspaceEngine.stopPlayback()
            if (wavPlayer.playbackState.value.status != WavPlaybackStatus.PLAYING &&
                !arrangementPlaybackEngine.playbackState.value.isPlaying &&
                !instrumentSessionRequested
            ) {
                DxrPlaybackService.stopIfIdle(appContext)
            }
        } else {
            explicitlyStoppedOrPausedByUser = false
            pausedByLifecycleBackground = false
            // Pause WAV streaming player & Arrangement mix if playing so MIDI synth owns focus cleanly
            if (wavPlayer.playbackState.value.status == WavPlaybackStatus.PLAYING) {
                wavPlayer.pause(reason = "Paused for MIDI playback")
            }
            if (arrangementPlaybackEngine.playbackState.value.isPlaying) {
                arrangementPlaybackEngine.pause("Paused for MIDI playback")
            }
            if (audioEngine.engineState.value.status != AudioEngineStatus.RUNNING) {
                audioEngine.startEngine(sampleRate, bufferFrames)
                syncInstrumentToEngine()
            }
            _controlFlags.update {
                it.copy(
                    lastActiveSource = PlaybackSource.MIDI_SEQUENCER,
                    explicitlyStopped = false,
                    lastControlMessage = null
                )
            }
            DxrPlaybackService.startForPlayback(appContext)
            midiWorkspaceEngine.togglePlayback()
        }
    }

    // --- MediaSession, Notification & Headphone Disconnect Controls ---

    fun playOrResumeFromMediaControl() {
        explicitlyStoppedOrPausedByUser = false
        pausedByLifecycleBackground = false
        midiPausedByFocusLoss = false

        val wav = wavPlayer.playbackState.value
        val midi = midiWorkspaceEngine.state.value
        val arr = arrangementPlaybackEngine.playbackState.value
        val preferred = _controlFlags.value.lastActiveSource

        when {
            arr.status == ArrangementPlaybackStatus.PAUSED ||
                (preferred == PlaybackSource.ARRANGEMENT &&
                    arr.status in setOf(
                        ArrangementPlaybackStatus.STOPPED,
                        ArrangementPlaybackStatus.COMPLETED,
                        ArrangementPlaybackStatus.IDLE
                    )) -> {
                if (wav.status == WavPlaybackStatus.PLAYING) wavPlayer.pause("Paused for Arrangement playback")
                if (midi.isPlaying) midiWorkspaceEngine.pausePlayback()
                _controlFlags.update {
                    it.copy(
                        lastActiveSource = PlaybackSource.ARRANGEMENT,
                        explicitlyStopped = false,
                        lastControlMessage = null
                    )
                }
                arrangementPlaybackEngine.resume()
            }
            wav.status == WavPlaybackStatus.PAUSED ||
                (preferred == PlaybackSource.WAV && wav.uriString != null &&
                    wav.status in setOf(WavPlaybackStatus.STOPPED, WavPlaybackStatus.COMPLETED)) -> {
                if (midi.isPlaying) midiWorkspaceEngine.pausePlayback()
                if (arr.isPlaying) arrangementPlaybackEngine.pause("Paused for WAV preview")
                _controlFlags.update {
                    it.copy(lastActiveSource = PlaybackSource.WAV, explicitlyStopped = false, lastControlMessage = null)
                }
                wavPlayer.resume()
            }
            midi.isPaused || preferred == PlaybackSource.MIDI_SEQUENCER || midi.notes.isNotEmpty() -> {
                if (wav.status == WavPlaybackStatus.PLAYING) {
                    wavPlayer.pause(reason = "Paused for MIDI playback")
                }
                if (arr.isPlaying) {
                    arrangementPlaybackEngine.pause("Paused for MIDI playback")
                }
                if (audioEngine.engineState.value.status != AudioEngineStatus.RUNNING) {
                    audioEngine.startEngine(sampleRate, bufferFrames)
                    syncInstrumentToEngine()
                }
                _controlFlags.update {
                    it.copy(
                        lastActiveSource = PlaybackSource.MIDI_SEQUENCER,
                        explicitlyStopped = false,
                        lastControlMessage = null
                    )
                }
                midiWorkspaceEngine.resumePlayback()
            }
            else -> {
                if (audioEngine.engineState.value.status != AudioEngineStatus.RUNNING) {
                    audioEngine.startEngine(sampleRate, bufferFrames)
                    syncInstrumentToEngine()
                }
                instrumentSessionRequested = true
                _controlFlags.update {
                    it.copy(
                        lastActiveSource = PlaybackSource.INSTRUMENT_ENGINE,
                        instrumentSessionRequested = true,
                        explicitlyStopped = false,
                        lastControlMessage = null
                    )
                }
            }
        }
    }

    fun pauseFromMediaControl(reason: String? = null) {
        explicitlyStoppedOrPausedByUser = true
        midiPausedByFocusLoss = false

        val wavPlaying = wavPlayer.playbackState.value.status == WavPlaybackStatus.PLAYING
        val arrPlaying = arrangementPlaybackEngine.playbackState.value.isPlaying
        val midiPlaying = midiWorkspaceEngine.state.value.isPlaying

        if (arrPlaying) {
            arrangementPlaybackEngine.pause(reason = reason)
        }
        if (wavPlaying) {
            wavPlayer.pause(reason = reason)
        }
        if (midiPlaying) {
            midiWorkspaceEngine.pausePlayback()
        }
        if (!wavPlaying && !arrPlaying && !midiPlaying && audioEngine.engineState.value.status == AudioEngineStatus.RUNNING) {
            audioEngine.pauseEngine()
        }
        if (reason != null) {
            emitControlMessage(reason)
        }
    }

    fun stopAllPlaybackFromUser() {
        explicitlyStoppedOrPausedByUser = true
        pausedByLifecycleBackground = false
        midiPausedByFocusLoss = false
        instrumentSessionRequested = false

        releaseTouchHeldNotesOnly()
        arrangementPlaybackEngine.stop()
        arrangementController.setPlayheadBeat(0.0, applySnap = false)
        midiWorkspaceEngine.stopPlayback()
        wavPlayer.stop()
        audioEngine.pauseEngine()

        _controlFlags.update {
            it.copy(
                lastActiveSource = PlaybackSource.NONE,
                instrumentSessionRequested = false,
                explicitlyStopped = true,
                lastControlMessage = "Playback stopped"
            )
        }
        emitControlMessage("Playback stopped")
    }

    fun onAudioBecomingNoisy() {
        val wavPlaying = wavPlayer.playbackState.value.status == WavPlaybackStatus.PLAYING
        val arrPlaying = arrangementPlaybackEngine.playbackState.value.isPlaying
        val midiPlaying = midiWorkspaceEngine.state.value.isPlaying
        val engineRunning = audioEngine.engineState.value.status == AudioEngineStatus.RUNNING

        if (wavPlaying || arrPlaying || midiPlaying || (engineRunning && instrumentSessionRequested)) {
            if (arrPlaying) {
                arrangementPlaybackEngine.pause(reason = "Paused: headphones disconnected")
            }
            if (midiPlaying) {
                midiWorkspaceEngine.pausePlayback()
            }
            if (engineRunning) {
                audioEngine.pauseEngine()
            }
            if (wavPlaying) {
                wavPlayer.pause(reason = "Paused: headphones disconnected")
            }
            explicitlyStoppedOrPausedByUser = true
            emitControlMessage("Paused: headphones disconnected")
        }
    }

    // --- Activity Lifecycle Synchronization (Safe Background Continuity) ---

    fun onAppResumed() {
        val status = audioEngine.engineState.value.status
        val wavActive = wavPlayer.playbackState.value.status == WavPlaybackStatus.PLAYING
        val arrActive = arrangementPlaybackEngine.playbackState.value.isPlaying

        // Never override an explicit user pause/stop from the notification or lock screen.
        // Only auto-start on cold launch (STANDBY) or when restoring a lifecycle-only background pause.
        if (!wavActive && !arrActive && !explicitlyStoppedOrPausedByUser) {
            if (status == AudioEngineStatus.STANDBY || pausedByLifecycleBackground) {
                pausedByLifecycleBackground = false
                audioEngine.startEngine(sampleRate, bufferFrames)
                syncInstrumentToEngine()
            }
        } else if (pausedByLifecycleBackground && !explicitlyStoppedOrPausedByUser) {
            pausedByLifecycleBackground = false
        }
    }

    fun onAppPaused() {
        // Always release touchscreen-held keys so leaving the screen never leaves stuck notes,
        // without disturbing scheduled MIDI sequencer or Arrangement playback.
        releaseTouchHeldNotesOnly()

        if (pauseAudioInBackground) {
            val wasEngineRunning = audioEngine.engineState.value.status == AudioEngineStatus.RUNNING
            val wasMidiPlaying = midiWorkspaceEngine.state.value.isPlaying
            if (wasMidiPlaying) {
                midiWorkspaceEngine.pausePlayback()
            }
            wavPlayer.onLifecyclePause(pauseInBackground = true)
            arrangementPlaybackEngine.onLifecyclePause(pauseInBackground = true)
            if (wasEngineRunning) {
                audioEngine.pauseEngine()
                pausedByLifecycleBackground = true
            }
            DxrPlaybackService.stopIfIdle(appContext)
        }
        // When pauseAudioInBackground == false (default):
        // Active Arrangement multi-clip playback, WAV playback, MIDI sequencer playback, and live
        // AudioTrack DSP continue uninterrupted in the foreground mediaPlayback service across Home,
        // app switching, screen lock, and Activity destruction.
    }

    private fun releaseTouchHeldNotesOnly() {
        val heldSnapshot = synchronized(touchNotesLock) {
            val copy = touchHeldNotes.toList()
            touchHeldNotes.clear()
            copy
        }
        heldSnapshot.forEach { note ->
            midiWorkspaceEngine.processNoteOff(note, source = "Touch Release")
        }
    }

    companion object {
        @Volatile
        private var instance: StudioPlaybackHost? = null

        fun getInstance(context: Context): StudioPlaybackHost {
            return instance ?: synchronized(this) {
                instance ?: StudioPlaybackHost(context.applicationContext).also { instance = it }
            }
        }

        internal fun computePlaybackSessionState(
            wav: WavPlaybackState,
            midi: MidiWorkspaceState,
            engine: AudioEngineState,
            inst: InstrumentUiState,
            flags: HostControlFlags,
            arrangement: ArrangementPlaybackState = ArrangementPlaybackState(),
            arrangementTitle: String = "DXR Arrangement",
            arrangementBpm: Int = 120
        ): BackgroundPlaybackState {
            val arrPlaying = arrangement.status == ArrangementPlaybackStatus.PLAYING
            val arrPaused = arrangement.status == ArrangementPlaybackStatus.PAUSED
            val wavPlaying = wav.status == WavPlaybackStatus.PLAYING || wav.status == WavPlaybackStatus.LOADING
            val wavPaused = wav.status == WavPlaybackStatus.PAUSED
            val midiPlaying = midi.isPlaying
            val midiPaused = midi.isPaused
            val engineRunning = engine.status == AudioEngineStatus.RUNNING

            return when {
                arrPlaying -> BackgroundPlaybackState(
                    activeSource = PlaybackSource.ARRANGEMENT,
                    isPlaying = true,
                    isPaused = false,
                    isSessionActive = true,
                    title = arrangementTitle.ifBlank { "DXR Arrangement" },
                    subtitle = "Arrangement · $arrangementBpm BPM · ${arrangement.totalScheduledClips} clip(s)",
                    positionMs = arrangement.positionMs,
                    durationMs = arrangement.durationMs,
                    isSeekable = arrangement.durationMs > 0L,
                    isForegroundServiceRunning = flags.isForegroundServiceRunning,
                    backgroundPlaybackEnabled = flags.backgroundPlaybackEnabled,
                    lastControlMessage = flags.lastControlMessage
                )

                wavPlaying -> BackgroundPlaybackState(
                    activeSource = PlaybackSource.WAV,
                    isPlaying = true,
                    isPaused = false,
                    isSessionActive = true,
                    title = wav.trackName ?: "WAV Playback",
                    subtitle = buildString {
                        append("WAV Audio")
                        if (wav.sampleRate > 0) append(" · ${wav.sampleRate / 1000.0} kHz")
                        if (wav.channelLabel.isNotEmpty()) append(" ${wav.channelLabel}")
                    },
                    positionMs = wav.positionMs,
                    durationMs = wav.durationMs,
                    isSeekable = wav.status == WavPlaybackStatus.PLAYING && wav.durationMs > 0L,
                    isForegroundServiceRunning = flags.isForegroundServiceRunning,
                    backgroundPlaybackEnabled = flags.backgroundPlaybackEnabled,
                    lastControlMessage = flags.lastControlMessage
                )

                midiPlaying -> BackgroundPlaybackState(
                    activeSource = PlaybackSource.MIDI_SEQUENCER,
                    isPlaying = true,
                    isPaused = false,
                    isSessionActive = true,
                    title = midi.projectName.ifBlank { "MIDI Sequence" },
                    subtitle = "MIDI · ${midi.bpm} BPM · ${inst.selectedInstrument.name}",
                    positionMs = 0L,
                    durationMs = 0L,
                    isSeekable = false,
                    isForegroundServiceRunning = flags.isForegroundServiceRunning,
                    backgroundPlaybackEnabled = flags.backgroundPlaybackEnabled,
                    lastControlMessage = flags.lastControlMessage
                )

                arrPaused && !flags.explicitlyStopped -> BackgroundPlaybackState(
                    activeSource = PlaybackSource.ARRANGEMENT,
                    isPlaying = false,
                    isPaused = true,
                    isSessionActive = true,
                    title = arrangementTitle.ifBlank { "DXR Arrangement" },
                    subtitle = arrangement.statusNote ?: "Paused · Arrangement ($arrangementBpm BPM)",
                    positionMs = arrangement.positionMs,
                    durationMs = arrangement.durationMs,
                    isSeekable = arrangement.durationMs > 0L,
                    isForegroundServiceRunning = flags.isForegroundServiceRunning,
                    backgroundPlaybackEnabled = flags.backgroundPlaybackEnabled,
                    lastControlMessage = flags.lastControlMessage
                )

                wavPaused && !flags.explicitlyStopped -> BackgroundPlaybackState(
                    activeSource = PlaybackSource.WAV,
                    isPlaying = false,
                    isPaused = true,
                    isSessionActive = true,
                    title = wav.trackName ?: "WAV Playback",
                    subtitle = wav.statusNote ?: "Paused · WAV Audio",
                    positionMs = wav.positionMs,
                    durationMs = wav.durationMs,
                    isSeekable = wav.durationMs > 0L,
                    isForegroundServiceRunning = flags.isForegroundServiceRunning,
                    backgroundPlaybackEnabled = flags.backgroundPlaybackEnabled,
                    lastControlMessage = flags.lastControlMessage
                )

                midiPaused && !flags.explicitlyStopped -> BackgroundPlaybackState(
                    activeSource = PlaybackSource.MIDI_SEQUENCER,
                    isPlaying = false,
                    isPaused = true,
                    isSessionActive = true,
                    title = midi.projectName.ifBlank { "MIDI Sequence" },
                    subtitle = "Paused · ${midi.bpm} BPM · ${inst.selectedInstrument.name}",
                    positionMs = 0L,
                    durationMs = 0L,
                    isSeekable = false,
                    isForegroundServiceRunning = flags.isForegroundServiceRunning,
                    backgroundPlaybackEnabled = flags.backgroundPlaybackEnabled,
                    lastControlMessage = flags.lastControlMessage
                )

                engineRunning && flags.instrumentSessionRequested && !flags.explicitlyStopped -> BackgroundPlaybackState(
                    activeSource = PlaybackSource.INSTRUMENT_ENGINE,
                    isPlaying = true,
                    isPaused = false,
                    isSessionActive = true,
                    title = inst.selectedInstrument.name,
                    subtitle = "Live Instrument · ${engine.sampleRate / 1000.0} kHz DSP",
                    positionMs = 0L,
                    durationMs = 0L,
                    isSeekable = false,
                    isForegroundServiceRunning = flags.isForegroundServiceRunning,
                    backgroundPlaybackEnabled = flags.backgroundPlaybackEnabled,
                    lastControlMessage = flags.lastControlMessage
                )

                flags.lastActiveSource == PlaybackSource.ARRANGEMENT && !flags.explicitlyStopped -> {
                    BackgroundPlaybackState(
                        activeSource = PlaybackSource.ARRANGEMENT,
                        isPlaying = false,
                        isPaused = true,
                        isSessionActive = flags.isForegroundServiceRunning,
                        title = arrangementTitle.ifBlank { "DXR Arrangement" },
                        subtitle = arrangement.statusNote ?: "Ready to resume Arrangement",
                        positionMs = arrangement.positionMs,
                        durationMs = arrangement.durationMs,
                        isSeekable = arrangement.durationMs > 0L,
                        isForegroundServiceRunning = flags.isForegroundServiceRunning,
                        backgroundPlaybackEnabled = flags.backgroundPlaybackEnabled,
                        lastControlMessage = flags.lastControlMessage
                    )
                }

                flags.lastActiveSource == PlaybackSource.WAV && wav.uriString != null && !flags.explicitlyStopped -> {
                    BackgroundPlaybackState(
                        activeSource = PlaybackSource.WAV,
                        isPlaying = false,
                        isPaused = true,
                        isSessionActive = flags.isForegroundServiceRunning,
                        title = wav.trackName ?: "WAV Playback",
                        subtitle = wav.statusNote ?: "Ready to resume WAV",
                        positionMs = wav.positionMs,
                        durationMs = wav.durationMs,
                        isSeekable = wav.durationMs > 0L,
                        isForegroundServiceRunning = flags.isForegroundServiceRunning,
                        backgroundPlaybackEnabled = flags.backgroundPlaybackEnabled,
                        lastControlMessage = flags.lastControlMessage
                    )
                }

                flags.lastActiveSource == PlaybackSource.MIDI_SEQUENCER && !flags.explicitlyStopped -> {
                    BackgroundPlaybackState(
                        activeSource = PlaybackSource.MIDI_SEQUENCER,
                        isPlaying = false,
                        isPaused = true,
                        isSessionActive = flags.isForegroundServiceRunning,
                        title = midi.projectName.ifBlank { "MIDI Sequence" },
                        subtitle = "Paused · ${midi.bpm} BPM · ${inst.selectedInstrument.name}",
                        positionMs = 0L,
                        durationMs = 0L,
                        isSeekable = false,
                        isForegroundServiceRunning = flags.isForegroundServiceRunning,
                        backgroundPlaybackEnabled = flags.backgroundPlaybackEnabled,
                        lastControlMessage = flags.lastControlMessage
                    )
                }

                else -> BackgroundPlaybackState(
                    activeSource = PlaybackSource.NONE,
                    isPlaying = false,
                    isPaused = false,
                    isSessionActive = false,
                    title = "DXR Plugin Studio",
                    subtitle = "Playback stopped",
                    positionMs = 0L,
                    durationMs = 0L,
                    isSeekable = false,
                    isForegroundServiceRunning = flags.isForegroundServiceRunning,
                    backgroundPlaybackEnabled = flags.backgroundPlaybackEnabled,
                    lastControlMessage = flags.lastControlMessage
                )
            }
        }
    }
}
