package studio.dxr.pluginstudio.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.audio.WavPlaybackState
import studio.dxr.pluginstudio.audio.WavPlaybackStatus
import studio.dxr.pluginstudio.data.PluginEntity
import studio.dxr.pluginstudio.data.PresetEntity
import studio.dxr.pluginstudio.model.AdsrParameters
import studio.dxr.pluginstudio.model.AudioEngineState
import studio.dxr.pluginstudio.model.AudioEngineStatus
import studio.dxr.pluginstudio.model.InstrumentEngineType
import studio.dxr.pluginstudio.model.InstrumentLoadStatus
import studio.dxr.pluginstudio.model.InstrumentSpec
import studio.dxr.pluginstudio.model.MidiDeviceUiInfo
import studio.dxr.pluginstudio.model.MidiNoteUtils
import studio.dxr.pluginstudio.model.VelocityMode
import studio.dxr.pluginstudio.ui.components.AdsrEnvelopeVisualizer
import studio.dxr.pluginstudio.ui.components.ControlEngineLinkState
import studio.dxr.pluginstudio.ui.components.InstrumentLoadStatusPill
import studio.dxr.pluginstudio.ui.components.InstrumentPresetBrowser
import studio.dxr.pluginstudio.ui.components.MidiActivityIndicator
import studio.dxr.pluginstudio.ui.components.ModuleLinkBadge
import studio.dxr.pluginstudio.ui.components.PitchModWheelRack
import studio.dxr.pluginstudio.ui.components.PresetLcdRackBar
import studio.dxr.pluginstudio.ui.components.StereoLevelMeter
import studio.dxr.pluginstudio.ui.components.StudioPanel
import studio.dxr.pluginstudio.ui.components.StudioRotaryKnob
import studio.dxr.pluginstudio.ui.components.VirtualPianoKeyboard
import studio.dxr.pluginstudio.ui.components.WavPlayerDeck
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyContainer
import studio.dxr.pluginstudio.ui.theme.StudioNavyDeep
import studio.dxr.pluginstudio.ui.theme.StudioNavySurface
import studio.dxr.pluginstudio.ui.theme.StudioTextMuted
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import studio.dxr.pluginstudio.ui.theme.VividVioletContainer
import studio.dxr.pluginstudio.viewmodel.InstrumentUiState

