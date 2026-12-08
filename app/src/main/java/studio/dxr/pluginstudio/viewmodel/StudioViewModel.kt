package studio.dxr.pluginstudio.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.dxr.pluginstudio.audio.AudioMixerConfig
import studio.dxr.pluginstudio.audio.AudioWavExporter
import studio.dxr.pluginstudio.audio.DspAudioEngine
import studio.dxr.pluginstudio.audio.MixerMeterSnapshot
import studio.dxr.pluginstudio.audio.WavAudioPlayerController
import studio.dxr.pluginstudio.audio.WavDecoder
import studio.dxr.pluginstudio.audio.WavExportReport
import studio.dxr.pluginstudio.audio.WavPlaybackState
import studio.dxr.pluginstudio.audio.WavPlaybackStatus
import studio.dxr.pluginstudio.data.MidiProjectEntity
import studio.dxr.pluginstudio.data.PluginEntity
import studio.dxr.pluginstudio.data.PresetEntity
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
import studio.dxr.pluginstudio.model.MidiQuantization
import studio.dxr.pluginstudio.model.StudioSettings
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

    val audioEngine = DspAudioEngine(appContext)
    val wavPlayer = WavAudioPlayerController(appContext)
    val wavPlaybackState: StateFlow<WavPlaybackState> = wavPlayer.playbackState

    // Dedicated MIDI event processor separated cleanly from Compose UI
    val midiWorkspaceEngine = MidiWorkspaceEngine(
        scope = viewModelScope,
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
                audioEngine.triggerMetronomeClick(accent, settings.value.metronomeVolume)
            }
        }
    )

    val midiController = MidiDeviceController(
        context = appContext,
        onNoteOn = { note, vel, _, source ->
            recordMidiActivity(
                summary = "ON ${MidiNoteUtils.noteName(note)} · V$vel",
                source = source,
                isExternal = true
            )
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

    val engineState: StateFlow<AudioEngineState> = audioEngine.engineState
    val mixerConfig: StateFlow<AudioMixerConfig> = audioEngine.mixerConfig
    val mixerMeters: StateFlow<MixerMeterSnapshot> = audioEngine.mixerMeters
    val midiState: StateFlow<MidiWorkspaceState> = midiWorkspaceEngine.state
    val activePressedNotes: StateFlow<Set<Int>> = midiWorkspaceEngine.activeNotes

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

    private val _instrumentState = MutableStateFlow(InstrumentUiState())
    val instrumentState: StateFlow<InstrumentUiState> = _instrumentState.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _isExportingWav = MutableStateFlow(false)
    val isExportingWav: StateFlow<Boolean> = _isExportingWav.asStateFlow()

    private val _lastWavExportReport = MutableStateFlow<WavExportReport?>(null)
    val lastWavExportReport: StateFlow<WavExportReport?> = _lastWavExportReport.asStateFlow()

    private var hasInitializedProjects = false
    private var hasInitializedDefaultWav = false
    private var hasAppliedPersistedOctave = false

    init {
        midiController.start()

        viewModelScope.launch {
            repository.initializeFactoryContentIfNeeded()
        }

        viewModelScope.launch {
            preferences.settingsFlow.collect { s ->
                if (!hasAppliedPersistedOctave) {
                    hasAppliedPersistedOctave = true
                    val clampedOctave = s.defaultOctave.coerceIn(1, 5)
                    _instrumentState.update { it.copy(keyboardOctave = clampedOctave) }
                }
            }
        }

        viewModelScope.launch {
            settings.collect { s ->
                audioEngine.setMasterVolume(s.masterVolume)
                midiWorkspaceEngine.setMetronomeEnabled(s.metronomeEnabled)
                if (audioEngine.engineState.value.status == AudioEngineStatus.STANDBY) {
                    audioEngine.startEngine(s.sampleRate, s.bufferFrames)
                }
            }
        }

        viewModelScope.launch {
            allProjects.collect { projects ->
                if (!hasInitializedProjects && projects.isNotEmpty()) {
                    hasInitializedProjects = true
                    loadProject(projects.first())
                }
            }
        }

        viewModelScope.launch {
            playableWavs.collect { wavs ->
                if (!hasInitializedDefaultWav && wavs.isNotEmpty()) {
                    hasInitializedDefaultWav = true
                    loadWavIntoSampler(wavs.first(), switchToSampler = false, announce = false)
                }
            }
        }

        syncInstrumentToEngine()
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    private fun postStatus(message: String) {
        _statusBanner.value = message
    }

    // --- Audio Engine Lifecycle ---

    fun onAppResumed() {
        val s = settings.value
        if (audioEngine.engineState.value.status != AudioEngineStatus.RUNNING) {
            audioEngine.startEngine(s.sampleRate, s.bufferFrames)
        }
    }

    fun onAppPaused() {
        midiWorkspaceEngine.stopPlayback()
        wavPlayer.onLifecyclePause(settings.value.pauseAudioInBackground)
        if (settings.value.pauseAudioInBackground) {
            audioEngine.pauseEngine()
        } else {
            audioEngine.allNotesOff()
        }
    }

    fun toggleAudioEngine() {
        val current = audioEngine.engineState.value.status
        if (current == AudioEngineStatus.RUNNING) {
            midiWorkspaceEngine.stopPlayback()
            audioEngine.pauseEngine()
            postStatus("Audio engine paused (MIDI events will record without sound)")
        } else {
            val s = settings.value
            audioEngine.startEngine(s.sampleRate, s.bufferFrames)
            syncInstrumentToEngine()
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
        val source = if (allowMidiRecord) "MIDI Keyboard" else "Touch Keyboard"
        recordMidiActivity(
            summary = "ON ${MidiNoteUtils.noteName(midiNote)} · V$velocity",
            source = source,
            isExternal = false
        )
        midiWorkspaceEngine.processNoteOn(
            midiNote = midiNote,
            velocity = velocity,
            source = source,
            allowRecording = allowMidiRecord
        )
    }

    fun triggerNoteOff(midiNote: Int) {
        recordMidiActivity(
            summary = "OFF ${MidiNoteUtils.noteName(midiNote)}",
            source = "Touch Keyboard",
            isExternal = false
        )
        midiWorkspaceEngine.processNoteOff(midiNote, source = "Touch Keyboard")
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
                wavPlayer.stop()
            }
            repository.deletePlugin(plugin)
            postStatus("Removed ${plugin.name} from library")
        }
    }

    fun previewWavPlugin(plugin: PluginEntity) {
        val current = wavPlaybackState.value
        if (current.uriString == plugin.uriString && current.status == WavPlaybackStatus.PLAYING) {
            wavPlayer.pause()
            return
        }
        if (current.uriString == plugin.uriString && current.status == WavPlaybackStatus.PAUSED) {
            wavPlayer.resume()
            return
        }
        wavPlayer.play(plugin.uriString, plugin.name)
    }

    fun toggleWavPlayPause() = wavPlayer.togglePlayPause()

    fun stopWavPlayback() = wavPlayer.stop()

    fun setWavPlayerVolume(volume: Float) = wavPlayer.setVolume(volume)

    fun loadWavIntoSampler(plugin: PluginEntity, switchToSampler: Boolean = true, announce: Boolean = true) {
        if (plugin.formatName != "WAV" || plugin.statusName != "SUPPORTED") {
            postStatus("Select a supported 16-bit PCM WAV file to load into DXR WAV Sampler.")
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
                            activePresetName = "WAV: ${plugin.name}",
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
                    postStatus("Loaded ${plugin.name} into DXR WAV Sampler (Root C4)")
                }
            }.onFailure { err ->
                _instrumentState.update {
                    it.copy(
                        loadStatus = InstrumentLoadStatus.ERROR,
                        loadStatusDetail = err.message ?: "WAV decode failed"
                    )
                }
                if (announce) {
                    postStatus("Could not load WAV: ${err.message ?: "Decode error"}")
                }
            }
        }
    }

    // --- MIDI Workspace Delegates ---

    fun togglePlayback() = midiWorkspaceEngine.togglePlayback()
    fun toggleLoop() = midiWorkspaceEngine.toggleLoop()
    fun toggleRecording() = midiWorkspaceEngine.toggleRecording()

    fun toggleMetronome() {
        val next = !midiState.value.metronomeEnabled
        midiWorkspaceEngine.setMetronomeEnabled(next)
        viewModelScope.launch { preferences.updateMetronomeEnabled(next) }
    }

    fun updateBpm(bpm: Int) = midiWorkspaceEngine.setBpm(bpm)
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

    fun loadProject(project: MidiProjectEntity) {
        val notes = StudioRepository.deserializeNotes(project.notesSerialized)
        midiWorkspaceEngine.loadSequence(
            projectId = project.id,
            projectName = project.name,
            bpm = project.bpm,
            stepCount = project.stepCount,
            notes = notes
        )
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

    // --- Settings Updates ---

    fun updateMasterVolume(volume: Float) {
        audioEngine.setMasterVolume(volume)
        viewModelScope.launch { preferences.updateMasterVolume(volume) }
    }

    fun updateSampleRate(rate: Int) {
        viewModelScope.launch {
            preferences.updateSampleRate(rate)
            audioEngine.restartEngine(rate, settings.value.bufferFrames)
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
        viewModelScope.launch { preferences.updatePauseInBackground(pause) }
    }

    override fun onCleared() {
        super.onCleared()
        midiWorkspaceEngine.stopPlayback()
        wavPlayer.release()
        midiController.release()
        audioEngine.release()
    }
}
