package studio.dxr.pluginstudio.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import android.provider.DocumentsContract
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicBoolean
import studio.dxr.pluginstudio.arrangement.ArrangementExportPlan
import studio.dxr.pluginstudio.arrangement.ArrangementExportPlanner
import studio.dxr.pluginstudio.arrangement.ArrangementExportSettings
import studio.dxr.pluginstudio.arrangement.ArrangementPlaybackState
import studio.dxr.pluginstudio.arrangement.ArrangementStateController
import studio.dxr.pluginstudio.arrangement.ArrangementTrackExporter
import studio.dxr.pluginstudio.arrangement.ArrangementWavImporter
import studio.dxr.pluginstudio.arrangement.ArrangementWaveformRepository
import studio.dxr.pluginstudio.audio.decoder.DxrAudioDecoderOpener
import studio.dxr.pluginstudio.ui.components.ArrangementSelectedExportUiState
import studio.dxr.pluginstudio.audio.AudioMixerConfig
import studio.dxr.pluginstudio.audio.AudioWavExporter
import studio.dxr.pluginstudio.audio.DspAudioEngine
import studio.dxr.pluginstudio.audio.MixerAuxSend
import studio.dxr.pluginstudio.audio.MixerBusConfig
import studio.dxr.pluginstudio.audio.MixerBusType
import studio.dxr.pluginstudio.audio.MixerMeterSnapshot
import studio.dxr.pluginstudio.audio.MixerRoutingGraph
import studio.dxr.pluginstudio.audio.MixerRoutingState
import studio.dxr.pluginstudio.audio.SendTapMode
import studio.dxr.pluginstudio.audio.UnifiedMixerMeterSnapshot
import studio.dxr.pluginstudio.audio.UnifiedMixerSnapshot
import studio.dxr.pluginstudio.audio.WavAudioPlayerController
import studio.dxr.pluginstudio.audio.WavDecoder
import studio.dxr.pluginstudio.audio.WavExportReport
import studio.dxr.pluginstudio.audio.WavPlaybackState
import studio.dxr.pluginstudio.audio.WavPlaybackStatus
import studio.dxr.pluginstudio.autotune.AutoTuneFileUiState
import studio.dxr.pluginstudio.autotune.AutoTuneInputMode
import studio.dxr.pluginstudio.autotune.AutoTuneQuantizerConfig
import studio.dxr.pluginstudio.autotune.AutoTuneQuickPickFile
import studio.dxr.pluginstudio.autotune.AutoTuneScaleType
import studio.dxr.pluginstudio.autotune.AutoTuneTunerUiState
import studio.dxr.pluginstudio.autotune.DxrAutoTuneFileController
import studio.dxr.pluginstudio.autotune.DxrAutoTuneTunerController
import studio.dxr.pluginstudio.data.MidiProjectEntity
import studio.dxr.pluginstudio.data.PluginEntity
import studio.dxr.pluginstudio.data.PresetEntity
import studio.dxr.pluginstudio.data.ProjectPersistenceMapper
import studio.dxr.pluginstudio.data.ProjectRepository
import studio.dxr.pluginstudio.data.ProjectSaveStatus
import studio.dxr.pluginstudio.data.ProjectSaveUiState
import studio.dxr.pluginstudio.data.ProjectSummaryRow
import studio.dxr.pluginstudio.data.StudioDatabase
import studio.dxr.pluginstudio.data.StudioPreferences
import studio.dxr.pluginstudio.data.StudioRepository
import studio.dxr.pluginstudio.midi.MidiDeviceController
import studio.dxr.pluginstudio.midi.MidiFileCodec
import studio.dxr.pluginstudio.midi.MidiWorkspaceEngine
import studio.dxr.pluginstudio.midi.MidiWorkspaceState
import studio.dxr.pluginstudio.model.AdsrParameters
import studio.dxr.pluginstudio.model.AudioEngineState
import studio.dxr.pluginstudio.model.AudioEngineStatus
import studio.dxr.pluginstudio.model.BuiltInInstruments
import studio.dxr.pluginstudio.model.CompatibilityStatus
import studio.dxr.pluginstudio.model.InstrumentLoadStatus
import studio.dxr.pluginstudio.model.InstrumentSpec
import studio.dxr.pluginstudio.model.MidiActivitySignal
import studio.dxr.pluginstudio.model.MidiDeviceUiInfo
import studio.dxr.pluginstudio.model.MidiNoteUtils
import studio.dxr.pluginstudio.playback.BackgroundPlaybackState
import studio.dxr.pluginstudio.playback.GlobalTransportState
import studio.dxr.pluginstudio.playback.StudioPlaybackHost
import studio.dxr.pluginstudio.model.ArrangementClip
import studio.dxr.pluginstudio.model.ArrangementImportFeedback
import studio.dxr.pluginstudio.model.ArrangementSnapMode
import studio.dxr.pluginstudio.model.ArrangementState
import studio.dxr.pluginstudio.model.ArrangementTimelineMath
import studio.dxr.pluginstudio.model.ArrangementViewport
import studio.dxr.pluginstudio.model.ClipWaveformState
import studio.dxr.pluginstudio.model.MidiQuantization
import studio.dxr.pluginstudio.model.StudioSettings
import studio.dxr.pluginstudio.ui.responsive.ScreenModePreset
import studio.dxr.pluginstudio.ui.responsive.UiScaleOptions
import studio.dxr.pluginstudio.model.VelocityMode

enum class PluginFilter(val label: String) {
    ALL("All"),
    SUPPORTED("Supported"),
    RECOGNIZED("Recognized"),
    UNSUPPORTED("Unsupported"),
    NOT_TESTED("Not Tested"),
    FAVORITES("Favorites")
}

enum class PluginSortOption(val label: String) {
    RECENT("Recent"),
    NAME_ASC("Name (A–Z)"),
    SIZE_DESC("Size (Largest)"),
    FORMAT("Format"),
    STATUS("Status")
}

data class InstrumentUiState(
    val selectedInstrument: InstrumentSpec = BuiltInInstruments.all.first(),
    val volume: Float = 0.82f,
    val pan: Float = 0f,
    val adsr: AdsrParameters = BuiltInInstruments.all.first().defaultAdsr,
    val pitchBend: Float = 0f,
    val modWheel: Float = 0f,
    val activePresetName: String = "Studio Rhodes 73",
    val activePresetId: Long? = null,
    val isPresetModified: Boolean = false,
    val loadStatus: InstrumentLoadStatus = InstrumentLoadStatus.READY,
    val loadStatusDetail: String? = "Built-in DSP",
    val midiActivity: MidiActivitySignal = MidiActivitySignal(),
    val keyboardOctave: Int = 4,
    val keyboardOctaveCount: Int = 2,
    val velocityMode: VelocityMode = VelocityMode.TOUCH_POSITION,
    val fixedVelocity: Int = 104,
    val loadedSampleUri: String? = null,
    val loadedSampleName: String? = null
)

class StudioViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val database = StudioDatabase.getInstance(appContext)
    private val preferences = StudioPreferences(appContext)
    private val repository = StudioRepository(appContext, database, preferences)
    private val projectRepository = ProjectRepository(database)

    private val playbackHost = StudioPlaybackHost.getInstance(appContext)

    val audioEngine: DspAudioEngine = playbackHost.audioEngine
    val wavPlayer: WavAudioPlayerController = playbackHost.wavPlayer
    val wavPlaybackState: StateFlow<WavPlaybackState> = wavPlayer.playbackState

    // Dedicated MIDI event processor & external hardware controller owned by StudioPlaybackHost
    val midiWorkspaceEngine: MidiWorkspaceEngine = playbackHost.midiWorkspaceEngine
    val midiController: MidiDeviceController = playbackHost.midiController

    val playbackSessionState: StateFlow<BackgroundPlaybackState> = playbackHost.playbackSessionState
    val globalTransportState: StateFlow<GlobalTransportState> = playbackHost.globalTransportState

    val engineState: StateFlow<AudioEngineState> = audioEngine.engineState
    val mixerConfig: StateFlow<AudioMixerConfig> = audioEngine.mixerConfig
    val mixerRoutingState: StateFlow<MixerRoutingState> = audioEngine.mixerRoutingState
    val mixerMeters: StateFlow<MixerMeterSnapshot> = audioEngine.mixerMeters
    val unifiedMixerSnapshot: StateFlow<UnifiedMixerSnapshot> = audioEngine.unifiedMixerSnapshot
    val unifiedMixerMeters: StateFlow<UnifiedMixerMeterSnapshot> = audioEngine.unifiedMixerMeters
    val midiState: StateFlow<MidiWorkspaceState> = midiWorkspaceEngine.state
    val activePressedNotes: StateFlow<Set<Int>> = midiWorkspaceEngine.activeNotes

    // Phase 3.1–3.6 Audio Arrangement state, Room persistence & shared multi-clip playback
    val arrangementController: ArrangementStateController = playbackHost.arrangementController
    val arrangementState: StateFlow<ArrangementState> = arrangementController.state
    val arrangementPlaybackState: StateFlow<ArrangementPlaybackState> =
        playbackHost.arrangementPlaybackEngine.playbackState
    private val waveformRepository = ArrangementWaveformRepository(appContext)
    private val waveformJobs = mutableMapOf<String, Job>()

    // Selected Arrangement Tracks Export (offline, real-time-independent, isolated from live playback)
    private val _arrangementExportUiState = MutableStateFlow(ArrangementSelectedExportUiState())
    val arrangementExportUiState: StateFlow<ArrangementSelectedExportUiState> =
        _arrangementExportUiState.asStateFlow()

    val arrangementExportPlan: StateFlow<ArrangementExportPlan> = combine(
        arrangementState,
        mixerConfig,
        mixerRoutingState,
        _arrangementExportUiState
    ) { arr, mix, routing, exportUi ->
        ArrangementExportPlanner.buildPlan(
            arrangement = arr,
            mixerConfig = mix,
            routingState = routing,
            selectedTrackIds = exportUi.selectedTrackIds,
            settings = exportUi.settings
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        ArrangementExportPlanner.buildPlan(
            arrangement = arrangementState.value,
            mixerConfig = mixerConfig.value,
            routingState = mixerRoutingState.value,
            selectedTrackIds = emptySet(),
            settings = ArrangementExportSettings()
        )
    )

    private var arrangementExportJob: Job? = null
    private var arrangementExportCancelFlag = AtomicBoolean(false)

    // DXR Custom AutoTune (Stages 1 & 2) — Dual-Mode (Live Microphone + Audio File) Native Pitch & Quantization
    private val _autoTuneInputMode = MutableStateFlow(AutoTuneInputMode.MICROPHONE)
    val autoTuneInputMode: StateFlow<AutoTuneInputMode> = _autoTuneInputMode.asStateFlow()

    private val _autoTuneQuantizerConfig = MutableStateFlow(AutoTuneQuantizerConfig())
    val autoTuneQuantizerConfig: StateFlow<AutoTuneQuantizerConfig> = _autoTuneQuantizerConfig.asStateFlow()

    private val autoTuneTunerController = DxrAutoTuneTunerController(appContext)
    val autoTuneTunerState: StateFlow<AutoTuneTunerUiState> = autoTuneTunerController.uiState

    private val autoTuneFileController = DxrAutoTuneFileController(appContext, playbackHost)
    val autoTuneFileState: StateFlow<AutoTuneFileUiState> = autoTuneFileController.uiState

    val arrangementProjects: StateFlow<List<ProjectSummaryRow>> = projectRepository.projectSummaries.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList()
    )
    private val _projectSaveState = MutableStateFlow(ProjectSaveUiState())
    val projectSaveState: StateFlow<ProjectSaveUiState> = _projectSaveState.asStateFlow()
    private val suppressAutosave = AtomicBoolean(false)
    private val saveMutex = Mutex()
    private var autosaveJob: Job? = null

    val settings: StateFlow<StudioSettings> = preferences.settingsFlow.stateIn(
        viewModelScope, SharingStarted.Eagerly, StudioSettings()
    )

    val recentInstrumentIds: StateFlow<List<String>> = preferences.recentInstrumentIdsFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000),
        listOf("dxr_grand_ep", "nova_poly_pad", "pulse_pluck", "dxr_wav_sampler")
    )

    val allPlugins: StateFlow<List<PluginEntity>> = repository.allPlugins.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList()
    )

    val playableWavs: StateFlow<List<PluginEntity>> = repository.playableWavs.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList()
    )

    val autoTuneQuickPickFiles: StateFlow<List<AutoTuneQuickPickFile>> = combine(
        arrangementState,
        playableWavs
    ) { arr, wavs ->
        val seen = LinkedHashSet<String>()
        val result = mutableListOf<AutoTuneQuickPickFile>()
        for (clip in arr.clips) {
            val uri = clip.sourceUri ?: continue
            if (seen.add(uri)) {
                result.add(
                    AutoTuneQuickPickFile(
                        sourceUri = uri,
                        displayName = clip.name,
                        originLabel = "Project Clip",
                        durationMs = clip.durationMs,
                        sampleRate = clip.sampleRate,
                        channels = clip.channels,
                        bitDepth = clip.bitDepth
                    )
                )
            }
        }
        for (wav in wavs) {
            if (seen.add(wav.uriString)) {
                result.add(
                    AutoTuneQuickPickFile(
                        sourceUri = wav.uriString,
                        displayName = wav.name,
                        originLabel = if (wav.isBundled) "Factory ${wav.formatName}" else "Library ${wav.formatName}",
                        durationMs = wav.durationMs,
                        sampleRate = wav.sampleRate,
                        channels = wav.channels,
                        bitDepth = wav.bitDepth
                    )
                )
            }
        }
        result
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allPresets: StateFlow<List<PresetEntity>> = repository.allPresets.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList()
    )

    val allProjects: StateFlow<List<MidiProjectEntity>> = repository.allProjects.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList()
    )

    val midiSupported: StateFlow<Boolean> = midiController.isSupported
    val midiDevices: StateFlow<List<MidiDeviceUiInfo>> = midiController.devices
    val lastMidiActivity: StateFlow<String?> = midiController.lastMidiActivity

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _pluginFilter = MutableStateFlow(PluginFilter.ALL)
    val pluginFilter: StateFlow<PluginFilter> = _pluginFilter.asStateFlow()

    private val _pluginSort = MutableStateFlow(PluginSortOption.RECENT)
    val pluginSort: StateFlow<PluginSortOption> = _pluginSort.asStateFlow()

    val filteredPlugins: StateFlow<List<PluginEntity>> = combine(
        allPlugins, _searchQuery, _pluginFilter, _pluginSort
    ) { plugins, query, filter, sort ->
        val filtered = plugins.filter { item ->
            val matchesQuery = query.isBlank() ||
                item.name.contains(query, ignoreCase = true) ||
                item.fileExtension.contains(query, ignoreCase = true) ||
                item.formatName.contains(query, ignoreCase = true) ||
                item.architecture.contains(query, ignoreCase = true) ||
                item.statusName.replace("_", " ").contains(query, ignoreCase = true)
            val matchesFilter = when (filter) {
                PluginFilter.ALL -> true
                PluginFilter.SUPPORTED -> item.statusName == "SUPPORTED"
                PluginFilter.RECOGNIZED -> item.statusName == "RECOGNIZED"
                PluginFilter.UNSUPPORTED -> item.statusName == "UNSUPPORTED"
                PluginFilter.NOT_TESTED -> item.statusName == "NOT_TESTED"
                PluginFilter.FAVORITES -> item.isFavorite
            }
            matchesQuery && matchesFilter
        }
        when (sort) {
            PluginSortOption.RECENT -> filtered.sortedWith(
                compareByDescending<PluginEntity> { it.isFavorite }.thenByDescending { it.importedAt }
            )
            PluginSortOption.NAME_ASC -> filtered.sortedBy { it.name.lowercase() }
            PluginSortOption.SIZE_DESC -> filtered.sortedByDescending { it.fileSizeBytes }
            PluginSortOption.FORMAT -> filtered.sortedWith(
                compareBy<PluginEntity> { it.formatName }.thenBy { it.name.lowercase() }
            )
            PluginSortOption.STATUS -> {
                val order = mapOf("SUPPORTED" to 0, "RECOGNIZED" to 1, "NOT_TESTED" to 2, "UNSUPPORTED" to 3)
                filtered.sortedWith(
                    compareBy<PluginEntity> { order[it.statusName] ?: 4 }.thenBy { it.name.lowercase() }
                )
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _instrumentState: MutableStateFlow<InstrumentUiState> = playbackHost.instrumentState
    val instrumentState: StateFlow<InstrumentUiState> = _instrumentState.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _isExportingWav = MutableStateFlow(false)
    val isExportingWav: StateFlow<Boolean> = _isExportingWav.asStateFlow()

    private val _lastWavExportReport = MutableStateFlow<WavExportReport?>(null)
    val lastWavExportReport: StateFlow<WavExportReport?> = _lastWavExportReport.asStateFlow()

    init {
        viewModelScope.launch {
            repository.initializeFactoryContentIfNeeded()
        }

        viewModelScope.launch {
            playbackHost.controlNotification.collect { msg ->
                if (msg != null) {
                    postStatus(msg)
                    playbackHost.clearControlNotification()
                }
            }
        }

        viewModelScope.launch {
            arrangementState
                .map { it.projectId to it.projectName }
                .distinctUntilChanged()
                .collect { (projectId, projectName) ->
                    autoTuneFileController.syncActiveProject(projectId, projectName)
                }
        }

        viewModelScope.launch {
            preferences.settingsFlow.collect { s ->
                playbackHost.updateBackgroundPolicy(s.pauseAudioInBackground)
                playbackHost.updateEngineSettings(s.sampleRate, s.bufferFrames, s.metronomeVolume)
                if (!playbackHost.hasAppliedPersistedOctave) {
                    playbackHost.hasAppliedPersistedOctave = true
                    val clampedOctave = s.defaultOctave.coerceIn(1, 5)
                    _instrumentState.update { it.copy(keyboardOctave = clampedOctave) }
                }
            }
        }

        var lastAppliedSettingsMasterVolume: Float? = null
        viewModelScope.launch {
            settings.collect { s ->
                if (lastAppliedSettingsMasterVolume != null && lastAppliedSettingsMasterVolume != s.masterVolume) {
                    audioEngine.setMasterVolume(s.masterVolume)
                    playbackHost.arrangementPlaybackEngine.setMasterVolume(s.masterVolume)
                } else if (lastAppliedSettingsMasterVolume == null && arrangementState.value.projectId == null) {
                    audioEngine.setMasterVolume(s.masterVolume)
                    playbackHost.arrangementPlaybackEngine.setMasterVolume(s.masterVolume)
                }
                lastAppliedSettingsMasterVolume = s.masterVolume
                midiWorkspaceEngine.setMetronomeEnabled(s.metronomeEnabled)
                playbackHost.updateBackgroundPolicy(s.pauseAudioInBackground)
                playbackHost.updateEngineSettings(s.sampleRate, s.bufferFrames, s.metronomeVolume)
                if (audioEngine.engineState.value.status == AudioEngineStatus.STANDBY &&
                    wavPlaybackState.value.status != WavPlaybackStatus.PLAYING &&
                    !arrangementPlaybackState.value.isPlaying
                ) {
                    audioEngine.startEngine(s.sampleRate, s.bufferFrames)
                }
            }
        }

        viewModelScope.launch {
            allProjects.collect { projects ->
                if (!playbackHost.hasInitializedProjects && projects.isNotEmpty()) {
                    playbackHost.hasInitializedProjects = true
                    loadProject(projects.first(), syncArrangementBpm = arrangementState.value.projectId == null)
                }
            }
        }

        // Phase 3.6 & 4.1: Restore last opened Arrangement project + Unified Mixer state from Room once per app process
        viewModelScope.launch {
            if (!playbackHost.hasInitializedArrangementProject) {
                playbackHost.hasInitializedArrangementProject = true
                restoreLastOpenedArrangementProject()
            } else if (arrangementState.value.projectId != null) {
                _projectSaveState.value = ProjectSaveUiState(
                    status = ProjectSaveStatus.SAVED,
                    lastSavedAtMs = arrangementState.value.lastModifiedAtMs.takeIf { it > 0L }
                )
            }
        }

        // Phase 3.6, 4.1 & 4.2: Debounced autosave observer for structural arrangement + unified mixer + routing changes
        // (ignores playhead ticks, waveform decode updates, meter refreshes, and transient import banners)
        viewModelScope.launch {
            combine(
                arrangementState.map { it.toPersistenceFingerprint() }.distinctUntilChanged(),
                mixerConfig,
                mixerRoutingState
            ) { arrFp, mixCfg, routing ->
                Triple(arrFp, mixCfg, routing)
            }
                .distinctUntilChanged()
                .drop(1)
                .collect { _ ->
                    if (suppressAutosave.get()) return@collect
                    val st = arrangementState.value
                    val hasRouting = mixerRoutingState.value.buses.isNotEmpty() || mixerRoutingState.value.auxSends.isNotEmpty()
                    if (st.projectId == null && st.clips.isEmpty() && !hasRouting) return@collect
                    scheduleDebouncedAutosave()
                }
        }

        viewModelScope.launch {
            playableWavs.collect { wavs ->
                if (!playbackHost.hasInitializedDefaultWav && wavs.isNotEmpty()) {
                    playbackHost.hasInitializedDefaultWav = true
                    loadWavIntoSampler(wavs.first(), switchToSampler = false, announce = false)
                }
            }
        }

        syncInstrumentToEngine()
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    fun postStatus(message: String) {
        _statusBanner.value = message
    }

    // --- Audio Engine & Background Service Lifecycle ---

    fun onAppResumed() {
        val s = settings.value
        playbackHost.updateBackgroundPolicy(s.pauseAudioInBackground)
        playbackHost.updateEngineSettings(s.sampleRate, s.bufferFrames, s.metronomeVolume)
        playbackHost.onAppResumed()
    }

    fun onAppPaused() {
        flushPendingArrangementSave()
        playbackHost.updateBackgroundPolicy(settings.value.pauseAudioInBackground)
        playbackHost.onAppPaused()
    }

    fun toggleAudioEngine() {
        val current = audioEngine.engineState.value.status
        if (current == AudioEngineStatus.RUNNING) {
            playbackHost.pauseAudioEngineFromUser()
            postStatus("Audio engine paused (MIDI events will record without sound)")
        } else {
            val s = settings.value
            playbackHost.startAudioEngineFromUser(s.sampleRate, s.bufferFrames)
            postStatus("Audio engine started (${s.sampleRate} Hz)")
        }
    }

    fun restartAudioEngine() {
        midiWorkspaceEngine.stopPlayback()
        val s = settings.value
        audioEngine.restartEngine(s.sampleRate, s.bufferFrames)
        syncInstrumentToEngine()
        postStatus("Audio engine restarted (${s.sampleRate} Hz · ${s.bufferFrames} frames)")
    }

    // --- Instrument & Virtual Keyboard Controls ---

    fun selectInstrument(spec: InstrumentSpec) {
        _instrumentState.update {
            it.copy(
                selectedInstrument = spec,
                volume = spec.defaultVolume,
                pan = spec.defaultPan,
                adsr = spec.defaultAdsr,
                pitchBend = 0f,
                modWheel = 0f,
                activePresetName = "Init (${spec.name})",
                activePresetId = null,
                isPresetModified = false,
                loadStatus = InstrumentLoadStatus.READY,
                loadStatusDetail = "Built-in DSP"
            )
        }
        syncInstrumentToEngine()
        viewModelScope.launch { preferences.recordRecentInstrument(spec.id) }
    }

    fun selectInstrumentById(id: String) {
        selectInstrument(BuiltInInstruments.byId(id))
    }

    fun updateInstrumentVolume(volume: Float) {
        if (audioEngine.engineState.value.status != AudioEngineStatus.RUNNING) return
        _instrumentState.update {
            it.copy(volume = volume.coerceIn(0f, 1f), isPresetModified = true)
        }
        syncInstrumentToEngine()
    }

    fun updateInstrumentPan(pan: Float) {
        if (audioEngine.engineState.value.status != AudioEngineStatus.RUNNING) return
        _instrumentState.update {
            it.copy(pan = pan.coerceIn(-1f, 1f), isPresetModified = true)
        }
        syncInstrumentToEngine()
    }

    fun updateAdsr(transform: (AdsrParameters) -> AdsrParameters) {
        val st = _instrumentState.value
        // ADSR only affects playback when connected to an active DSP instrument engine
        if (!st.selectedInstrument.supportsAdsr ||
            audioEngine.engineState.value.status != AudioEngineStatus.RUNNING
        ) {
            return
        }
        _instrumentState.update {
            it.copy(adsr = transform(it.adsr), isPresetModified = true)
        }
        syncInstrumentToEngine()
    }

    fun updatePitchBend(normalizedBend: Float, source: String = "Wheel", isExternal: Boolean = false) {
        val clamped = normalizedBend.coerceIn(-1f, 1f)
        _instrumentState.update { it.copy(pitchBend = clamped) }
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
        _instrumentState.update { it.copy(modWheel = clamped) }
        if (audioEngine.engineState.value.status == AudioEngineStatus.RUNNING) {
            audioEngine.setModWheel(clamped)
        }
        recordMidiActivity(
            summary = "MOD ${(clamped * 100).toInt()}%",
            source = source,
            isExternal = isExternal
        )
    }

    fun shiftKeyboardOctave(delta: Int) {
        _instrumentState.update { st ->
            val maxBase = (8 - st.keyboardOctaveCount).coerceIn(1, 5)
            st.copy(keyboardOctave = (st.keyboardOctave + delta).coerceIn(1, maxBase))
        }
    }

    fun selectKeyboardOctave(octave: Int) {
        _instrumentState.update { st ->
            val maxBase = (8 - st.keyboardOctaveCount).coerceIn(1, 5)
            st.copy(keyboardOctave = octave.coerceIn(1, maxBase))
        }
    }

    fun updateInstrumentKeyboardOctaveCount(octaves: Int) {
        val clamped = octaves.coerceIn(2, 5)
        _instrumentState.update { st ->
            val maxBase = (8 - clamped).coerceIn(1, 5)
            st.copy(
                keyboardOctaveCount = clamped,
                keyboardOctave = st.keyboardOctave.coerceAtMost(maxBase)
            )
        }
    }

    fun updateInstrumentVelocityMode(mode: VelocityMode) {
        _instrumentState.update { it.copy(velocityMode = mode) }
    }

    fun updateInstrumentFixedVelocity(velocity: Int) {
        _instrumentState.update { it.copy(fixedVelocity = velocity.coerceIn(1, 127)) }
    }

    fun stepPreset(delta: Int) {
        val list = allPresets.value
        if (list.isEmpty()) return
        val currentId = _instrumentState.value.activePresetId
        val currentName = _instrumentState.value.activePresetName
        val idx = list.indexOfFirst { (currentId != null && it.id == currentId) || it.name == currentName }
        val targetIndex = if (idx < 0) {
            0
        } else {
            ((idx + delta) % list.size + list.size) % list.size
        }
        applyPreset(list[targetIndex])
    }

    fun resetToActivePreset() {
        val st = _instrumentState.value
        val existing = allPresets.value.firstOrNull {
            (st.activePresetId != null && it.id == st.activePresetId) || it.name == st.activePresetName
        }
        if (existing != null) {
            applyPreset(existing)
        } else {
            selectInstrument(st.selectedInstrument)
        }
    }

    fun applyPreset(preset: PresetEntity) {
        val spec = BuiltInInstruments.byId(preset.instrumentId)
        _instrumentState.update {
            it.copy(
                selectedInstrument = spec,
                volume = preset.volume,
                pan = preset.pan,
                adsr = AdsrParameters(
                    attackMs = preset.attackMs,
                    decayMs = preset.decayMs,
                    sustainLevel = preset.sustainLevel,
                    releaseMs = preset.releaseMs
                ),
                pitchBend = 0f,
                modWheel = 0f,
                activePresetName = preset.name,
                activePresetId = preset.id,
                isPresetModified = false,
                loadStatus = InstrumentLoadStatus.READY,
                loadStatusDetail = "Preset recalled"
            )
        }
        syncInstrumentToEngine()
        viewModelScope.launch { preferences.recordRecentInstrument(spec.id) }
        postStatus("Recalled preset \"${preset.name}\"")
    }

    fun saveCurrentAsPreset(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val st = _instrumentState.value
        viewModelScope.launch {
            repository.savePreset(
                PresetEntity(
                    name = trimmed,
                    instrumentId = st.selectedInstrument.id,
                    volume = st.volume,
                    pan = st.pan,
                    attackMs = st.adsr.attackMs,
                    decayMs = st.adsr.decayMs,
                    sustainLevel = st.adsr.sustainLevel,
                    releaseMs = st.adsr.releaseMs,
                    sampleUri = st.loadedSampleUri,
                    isFactory = false
                )
            )
            _instrumentState.update {
                it.copy(
                    activePresetName = trimmed,
                    isPresetModified = false
                )
            }
            postStatus("Saved preset \"$trimmed\"")
        }
    }

    fun deletePreset(preset: PresetEntity) {
        if (preset.isFactory) return
        viewModelScope.launch {
            repository.deleteUserPreset(preset.id)
            postStatus("Deleted preset \"${preset.name}\"")
        }
    }

    private fun syncInstrumentToEngine() {
        val st = _instrumentState.value
        audioEngine.setInstrumentParameters(
            engineType = st.selectedInstrument.engineType,
            volume = st.volume,
            pan = st.pan,
            adsrParams = st.adsr
        )
        audioEngine.setPitchBend(st.pitchBend)
        audioEngine.setModWheel(st.modWheel)
    }

    private fun recordMidiActivity(summary: String, source: String, isExternal: Boolean) {
        _instrumentState.update {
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

    fun triggerNoteOn(midiNote: Int, velocity: Int = 104, allowMidiRecord: Boolean = false) {
        playbackHost.triggerNoteOnFromUi(midiNote, velocity, allowMidiRecord)
    }

    fun triggerNoteOff(midiNote: Int) {
        playbackHost.triggerNoteOffFromUi(midiNote)
    }

    // --- Plugin Manager & WAV AudioTrack Playback ---

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun updatePluginFilter(filter: PluginFilter) {
        _pluginFilter.value = filter
    }

    fun updatePluginSort(sort: PluginSortOption) {
        _pluginSort.value = sort
    }

    fun importPluginUri(uri: Uri) {
        importPluginUris(listOf(uri))
    }

    fun importPluginUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _isScanning.value = true
            var successCount = 0
            var lastScanned: PluginEntity? = null
            var lastError: String? = null
            for (uri in uris) {
                repository.scanAndImportPlugin(uri)
                    .onSuccess { entity ->
                        successCount++
                        lastScanned = entity
                    }
                    .onFailure { err ->
                        lastError = err.message ?: "Unable to inspect file"
                    }
            }
            _isScanning.value = false
            when {
                successCount == 1 && lastScanned != null -> {
                    val entity = lastScanned!!
                    val statusLabel = runCatching {
                        CompatibilityStatus.valueOf(entity.statusName).label
                    }.getOrDefault(entity.statusName)
                    postStatus("Scanned ${entity.name} (${entity.formatName} · $statusLabel)")
                }
                successCount > 1 -> postStatus("Scanned and imported $successCount files into Plugin Manager")
                lastError != null -> postStatus("Import failed: $lastError")
            }
        }
    }

    fun importBundleTreeUri(treeUri: Uri) {
        viewModelScope.launch {
            _isScanning.value = true
            repository.scanAndImportBundleTree(treeUri)
                .onSuccess { entity ->
                    val statusLabel = runCatching {
                        CompatibilityStatus.valueOf(entity.statusName).label
                    }.getOrDefault(entity.statusName)
                    postStatus("Inspected bundle ${entity.name} (${entity.formatName} · $statusLabel)")
                }
                .onFailure { err ->
                    postStatus("Bundle inspection failed: ${err.message ?: "Unable to inspect folder"}")
                }
            _isScanning.value = false
        }
    }

    fun togglePluginFavorite(plugin: PluginEntity) {
        viewModelScope.launch {
            repository.togglePluginFavorite(plugin.id, !plugin.isFavorite)
        }
    }

    fun deletePlugin(plugin: PluginEntity) {
        viewModelScope.launch {
            if (wavPlaybackState.value.uriString == plugin.uriString) {
                playbackHost.stopWavFromUi()
            }
            repository.deletePlugin(plugin)
            postStatus("Removed ${plugin.name} from library")
        }
    }

    fun previewWavPlugin(plugin: PluginEntity) {
        val current = wavPlaybackState.value
        if (current.uriString == plugin.uriString && current.status == WavPlaybackStatus.PLAYING) {
            playbackHost.pauseWavFromUi()
            return
        }
        if (current.uriString == plugin.uriString && current.status == WavPlaybackStatus.PAUSED) {
            playbackHost.resumeWavFromUi()
            return
        }
        playbackHost.playWavFromUi(plugin.uriString, plugin.name)
    }

    fun toggleWavPlayPause() = playbackHost.toggleWavPlayPauseFromUi()

    fun stopWavPlayback() = playbackHost.stopWavFromUi()

    fun seekWavTo(positionMs: Long) = playbackHost.seekTo(positionMs)

    fun setWavPlayerVolume(volume: Float) = wavPlayer.setVolume(volume)

    fun loadWavIntoSampler(plugin: PluginEntity, switchToSampler: Boolean = true, announce: Boolean = true) {
        val playableFormats = setOf("WAV", "MP3", "FLAC")
        if (plugin.formatName !in playableFormats || plugin.statusName != "SUPPORTED") {
            postStatus("Select a supported WAV, MP3, or FLAC audio file to load into DXR Sampler.")
            return
        }
        viewModelScope.launch {
            _instrumentState.update {
                it.copy(
                    loadStatus = InstrumentLoadStatus.LOADING,
                    loadStatusDetail = "Decoding ${plugin.name}"
                )
            }
            val result = withContext(Dispatchers.IO) {
                WavDecoder.decodeFromUri(appContext, plugin.uriString, plugin.name)
            }
            result.onSuccess { decoded ->
                audioEngine.loadSamplerWav(decoded)
                val samplerSpec = BuiltInInstruments.byId("dxr_wav_sampler")
                _instrumentState.update { state ->
                    if (switchToSampler) {
                        state.copy(
                            selectedInstrument = samplerSpec,
                            loadedSampleUri = plugin.uriString,
                            loadedSampleName = plugin.name,
                            activePresetName = "${decoded.formatName}: ${plugin.name}",
                            activePresetId = null,
                            isPresetModified = false,
                            loadStatus = InstrumentLoadStatus.READY,
                            loadStatusDetail = plugin.name
                        )
                    } else {
                        state.copy(
                            loadedSampleUri = plugin.uriString,
                            loadedSampleName = plugin.name,
                            loadStatus = InstrumentLoadStatus.READY,
                            loadStatusDetail = "Built-in DSP"
                        )
                    }
                }
                syncInstrumentToEngine()
                if (switchToSampler) {
                    preferences.recordRecentInstrument(samplerSpec.id)
                }
                if (announce) {
                    val capNote = if (decoded.wasTruncatedByMemoryCap) " (capped to 12s)" else ""
                    postStatus("Loaded ${plugin.name} (${decoded.formatName}) into DXR Sampler$capNote")
                }
            }.onFailure { err ->
                _instrumentState.update {
                    it.copy(
                        loadStatus = InstrumentLoadStatus.ERROR,
                        loadStatusDetail = err.message ?: "Audio decode failed"
                    )
                }
                if (announce) {
                    postStatus("Could not load sample: ${err.message ?: "Decode error"}")
                }
            }
        }
    }

    // --- MIDI Workspace Delegates ---

    fun togglePlayback() = playbackHost.toggleMidiPlaybackFromUi()
    fun toggleLoop() = midiWorkspaceEngine.toggleLoop()
    fun toggleRecording() = midiWorkspaceEngine.toggleRecording()

    fun toggleMetronome() {
        val next = !midiState.value.metronomeEnabled
        midiWorkspaceEngine.setMetronomeEnabled(next)
        viewModelScope.launch { preferences.updateMetronomeEnabled(next) }
    }

    fun updateBpm(bpm: Int) {
        playbackHost.syncProjectBpm(bpm)
    }
    fun updateQuantization(q: MidiQuantization) = midiWorkspaceEngine.setQuantization(q)

    fun quantizeAllNotes() {
        val count = midiWorkspaceEngine.quantizeAllNotes()
        postStatus("Quantized $count notes to ${midiState.value.quantization.label}")
    }

    fun updateStepCount(steps: Int) = midiWorkspaceEngine.setStepCount(steps)
    fun shiftRollOctave(delta: Int) = midiWorkspaceEngine.shiftRollOctave(delta)
    fun updateMidiKeyboardOctaveCount(octaves: Int) = midiWorkspaceEngine.setKeyboardOctaveCount(octaves)
    fun updateMidiVelocityMode(mode: VelocityMode) = midiWorkspaceEngine.setVelocityMode(mode)
    fun updateMidiFixedVelocity(velocity: Int) = midiWorkspaceEngine.setFixedVelocity(velocity)

    fun placeOrSelectMidiNote(midiNote: Int, step: Int) = midiWorkspaceEngine.placeOrSelectNote(midiNote, step)
    fun selectMidiNote(noteId: String) = midiWorkspaceEngine.selectNote(noteId)
    fun auditionMidiPitch(midiNote: Int) = midiWorkspaceEngine.auditionPitch(midiNote)
    fun moveMidiNote(noteId: String, targetMidiNote: Int, targetStartStep: Int) =
        midiWorkspaceEngine.moveNote(noteId, targetMidiNote, targetStartStep)
    fun resizeMidiNote(noteId: String, targetDurationSteps: Int) =
        midiWorkspaceEngine.resizeNote(noteId, targetDurationSteps)
    fun nudgeSelectedMidiNote(deltaStep: Int, deltaPitch: Int) =
        midiWorkspaceEngine.nudgeSelectedNote(deltaStep, deltaPitch)
    fun updateSelectedNoteVelocity(velocity: Int) = midiWorkspaceEngine.updateSelectedNoteVelocity(velocity)
    fun updateSelectedNoteDuration(durationSteps: Int) = midiWorkspaceEngine.updateSelectedNoteDuration(durationSteps)
    fun deleteSelectedNote() = midiWorkspaceEngine.deleteSelectedNote()

    fun clearAllMidiNotes() {
        midiWorkspaceEngine.clearAllNotes()
        postStatus("Cleared MIDI sequence")
    }

    fun loadProject(project: MidiProjectEntity, syncArrangementBpm: Boolean = true) {
        val notes = StudioRepository.deserializeNotes(project.notesSerialized)
        midiWorkspaceEngine.loadSequence(
            projectId = project.id,
            projectName = project.name,
            bpm = project.bpm,
            stepCount = project.stepCount,
            notes = notes
        )
        if (syncArrangementBpm) {
            playbackHost.syncProjectBpm(project.bpm)
        }
        selectInstrumentById(project.instrumentId)
    }

    fun createNewProject(name: String) {
        val cleanName = name.trim().ifEmpty { "Untitled Sequence" }
        midiWorkspaceEngine.stopPlayback()
        viewModelScope.launch {
            val id = repository.saveProject(
                MidiProjectEntity(
                    name = cleanName,
                    bpm = 120,
                    stepCount = 16,
                    instrumentId = _instrumentState.value.selectedInstrument.id,
                    notesSerialized = ""
                )
            )
            midiWorkspaceEngine.loadSequence(id, cleanName, 120, 16, emptyList())
            playbackHost.syncProjectBpm(120)
            postStatus("Created project \"$cleanName\"")
        }
    }

    fun saveCurrentProject(customName: String? = null) {
        val st = midiState.value
        val name = customName?.trim()?.takeIf { it.isNotEmpty() } ?: st.projectName
        viewModelScope.launch {
            val id = repository.saveProject(
                MidiProjectEntity(
                    id = st.currentProjectId ?: 0L,
                    name = name,
                    bpm = st.bpm,
                    stepCount = st.stepCount,
                    instrumentId = _instrumentState.value.selectedInstrument.id,
                    notesSerialized = StudioRepository.serializeNotes(st.notes)
                )
            )
            midiWorkspaceEngine.updateProjectMeta(id, name)
            postStatus("Saved \"$name\"")
        }
    }

    fun importMidiFile(uri: Uri) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                appContext.contentResolver.openInputStream(uri)?.use { stream ->
                    MidiFileCodec.importMidi(stream)
                } ?: Result.failure(IllegalStateException("Could not open MIDI file"))
            }
            result.onSuccess { seq ->
                val current = midiState.value
                midiWorkspaceEngine.loadSequence(
                    projectId = current.currentProjectId,
                    projectName = current.projectName,
                    bpm = seq.bpm,
                    stepCount = seq.stepCount,
                    notes = seq.notes
                )
                playbackHost.syncProjectBpm(seq.bpm)
                postStatus("Imported ${seq.notes.size} MIDI notes at ${seq.bpm} BPM")
            }.onFailure { err ->
                postStatus("MIDI import error: ${err.message ?: "Invalid SMF file"}")
            }
        }
    }

    fun exportMidiFile(uri: Uri) {
        viewModelScope.launch {
            val st = midiState.value
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    appContext.contentResolver.openOutputStream(uri)?.use { out ->
                        MidiFileCodec.exportMidi(
                            outputStream = out,
                            bpm = st.bpm,
                            notes = st.notes,
                            trackName = st.projectName
                        )
                    } ?: error("Unable to open destination file")
                }
            }
            result.onSuccess {
                postStatus("Exported \"${st.projectName}.mid\" (${st.notes.size} notes)")
            }.onFailure { err ->
                postStatus("MIDI export failed: ${err.message ?: "Write error"}")
            }
        }
    }

    fun refreshMidiDevices() {
        midiController.refreshDevices()
        val connected = midiDevices.value.count { it.isConnected }
        val total = midiDevices.value.size
        postStatus(
            when {
                total == 0 -> "No external USB/Bluetooth MIDI devices connected"
                connected > 0 -> "$connected external MIDI device(s) connected"
                else -> "Detected $total MIDI device(s)"
            }
        )
    }

    // --- Audio Mixer & WAV Export ---

    fun updateMixerConfig(transform: (AudioMixerConfig) -> AudioMixerConfig) {
        audioEngine.updateMixerConfig(transform)
    }

    fun resetMixerClipIndicators() {
        audioEngine.resetMixerClipIndicators()
    }

    // --- Phase 4.2 Sub-Bus & Auxiliary Send/Return Routing Controls ---

    fun createSubBus(name: String) {
        val current = mixerRoutingState.value
        if (current.buses.size >= MixerRoutingGraph.MAX_BUS_COUNT) {
            postStatus("Maximum bus limit (${MixerRoutingGraph.MAX_BUS_COUNT}) reached.")
            return
        }
        val nextNum = current.subBuses.size + 1
        val cleanName = name.trim().ifEmpty { "Sub-Bus $nextNum" }
        val newBus = MixerBusConfig(
            id = MixerRoutingGraph.newBusId(MixerBusType.SUB_BUS),
            name = cleanName,
            type = MixerBusType.SUB_BUS,
            volume = 1.0f,
            gainDb = 0f,
            pan = 0f,
            muted = false,
            soloed = false,
            outputBusId = MixerRoutingGraph.MASTER_BUS_ID,
            sortOrder = current.buses.size
        )
        audioEngine.updateRoutingState { it.copy(buses = it.buses + newBus) }
        postStatus("Created Sub-Bus \"$cleanName\"")
    }

    fun createAuxBus(name: String) {
        val current = mixerRoutingState.value
        if (current.buses.size >= MixerRoutingGraph.MAX_BUS_COUNT) {
            postStatus("Maximum bus limit (${MixerRoutingGraph.MAX_BUS_COUNT}) reached.")
            return
        }
        val nextNum = current.auxBuses.size + 1
        val cleanName = name.trim().ifEmpty { "Aux $nextNum" }
        val newBus = MixerBusConfig(
            id = MixerRoutingGraph.newBusId(MixerBusType.AUX_BUS),
            name = cleanName,
            type = MixerBusType.AUX_BUS,
            volume = 1.0f,
            gainDb = 0f,
            pan = 0f,
            muted = false,
            soloed = false,
            outputBusId = MixerRoutingGraph.MASTER_BUS_ID,
            sortOrder = current.buses.size
        )
        audioEngine.updateRoutingState { it.copy(buses = it.buses + newBus) }
        postStatus("Created Aux Return \"$cleanName\"")
    }

    fun renameMixerBus(busId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) {
            postStatus("Bus name cannot be empty.")
            return
        }
        audioEngine.updateRoutingState { state ->
            state.copy(
                buses = state.buses.map { b ->
                    if (b.id == busId) b.copy(name = clean) else b
                }
            )
        }
        postStatus("Renamed bus to \"$clean\"")
    }

    fun updateMixerBusVolume(busId: String, volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        audioEngine.updateRoutingState { state ->
            state.copy(
                buses = state.buses.map { b ->
                    if (b.id == busId) b.copy(volume = clamped) else b
                }
            )
        }
    }

    fun updateMixerBusGainDb(busId: String, gainDb: Float) {
        val clamped = gainDb.coerceIn(-24f, 12f)
        audioEngine.updateRoutingState { state ->
            state.copy(
                buses = state.buses.map { b ->
                    if (b.id == busId) b.copy(gainDb = clamped) else b
                }
            )
        }
    }

    fun updateMixerBusPan(busId: String, pan: Float) {
        val clamped = pan.coerceIn(-1f, 1f)
        audioEngine.updateRoutingState { state ->
            state.copy(
                buses = state.buses.map { b ->
                    if (b.id == busId) b.copy(pan = clamped) else b
                }
            )
        }
    }

    fun toggleMixerBusMute(busId: String) {
        audioEngine.updateRoutingState { state ->
            state.copy(
                buses = state.buses.map { b ->
                    if (b.id == busId) b.copy(muted = !b.muted) else b
                }
            )
        }
    }

    fun toggleMixerBusSolo(busId: String) {
        audioEngine.updateRoutingState { state ->
            state.copy(
                buses = state.buses.map { b ->
                    if (b.id == busId) b.copy(soloed = !b.soloed) else b
                }
            )
        }
    }

    fun setMixerBusOutputDestination(busId: String, targetBusId: String) {
        val current = mixerRoutingState.value
        val validation = MixerRoutingGraph.validateBusOutputRoute(current.buses, busId, targetBusId)
        if (!validation.isValid) {
            postStatus(validation.reason ?: "Invalid bus routing destination.")
            return
        }
        audioEngine.updateRoutingState { state ->
            state.copy(
                buses = state.buses.map { b ->
                    if (b.id == busId) b.copy(outputBusId = targetBusId) else b
                }
            )
        }
    }

    fun setChannelOutputDestination(channelId: String, targetBusId: String) {
        val currentBuses = mixerRoutingState.value.buses
        val validation = MixerRoutingGraph.validateChannelOutputRoute(currentBuses, targetBusId)
        if (!validation.isValid) {
            postStatus(validation.reason ?: "Invalid channel routing destination.")
            return
        }
        when (channelId) {
            UnifiedMixerSnapshot.CHANNEL_ID_MIDI -> {
                audioEngine.updateMixerConfig {
                    it.copy(instrumentChannel = it.instrumentChannel.copy(outputBusId = targetBusId))
                }
            }
            UnifiedMixerSnapshot.CHANNEL_ID_METRONOME -> {
                audioEngine.updateMixerConfig {
                    it.copy(metronomeChannel = it.metronomeChannel.copy(outputBusId = targetBusId))
                }
            }
            else -> {
                arrangementController.setTrackOutputBus(channelId, targetBusId)
            }
        }
    }

    fun deleteMixerBus(
        busId: String,
        rerouteDestinationBusId: String = MixerRoutingGraph.MASTER_BUS_ID
    ) {
        val currentRouting = mixerRoutingState.value
        val targetBus = currentRouting.buses.firstOrNull { it.id == busId } ?: return

        val assignments = buildMap<String, String> {
            put(UnifiedMixerSnapshot.CHANNEL_ID_MIDI, mixerConfig.value.instrumentChannel.outputBusId)
            put(UnifiedMixerSnapshot.CHANNEL_ID_METRONOME, mixerConfig.value.metronomeChannel.outputBusId)
            arrangementState.value.tracks.forEach { put(it.id, it.outputBusId) }
        }

        val outcome = MixerRoutingGraph.deleteBusSafely(
            routing = currentRouting,
            channelOutputAssignments = assignments,
            busIdToDelete = busId,
            requestedRerouteBusId = rerouteDestinationBusId
        )

        val fallback = outcome.resolvedFallbackBusId
        if (UnifiedMixerSnapshot.CHANNEL_ID_MIDI in outcome.reroutedChannelIds ||
            UnifiedMixerSnapshot.CHANNEL_ID_METRONOME in outcome.reroutedChannelIds
        ) {
            audioEngine.updateMixerConfig { cfg ->
                cfg.copy(
                    instrumentChannel = if (cfg.instrumentChannel.outputBusId == busId) {
                        cfg.instrumentChannel.copy(outputBusId = fallback)
                    } else cfg.instrumentChannel,
                    metronomeChannel = if (cfg.metronomeChannel.outputBusId == busId) {
                        cfg.metronomeChannel.copy(outputBusId = fallback)
                    } else cfg.metronomeChannel
                )
            }
        }
        arrangementController.rerouteTracksFromBus(busId, fallback)
        audioEngine.setRoutingState(outcome.updatedRouting)

        val fallbackName = if (fallback == MixerRoutingGraph.MASTER_BUS_ID) {
            MixerRoutingGraph.MASTER_BUS_LABEL
        } else {
            outcome.updatedRouting.buses.firstOrNull { it.id == fallback }?.name
                ?: MixerRoutingGraph.MASTER_BUS_LABEL
        }
        val detail = when {
            outcome.reroutedChannelIds.isNotEmpty() || outcome.reroutedBusCount > 0 ->
                "Deleted \"${targetBus.name}\" · rerouted connections to $fallbackName"
            outcome.removedSendCount > 0 ->
                "Deleted \"${targetBus.name}\" · removed ${outcome.removedSendCount} send(s)"
            else -> "Deleted \"${targetBus.name}\""
        }
        postStatus(detail)
    }

    fun addAuxSend(sourceChannelId: String, targetAuxBusId: String, initialLevel: Float = 0.5f) {
        val current = mixerRoutingState.value
        val validation = MixerRoutingGraph.validateNewAuxSend(current, sourceChannelId, targetAuxBusId)
        if (!validation.isValid) {
            postStatus(validation.reason ?: "Unable to add auxiliary send.")
            return
        }
        val send = MixerAuxSend(
            id = MixerRoutingGraph.newSendId(),
            sourceChannelId = sourceChannelId,
            targetAuxBusId = targetAuxBusId,
            level = initialLevel.coerceIn(0f, 1f),
            tapMode = SendTapMode.POST_FADER,
            enabled = true
        )
        audioEngine.updateRoutingState { it.copy(auxSends = it.auxSends + send) }
    }

    fun updateAuxSendLevel(sendId: String, level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        audioEngine.updateRoutingState { state ->
            state.copy(
                auxSends = state.auxSends.map { s ->
                    if (s.id == sendId) s.copy(level = clamped) else s
                }
            )
        }
    }

    fun toggleAuxSendTapMode(sendId: String) {
        audioEngine.updateRoutingState { state ->
            state.copy(
                auxSends = state.auxSends.map { s ->
                    if (s.id == sendId) {
                        val nextMode = if (s.tapMode == SendTapMode.POST_FADER) {
                            SendTapMode.PRE_FADER
                        } else {
                            SendTapMode.POST_FADER
                        }
                        s.copy(tapMode = nextMode)
                    } else s
                }
            )
        }
    }

    fun toggleAuxSendEnabled(sendId: String) {
        audioEngine.updateRoutingState { state ->
            state.copy(
                auxSends = state.auxSends.map { s ->
                    if (s.id == sendId) s.copy(enabled = !s.enabled) else s
                }
            )
        }
    }

    fun removeAuxSend(sendId: String) {
        audioEngine.updateRoutingState { state ->
            state.copy(auxSends = state.auxSends.filterNot { it.id == sendId })
        }
    }

    fun exportMidiSequenceToWav(destinationUri: Uri) {
        val midi = midiState.value
        val inst = _instrumentState.value
        val mixSnapshot = mixerConfig.value
        val sampleRate = settings.value.sampleRate
        val samplerWav = audioEngine.getLoadedSamplerWav()

        viewModelScope.launch {
            _isExportingWav.value = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    appContext.contentResolver.openOutputStream(destinationUri)?.use { out ->
                        AudioWavExporter.exportMidiSequenceWav(
                            outputStream = out,
                            notes = midi.notes,
                            bpm = midi.bpm,
                            stepCount = midi.stepCount,
                            engineType = inst.selectedInstrument.engineType,
                            instrumentVolume = inst.volume,
                            instrumentPan = inst.pan,
                            adsr = inst.adsr,
                            samplerWav = samplerWav,
                            mixerConfig = mixSnapshot,
                            sampleRate = sampleRate,
                            sourceLabel = midi.projectName
                        ).getOrThrow()
                    } ?: error("Unable to open destination WAV output stream.")
                }
            }
            _isExportingWav.value = false
            result.onSuccess { report ->
                _lastWavExportReport.value = report
                postStatus("Exported WAV (${MidiNoteUtils.formatFileSize(report.bytesWritten)} · ${report.sampleRate / 1000.0}kHz)")
            }.onFailure { err ->
                postStatus("WAV export failed: ${err.message ?: "Write error"}")
            }
        }
    }

    fun exportProcessedWavToUri(sourcePlugin: PluginEntity, destinationUri: Uri) {
        val mixSnapshot = mixerConfig.value
        viewModelScope.launch {
            _isExportingWav.value = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    appContext.contentResolver.openOutputStream(destinationUri)?.use { out ->
                        AudioWavExporter.exportProcessedWavSource(
                            context = appContext,
                            sourceUriString = sourcePlugin.uriString,
                            sourceName = sourcePlugin.name,
                            outputStream = out,
                            mixerConfig = mixSnapshot
                        ).getOrThrow()
                    } ?: error("Unable to open destination WAV output stream.")
                }
            }
            _isExportingWav.value = false
            result.onSuccess { report ->
                _lastWavExportReport.value = report
                postStatus("Exported processed WAV (${MidiNoteUtils.formatFileSize(report.bytesWritten)})")
            }.onFailure { err ->
                postStatus("WAV export failed: ${err.message ?: "Unsupported source"}")
            }
        }
    }

    // --- Phase 3.1 & 3.2 Audio Arrangement UI & Multi-WAV Import Delegates ---

    fun addArrangementTrack() {
        val track = arrangementController.addTrack()
        postStatus("Added track ${track.number}: ${track.name}")
    }

    fun removeEmptyArrangementTrack(trackId: String) {
        val removed = arrangementController.removeEmptyTrack(trackId)
        if (!removed) {
            postStatus("Only empty tracks can be removed (minimum 1 track required).")
        } else {
            audioEngine.updateRoutingState { state ->
                state.copy(auxSends = state.auxSends.filterNot { it.sourceChannelId == trackId })
            }
        }
    }

    fun selectArrangementTrack(trackId: String) = arrangementController.selectTrack(trackId)
    fun toggleArrangementTrackMute(trackId: String) = arrangementController.toggleTrackMute(trackId)
    fun toggleArrangementTrackSolo(trackId: String) = arrangementController.toggleTrackSolo(trackId)
    fun updateArrangementTrackVolume(trackId: String, volume: Float) =
        arrangementController.setTrackVolume(trackId, volume)
    fun updateArrangementTrackGainDb(trackId: String, gainDb: Float) =
        arrangementController.setTrackGainDb(trackId, gainDb)
    fun updateArrangementTrackPan(trackId: String, pan: Float) =
        arrangementController.setTrackPan(trackId, pan)

    /**
     * Imports one or multiple SAF WAV URIs into the Audio Arrangement timeline using
     * header-only streaming metadata extraction without loading audio samples into RAM.
     */
    fun importArrangementWavUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            arrangementController.setImportingWavs(true)
            val result = ArrangementWavImporter.importFromUris(appContext, uris)
            val addedClips = arrangementController.importWavClips(result.imported)
            arrangementController.setImportingWavs(false)

            // Kick off background streaming PCM waveform peak decoding for newly imported WAVs
            addedClips.distinctBy { it.sourceUri }.forEach { clip ->
                ensureWaveformForClip(clip)
            }

            val okCount = addedClips.size
            val failCount = result.failures.size
            when {
                okCount > 0 && failCount == 0 -> {
                    val first = addedClips.first()
                    val feedback = if (okCount == 1) {
                        val meta = first.formatMetadataSummary()
                        val dur = ArrangementTimelineMath.formatClipDuration(first.durationMs, first.durationBeats)
                        ArrangementImportFeedback(
                            title = "Imported \"${first.name}\"",
                            detail = listOfNotNull(meta, dur).joinToString(" · ")
                        )
                    } else {
                        ArrangementImportFeedback(
                            title = "Imported $okCount audio clips",
                            detail = "Placed across tracks starting at ${ArrangementTimelineMath.formatBarBeat(first.startBeat)}."
                        )
                    }
                    arrangementController.setImportFeedback(feedback)
                    postStatus(feedback.title)
                }
                okCount > 0 && failCount > 0 -> {
                    val firstFail = result.failures.first()
                    val detail = "Skipped ${firstFail.fileName}: ${firstFail.reason}" +
                        if (failCount > 1) " (+${failCount - 1} more)" else ""
                    val feedback = ArrangementImportFeedback(
                        title = "Imported $okCount of ${okCount + failCount} audio files ($failCount skipped)",
                        detail = detail,
                        isWarning = true
                    )
                    arrangementController.setImportFeedback(feedback)
                    postStatus(feedback.title)
                }
                failCount > 0 -> {
                    val firstFail = result.failures.first()
                    val detail = "${firstFail.fileName}: ${firstFail.reason}" +
                        if (failCount > 1) " (+${failCount - 1} more)" else ""
                    val feedback = ArrangementImportFeedback(
                        title = if (failCount == 1) "Could not import audio file" else "Could not import $failCount files",
                        detail = detail,
                        isError = true
                    )
                    arrangementController.setImportFeedback(feedback)
                    postStatus(feedback.title)
                }
            }
        }
    }

    fun addWavClipToArrangement(trackId: String?, wav: PluginEntity) {
        viewModelScope.launch {
            val accessible = withContext(Dispatchers.IO) {
                ArrangementWavImporter.isSourceAccessibleSync(appContext, wav.uriString)
            }
            if (!accessible) {
                val feedback = ArrangementImportFeedback(
                    title = "Source audio unavailable",
                    detail = "\"${wav.name}\" could not be opened. The file may have been moved, deleted, or had its permission revoked.",
                    isError = true
                )
                arrangementController.setImportFeedback(feedback)
                postStatus(feedback.title)
                return@launch
            }

            val bpm = arrangementState.value.bpm
            val durationBeats = wav.durationMs?.let { ms ->
                ArrangementTimelineMath.durationMsToBeats(ms, bpm)
            } ?: ArrangementTimelineMath.BEATS_PER_BAR
            val durationMs = wav.durationMs ?: ArrangementTimelineMath.beatsToDurationMs(durationBeats, bpm)
            val created = arrangementController.addClip(
                trackId = trackId,
                name = wav.name,
                durationBeats = durationBeats,
                durationMs = durationMs,
                sourceUri = wav.uriString,
                sampleRate = wav.sampleRate,
                channels = wav.channels,
                bitDepth = wav.bitDepth,
                hasPersistablePermission = wav.hasPersistablePermission
            )
            if (created != null) {
                ensureWaveformForClip(created)
                val meta = created.formatMetadataSummary()
                arrangementController.setImportFeedback(
                    ArrangementImportFeedback(
                        title = "Added \"${created.name}\" from library",
                        detail = listOfNotNull(
                            meta,
                            ArrangementTimelineMath.formatBarBeat(created.startBeat)
                        ).joinToString(" · ")
                    )
                )
                postStatus("Added \"${created.name}\" to timeline")
            }
        }
    }

    fun selectArrangementClip(clipId: String?) = arrangementController.selectClip(clipId)

    fun moveArrangementClip(clipId: String, targetTrackId: String, targetStartBeat: Double) {
        arrangementController.moveClip(
            clipId = clipId,
            targetTrackId = targetTrackId,
            rawStartBeat = targetStartBeat
        )
    }

    fun nudgeSelectedArrangementClip(deltaBeats: Double) =
        arrangementController.nudgeSelectedClip(deltaBeats)

    fun duplicateSelectedArrangementClip() {
        val copy = arrangementController.duplicateSelectedClip()
        if (copy != null) {
            postStatus("Duplicated \"${copy.name}\" at ${ArrangementTimelineMath.formatBarBeat(copy.startBeat)}")
        }
    }

    fun deleteSelectedArrangementClip() {
        val selectedId = arrangementState.value.selectedClipId ?: return
        val deletedUri = arrangementState.value.clips.firstOrNull { it.id == selectedId }?.sourceUri
        val deleted = arrangementController.deleteSelectedClip()
        if (deleted) {
            if (deletedUri != null && arrangementState.value.clips.none { it.sourceUri == deletedUri }) {
                waveformJobs.remove(deletedUri)?.cancel()
            }
            postStatus("Deleted selected arrangement clip")
        }
    }

    /**
     * Re-checks source URI readability for all imported clips without reading audio samples,
     * invalidates missing sources, and ensures waveform peak data is generated or cache-validated.
     */
    fun verifyArrangementClipSources() {
        val clipsSnapshot = arrangementState.value.clips
        val uris = clipsSnapshot.mapNotNull { it.sourceUri }.toSet()
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val statusMap = ArrangementWavImporter.checkSourcesAccessibility(appContext, uris)
            arrangementController.updateSourceAccessibility(statusMap)

            statusMap.forEach { (uri, accessible) ->
                if (!accessible) {
                    waveformJobs.remove(uri)?.cancel()
                    waveformRepository.invalidate(uri)
                }
            }

            // Ensure every accessible clip has valid cached/decoded waveform peaks (cache hit is instant;
            // if underlying file size or timestamp changed on disk, stale cache entry auto-refreshes)
            arrangementState.value.clips
                .filter { it.isSourceAccessible && it.sourceUri != null }
                .distinctBy { it.sourceUri }
                .forEach { clip ->
                    val currentWave = arrangementState.value.waveformsByUri[clip.sourceUri]
                    ensureWaveformForClip(
                        clip = clip,
                        validateExistingCache = currentWave is ClipWaveformState.Ready
                    )
                }

            val missingCount = statusMap.values.count { !it }
            if (missingCount > 0) {
                arrangementController.setImportFeedback(
                    ArrangementImportFeedback(
                        title = "$missingCount clip source file${if (missingCount == 1) "" else "s"} inaccessible",
                        detail = "The original WAV file may have been moved, deleted, or had SAF read permission revoked.",
                        isWarning = true
                    )
                )
            }
        }
    }

    private fun ensureWaveformForClip(
        clip: ArrangementClip,
        validateExistingCache: Boolean = false
    ) {
        val uri = clip.sourceUri ?: return
        if (!clip.isSourceAccessible) return

        val existingState = arrangementState.value.waveformsByUri[uri]
        val existingJob = waveformJobs[uri]
        if (existingJob != null && existingJob.isActive) return
        if (!validateExistingCache && existingState is ClipWaveformState.Ready) return

        // Avoid flashing Loading if we already have peaks and are only validating cache freshness
        if (existingState !is ClipWaveformState.Ready) {
            arrangementController.setWaveformState(uri, ClipWaveformState.Loading)
        }

        val job = viewModelScope.launch {
            try {
                val result = waveformRepository.getOrGenerateWaveform(
                    sourceUri = uri,
                    durationMs = clip.durationMs,
                    sampleRate = clip.sampleRate ?: 44100,
                    channels = clip.channels ?: 2,
                    bitDepth = clip.bitDepth ?: 16
                )
                // Safe guard: drop result if all clips referencing this URI were deleted mid-decode
                if (arrangementState.value.clips.none { it.sourceUri == uri }) return@launch

                result.onSuccess { peaks ->
                    arrangementController.setWaveformState(uri, ClipWaveformState.Ready(peaks))
                }.onFailure { err ->
                    val reason = err.message?.takeIf { it.isNotBlank() } ?: "Unable to decode audio waveform"
                    arrangementController.setWaveformState(uri, ClipWaveformState.Error(reason))
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                if (waveformJobs[uri] === coroutineContext[Job]) {
                    waveformJobs.remove(uri)
                }
            }
        }
        waveformJobs[uri] = job
    }

    fun dismissArrangementImportFeedback() = arrangementController.dismissImportFeedback()

    // --- Phase 3.4 & 3.5 Unified Global & Arrangement Transport Delegates ---

    fun toggleArrangementPlayPause() = playbackHost.toggleArrangementPlayPauseFromUi()
    fun stopArrangementPlayback() = playbackHost.stopArrangementFromUi()
    fun restartArrangementPlayback() = playbackHost.restartArrangementFromUi()

    fun toggleGlobalTransportPlayPause() = playbackHost.toggleGlobalTransportPlayPause()
    fun playGlobalTransport() = playbackHost.playGlobalTransport()
    fun pauseGlobalTransport() = playbackHost.pauseGlobalTransport()
    fun stopGlobalTransport() = playbackHost.stopGlobalTransport()
    fun restartGlobalTransport() = playbackHost.restartGlobalTransport()
    fun seekGlobalTransportToMs(positionMs: Long) = playbackHost.seekTo(positionMs)

    fun setArrangementPlayheadBeat(rawBeat: Double) =
        playbackHost.seekArrangementToBeat(rawBeat, applySnap = true)
    fun setArrangementSnapMode(mode: ArrangementSnapMode) = arrangementController.setSnapMode(mode)
    fun setArrangementTotalBars(bars: Int) = arrangementController.setTotalBars(bars)
    fun updateArrangementTimeSignature(beatsPerBar: Int, beatUnit: Int) =
        arrangementController.setTimeSignature(beatsPerBar, beatUnit)
    fun updateArrangementViewport(transform: (ArrangementViewport) -> ArrangementViewport) =
        arrangementController.updateViewport(transform)

    // --- Phase 3.6 Room Project Persistence, Autosave, Restoration & SAF Relinking ---

    private data class ArrangementPersistenceFingerprint(
        val projectId: String?,
        val projectName: String,
        val bpm: Int,
        val beatsPerBar: Int,
        val beatUnit: Int,
        val totalBars: Int,
        val snapMode: ArrangementSnapMode,
        val tracks: List<studio.dxr.pluginstudio.model.ArrangementTrack>,
        val clips: List<ArrangementClip>,
        val zoomX: Float,
        val scrollX: Float
    )

    private fun ArrangementState.toPersistenceFingerprint() = ArrangementPersistenceFingerprint(
        projectId = projectId,
        projectName = projectName,
        bpm = bpm,
        beatsPerBar = beatsPerBar,
        beatUnit = beatUnit,
        totalBars = totalBars,
        snapMode = snapMode,
        tracks = tracks,
        clips = clips.map { it.copy(hasWaveformData = false) },
        zoomX = viewport.zoomX,
        scrollX = viewport.scrollX
    )

    private fun scheduleDebouncedAutosave() {
        _projectSaveState.update {
            it.copy(status = ProjectSaveStatus.UNSAVED_CHANGES, errorMessage = null)
        }
        autosaveJob?.cancel()
        autosaveJob = viewModelScope.launch {
            delay(900L)
            persistCurrentArrangementInternal(showSuccessBanner = false)
        }
    }

    fun saveCurrentArrangementProjectNow() {
        autosaveJob?.cancel()
        viewModelScope.launch {
            persistCurrentArrangementInternal(showSuccessBanner = true)
        }
    }

    fun flushPendingArrangementSave() {
        val currentStatus = _projectSaveState.value.status
        val st = arrangementState.value
        if (currentStatus == ProjectSaveStatus.UNSAVED_CHANGES &&
            (st.projectId != null || st.clips.isNotEmpty())
        ) {
            autosaveJob?.cancel()
            // Use process-scoped hostScope so saves complete safely even when Activity pauses
            playbackHost.hostScope.launch {
                persistCurrentArrangementInternal(showSuccessBanner = false)
            }
        }
    }

    private suspend fun persistCurrentArrangementInternal(showSuccessBanner: Boolean): Boolean {
        return saveMutex.withLock {
            val snapshot = arrangementState.value
            _projectSaveState.update {
                it.copy(status = ProjectSaveStatus.SAVING, errorMessage = null)
            }
            val result = projectRepository.saveArrangementProject(
                state = snapshot,
                sampleRate = settings.value.sampleRate,
                mixerConfig = mixerConfig.value,
                routingState = mixerRoutingState.value,
                autoTuneConfig = _autoTuneQuantizerConfig.value
            )
            result.fold(
                onSuccess = { saved ->
                    suppressAutosave.set(true)
                    try {
                        arrangementController.setProjectIdentity(
                            projectId = saved.projectId!!,
                            projectName = saved.projectName,
                            createdAtMs = saved.createdAtMs,
                            lastModifiedAtMs = saved.lastModifiedAtMs
                        )
                    } finally {
                        suppressAutosave.set(false)
                    }
                    preferences.updateLastOpenedProjectId(saved.projectId)
                    _projectSaveState.value = ProjectSaveUiState(
                        status = ProjectSaveStatus.SAVED,
                        lastSavedAtMs = saved.lastModifiedAtMs,
                        errorMessage = null
                    )
                    if (showSuccessBanner) {
                        postStatus("Saved \"${saved.projectName}\"")
                    }
                    true
                },
                onFailure = { err ->
                    val reason = err.message?.takeIf { it.isNotBlank() } ?: "Database write error"
                    _projectSaveState.update {
                        it.copy(status = ProjectSaveStatus.ERROR, errorMessage = reason)
                    }
                    postStatus("Save failed: $reason")
                    false
                }
            )
        }
    }

    private suspend fun restoreLastOpenedArrangementProject() {
        val preferredId = runCatching { preferences.lastOpenedProjectIdFlow.first() }.getOrNull()
        val result = projectRepository.loadLastOrMostRecentProjectWithMixer(preferredId)
        result.onSuccess { restored ->
            if (restored != null) {
                applyRestoredProjectState(
                    restored = restored.arrangementState,
                    restoredMixerConfig = restored.mixerConfig,
                    restoredRoutingState = restored.routingState,
                    restoredAutoTuneConfig = restored.autoTuneConfig
                )
            }
        }.onFailure { err ->
            _projectSaveState.update {
                it.copy(
                    status = ProjectSaveStatus.ERROR,
                    errorMessage = err.message ?: "Failed to restore last project"
                )
            }
        }
    }

    private suspend fun applyRestoredProjectState(
        restored: ArrangementState,
        restoredMixerConfig: AudioMixerConfig? = null,
        restoredRoutingState: MixerRoutingState = MixerRoutingState(),
        restoredAutoTuneConfig: AutoTuneQuantizerConfig = AutoTuneQuantizerConfig()
    ) {
        // Always stop playback safely when restoring or switching projects (never auto-play on open)
        playbackHost.stopArrangementFromUi()
        waveformJobs.values.forEach { it.cancel() }
        waveformJobs.clear()

        suppressAutosave.set(true)
        try {
            arrangementController.loadProjectState(restored)
            midiWorkspaceEngine.setBpm(restored.bpm)
            audioEngine.setRoutingState(restoredRoutingState)
            if (restoredMixerConfig != null) {
                audioEngine.updateMixerConfig { restoredMixerConfig }
            }
            val cleanAutoTune = restoredAutoTuneConfig.sanitized()
            _autoTuneQuantizerConfig.value = cleanAutoTune
            autoTuneTunerController.updateQuantizerConfig(cleanAutoTune)
            autoTuneFileController.updateQuantizerConfig(cleanAutoTune)
            playbackHost.arrangementPlaybackEngine.updateSnapshot(arrangementController.state.value)
        } finally {
            suppressAutosave.set(false)
        }

        preferences.updateLastOpenedProjectId(restored.projectId)
        _projectSaveState.value = ProjectSaveUiState(
            status = ProjectSaveStatus.SAVED,
            lastSavedAtMs = restored.lastModifiedAtMs.takeIf { it > 0L },
            errorMessage = null
        )

        // Validate SAF URI permissions & restore waveform display via existing cache off main thread
        verifyArrangementClipSources()
    }

    fun createArrangementProject(
        name: String,
        bpm: Int = 120,
        beatsPerBar: Int = 4,
        beatUnit: Int = 4,
        onCreated: () -> Unit = {}
    ) {
        viewModelScope.launch {
            if (_projectSaveState.value.status == ProjectSaveStatus.UNSAVED_CHANGES &&
                arrangementState.value.projectId != null
            ) {
                autosaveJob?.cancel()
                persistCurrentArrangementInternal(showSuccessBanner = false)
            }
            val result = projectRepository.createNewProject(
                name = name,
                bpm = bpm,
                beatsPerBar = beatsPerBar,
                beatUnit = beatUnit,
                sampleRate = settings.value.sampleRate
            )
            result.onSuccess { created ->
                applyRestoredProjectState(
                    restored = created,
                    restoredMixerConfig = AudioMixerConfig(),
                    restoredRoutingState = MixerRoutingState(),
                    restoredAutoTuneConfig = AutoTuneQuantizerConfig()
                )
                postStatus("Created project \"${created.projectName}\"")
                onCreated()
            }.onFailure { err ->
                postStatus("Failed to create project: ${err.message ?: "Database error"}")
            }
        }
    }

    fun openArrangementProject(projectId: String, onOpened: () -> Unit = {}) {
        viewModelScope.launch {
            val activeId = arrangementState.value.projectId
            if (activeId != null && activeId != projectId &&
                _projectSaveState.value.status == ProjectSaveStatus.UNSAVED_CHANGES
            ) {
                autosaveJob?.cancel()
                persistCurrentArrangementInternal(showSuccessBanner = false)
            }
            val result = projectRepository.loadProjectWithMixer(projectId)
            result.onSuccess { restored ->
                applyRestoredProjectState(
                    restored = restored.arrangementState,
                    restoredMixerConfig = restored.mixerConfig,
                    restoredRoutingState = restored.routingState,
                    restoredAutoTuneConfig = restored.autoTuneConfig
                )
                postStatus("Opened \"${restored.arrangementState.projectName}\"")
                onOpened()
            }.onFailure { err ->
                postStatus("Unable to open project: ${err.message ?: "Database error"}")
            }
        }
    }

    fun renameArrangementProject(projectId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) {
            postStatus("Project name cannot be empty")
            return
        }
        viewModelScope.launch {
            val result = projectRepository.renameProject(projectId, clean)
            result.onSuccess { updatedAt ->
                if (arrangementState.value.projectId == projectId) {
                    suppressAutosave.set(true)
                    try {
                        arrangementController.setProjectIdentity(
                            projectId = projectId,
                            projectName = clean,
                            createdAtMs = arrangementState.value.createdAtMs,
                            lastModifiedAtMs = updatedAt
                        )
                    } finally {
                        suppressAutosave.set(false)
                    }
                    _projectSaveState.update {
                        it.copy(status = ProjectSaveStatus.SAVED, lastSavedAtMs = updatedAt, errorMessage = null)
                    }
                }
                postStatus("Renamed project to \"$clean\"")
            }.onFailure { err ->
                postStatus("Rename failed: ${err.message ?: "Database error"}")
            }
        }
    }

    fun duplicateArrangementProject(projectId: String) {
        viewModelScope.launch {
            if (arrangementState.value.projectId == projectId &&
                _projectSaveState.value.status == ProjectSaveStatus.UNSAVED_CHANGES
            ) {
                autosaveJob?.cancel()
                persistCurrentArrangementInternal(showSuccessBanner = false)
            }
            val result = projectRepository.duplicateProject(projectId)
            result.onSuccess { copy ->
                postStatus("Duplicated project as \"${copy.name}\"")
            }.onFailure { err ->
                postStatus("Duplicate failed: ${err.message ?: "Database error"}")
            }
        }
    }

    fun deleteArrangementProject(projectId: String) {
        viewModelScope.launch {
            val deletingActive = arrangementState.value.projectId == projectId
            if (deletingActive) {
                autosaveJob?.cancel()
                playbackHost.stopArrangementFromUi()
            }
            val result = projectRepository.deleteProject(projectId)
            result.onSuccess {
                if (deletingActive) {
                    val next = projectRepository.loadLastOrMostRecentProjectWithMixer(preferredProjectId = null).getOrNull()
                    if (next != null) {
                        applyRestoredProjectState(
                            restored = next.arrangementState,
                            restoredMixerConfig = next.mixerConfig,
                            restoredRoutingState = next.routingState,
                            restoredAutoTuneConfig = next.autoTuneConfig
                        )
                    } else {
                        val blank = ProjectPersistenceMapper.toArrangementState(
                            ProjectPersistenceMapper.createEmptyProjectBundle(
                                name = "DXR Arrangement",
                                bpm = settings.value.let { 120 }
                            )
                        ).copy(projectId = null, createdAtMs = 0L, lastModifiedAtMs = 0L)
                        suppressAutosave.set(true)
                        try {
                            arrangementController.loadProjectState(blank)
                            audioEngine.setRoutingState(MixerRoutingState())
                            val defaultAt = AutoTuneQuantizerConfig()
                            _autoTuneQuantizerConfig.value = defaultAt
                            autoTuneTunerController.updateQuantizerConfig(defaultAt)
                            autoTuneFileController.updateQuantizerConfig(defaultAt)
                            playbackHost.arrangementPlaybackEngine.updateSnapshot(arrangementController.state.value)
                        } finally {
                            suppressAutosave.set(false)
                        }
                        preferences.updateLastOpenedProjectId(null)
                        _projectSaveState.value = ProjectSaveUiState(status = ProjectSaveStatus.IDLE)
                    }
                }
                postStatus("Project deleted (original audio files untouched)")
            }.onFailure { err ->
                postStatus("Delete failed: ${err.message ?: "Database error"}")
            }
        }
    }

    /**
     * Relinks a missing/inaccessible arrangement clip to a newly picked SAF WAV file,
     * preserving persistable read permission, validating the WAV header, restoring waveform
     * display, and immediately saving the updated project to Room.
     */
    fun relinkArrangementClip(clipId: String, newUri: Uri) {
        viewModelScope.launch {
            arrangementController.setImportingWavs(true)
            val batch = ArrangementWavImporter.importFromUris(appContext, listOf(newUri))
            arrangementController.setImportingWavs(false)

            val validSpec = batch.imported.firstOrNull()
            if (validSpec == null) {
                val reason = batch.failures.firstOrNull()?.reason ?: "Selected file is not a supported WAV file."
                arrangementController.setImportFeedback(
                    ArrangementImportFeedback(
                        title = "Relink failed",
                        detail = reason,
                        isError = true
                    )
                )
                postStatus("Relink failed: $reason")
                return@launch
            }

            val updatedCount = arrangementController.relinkClipSource(clipId, validSpec)
            if (updatedCount > 0) {
                arrangementState.value.clips
                    .firstOrNull { it.sourceUri == validSpec.sourceUri }
                    ?.let { relinkedClip ->
                        waveformRepository.invalidate(validSpec.sourceUri)
                        ensureWaveformForClip(relinkedClip, validateExistingCache = false)
                    }
                arrangementController.setImportFeedback(
                    ArrangementImportFeedback(
                        title = "Relinked \"${validSpec.name}\" ($updatedCount clip${if (updatedCount == 1) "" else "s"})",
                        detail = if (validSpec.hasPersistablePermission) {
                            "Persistable SAF read permission preserved."
                        } else {
                            "Linked for current session (provider did not offer persistable permission)."
                        }
                    )
                )
                // Save immediately so relinked URI is safely persisted in Room
                persistCurrentArrangementInternal(showSuccessBanner = false)
                postStatus("Relinked \"${validSpec.name}\"")
            }
        }
    }

    // --- Settings Updates ---

    fun updateMasterVolume(volume: Float) {
        audioEngine.setMasterVolume(volume)
        playbackHost.arrangementPlaybackEngine.setMasterVolume(volume)
        viewModelScope.launch { preferences.updateMasterVolume(volume) }
    }

    fun updateSampleRate(rate: Int) {
        viewModelScope.launch {
            preferences.updateSampleRate(rate)
            audioEngine.restartEngine(rate, settings.value.bufferFrames)
            autoTuneTunerController.updatePreferredSampleRate(rate)
            postStatus("Audio sample rate set to $rate Hz")
        }
    }

    fun updateBufferFrames(frames: Int) {
        viewModelScope.launch {
            preferences.updateBufferFrames(frames)
            audioEngine.restartEngine(settings.value.sampleRate, frames)
            postStatus("Audio buffer set to $frames frames")
        }
    }

    fun updateMetronomeVolume(volume: Float) {
        viewModelScope.launch { preferences.updateMetronomeVolume(volume) }
    }

    fun updateDefaultOctave(octave: Int) {
        _instrumentState.update { it.copy(keyboardOctave = octave.coerceIn(1, 5)) }
        viewModelScope.launch { preferences.updateDefaultOctave(octave) }
    }

    fun updateShowKeyLabels(show: Boolean) {
        viewModelScope.launch { preferences.updateShowKeyLabels(show) }
    }

    fun updatePauseInBackground(pause: Boolean) {
        playbackHost.updateBackgroundPolicy(pause)
        viewModelScope.launch { preferences.updatePauseInBackground(pause) }
    }

    // ---- Screen Mode & Custom UI Scaling (DataStore-persisted, zero audio engine disruption) ----

    fun updateScreenModePreset(preset: ScreenModePreset) {
        viewModelScope.launch { preferences.updateScreenModePreset(preset) }
    }

    fun updateUiScalePercent(percent: Int) {
        viewModelScope.launch { preferences.updateUiScalePercent(UiScaleOptions.snapToSupported(percent)) }
    }

    fun resetScreenModeToAuto() {
        viewModelScope.launch { preferences.updateScreenModePreset(ScreenModePreset.AUTO) }
    }

    fun resetUiScaleToDefault() {
        viewModelScope.launch { preferences.updateUiScalePercent(UiScaleOptions.DEFAULT_PERCENT) }
    }

    // ---- DXR Custom AutoTune (Stage 1) Dual-Mode (Microphone + Audio File) ----

    fun selectAutoTuneInputMode(mode: AutoTuneInputMode) {
        if (_autoTuneInputMode.value == mode) return
        if (mode == AutoTuneInputMode.AUDIO_FILE) {
            autoTuneTunerController.stopTuner()
        } else {
            autoTuneFileController.pausePreviewIfActive()
        }
        _autoTuneInputMode.value = mode
    }

    fun hasAutoTuneMicPermission(): Boolean = autoTuneTunerController.hasRecordAudioPermission()

    fun startAutoTuneTuner() {
        autoTuneFileController.pausePreviewIfActive()
        autoTuneTunerController.startTuner(preferredSampleRate = settings.value.sampleRate)
    }

    fun stopAutoTuneTuner() {
        autoTuneTunerController.stopTuner()
    }

    fun notifyAutoTuneMicPermissionDenied() {
        autoTuneTunerController.notifyPermissionDenied()
        postStatus("Microphone permission is required for live microphone pitch analysis.")
    }

    fun importAutoTuneAudioFile(uri: Uri) {
        _autoTuneInputMode.value = AutoTuneInputMode.AUDIO_FILE
        autoTuneTunerController.stopTuner()
        autoTuneFileController.importSafDocumentAndAnalyze(uri)
    }

    fun selectExistingAutoTuneAudioFile(sourceUri: String, displayName: String) {
        _autoTuneInputMode.value = AutoTuneInputMode.AUDIO_FILE
        autoTuneTunerController.stopTuner()
        autoTuneFileController.selectExistingSourceAndAnalyze(sourceUri, displayName)
    }

    fun reanalyzeAutoTuneAudioFile() {
        autoTuneFileController.reanalyzeCurrentFile()
    }

    fun cancelAutoTuneFileAnalysis() {
        autoTuneFileController.cancelAnalysis()
    }

    fun toggleAutoTuneFilePreviewPlayPause() {
        autoTuneTunerController.stopTuner()
        autoTuneFileController.togglePreviewPlayPause()
    }

    fun stopAutoTuneFilePreview() {
        autoTuneFileController.stopPreview()
    }

    fun seekAutoTuneFilePreviewTo(positionMs: Long) {
        autoTuneFileController.seekPreviewTo(positionMs)
    }

    // ---- DXR Custom AutoTune (Stage 3) Offline Pitch Correction, A-B Preview & SAF Export ----

    fun processAutoTuneFileCorrection() {
        autoTuneTunerController.stopTuner()
        autoTuneFileController.processPitchCorrection()
    }

    fun cancelAutoTuneFileCorrection() {
        autoTuneFileController.cancelPitchCorrection()
    }

    fun selectAutoTunePreviewSource(source: studio.dxr.pluginstudio.autotune.AutoTunePreviewSource) {
        autoTuneTunerController.stopTuner()
        autoTuneFileController.selectPreviewSource(source)
    }

    fun suggestedAutoTuneExportFileName(): String {
        return autoTuneFileController.suggestedCorrectedExportFileName()
    }

    fun exportAutoTuneCorrectedWavToSaf(destinationUri: Uri) {
        autoTuneFileController.exportCorrectedWavToSafUri(destinationUri) { result ->
            result.fold(
                onSuccess = { msg -> postStatus(msg) },
                onFailure = { err -> postStatus(err.message ?: "Failed to export corrected WAV.") }
            )
        }
    }

    // ---- DXR Custom AutoTune (Stage 2) Key, Scale & Quantization Controls ----

    private fun applyAutoTuneQuantizerConfig(
        transform: (AutoTuneQuantizerConfig) -> AutoTuneQuantizerConfig
    ) {
        val updated = transform(_autoTuneQuantizerConfig.value).sanitized()
        if (updated == _autoTuneQuantizerConfig.value) return
        _autoTuneQuantizerConfig.value = updated
        autoTuneTunerController.updateQuantizerConfig(updated)
        autoTuneFileController.updateQuantizerConfig(updated)
        if (!suppressAutosave.get()) {
            scheduleDebouncedAutosave()
        }
    }

    fun updateAutoTuneRootNote(rootNote: Int) {
        applyAutoTuneQuantizerConfig { it.copy(rootNote = rootNote) }
    }

    fun updateAutoTuneScaleType(scaleType: AutoTuneScaleType) {
        applyAutoTuneQuantizerConfig { current ->
            val nextCustomMask = if (scaleType == AutoTuneScaleType.CUSTOM &&
                current.scaleType != AutoTuneScaleType.CUSTOM
            ) {
                current.activeRelativeMask()
            } else {
                current.customScaleMask
            }
            current.copy(scaleType = scaleType, customScaleMask = nextCustomMask)
        }
    }

    fun toggleAutoTuneCustomScaleInterval(semitoneOffset: Int) {
        val bit = 1 shl (((semitoneOffset % 12) + 12) % 12)
        applyAutoTuneQuantizerConfig { current ->
            val baseMask = if (current.scaleType == AutoTuneScaleType.CUSTOM) {
                current.customScaleMask
            } else {
                current.activeRelativeMask()
            }
            val toggled = baseMask xor bit
            // Guarantee at least 1 active note remains in the custom scale
            val safeMask = if ((toggled and 0x0FFF) == 0) baseMask else (toggled and 0x0FFF)
            current.copy(
                scaleType = AutoTuneScaleType.CUSTOM,
                customScaleMask = safeMask
            )
        }
    }

    fun updateAutoTuneA4Reference(a4Hz: Float) {
        applyAutoTuneQuantizerConfig { it.copy(a4ReferenceHz = a4Hz) }
    }

    fun updateAutoTuneOctaveRange(minOctave: Int, maxOctave: Int) {
        applyAutoTuneQuantizerConfig {
            val lo = minOctave.coerceIn(0, 8)
            val hi = maxOctave.coerceIn(lo, 8)
            it.copy(minOctave = lo, maxOctave = hi)
        }
    }

    fun updateAutoTuneMinConfidence(minConfidence: Float) {
        applyAutoTuneQuantizerConfig { it.copy(minConfidence = minConfidence) }
    }

    fun resetAutoTuneQuantizerDefaults() {
        applyAutoTuneQuantizerConfig { AutoTuneQuantizerConfig() }
    }

    // ---- Selected Arrangement Tracks Export (WAV / FLAC / MP3) ----

    fun openArrangementTrackExportDialog() {
        val currentArrangement = arrangementState.value
        val defaultName = ArrangementExportPlanner.defaultFileName(currentArrangement.projectName)
        val initialPlan = ArrangementExportPlanner.buildPlan(
            arrangement = currentArrangement,
            mixerConfig = mixerConfig.value,
            routingState = mixerRoutingState.value,
            selectedTrackIds = emptySet(),
            settings = _arrangementExportUiState.value.settings.copy(fileName = defaultName)
        )
        val eligibleIds = initialPlan.eligibleTracks.map { it.trackId }.toSet()
        _arrangementExportUiState.update { prev ->
            // Pre-select previously chosen eligible tracks if still valid, else all eligible audio tracks
            val kept = prev.selectedTrackIds.intersect(eligibleIds)
            val nextSelection = if (kept.isNotEmpty()) kept else eligibleIds
            val nextSettings = if (prev.settings.fileName.isBlank() ||
                prev.settings.fileName == "DXR_Project_SelectedTracks_Export"
            ) {
                prev.settings.copy(fileName = defaultName)
            } else {
                prev.settings
            }
            prev.copy(
                isDialogOpen = true,
                selectedTrackIds = nextSelection,
                settings = nextSettings,
                lastResult = null,
                errorMessage = null,
                wasCancelled = false
            )
        }
    }

    fun dismissArrangementTrackExportDialog() {
        if (_arrangementExportUiState.value.isExporting) return
        _arrangementExportUiState.update {
            it.copy(
                isDialogOpen = false,
                progress = null,
                errorMessage = null,
                wasCancelled = false
            )
        }
    }

    fun toggleArrangementExportTrack(trackId: String) {
        if (_arrangementExportUiState.value.isExporting) return
        _arrangementExportUiState.update { state ->
            val next = state.selectedTrackIds.toMutableSet()
            if (!next.add(trackId)) {
                next.remove(trackId)
            }
            state.copy(
                selectedTrackIds = next,
                lastResult = null,
                errorMessage = null,
                wasCancelled = false
            )
        }
    }

    fun selectAllArrangementExportTracks() {
        if (_arrangementExportUiState.value.isExporting) return
        val allEligible = arrangementExportPlan.value.eligibleTracks.map { it.trackId }.toSet()
        _arrangementExportUiState.update {
            it.copy(
                selectedTrackIds = allEligible,
                lastResult = null,
                errorMessage = null,
                wasCancelled = false
            )
        }
    }

    fun deselectAllArrangementExportTracks() {
        if (_arrangementExportUiState.value.isExporting) return
        _arrangementExportUiState.update {
            it.copy(
                selectedTrackIds = emptySet(),
                lastResult = null,
                errorMessage = null,
                wasCancelled = false
            )
        }
    }

    fun updateArrangementExportSettings(transform: (ArrangementExportSettings) -> ArrangementExportSettings) {
        if (_arrangementExportUiState.value.isExporting) return
        _arrangementExportUiState.update { state ->
            state.copy(
                settings = transform(state.settings),
                lastResult = null,
                errorMessage = null,
                wasCancelled = false
            )
        }
    }

    fun cancelArrangementSelectedTracksExport() {
        arrangementExportCancelFlag.set(true)
        arrangementExportJob?.cancel()
    }

    fun startArrangementSelectedTracksExportToSaf(destUri: Uri) {
        val uiSnap = _arrangementExportUiState.value
        if (uiSnap.isExporting) return

        // Snapshot immutable arrangement + mixer + routing state so live editing/playback is never mutated
        val arrSnap = arrangementState.value
        val mixSnap = mixerConfig.value
        val routingSnap = mixerRoutingState.value
        val selectedIds = uiSnap.selectedTrackIds
        val settings = uiSnap.settings

        val plan = ArrangementExportPlanner.buildPlan(
            arrangement = arrSnap,
            mixerConfig = mixSnap,
            routingState = routingSnap,
            selectedTrackIds = selectedIds,
            settings = settings
        )
        if (!plan.canExport) {
            _arrangementExportUiState.update {
                it.copy(errorMessage = plan.validationError ?: "Select at least one audio track to export.")
            }
            return
        }

        // Prevent overwriting any source clip URI
        val destUriStr = destUri.toString()
        val sourceUris = plan.selectedClips.map { it.sourceUri }.toSet()
        if (destUriStr in sourceUris) {
            _arrangementExportUiState.update {
                it.copy(errorMessage = "Destination file matches an active source clip. Choose a new file name.")
            }
            return
        }

        val cancelFlag = AtomicBoolean(false)
        arrangementExportCancelFlag = cancelFlag
        arrangementExportJob?.cancel()

        _arrangementExportUiState.update {
            it.copy(
                isExporting = true,
                progress = null,
                lastResult = null,
                errorMessage = null,
                wasCancelled = false
            )
        }

        arrangementExportJob = viewModelScope.launch(Dispatchers.IO) {
            val exportCacheDir = File(appContext.cacheDir, "dxr_exports").apply { mkdirs() }
            val tempOutFile = File(
                exportCacheDir,
                "dxr_export_${System.currentTimeMillis()}.${settings.format.extension}"
            )
            var safWriteSucceeded = false
            try {
                val exporter = ArrangementTrackExporter(
                    decoderOpener = DxrAudioDecoderOpener.forAndroidContext(appContext)
                )
                val renderResult = exporter.exportToFile(
                    arrangement = arrSnap,
                    mixerConfig = mixSnap,
                    routingState = routingSnap,
                    selectedTrackIds = selectedIds,
                    settings = settings,
                    outputFile = tempOutFile,
                    cancelFlag = cancelFlag,
                    onProgress = { progress ->
                        _arrangementExportUiState.update { current ->
                            if (current.isExporting) current.copy(progress = progress) else current
                        }
                    }
                )

                val report = renderResult.getOrElse { err ->
                    throw err
                }

                if (cancelFlag.get()) {
                    throw CancellationException("Export cancelled before saving file.")
                }

                // Stream finalized file in bounded 32 KB chunks to the SAF destination document
                val outStream = appContext.contentResolver.openOutputStream(destUri, "wt")
                    ?: throw IllegalStateException("Unable to open destination file for writing.")

                outStream.use { os ->
                    FileInputStream(tempOutFile).use { fis ->
                        val copyBuf = ByteArray(32_768)
                        while (true) {
                            if (cancelFlag.get()) {
                                throw CancellationException("Export cancelled while saving to storage.")
                            }
                            val n = fis.read(copyBuf)
                            if (n <= 0) break
                            os.write(copyBuf, 0, n)
                        }
                    }
                    os.flush()
                }
                safWriteSucceeded = true

                val finalizedReport = report.copy(outputTarget = destUriStr)
                _arrangementExportUiState.update {
                    it.copy(
                        isExporting = false,
                        progress = null,
                        lastResult = finalizedReport,
                        errorMessage = null,
                        wasCancelled = false
                    )
                }
                postStatus(
                    "Exported ${finalizedReport.displayFileName} (${finalizedReport.format.displayName}, " +
                        "${finalizedReport.selectedTrackCount} track(s))"
                )
            } catch (_: CancellationException) {
                runCatching { DocumentsContract.deleteDocument(appContext.contentResolver, destUri) }
                _arrangementExportUiState.update {
                    it.copy(
                        isExporting = false,
                        progress = null,
                        lastResult = null,
                        errorMessage = null,
                        wasCancelled = true
                    )
                }
            } catch (t: Throwable) {
                if (!safWriteSucceeded) {
                    runCatching { DocumentsContract.deleteDocument(appContext.contentResolver, destUri) }
                }
                _arrangementExportUiState.update {
                    it.copy(
                        isExporting = false,
                        progress = null,
                        lastResult = null,
                        errorMessage = t.message ?: "Selected tracks export failed.",
                        wasCancelled = false
                    )
                }
            } finally {
                runCatching {
                    if (tempOutFile.exists()) {
                        tempOutFile.delete()
                    }
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        arrangementExportCancelFlag.set(true)
        arrangementExportJob?.cancel()
        autoTuneTunerController.release()
        autoTuneFileController.release()
        waveformJobs.values.forEach { it.cancel() }
        waveformJobs.clear()
        // Active audio engines, MIDI sequencer, and WAV playback are owned by StudioPlaybackHost
        // and coordinated by DxrPlaybackService so playback survives Activity/ViewModel destruction.
    }
}