@Composable
fun InstrumentsScreen(
    instrumentState: InstrumentUiState,
    engineState: AudioEngineState,
    wavPlaybackState: WavPlaybackState,
    presets: List<PresetEntity>,
    wavSamples: List<PluginEntity>,
    midiDevices: List<MidiDeviceUiInfo>,
    activeNotes: Set<Int>,
    showKeyLabels: Boolean,
    onSelectInstrument: (InstrumentSpec) -> Unit,
    onMasterVolumeChange: (Float) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onPanChange: (Float) -> Unit,
    onAdsrChange: ((AdsrParameters) -> AdsrParameters) -> Unit,
    onPitchBendChange: (Float) -> Unit,
    onModWheelChange: (Float) -> Unit,
    onStepPreset: (Int) -> Unit,
    onResetPreset: () -> Unit,
    onApplyPreset: (PresetEntity) -> Unit,
    onSavePreset: (String) -> Unit,
    onDeletePreset: (PresetEntity) -> Unit,
    onToggleAudioEngine: () -> Unit,
    onOpenMixer: () -> Unit,
    onPreviewWav: (PluginEntity) -> Unit,
    onToggleWavPlayPause: () -> Unit,
    onStopWavPlayback: () -> Unit,
    onSeekWavTo: (Long) -> Unit,
    onWavVolumeChange: (Float) -> Unit,
    onLoadWavSampler: (PluginEntity) -> Unit,
    onImportWavClick: () -> Unit,
    onNoteOn: (Int, Int) -> Unit,
    onNoteOff: (Int) -> Unit,
    onOctaveShift: (Int) -> Unit,
    onSelectOctave: (Int) -> Unit,
    onOctaveCountChange: (Int) -> Unit,
    onVelocityModeChange: (VelocityMode) -> Unit,
    onFixedVelocityChange: (Int) -> Unit,
    onOpenScreenMode: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    var selectedTab by remember { mutableIntStateOf(0) }
    var showSavePresetDialog by remember { mutableStateOf(false) }

    val isEngineRunning = engineState.status == AudioEngineStatus.RUNNING
    val connectedExternalMidi = remember(midiDevices) { midiDevices.count { it.isConnected } }

    // Effective truthful instrument loading status
    val effectiveLoadStatus = remember(instrumentState.loadStatus, engineState.status, instrumentState.selectedInstrument, instrumentState.loadedSampleUri) {
        when {
            instrumentState.loadStatus == InstrumentLoadStatus.LOADING -> InstrumentLoadStatus.LOADING
            instrumentState.loadStatus == InstrumentLoadStatus.ERROR -> InstrumentLoadStatus.ERROR
            !isEngineRunning -> InstrumentLoadStatus.ENGINE_PAUSED
            instrumentState.selectedInstrument.engineType == InstrumentEngineType.WAV_SAMPLER &&
                instrumentState.loadedSampleUri == null -> InstrumentLoadStatus.NO_SAMPLE
            else -> InstrumentLoadStatus.READY
        }
    }
    val effectiveStatusDetail = remember(effectiveLoadStatus, instrumentState.loadStatusDetail, engineState.sampleRate, instrumentState.loadedSampleName) {
        when (effectiveLoadStatus) {
            InstrumentLoadStatus.LOADING -> instrumentState.loadStatusDetail ?: "Decoding sample"
            InstrumentLoadStatus.ERROR -> instrumentState.loadStatusDetail ?: "Load error"
            InstrumentLoadStatus.ENGINE_PAUSED -> "Tap to start"
            InstrumentLoadStatus.NO_SAMPLE -> "Fallback sine"
            InstrumentLoadStatus.READY -> {
                if (instrumentState.selectedInstrument.engineType == InstrumentEngineType.WAV_SAMPLER && instrumentState.loadedSampleName != null) {
                    instrumentState.loadedSampleName
                } else {
                    "${engineState.sampleRate / 1000}kHz DSP"
                }
            }
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isWide = screenConfig.useMultiPanelLayout || maxWidth >= 820.dp
        val useSideBySideLandscape = screenConfig.isCompactHeight && maxWidth >= 520.dp

        @Composable
        fun HeaderAndTabsSection(sectionModifier: Modifier) {
            Column(modifier = sectionModifier) {
                // Desktop-Inspired Virtual Instrument Top Rack Bar
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(StudioNavyDeep.copy(alpha = 0.72f))
                        .padding(
                            horizontal = screenConfig.scaledDp(10f, minDp = 6f, maxDp = 16f),
                            vertical = if (screenConfig.isCompactHeight) 4.dp else 8.dp
                        ),
                    verticalArrangement = Arrangement.spacedBy(if (screenConfig.isCompactHeight) 4.dp else 6.dp)
                ) {
                    PresetLcdRackBar(
                        instrumentName = instrumentState.selectedInstrument.name,
                        instrumentCategory = instrumentState.selectedInstrument.category,
                        presetName = instrumentState.activePresetName,
                        isModified = instrumentState.isPresetModified,
                        onPrevPreset = { onStepPreset(-1) },
                        onNextPreset = { onStepPreset(1) },
                        onOpenBrowser = { selectedTab = 1 },
                        onSavePreset = { showSavePresetDialog = true },
                        onResetPreset = onResetPreset
                    )

                    // Live Instrument Loading Status + MIDI Activity Indicator + Mixer + Screen Mode
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        InstrumentLoadStatusPill(
                            status = effectiveLoadStatus,
                            detail = effectiveStatusDetail,
                            onStartEngineClick = if (!isEngineRunning) onToggleAudioEngine else null,
                            modifier = Modifier.weight(0.42f, fill = false)
                        )
                        MidiActivityIndicator(
                            signal = instrumentState.midiActivity,
                            activeVoices = engineState.activeVoices,
                            connectedExternalCount = connectedExternalMidi,
                            modifier = Modifier.weight(1f)
                        )
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClick = onOpenMixer)
                                .testTag("instruments_open_mixer_button"),
                            shape = RoundedCornerShape(8.dp),
                            color = VividVioletContainer,
                            border = BorderStroke(1.dp, VividViolet.copy(alpha = 0.65f))
                        ) {
                            Text(
                                text = "MIXER",
                                style = MaterialTheme.typography.labelSmall,
                                color = VividVioletBright,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                            )
                        }
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClick = onOpenScreenMode)
                                .testTag("instruments_screen_mode_button"),
                            shape = RoundedCornerShape(8.dp),
                            color = StudioNavyContainer,
                            border = BorderStroke(1.dp, StudioBorderSubtle)
                        ) {
                            Box(modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp)) {
                                Icon(
                                    imageVector = Icons.Filled.AspectRatio,
                                    contentDescription = "Screen Mode & UI Scaling",
                                    tint = ElectricBlueBright,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                // Section Tabs (Synth Rack / Instrument & Preset Browser / Sample Library)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    TabRow(
                        selectedTabIndex = selectedTab,
                        containerColor = StudioNavySurface,
                        contentColor = ElectricBlueBright,
                        indicator = { tabPositions ->
                            TabRowDefaults.SecondaryIndicator(
                                modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTab]),
                                color = ElectricBlueBright
                            )
                        }
                    ) {
                        Tab(
                            selected = selectedTab == 0,
                            onClick = { selectedTab = 0 },
                            text = { Text("Synth Rack", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.testTag("instruments_tab_controls")
                        )
                        Tab(
                            selected = selectedTab == 1,
                            onClick = { selectedTab = 1 },
                            text = { Text("Browser (${presets.size})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.testTag("instruments_tab_presets")
                        )
                        Tab(
                            selected = selectedTab == 2,
                            onClick = { selectedTab = 2 },
                            text = { Text("Samples (${wavSamples.size})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.testTag("instruments_tab_samples")
                        )
                    }

                    when (selectedTab) {
                        0 -> InstrumentSynthRackTab(
                            state = instrumentState,
                            engineState = engineState,
                            isWide = isWide && !useSideBySideLandscape,
                            onMasterVolumeChange = onMasterVolumeChange,
                            onVolumeChange = onVolumeChange,
                            onPanChange = onPanChange,
                            onAdsrChange = onAdsrChange,
                            onToggleAudioEngine = onToggleAudioEngine,
                            modifier = Modifier.weight(1f)
                        )
                        1 -> InstrumentPresetBrowser(
                            selectedInstrument = instrumentState.selectedInstrument,
                            activePresetName = instrumentState.activePresetName,
                            presets = presets,
                            isEngineRunning = isEngineRunning,
                            onSelectInstrument = { spec ->
                                onSelectInstrument(spec)
                                selectedTab = 0
                            },
                            onApplyPreset = { preset ->
                                onApplyPreset(preset)
                                selectedTab = 0
                            },
                            onSavePresetClick = { showSavePresetDialog = true },
                            onDeletePreset = onDeletePreset,
                            modifier = Modifier.weight(1f)
                        )
                        2 -> SampleLibraryTab(
                            wavSamples = wavSamples,
                            wavPlaybackState = wavPlaybackState,
                            loadedSampleUri = instrumentState.loadedSampleUri,
                            onPreview = onPreviewWav,
                            onToggleWavPlayPause = onToggleWavPlayPause,
                            onStopWavPlayback = onStopWavPlayback,
                            onSeekWavTo = onSeekWavTo,
                            onWavVolumeChange = onWavVolumeChange,
                            onLoad = onLoadWavSampler,
                            onImportWav = onImportWavClick,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        @Composable
        fun PerformanceDockSection(dockModifier: Modifier) {
            Surface(
                modifier = dockModifier,
                color = StudioNavyDeep,
                border = BorderStroke(1.dp, StudioBorderSubtle)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(
                            horizontal = if (screenConfig.isCompactHeight) 6.dp else 10.dp,
                            vertical = if (screenConfig.isCompactHeight) 4.dp else 6.dp
                        ),
                    verticalArrangement = Arrangement.spacedBy(if (screenConfig.isCompactHeight) 4.dp else 6.dp)
                ) {
                    // Direct Octave Selector Strip (C1..C6)
                    OctaveQuickSelectorBar(
                        selectedOctave = instrumentState.keyboardOctave,
                        octaveCount = instrumentState.keyboardOctaveCount,
                        onSelectOctave = onSelectOctave
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        PitchModWheelRack(
                            pitchBend = instrumentState.pitchBend,
                            modWheel = instrumentState.modWheel,
                            enabled = isEngineRunning,
                            onPitchBendChange = onPitchBendChange,
                            onModWheelChange = onModWheelChange,
                            wheelHeight = screenConfig.instrumentWheelHeight
                        )

                        VirtualPianoKeyboard(
                            baseOctave = instrumentState.keyboardOctave,
                            activeNotes = activeNotes,
                            showLabels = showKeyLabels,
                            onNoteOn = onNoteOn,
                            onNoteOff = onNoteOff,
                            onOctaveShift = onOctaveShift,
                            keyHeight = screenConfig.instrumentKeyboardHeight,
                            octaveCount = instrumentState.keyboardOctaveCount,
                            onOctaveCountChange = onOctaveCountChange,
                            velocityMode = instrumentState.velocityMode,
                            fixedVelocity = instrumentState.fixedVelocity,
                            onVelocityModeChange = onVelocityModeChange,
                            onFixedVelocityChange = onFixedVelocityChange,
                            compactHeader = screenConfig.isCompactHeight,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        if (useSideBySideLandscape) {
            // Landscape Phone: Side-by-side split so BOTH Synth Rack/Browser/Samples AND Keyboard Dock remain fully visible!
            Row(modifier = Modifier.fillMaxSize()) {
                HeaderAndTabsSection(
                    sectionModifier = Modifier
                        .weight(0.50f)
                        .fillMaxSize()
                )
                PerformanceDockSection(
                    dockModifier = Modifier
                        .weight(0.50f)
                        .fillMaxSize()
                )
            }
        } else {
            // Portrait Phone / Tablet / Tablet XL: Full-width upper Synth Rack + adaptive bottom Performance Dock
            Column(modifier = Modifier.fillMaxSize()) {
                HeaderAndTabsSection(
                    sectionModifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                )
                PerformanceDockSection(
                    dockModifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    if (showSavePresetDialog) {
        SavePresetDialog(
            defaultName = "${instrumentState.selectedInstrument.category} Custom",
            onDismiss = { showSavePresetDialog = false },
            onConfirm = { name ->
                onSavePreset(name)
                showSavePresetDialog = false
            }
        )
    }
}

@Composable
private fun OctaveQuickSelectorBar(
    selectedOctave: Int,
    octaveCount: Int,
    onSelectOctave: (Int) -> Unit
) {
    val maxBase = (8 - octaveCount).coerceIn(1, 5)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "OCTAVE RANGE · C$selectedOctave – C${(selectedOctave + octaveCount).coerceAtMost(8)}",
            style = MaterialTheme.typography.labelSmall,
            color = StudioTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            (1..5).forEach { oct ->
                val enabled = oct <= maxBase
                val selected = oct == selectedOctave
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = enabled) { onSelectOctave(oct) }
                        .testTag("octave_select_c$oct"),
                    shape = RoundedCornerShape(6.dp),
                    color = when {
                        selected -> ElectricBlueContainer
                        enabled -> StudioNavySurface
                        else -> StudioNavyDeep
                    },
                    border = BorderStroke(
                        1.dp,
                        when {
                            selected -> ElectricBlueBright
                            enabled -> StudioBorderSubtle
                            else -> StudioBorderSubtle.copy(alpha = 0.35f)
                        }
                    )
                ) {
                    Text(
                        text = "C$oct",
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            selected -> ElectricBlueBright
                            enabled -> StudioTextSecondary
                            else -> StudioTextMuted.copy(alpha = 0.5f)
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun InstrumentSynthRackTab(
    state: InstrumentUiState,
    engineState: AudioEngineState,
    isWide: Boolean,
    onMasterVolumeChange: (Float) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onPanChange: (Float) -> Unit,
    onAdsrChange: ((AdsrParameters) -> AdsrParameters) -> Unit,
    onToggleAudioEngine: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isEngineRunning = engineState.status == AudioEngineStatus.RUNNING
    val adsrConnected = isEngineRunning && state.selectedInstrument.supportsAdsr

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // WAV Sampler active sample banner
        if (state.selectedInstrument.engineType == InstrumentEngineType.WAV_SAMPLER) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(VividVioletContainer.copy(alpha = 0.7f))
                    .border(1.dp, VividViolet.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.Tune, contentDescription = null, tint = VividVioletBright, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "WAV Sampler: ${state.loadedSampleName ?: "No sample loaded (fallback sine)"} · Root C4",
                    style = MaterialTheme.typography.labelMedium,
                    color = VividVioletBright,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (isWide) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MasterOutputModuleCard(
                    masterVolume = engineState.masterVolume,
                    channelVolume = state.volume,
                    pan = state.pan,
                    peakLeft = engineState.peakLeft,
                    peakRight = engineState.peakRight,
                    isEngineRunning = isEngineRunning,
                    onMasterVolumeChange = onMasterVolumeChange,
                    onVolumeChange = onVolumeChange,
                    onPanChange = onPanChange,
                    modifier = Modifier.weight(0.45f)
                )
                AdsrEnvelopeModuleCard(
                    adsr = state.adsr,
                    defaultAdsr = state.selectedInstrument.defaultAdsr,
                    adsrConnected = adsrConnected,
                    isEngineRunning = isEngineRunning,
                    onAdsrChange = onAdsrChange,
                    onStartEngine = onToggleAudioEngine,
                    modifier = Modifier.weight(0.55f)
                )
            }
        } else {
            MasterOutputModuleCard(
                masterVolume = engineState.masterVolume,
                channelVolume = state.volume,
                pan = state.pan,
                peakLeft = engineState.peakLeft,
                peakRight = engineState.peakRight,
                isEngineRunning = isEngineRunning,
                onMasterVolumeChange = onMasterVolumeChange,
                onVolumeChange = onVolumeChange,
                onPanChange = onPanChange
            )
            AdsrEnvelopeModuleCard(
                adsr = state.adsr,
                defaultAdsr = state.selectedInstrument.defaultAdsr,
                adsrConnected = adsrConnected,
                isEngineRunning = isEngineRunning,
                onAdsrChange = onAdsrChange,
                onStartEngine = onToggleAudioEngine
            )
        }

        // Honest Expansion Module Bay: clearly distinguishes modules awaiting future audio-engine integration
        AwaitingEngineModulesCard()
    }
}

@Composable
private fun MasterOutputModuleCard(
    masterVolume: Float,
    channelVolume: Float,
    pan: Float,
    peakLeft: Float,
    peakRight: Float,
    isEngineRunning: Boolean,
    onMasterVolumeChange: (Float) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onPanChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    StudioPanel(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "MASTER & CHANNEL OUTPUT",
                style = MaterialTheme.typography.labelMedium,
                color = ElectricBlueBright
            )
            ModuleLinkBadge(
                state = if (isEngineRunning) ControlEngineLinkState.DSP_LIVE else ControlEngineLinkState.ENGINE_DISCONNECTED
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            StudioRotaryKnob(
                label = "Master",
                valueText = "${(masterVolume * 100).toInt()}%",
                value = masterVolume,
                valueRange = 0f..1f,
                defaultValue = 0.85f,
                accentColor = ElectricBlueBright,
                onValueChange = onMasterVolumeChange,
                enabled = true,
                testTag = "instrument_master_volume_knob"
            )
            StudioRotaryKnob(
                label = "Inst Gain",
                valueText = "${(channelVolume * 100).toInt()}%",
                value = channelVolume,
                valueRange = 0f..1f,
                defaultValue = 0.82f,
                accentColor = ElectricBlue,
                onValueChange = onVolumeChange,
                enabled = isEngineRunning,
                testTag = "instrument_volume_knob"
            )
            val panText = when {
                pan < -0.04f -> "L ${(-pan * 100).toInt()}"
                pan > 0.04f -> "R ${(pan * 100).toInt()}"
                else -> "C"
            }
            StudioRotaryKnob(
                label = "Pan",
                valueText = panText,
                value = pan,
                valueRange = -1f..1f,
                defaultValue = 0f,
                accentColor = VividVioletBright,
                onValueChange = onPanChange,
                bipolar = true,
                enabled = isEngineRunning,
                testTag = "instrument_pan_knob"
            )
        }
        Spacer(Modifier.height(10.dp))
        StereoLevelMeter(
            leftLevel = if (isEngineRunning) peakLeft else 0f,
            rightLevel = if (isEngineRunning) peakRight else 0f
        )
    }
}

@Composable
private fun AdsrEnvelopeModuleCard(
    adsr: AdsrParameters,
    defaultAdsr: AdsrParameters,
    adsrConnected: Boolean,
    isEngineRunning: Boolean,
    onAdsrChange: ((AdsrParameters) -> AdsrParameters) -> Unit,
    onStartEngine: () -> Unit,
    modifier: Modifier = Modifier
) {
    StudioPanel(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "AMP ENVELOPE (ADSR)",
                style = MaterialTheme.typography.labelMedium,
                color = VividVioletBright
            )
            ModuleLinkBadge(
                state = if (adsrConnected) ControlEngineLinkState.DSP_LIVE else ControlEngineLinkState.ENGINE_DISCONNECTED
            )
        }

        if (!isEngineRunning) {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(StudioNavyDeep)
                    .border(1.dp, StudioBorderSubtle, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "ADSR locked while audio engine is paused.",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextSecondary,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onStartEngine,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.testTag("adsr_start_engine_button")
                ) {
                    Text("Start Engine", style = MaterialTheme.typography.labelSmall, color = ElectricBlueBright)
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        AdsrEnvelopeVisualizer(adsr = adsr)
        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            StudioRotaryKnob(
                label = "Attack",
                valueText = "${adsr.attackMs.toInt()} ms",
                value = adsr.attackMs,
                valueRange = 2f..800f,
                defaultValue = defaultAdsr.attackMs,
                accentColor = ElectricBlueBright,
                onValueChange = { v -> onAdsrChange { it.copy(attackMs = v) } },
                enabled = adsrConnected,
                testTag = "adsr_attack_knob"
            )
            StudioRotaryKnob(
                label = "Decay",
                valueText = "${adsr.decayMs.toInt()} ms",
                value = adsr.decayMs,
                valueRange = 20f..1200f,
                defaultValue = defaultAdsr.decayMs,
                accentColor = ElectricBlue,
                onValueChange = { v -> onAdsrChange { it.copy(decayMs = v) } },
                enabled = adsrConnected,
                testTag = "adsr_decay_knob"
            )
            StudioRotaryKnob(
                label = "Sustain",
                valueText = "${(adsr.sustainLevel * 100).toInt()}%",
                value = adsr.sustainLevel,
                valueRange = 0.05f..1f,
                defaultValue = defaultAdsr.sustainLevel,
                accentColor = VividViolet,
                onValueChange = { v -> onAdsrChange { it.copy(sustainLevel = v) } },
                enabled = adsrConnected,
                testTag = "adsr_sustain_knob"
            )
            StudioRotaryKnob(
                label = "Release",
                valueText = "${adsr.releaseMs.toInt()} ms",
                value = adsr.releaseMs,
                valueRange = 25f..1600f,
                defaultValue = defaultAdsr.releaseMs,
                accentColor = VividVioletBright,
                onValueChange = { v -> onAdsrChange { it.copy(releaseMs = v) } },
                enabled = adsrConnected,
                testTag = "adsr_release_knob"
            )
        }
    }
}

/**
 * Transparently separates future DSP modules awaiting audio-engine integration from active DSP controls.
 */
@Composable
private fun AwaitingEngineModulesCard() {
    StudioPanel(
        modifier = Modifier.fillMaxWidth(),
        containerColor = StudioNavyDeep,
        borderColor = StudioBorderSubtle.copy(alpha = 0.7f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "EXPANSION SLOTS · FILTER & INSERT FX",
                style = MaterialTheme.typography.labelMedium,
                color = StudioTextSecondary
            )
            ModuleLinkBadge(state = ControlEngineLinkState.AWAITING_ENGINE)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Filter Cutoff/Resonance, Stereo Reverb/Delay FX, and SF2/SFZ multi-sample engines are locked until their native audio-engine DSP modules are integrated.",
            style = MaterialTheme.typography.bodySmall,
            color = StudioTextMuted
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LockedSlotTag(title = "VCF Filter", subtitle = "Cutoff · Res", modifier = Modifier.weight(1f))
            LockedSlotTag(title = "FX Send", subtitle = "Chorus · Reverb", modifier = Modifier.weight(1f))
            LockedSlotTag(title = "SF2 / SFZ", subtitle = "SoundFont Host", modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun LockedSlotTag(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(StudioNavySurface.copy(alpha = 0.6f))
            .border(1.dp, StudioBorderSubtle.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Text(text = title, style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary, maxLines = 1)
        Text(text = subtitle, style = MaterialTheme.typography.labelSmall, color = StudioTextMuted, maxLines = 1)
    }
}

@Composable
private fun SampleLibraryTab(
    wavSamples: List<PluginEntity>,
    wavPlaybackState: WavPlaybackState,
    loadedSampleUri: String?,
    onPreview: (PluginEntity) -> Unit,
    onToggleWavPlayPause: () -> Unit,
    onStopWavPlayback: () -> Unit,
    onSeekWavTo: (Long) -> Unit,
    onWavVolumeChange: (Float) -> Unit,
    onLoad: (PluginEntity) -> Unit,
    onImportWav: () -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Playable Audio (WAV · MP3 · FLAC)", style = MaterialTheme.typography.titleSmall)
                OutlinedButton(
                    onClick = onImportWav,
                    border = BorderStroke(1.dp, ElectricBlue.copy(alpha = 0.6f))
                ) {
                    Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import Audio", color = ElectricBlueBright)
                }
            }
        }
        if (wavPlaybackState.status != WavPlaybackStatus.IDLE && wavPlaybackState.trackName != null) {
            item(key = "sample_tab_wav_deck") {
                WavPlayerDeck(
                    state = wavPlaybackState,
                    onTogglePlayPause = onToggleWavPlayPause,
                    onStop = onStopWavPlayback,
                    onSeekTo = onSeekWavTo,
                    onVolumeChange = onWavVolumeChange
                )
            }
        }
        items(wavSamples, key = { it.id }) { wav ->
            val isLoaded = wav.uriString == loadedSampleUri
            val isPlayingThis = wavPlaybackState.uriString == wav.uriString &&
                wavPlaybackState.status == WavPlaybackStatus.PLAYING
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.small,
                color = if (isLoaded) VividVioletContainer.copy(alpha = 0.65f) else StudioNavyContainer,
                border = BorderStroke(1.dp, if (isLoaded) VividVioletBright else StudioBorderSubtle)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = wav.name,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val chText = if ((wav.channels ?: 1) == 2) "Stereo" else "Mono"
                        Text(
                            text = "${MidiNoteUtils.formatFileSize(wav.fileSizeBytes)} · ${wav.sampleRate ?: 44100} Hz · $chText · ${wav.durationMs ?: 0} ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextSecondary
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        IconButton(onClick = { onPreview(wav) }) {
                            Icon(
                                imageVector = if (isPlayingThis) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (isPlayingThis) "Pause WAV sample" else "Play WAV sample",
                                tint = if (isPlayingThis) ElectricBlueBright else MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Button(
                            onClick = { onLoad(wav) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isLoaded) VividViolet else ElectricBlue
                            )
                        ) {
                            Text(if (isLoaded) "Loaded" else "Load")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SavePresetDialog(
    defaultName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember { mutableStateOf(defaultName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioNavyContainer,
        title = { Text("Save Instrument Preset") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Preset Name") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("save_preset_name_input")
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name) },
                enabled = name.isNotBlank(),
                modifier = Modifier.testTag("save_preset_confirm_button")
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
