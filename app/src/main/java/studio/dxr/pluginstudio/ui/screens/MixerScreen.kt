package studio.dxr.pluginstudio.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import studio.dxr.pluginstudio.audio.AudioMixerConfig
import studio.dxr.pluginstudio.audio.MixerBusConfig
import studio.dxr.pluginstudio.audio.MixerBusType
import studio.dxr.pluginstudio.audio.MixerChannelConfig
import studio.dxr.pluginstudio.audio.MixerMeterSnapshot
import studio.dxr.pluginstudio.audio.MixerRoutingGraph
import studio.dxr.pluginstudio.audio.MixerRoutingState
import studio.dxr.pluginstudio.audio.ParametricEqConfig
import studio.dxr.pluginstudio.audio.UnifiedMixerMeterSnapshot
import studio.dxr.pluginstudio.audio.UnifiedMixerSnapshot
import studio.dxr.pluginstudio.audio.WavExportReport
import studio.dxr.pluginstudio.data.PluginEntity
import studio.dxr.pluginstudio.model.ArrangementClip
import studio.dxr.pluginstudio.model.ArrangementTrack
import studio.dxr.pluginstudio.model.ArrangementTrackColor
import studio.dxr.pluginstudio.model.AudioEngineState
import studio.dxr.pluginstudio.model.AudioEngineStatus
import studio.dxr.pluginstudio.model.MidiNoteUtils
import studio.dxr.pluginstudio.ui.components.BusRoutingOverviewCard
import studio.dxr.pluginstudio.ui.components.ChannelRoutingAndSendsFooter
import studio.dxr.pluginstudio.ui.components.ControlEngineLinkState
import studio.dxr.pluginstudio.ui.components.CreateMixerBusDialog
import studio.dxr.pluginstudio.ui.components.DeleteMixerBusRerouteDialog
import studio.dxr.pluginstudio.ui.components.EngineStatusPill
import studio.dxr.pluginstudio.ui.components.InputOutputMeterRack
import studio.dxr.pluginstudio.ui.components.MixerBusStripCard
import studio.dxr.pluginstudio.ui.components.MixerChannelStripCard
import studio.dxr.pluginstudio.ui.components.ModuleLinkBadge
import studio.dxr.pluginstudio.ui.components.ParametricEqResponseCanvas
import studio.dxr.pluginstudio.ui.components.RenameMixerBusDialog
import studio.dxr.pluginstudio.ui.components.StudioPanel
import studio.dxr.pluginstudio.ui.components.StudioRotaryKnob
import studio.dxr.pluginstudio.ui.components.formatDb
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.StatusSupported
import studio.dxr.pluginstudio.ui.theme.StatusSupportedBg
import studio.dxr.pluginstudio.ui.theme.StatusUnsupported
import studio.dxr.pluginstudio.ui.theme.StatusUnsupportedBg
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyContainer
import studio.dxr.pluginstudio.ui.theme.StudioNavyDeep
import studio.dxr.pluginstudio.ui.theme.StudioNavySurface
import studio.dxr.pluginstudio.ui.theme.StudioTextMuted
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import studio.dxr.pluginstudio.ui.theme.VividVioletContainer
import java.util.Locale

@Composable
fun MixerScreen(
    mixerConfig: AudioMixerConfig,
    meters: MixerMeterSnapshot,
    engineState: AudioEngineState,
    activeInstrumentName: String,
    activeSequenceName: String,
    activeSequenceNoteCount: Int,
    activeSequenceBpm: Int,
    isSequencePlaying: Boolean,
    playableWavs: List<PluginEntity>,
    isExportingWav: Boolean,
    lastExportReport: WavExportReport?,
    onBackClick: (() -> Unit)? = null,
    onToggleAudioEngine: () -> Unit,
    onToggleSequencePlay: () -> Unit,
    onUpdateMixer: ((AudioMixerConfig) -> AudioMixerConfig) -> Unit,
    onMasterVolumeChange: (Float) -> Unit,
    onResetClipIndicators: () -> Unit,
    onExportSequenceWavClick: () -> Unit,
    onExportProcessedWavClick: (PluginEntity) -> Unit,
    onOpenScreenMode: () -> Unit = {},
    unifiedMeters: UnifiedMixerMeterSnapshot = UnifiedMixerMeterSnapshot(),
    arrangementTracks: List<ArrangementTrack> = emptyList(),
    arrangementClips: List<ArrangementClip> = emptyList(),
    onTrackVolumeChange: (String, Float) -> Unit = { _, _ -> },
    onTrackGainDbChange: (String, Float) -> Unit = { _, _ -> },
    onTrackPanChange: (String, Float) -> Unit = { _, _ -> },
    onToggleTrackMute: (String) -> Unit = {},
    onToggleTrackSolo: (String) -> Unit = {},
    routingState: MixerRoutingState = MixerRoutingState(),
    onCreateSubBus: (String) -> Unit = {},
    onCreateAuxBus: (String) -> Unit = {},
    onRenameBus: (String, String) -> Unit = { _, _ -> },
    onDeleteBus: (String, String) -> Unit = { _, _ -> },
    onBusVolumeChange: (String, Float) -> Unit = { _, _ -> },
    onBusGainDbChange: (String, Float) -> Unit = { _, _ -> },
    onBusPanChange: (String, Float) -> Unit = { _, _ -> },
    onToggleBusMute: (String) -> Unit = {},
    onToggleBusSolo: (String) -> Unit = {},
    onSelectBusOutput: (String, String) -> Unit = { _, _ -> },
    onSelectChannelOutput: (String, String) -> Unit = { _, _ -> },
    onAddAuxSend: (String, String) -> Unit = { _, _ -> },
    onUpdateAuxSendLevel: (String, Float) -> Unit = { _, _ -> },
    onToggleAuxSendTapMode: (String) -> Unit = {},
    onToggleAuxSendEnabled: (String) -> Unit = {},
    onRemoveAuxSend: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    val isEngineRunning = engineState.status == AudioEngineStatus.RUNNING
    val anySoloActive = mixerConfig.instrumentChannel.soloed ||
        mixerConfig.metronomeChannel.soloed ||
        arrangementTracks.any { it.isSoloed } ||
        routingState.buses.any { it.soloed }
    val activeSoloCount = listOf(
        mixerConfig.instrumentChannel.soloed,
        mixerConfig.metronomeChannel.soloed
    ).count { it } +
        arrangementTracks.count { it.isSoloed } +
        routingState.buses.count { it.soloed }

    val clipCountByTrack = remember(arrangementClips) {
        arrangementClips.groupingBy { it.trackId }.eachCount()
    }
    val busNameById = remember(routingState.buses) {
        routingState.buses.associate { it.id to it.name }
    }
    val subBuses = remember(routingState.buses) { routingState.subBuses }
    val auxBuses = remember(routingState.buses) { routingState.auxBuses }

    // Live routing path summaries shown in the overview strip
    val channelRouteSummaries = remember(mixerConfig, arrangementTracks, routingState) {
        buildList {
            fun labelOf(busId: String): String =
                if (busId == MixerRoutingGraph.MASTER_BUS_ID) "Master" else (busNameById[busId] ?: "Master")

            if (mixerConfig.instrumentChannel.outputBusId != MixerRoutingGraph.MASTER_BUS_ID) {
                add("MIDI → ${labelOf(mixerConfig.instrumentChannel.outputBusId)}")
            }
            if (mixerConfig.metronomeChannel.outputBusId != MixerRoutingGraph.MASTER_BUS_ID) {
                add("Click → ${labelOf(mixerConfig.metronomeChannel.outputBusId)}")
            }
            arrangementTracks.forEach { trk ->
                if (trk.outputBusId != MixerRoutingGraph.MASTER_BUS_ID) {
                    add("${trk.name} → ${labelOf(trk.outputBusId)}")
                }
            }
            routingState.auxSends.filter { it.enabled }.forEach { send ->
                val srcName = when (send.sourceChannelId) {
                    UnifiedMixerSnapshot.CHANNEL_ID_MIDI -> "MIDI"
                    UnifiedMixerSnapshot.CHANNEL_ID_METRONOME -> "Click"
                    else -> arrangementTracks.firstOrNull { it.id == send.sourceChannelId }?.name ?: "Ch"
                }
                val auxName = busNameById[send.targetAuxBusId] ?: "Aux"
                add("$srcName ⇢ $auxName (${send.tapMode.label} ${(send.level * 100).toInt()}%)")
            }
            routingState.buses.forEach { b ->
                if (b.outputBusId != MixerRoutingGraph.MASTER_BUS_ID) {
                    add("${b.name} → ${labelOf(b.outputBusId)}")
                }
            }
        }
    }

    var createBusDialogType by remember { mutableStateOf<MixerBusType?>(null) }
    var renameBusTarget by remember { mutableStateOf<MixerBusConfig?>(null) }
    var deleteBusTarget by remember { mutableStateOf<MixerBusConfig?>(null) }

    var selectedWavId by remember(playableWavs) {
        mutableStateOf(playableWavs.firstOrNull()?.id)
    }
    val selectedWav = remember(playableWavs, selectedWavId) {
        playableWavs.firstOrNull { it.id == selectedWavId } ?: playableWavs.firstOrNull()
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isWide = screenConfig.useMultiPanelLayout || maxWidth >= 760.dp

        Column(modifier = Modifier.fillMaxSize()) {
            // Standalone Header when navigated to AppDestination.MIXER
            if (onBackClick != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = StudioNavyDeep,
                    border = BorderStroke(1.dp, StudioBorderSubtle)
                ) {
                    val headerBtnSize = screenConfig.scaledDp(36f, minDp = 30f, maxDp = 46f)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = screenConfig.toolbarHorizontalPadding, vertical = screenConfig.toolbarVerticalPadding),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            IconButton(
                                onClick = onBackClick,
                                modifier = Modifier.size(headerBtnSize).testTag("mixer_back_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = ElectricBlueBright,
                                    modifier = Modifier.size(screenConfig.iconSize)
                                )
                            }
                            Icon(
                                imageVector = Icons.Filled.Equalizer,
                                contentDescription = null,
                                tint = VividVioletBright,
                                modifier = Modifier.size(screenConfig.iconSize)
                            )
                            Spacer(Modifier.width(screenConfig.controlSpacing))
                            Column {
                                Text("Unified Audio Mixer", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    text = "${engineState.sampleRate / 1000.0} kHz · MIDI + ${arrangementTracks.size} Audio Track${if (arrangementTracks.size == 1) "" else "s"} · 1 Shared AudioTrack",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StudioTextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedButton(
                                onClick = onToggleSequencePlay,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                border = BorderStroke(1.dp, ElectricBlue.copy(alpha = 0.6f)),
                                modifier = Modifier.testTag("mixer_audition_sequence_button")
                            ) {
                                Icon(
                                    imageVector = if (isSequencePlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                    tint = ElectricBlueBright
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = if (isSequencePlaying) "Pause Mix" else "Play Mix",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ElectricBlueBright
                                )
                            }
                            IconButton(
                                onClick = onOpenScreenMode,
                                modifier = Modifier.testTag("mixer_screen_mode_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AspectRatio,
                                    contentDescription = "Screen Mode & UI Scaling",
                                    tint = VividVioletBright
                                )
                            }
                            EngineStatusPill(
                                status = engineState.status,
                                modifier = Modifier.clickable(onClick = onToggleAudioEngine)
                            )
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(screenConfig.contentPadding),
                verticalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)
            ) {
                // 1. Input / Output Meters + Peak Clip Indicator + Master Bus Strip
                item(key = "mixer_master_and_meters") {
                    if (isWide) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            InputOutputMeterRack(
                                meters = meters,
                                isEngineRunning = isEngineRunning,
                                onResetClip = onResetClipIndicators,
                                modifier = Modifier.weight(0.5f)
                            )
                            MasterBusControlCard(
                                config = mixerConfig,
                                isEngineRunning = isEngineRunning,
                                onMasterVolumeChange = onMasterVolumeChange,
                                onMasterGainDbChange = { db ->
                                    onUpdateMixer { it.copy(masterGainDb = db) }
                                },
                                onMasterBalanceChange = { bal ->
                                    onUpdateMixer { it.copy(masterBalance = bal) }
                                },
                                onToggleMasterMute = {
                                    onUpdateMixer { it.copy(masterMuted = !it.masterMuted) }
                                },
                                modifier = Modifier.weight(0.5f)
                            )
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            InputOutputMeterRack(
                                meters = meters,
                                isEngineRunning = isEngineRunning,
                                onResetClip = onResetClipIndicators
                            )
                            MasterBusControlCard(
                                config = mixerConfig,
                                isEngineRunning = isEngineRunning,
                                onMasterVolumeChange = onMasterVolumeChange,
                                onMasterGainDbChange = { db ->
                                    onUpdateMixer { it.copy(masterGainDb = db) }
                                },
                                onMasterBalanceChange = { bal ->
                                    onUpdateMixer { it.copy(masterBalance = bal) }
                                },
                                onToggleMasterMute = {
                                    onUpdateMixer { it.copy(masterMuted = !it.masterMuted) }
                                }
                            )
                        }
                    }
                }

                // 1B. Bus Routing & Auxiliary Send/Return Overview + Quick Bus Creation Bar
                item(key = "mixer_bus_routing_overview") {
                    BusRoutingOverviewCard(
                        routingState = routingState,
                        channelRouteSummaries = channelRouteSummaries,
                        onCreateSubBusClick = { createBusDialogType = MixerBusType.SUB_BUS },
                        onCreateAuxBusClick = { createBusDialogType = MixerBusType.AUX_BUS }
                    )
                }

                // 2. Real 3-Band RBJ Biquad Parametric Equalizer
                item(key = "mixer_parametric_eq") {
                    ParametricEqCard(
                        eq = mixerConfig.eq,
                        sampleRate = engineState.sampleRate,
                        isEngineRunning = isEngineRunning,
                        onUpdateEq = { transform ->
                            onUpdateMixer { it.copy(eq = transform(it.eq)) }
                        }
                    )
                }

                // 3. MIDI & Click Bus Channel Strips (Unified Mixer)
                item(key = "mixer_channels_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "MIDI & CLICK CHANNELS",
                            style = MaterialTheme.typography.labelMedium,
                            color = ElectricBlueBright
                        )
                        if (anySoloActive) {
                            Text(
                                text = "SOLO ACTIVE ($activeSoloCount)",
                                style = MaterialTheme.typography.labelSmall,
                                color = VividVioletBright
                            )
                        }
                    }
                }

                item(key = "mixer_midi_click_strips") {
                    val midiMeter = unifiedMeters.channelMeters[UnifiedMixerSnapshot.CHANNEL_ID_MIDI]
                    val metroMeter = unifiedMeters.channelMeters[UnifiedMixerSnapshot.CHANNEL_ID_METRONOME]

                    val midiStrip: @Composable (Modifier) -> Unit = { mod ->
                        MixerChannelStripCard(
                            channel = mixerConfig.instrumentChannel,
                            peakLevel = midiMeter?.peakLeft ?: meters.instrumentPeak,
                            peakRightLevel = midiMeter?.peakRight ?: meters.instrumentPeak,
                            anySoloActive = anySoloActive,
                            isEngineRunning = isEngineRunning,
                            subtitle = "MIDI Synth / Sampler · $activeInstrumentName ($activeSequenceNoteCount notes)",
                            sourceBadge = "MIDI",
                            accentColor = ElectricBlueBright,
                            onVolumeChange = { v ->
                                onUpdateMixer { it.copy(instrumentChannel = it.instrumentChannel.copy(volume = v)) }
                            },
                            onGainDbChange = { db ->
                                onUpdateMixer { it.copy(instrumentChannel = it.instrumentChannel.copy(gainDb = db)) }
                            },
                            onBalanceChange = { b ->
                                onUpdateMixer { it.copy(instrumentChannel = it.instrumentChannel.copy(balance = b)) }
                            },
                            onToggleMute = {
                                onUpdateMixer { it.copy(instrumentChannel = it.instrumentChannel.copy(muted = !it.instrumentChannel.muted)) }
                            },
                            onToggleSolo = {
                                onUpdateMixer { it.copy(instrumentChannel = it.instrumentChannel.copy(soloed = !it.instrumentChannel.soloed)) }
                            },
                            routingFooter = {
                                ChannelRoutingAndSendsFooter(
                                    channelId = UnifiedMixerSnapshot.CHANNEL_ID_MIDI,
                                    currentOutputBusId = mixerConfig.instrumentChannel.outputBusId,
                                    routingState = routingState,
                                    onSelectOutputBus = { targetId ->
                                        onSelectChannelOutput(UnifiedMixerSnapshot.CHANNEL_ID_MIDI, targetId)
                                    },
                                    onAddAuxSend = { auxId ->
                                        onAddAuxSend(UnifiedMixerSnapshot.CHANNEL_ID_MIDI, auxId)
                                    },
                                    onUpdateSendLevel = onUpdateAuxSendLevel,
                                    onToggleSendTapMode = onToggleAuxSendTapMode,
                                    onToggleSendEnabled = onToggleAuxSendEnabled,
                                    onRemoveAuxSend = onRemoveAuxSend,
                                    onRequestCreateAuxBus = { createBusDialogType = MixerBusType.AUX_BUS }
                                )
                            },
                            modifier = mod
                        )
                    }

                    val metroStrip: @Composable (Modifier) -> Unit = { mod ->
                        MixerChannelStripCard(
                            channel = mixerConfig.metronomeChannel,
                            peakLevel = metroMeter?.peakLeft ?: meters.metronomePeak,
                            peakRightLevel = metroMeter?.peakRight ?: meters.metronomePeak,
                            anySoloActive = anySoloActive,
                            isEngineRunning = isEngineRunning,
                            subtitle = "Unified Transport Click · $activeSequenceBpm BPM",
                            sourceBadge = "CLICK",
                            accentColor = VividVioletBright,
                            onVolumeChange = { v ->
                                onUpdateMixer { it.copy(metronomeChannel = it.metronomeChannel.copy(volume = v)) }
                            },
                            onGainDbChange = { db ->
                                onUpdateMixer { it.copy(metronomeChannel = it.metronomeChannel.copy(gainDb = db)) }
                            },
                            onBalanceChange = { b ->
                                onUpdateMixer { it.copy(metronomeChannel = it.metronomeChannel.copy(balance = b)) }
                            },
                            onToggleMute = {
                                onUpdateMixer { it.copy(metronomeChannel = it.metronomeChannel.copy(muted = !it.metronomeChannel.muted)) }
                            },
                            onToggleSolo = {
                                onUpdateMixer { it.copy(metronomeChannel = it.metronomeChannel.copy(soloed = !it.metronomeChannel.soloed)) }
                            },
                            routingFooter = {
                                ChannelRoutingAndSendsFooter(
                                    channelId = UnifiedMixerSnapshot.CHANNEL_ID_METRONOME,
                                    currentOutputBusId = mixerConfig.metronomeChannel.outputBusId,
                                    routingState = routingState,
                                    onSelectOutputBus = { targetId ->
                                        onSelectChannelOutput(UnifiedMixerSnapshot.CHANNEL_ID_METRONOME, targetId)
                                    },
                                    onAddAuxSend = { auxId ->
                                        onAddAuxSend(UnifiedMixerSnapshot.CHANNEL_ID_METRONOME, auxId)
                                    },
                                    onUpdateSendLevel = onUpdateAuxSendLevel,
                                    onToggleSendTapMode = onToggleAuxSendTapMode,
                                    onToggleSendEnabled = onToggleAuxSendEnabled,
                                    onRemoveAuxSend = onRemoveAuxSend,
                                    onRequestCreateAuxBus = { createBusDialogType = MixerBusType.AUX_BUS }
                                )
                            },
                            modifier = mod
                        )
                    }

                    if (isWide) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)
                        ) {
                            midiStrip(Modifier.weight(1f))
                            metroStrip(Modifier.weight(1f))
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)) {
                            midiStrip(Modifier)
                            metroStrip(Modifier)
                        }
                    }
                }

                // 4. Dynamic Arrangement Audio Track Channels (Live Multi-Track WAV Mixer + Bus Routing)
                item(key = "mixer_audio_tracks_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "ARRANGEMENT AUDIO TRACKS (${arrangementTracks.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = VividVioletBright
                        )
                        Text(
                            text = "${arrangementClips.size} WAV clip${if (arrangementClips.size == 1) "" else "s"} in live routing graph",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextSecondary
                        )
                    }
                }

                if (arrangementTracks.isEmpty()) {
                    item(key = "mixer_audio_tracks_empty") {
                        StudioPanel(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "Add tracks and import WAV clips in the Arrangement timeline to mix audio tracks here alongside MIDI.",
                                style = MaterialTheme.typography.bodySmall,
                                color = StudioTextSecondary
                            )
                        }
                    }
                } else if (isWide) {
                    val trackPairs = arrangementTracks.chunked(2)
                    items(trackPairs, key = { pair -> pair.joinToString("_") { it.id } }) { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)
                        ) {
                            pair.forEach { track ->
                                ArrangementTrackMixerStrip(
                                    track = track,
                                    clipCount = clipCountByTrack[track.id] ?: 0,
                                    meter = unifiedMeters.channelMeters[track.id],
                                    routingState = routingState,
                                    busNameById = busNameById,
                                    anySoloActive = anySoloActive,
                                    isEngineRunning = isEngineRunning,
                                    onVolumeChange = { v -> onTrackVolumeChange(track.id, v) },
                                    onGainDbChange = { db -> onTrackGainDbChange(track.id, db) },
                                    onPanChange = { p -> onTrackPanChange(track.id, p) },
                                    onToggleMute = { onToggleTrackMute(track.id) },
                                    onToggleSolo = { onToggleTrackSolo(track.id) },
                                    onSelectOutputBus = { busId -> onSelectChannelOutput(track.id, busId) },
                                    onAddAuxSend = { auxId -> onAddAuxSend(track.id, auxId) },
                                    onUpdateSendLevel = onUpdateAuxSendLevel,
                                    onToggleSendTapMode = onToggleAuxSendTapMode,
                                    onToggleSendEnabled = onToggleAuxSendEnabled,
                                    onRemoveAuxSend = onRemoveAuxSend,
                                    onRequestCreateAuxBus = { createBusDialogType = MixerBusType.AUX_BUS },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                } else {
                    items(arrangementTracks, key = { it.id }) { track ->
                        ArrangementTrackMixerStrip(
                            track = track,
                            clipCount = clipCountByTrack[track.id] ?: 0,
                            meter = unifiedMeters.channelMeters[track.id],
                            routingState = routingState,
                            busNameById = busNameById,
                            anySoloActive = anySoloActive,
                            isEngineRunning = isEngineRunning,
                            onVolumeChange = { v -> onTrackVolumeChange(track.id, v) },
                            onGainDbChange = { db -> onTrackGainDbChange(track.id, db) },
                            onPanChange = { p -> onTrackPanChange(track.id, p) },
                            onToggleMute = { onToggleTrackMute(track.id) },
                            onToggleSolo = { onToggleTrackSolo(track.id) },
                            onSelectOutputBus = { busId -> onSelectChannelOutput(track.id, busId) },
                            onAddAuxSend = { auxId -> onAddAuxSend(track.id, auxId) },
                            onUpdateSendLevel = onUpdateAuxSendLevel,
                            onToggleSendTapMode = onToggleAuxSendTapMode,
                            onToggleSendEnabled = onToggleAuxSendEnabled,
                            onRemoveAuxSend = onRemoveAuxSend,
                            onRequestCreateAuxBus = { createBusDialogType = MixerBusType.AUX_BUS }
                        )
                    }
                }

                // 5. Sub-Bus Group Channels Section
                item(key = "mixer_sub_buses_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "SUB-BUSES / GROUPS (${subBuses.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(0xFF22D3EE)
                        )
                        OutlinedButton(
                            onClick = { createBusDialogType = MixerBusType.SUB_BUS },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            border = BorderStroke(1.dp, Color(0xFF22D3EE).copy(alpha = 0.55f))
                        ) {
                            Text("+ New Sub-Bus", style = MaterialTheme.typography.labelSmall, color = Color(0xFF22D3EE))
                        }
                    }
                }

                if (subBuses.isEmpty()) {
                    item(key = "mixer_sub_buses_empty") {
                        StudioPanel(modifier = Modifier.fillMaxWidth()) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "No Sub-Buses yet. Create group buses (e.g., Drums, Vocals, Instruments, Synths) to sum and control multiple channels together.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = StudioTextSecondary
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(MixerRoutingGraph.PRESET_SUB_BUS_NAMES.take(4)) { preset ->
                                        OutlinedButton(
                                            onClick = { onCreateSubBus(preset) },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            border = BorderStroke(1.dp, Color(0xFF22D3EE).copy(alpha = 0.5f))
                                        ) {
                                            Text("+ $preset", style = MaterialTheme.typography.labelSmall, color = Color(0xFF22D3EE))
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (isWide) {
                    val busPairs = subBuses.chunked(2)
                    items(busPairs, key = { pair -> "sub_" + pair.joinToString("_") { it.id } }) { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)
                        ) {
                            pair.forEach { bus ->
                                MixerBusStripCard(
                                    bus = bus,
                                    allBuses = routingState.buses,
                                    meter = unifiedMeters.busMeters[bus.id],
                                    inputCount = unifiedMeters.busInputCounts[bus.id] ?: 0,
                                    anySoloActive = anySoloActive,
                                    isEngineRunning = isEngineRunning,
                                    onVolumeChange = { v -> onBusVolumeChange(bus.id, v) },
                                    onGainDbChange = { db -> onBusGainDbChange(bus.id, db) },
                                    onPanChange = { p -> onBusPanChange(bus.id, p) },
                                    onToggleMute = { onToggleBusMute(bus.id) },
                                    onToggleSolo = { onToggleBusSolo(bus.id) },
                                    onSelectOutputBus = { dest -> onSelectBusOutput(bus.id, dest) },
                                    onRenameClick = { renameBusTarget = bus },
                                    onDeleteClick = { deleteBusTarget = bus },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                } else {
                    items(subBuses, key = { "sub_${it.id}" }) { bus ->
                        MixerBusStripCard(
                            bus = bus,
                            allBuses = routingState.buses,
                            meter = unifiedMeters.busMeters[bus.id],
                            inputCount = unifiedMeters.busInputCounts[bus.id] ?: 0,
                            anySoloActive = anySoloActive,
                            isEngineRunning = isEngineRunning,
                            onVolumeChange = { v -> onBusVolumeChange(bus.id, v) },
                            onGainDbChange = { db -> onBusGainDbChange(bus.id, db) },
                            onPanChange = { p -> onBusPanChange(bus.id, p) },
                            onToggleMute = { onToggleBusMute(bus.id) },
                            onToggleSolo = { onToggleBusSolo(bus.id) },
                            onSelectOutputBus = { dest -> onSelectBusOutput(bus.id, dest) },
                            onRenameClick = { renameBusTarget = bus },
                            onDeleteClick = { deleteBusTarget = bus }
                        )
                    }
                }

                // 6. Auxiliary Send/Return Channels Section
                item(key = "mixer_aux_buses_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "AUXILIARY RETURNS (${auxBuses.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(0xFFC084FC)
                        )
                        OutlinedButton(
                            onClick = { createBusDialogType = MixerBusType.AUX_BUS },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            border = BorderStroke(1.dp, Color(0xFFC084FC).copy(alpha = 0.55f))
                        ) {
                            Text("+ New Aux Return", style = MaterialTheme.typography.labelSmall, color = Color(0xFFC084FC))
                        }
                    }
                }

                if (auxBuses.isEmpty()) {
                    item(key = "mixer_aux_buses_empty") {
                        StudioPanel(modifier = Modifier.fillMaxWidth()) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "No Auxiliary Returns yet. Create shared Aux buses to feed clean parallel pre-fader or post-fader sends from multiple channels without removing their dry signal.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = StudioTextSecondary
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(MixerRoutingGraph.PRESET_AUX_BUS_NAMES.take(3)) { preset ->
                                        OutlinedButton(
                                            onClick = { onCreateAuxBus(preset) },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            border = BorderStroke(1.dp, Color(0xFFC084FC).copy(alpha = 0.5f))
                                        ) {
                                            Text("+ $preset", style = MaterialTheme.typography.labelSmall, color = Color(0xFFC084FC))
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (isWide) {
                    val auxPairs = auxBuses.chunked(2)
                    items(auxPairs, key = { pair -> "aux_" + pair.joinToString("_") { it.id } }) { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)
                        ) {
                            pair.forEach { bus ->
                                MixerBusStripCard(
                                    bus = bus,
                                    allBuses = routingState.buses,
                                    meter = unifiedMeters.busMeters[bus.id],
                                    inputCount = unifiedMeters.busInputCounts[bus.id] ?: 0,
                                    anySoloActive = anySoloActive,
                                    isEngineRunning = isEngineRunning,
                                    onVolumeChange = { v -> onBusVolumeChange(bus.id, v) },
                                    onGainDbChange = { db -> onBusGainDbChange(bus.id, db) },
                                    onPanChange = { p -> onBusPanChange(bus.id, p) },
                                    onToggleMute = { onToggleBusMute(bus.id) },
                                    onToggleSolo = { onToggleBusSolo(bus.id) },
                                    onSelectOutputBus = { dest -> onSelectBusOutput(bus.id, dest) },
                                    onRenameClick = { renameBusTarget = bus },
                                    onDeleteClick = { deleteBusTarget = bus },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                } else {
                    items(auxBuses, key = { "aux_${it.id}" }) { bus ->
                        MixerBusStripCard(
                            bus = bus,
                            allBuses = routingState.buses,
                            meter = unifiedMeters.busMeters[bus.id],
                            inputCount = unifiedMeters.busInputCounts[bus.id] ?: 0,
                            anySoloActive = anySoloActive,
                            isEngineRunning = isEngineRunning,
                            onVolumeChange = { v -> onBusVolumeChange(bus.id, v) },
                            onGainDbChange = { db -> onBusGainDbChange(bus.id, db) },
                            onPanChange = { p -> onBusPanChange(bus.id, p) },
                            onToggleMute = { onToggleBusMute(bus.id) },
                            onToggleSolo = { onToggleBusSolo(bus.id) },
                            onSelectOutputBus = { dest -> onSelectBusOutput(bus.id, dest) },
                            onRenameClick = { renameBusTarget = bus },
                            onDeleteClick = { deleteBusTarget = bus }
                        )
                    }
                }

                // 7. Real WAV Export Panel (Supported Audio Sources processed through Mixer DSP)
                item(key = "mixer_wav_export") {
                    WavExportCard(
                        activeInstrumentName = activeInstrumentName,
                        activeSequenceName = activeSequenceName,
                        activeSequenceNoteCount = activeSequenceNoteCount,
                        activeSequenceBpm = activeSequenceBpm,
                        playableWavs = playableWavs,
                        selectedWav = selectedWav,
                        isExporting = isExportingWav,
                        lastExportReport = lastExportReport,
                        onSelectWav = { selectedWavId = it.id },
                        onExportSequence = onExportSequenceWavClick,
                        onExportSelectedWav = { wav -> onExportProcessedWavClick(wav) }
                    )
                }

                // 8. Explicit Transparency Card: Features Reserved for Future Phases
                item(key = "mixer_unconnected_pipeline") {
                    UnconnectedPipelineCard()
                }
            }
        }
    }

    // Create Sub-Bus / Aux Return Dialog
    createBusDialogType?.let { type ->
        val count = if (type == MixerBusType.SUB_BUS) subBuses.size else auxBuses.size
        CreateMixerBusDialog(
            busType = type,
            existingCount = count,
            onDismiss = { createBusDialogType = null },
            onConfirm = { name ->
                if (type == MixerBusType.SUB_BUS) onCreateSubBus(name) else onCreateAuxBus(name)
                createBusDialogType = null
            }
        )
    }

    // Rename Bus Dialog
    renameBusTarget?.let { bus ->
        RenameMixerBusDialog(
            bus = bus,
            onDismiss = { renameBusTarget = null },
            onConfirm = { newName ->
                onRenameBus(bus.id, newName)
                renameBusTarget = null
            }
        )
    }

    // Safe Delete & Reroute Dialog
    deleteBusTarget?.let { bus ->
        val connectedCount = if (bus.type == MixerBusType.AUX_BUS) {
            routingState.auxSends.count { it.targetAuxBusId == bus.id }
        } else {
            val chCount = (if (mixerConfig.instrumentChannel.outputBusId == bus.id) 1 else 0) +
                (if (mixerConfig.metronomeChannel.outputBusId == bus.id) 1 else 0) +
                arrangementTracks.count { it.outputBusId == bus.id }
            val busCount = routingState.buses.count { it.id != bus.id && it.outputBusId == bus.id }
            chCount + busCount
        }
        DeleteMixerBusRerouteDialog(
            bus = bus,
            allBuses = routingState.buses,
            connectedCount = connectedCount,
            onDismiss = { deleteBusTarget = null },
            onConfirmDelete = { rerouteDestId ->
                onDeleteBus(bus.id, rerouteDestId)
                deleteBusTarget = null
            }
        )
    }
}

@Composable
private fun MasterBusControlCard(
    config: AudioMixerConfig,
    isEngineRunning: Boolean,
    onMasterVolumeChange: (Float) -> Unit,
    onMasterGainDbChange: (Float) -> Unit,
    onMasterBalanceChange: (Float) -> Unit,
    onToggleMasterMute: () -> Unit,
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    StudioPanel(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "MASTER OUTPUT & GAIN",
                style = MaterialTheme.typography.labelMedium,
                color = VividVioletBright
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ModuleLinkBadge(
                    state = if (isEngineRunning) ControlEngineLinkState.DSP_LIVE else ControlEngineLinkState.ENGINE_DISCONNECTED
                )
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .clickable(onClick = onToggleMasterMute)
                        .testTag("mixer_master_mute_button"),
                    shape = RoundedCornerShape(7.dp),
                    color = if (config.masterMuted) StatusUnsupportedBg else StudioNavyContainer,
                    border = BorderStroke(
                        1.dp,
                        if (config.masterMuted) StatusUnsupported else StudioBorderSubtle
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = if (config.masterMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = "Master mute",
                            tint = if (config.masterMuted) StatusUnsupported else ElectricBlueBright,
                            modifier = Modifier.size(screenConfig.smallIconSize)
                        )
                        Text(
                            text = if (config.masterMuted) "MUTED" else "MUTE",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (config.masterMuted) StatusUnsupported else StudioTextSecondary
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(screenConfig.controlSpacing))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            StudioRotaryKnob(
                label = "Master Vol",
                valueText = "${(config.masterVolume * 100).toInt()}%",
                value = config.masterVolume,
                valueRange = 0f..1f,
                defaultValue = 0.85f,
                accentColor = ElectricBlueBright,
                onValueChange = onMasterVolumeChange,
                enabled = true,
                knobSize = screenConfig.mixerMasterKnobSize,
                testTag = "mixer_master_volume_knob"
            )
            StudioRotaryKnob(
                label = "Digital Gain",
                valueText = String.format(Locale.US, "%+.1fdB", config.masterGainDb),
                value = config.masterGainDb,
                valueRange = -18f..18f,
                defaultValue = 0f,
                accentColor = VividVioletBright,
                onValueChange = onMasterGainDbChange,
                bipolar = true,
                enabled = true,
                knobSize = screenConfig.mixerMasterKnobSize,
                testTag = "mixer_master_gain_knob"
            )
            val balText = when {
                config.masterBalance < -0.04f -> "L ${(-config.masterBalance * 100).toInt()}"
                config.masterBalance > 0.04f -> "R ${(config.masterBalance * 100).toInt()}"
                else -> "Center"
            }
            StudioRotaryKnob(
                label = "Balance",
                valueText = balText,
                value = config.masterBalance,
                valueRange = -1f..1f,
                defaultValue = 0f,
                accentColor = ElectricBlue,
                onValueChange = onMasterBalanceChange,
                bipolar = true,
                enabled = true,
                knobSize = screenConfig.mixerMasterKnobSize,
                testTag = "mixer_master_balance_knob"
            )
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = "Tip: Drag knobs vertically (double-tap to reset). Push Digital Gain positive to verify real peak clipping detection.",
            style = MaterialTheme.typography.labelSmall,
            color = StudioTextMuted
        )
    }
}

@Composable
private fun ParametricEqCard(
    eq: ParametricEqConfig,
    sampleRate: Int,
    isEngineRunning: Boolean,
    onUpdateEq: ((ParametricEqConfig) -> ParametricEqConfig) -> Unit
) {
    val screenConfig = LocalStudioScreenConfig.current
    StudioPanel(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "3-BAND PARAMETRIC EQUALIZER",
                    style = MaterialTheme.typography.labelMedium,
                    color = ElectricBlueBright
                )
                Text(
                    text = "RBJ Stereo Biquad DSP · Low Shelf / Mid Peak / High Shelf",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextSecondary
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = { onUpdateEq { ParametricEqConfig(enabled = it.enabled) } },
                    modifier = Modifier
                        .size(screenConfig.scaledDp(34f, minDp = 28f, maxDp = 42f))
                        .testTag("mixer_eq_reset_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Reset EQ flat",
                        tint = StudioTextSecondary,
                        modifier = Modifier.size(screenConfig.iconSize)
                    )
                }
                Switch(
                    checked = eq.enabled,
                    onCheckedChange = { enabled -> onUpdateEq { it.copy(enabled = enabled) } },
                    modifier = Modifier.testTag("mixer_eq_enable_switch"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = ElectricBlueBright,
                        checkedTrackColor = ElectricBlueContainer
                    )
                )
            }
        }

        Spacer(Modifier.height(screenConfig.controlSpacing))
        ParametricEqResponseCanvas(config = eq, sampleRate = sampleRate)
        Spacer(Modifier.height(screenConfig.controlSpacing + 2.dp))

        // 3 Band Controls: Low, Mid (with Q), High
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            StudioRotaryKnob(
                label = "Low Gain",
                valueText = String.format(Locale.US, "%+.1fdB", eq.lowBand.gainDb),
                value = eq.lowBand.gainDb,
                valueRange = -12f..12f,
                defaultValue = 0f,
                accentColor = ElectricBlueBright,
                onValueChange = { g -> onUpdateEq { it.copy(lowBand = it.lowBand.copy(gainDb = g)) } },
                bipolar = true,
                enabled = eq.enabled && isEngineRunning,
                knobSize = screenConfig.mixerCompactKnobSize,
                testTag = "mixer_eq_low_gain"
            )
            StudioRotaryKnob(
                label = "Mid Gain",
                valueText = String.format(Locale.US, "%+.1fdB", eq.midBand.gainDb),
                value = eq.midBand.gainDb,
                valueRange = -12f..12f,
                defaultValue = 0f,
                accentColor = VividVioletBright,
                onValueChange = { g -> onUpdateEq { it.copy(midBand = it.midBand.copy(gainDb = g)) } },
                bipolar = true,
                enabled = eq.enabled && isEngineRunning,
                knobSize = screenConfig.mixerCompactKnobSize,
                testTag = "mixer_eq_mid_gain"
            )
            StudioRotaryKnob(
                label = "Mid Q",
                valueText = String.format(Locale.US, "%.2f", eq.midBand.q),
                value = eq.midBand.q,
                valueRange = 0.5f..4.0f,
                defaultValue = 1.2f,
                accentColor = VividViolet,
                onValueChange = { q -> onUpdateEq { it.copy(midBand = it.midBand.copy(q = q)) } },
                enabled = eq.enabled && isEngineRunning,
                knobSize = screenConfig.mixerCompactKnobSize,
                testTag = "mixer_eq_mid_q"
            )
            StudioRotaryKnob(
                label = "High Gain",
                valueText = String.format(Locale.US, "%+.1fdB", eq.highBand.gainDb),
                value = eq.highBand.gainDb,
                valueRange = -12f..12f,
                defaultValue = 0f,
                accentColor = ElectricBlue,
                onValueChange = { g -> onUpdateEq { it.copy(highBand = it.highBand.copy(gainDb = g)) } },
                bipolar = true,
                enabled = eq.enabled && isEngineRunning,
                knobSize = screenConfig.mixerCompactKnobSize,
                testTag = "mixer_eq_high_gain"
            )
        }

        Spacer(Modifier.height(8.dp))
        // Band Frequency Sliders (Compact precision tuning)
        EqFreqSliderRow(
            label = "Low Freq",
            freqHz = eq.lowBand.frequencyHz,
            range = 40f..400f,
            enabled = eq.enabled && isEngineRunning,
            accent = ElectricBlueBright,
            onChange = { f -> onUpdateEq { it.copy(lowBand = it.lowBand.copy(frequencyHz = f)) } }
        )
        EqFreqSliderRow(
            label = "Mid Freq",
            freqHz = eq.midBand.frequencyHz,
            range = 250f..6000f,
            enabled = eq.enabled && isEngineRunning,
            accent = VividVioletBright,
            onChange = { f -> onUpdateEq { it.copy(midBand = it.midBand.copy(frequencyHz = f)) } }
        )
        EqFreqSliderRow(
            label = "High Freq",
            freqHz = eq.highBand.frequencyHz,
            range = 2500f..16000f,
            enabled = eq.enabled && isEngineRunning,
            accent = ElectricBlue,
            onChange = { f -> onUpdateEq { it.copy(highBand = it.highBand.copy(frequencyHz = f)) } }
        )
    }
}

@Composable
private fun EqFreqSliderRow(
    label: String,
    freqHz: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    accent: androidx.compose.ui.graphics.Color,
    onChange: (Float) -> Unit
) {
    val screenConfig = LocalStudioScreenConfig.current
    val freqLabel = if (freqHz >= 1000f) {
        String.format(Locale.US, "%.1f kHz", freqHz / 1000f)
    } else {
        "${freqHz.toInt()} Hz"
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = StudioTextSecondary,
            modifier = Modifier.width(screenConfig.scaledDp(60f, minDp = 46f, maxDp = 76f))
        )
        Slider(
            value = freqHz,
            onValueChange = onChange,
            valueRange = range,
            enabled = enabled,
            modifier = Modifier
                .weight(1f)
                .height(screenConfig.scaledDp(28f, minDp = 22f, maxDp = 38f)),
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = StudioBorderSubtle
            )
        )
        Text(
            text = freqLabel,
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) accent else StudioTextMuted,
            modifier = Modifier.width(screenConfig.scaledDp(52f, minDp = 42f, maxDp = 66f)),
            maxLines = 1
        )
    }
}

@Composable
private fun WavExportCard(
    activeInstrumentName: String,
    activeSequenceName: String,
    activeSequenceNoteCount: Int,
    activeSequenceBpm: Int,
    playableWavs: List<PluginEntity>,
    selectedWav: PluginEntity?,
    isExporting: Boolean,
    lastExportReport: WavExportReport?,
    onSelectWav: (PluginEntity) -> Unit,
    onExportSequence: () -> Unit,
    onExportSelectedWav: (PluginEntity) -> Unit
) {
    StudioPanel(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "STEREO WAV EXPORT (16-BIT PCM)",
                    style = MaterialTheme.typography.labelMedium,
                    color = ElectricBlueBright
                )
                Text(
                    text = "Renders supported sources through active Gain, 3-Band EQ, Balance & Master Volume",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextSecondary
                )
            }
            ModuleLinkBadge(state = ControlEngineLinkState.DSP_LIVE)
        }

        Spacer(Modifier.height(10.dp))

        // Export Source 1: Current MIDI Sequence Bounce
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = StudioNavyDeep,
            border = BorderStroke(1.dp, StudioBorderSubtle)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "MIDI Sequence: $activeSequenceName",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "$activeInstrumentName · $activeSequenceNoteCount notes @ $activeSequenceBpm BPM",
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioTextSecondary
                    )
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = onExportSequence,
                    enabled = !isExporting && activeSequenceNoteCount > 0,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = ElectricBlue),
                    modifier = Modifier.testTag("mixer_export_sequence_wav_button")
                ) {
                    if (isExporting) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    } else {
                        Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(4.dp))
                    Text("Export WAV")
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // Export Source 2: Process & Export Supported PCM WAV File
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = StudioNavyDeep,
            border = BorderStroke(1.dp, StudioBorderSubtle)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Process Supported WAV Through Mixer",
                    style = MaterialTheme.typography.titleSmall
                )
                if (playableWavs.isEmpty()) {
                    Text(
                        text = "Import a 16-bit PCM WAV file in Plugin Manager to process and export it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioTextMuted
                    )
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(playableWavs, key = { it.id }) { wav ->
                            FilterChip(
                                selected = selectedWav?.id == wav.id,
                                onClick = { onSelectWav(wav) },
                                label = { Text(wav.name, maxLines = 1, style = MaterialTheme.typography.labelSmall) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = VividVioletContainer,
                                    selectedLabelColor = VividVioletBright
                                )
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = selectedWav?.let { "${it.sampleRate ?: 44100} Hz · ${MidiNoteUtils.formatFileSize(it.fileSizeBytes)}" } ?: "",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextSecondary
                        )
                        OutlinedButton(
                            onClick = { selectedWav?.let(onExportSelectedWav) },
                            enabled = !isExporting && selectedWav != null,
                            border = BorderStroke(1.dp, VividViolet.copy(alpha = 0.7f)),
                            modifier = Modifier.testTag("mixer_export_processed_wav_button")
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp), tint = VividVioletBright)
                            Spacer(Modifier.width(4.dp))
                            Text("Export Processed WAV", color = VividVioletBright)
                        }
                    }
                }
            }
        }

        lastExportReport?.let { report ->
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(StatusSupportedBg)
                    .border(1.dp, StatusSupported.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val clipNote = if (report.clippedSamples > 0) " · ${report.clippedSamples} clipped" else " · Clean"
                Text(
                    text = "Last WAV: ${report.sourceLabel} · ${report.sampleRate / 1000.0}kHz · ${MidiNoteUtils.formatFileSize(report.bytesWritten)} · Peak ${formatDb(report.peakDb)}$clipNote",
                    style = MaterialTheme.typography.labelSmall,
                    color = StatusSupported
                )
            }
        }
    }
}

@Composable
private fun UnconnectedPipelineCard() {
    StudioPanel(
        modifier = Modifier.fillMaxWidth(),
        containerColor = StudioNavyDeep,
        borderColor = StudioBorderSubtle.copy(alpha = 0.75f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "NOT YET CONNECTED TO AUDIO PIPELINE",
                style = MaterialTheme.typography.labelMedium,
                color = StudioTextSecondary
            )
            ModuleLinkBadge(state = ControlEngineLinkState.AWAITING_ENGINE)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "These studio mixer stages are intentionally locked until native Android DSP/host integration is built:",
            style = MaterialTheme.typography.bodySmall,
            color = StudioTextMuted
        )
        Spacer(Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            UnconnectedPipelineRow("Hardware Input Recording", "No live microphone / USB audio interface capture connected")
            UnconnectedPipelineRow("Per-Bus Insert Effects (Phase 4.3)", "Bus compressors, channel EQ, and brickwall limiters are reserved for Phase 4.3")
            UnconnectedPipelineRow("Aux Send FX Processors (Phase 4.3)", "Aux send/return routing is live with clean signal; Reverb & Delay DSP belong to Phase 4.3")
            UnconnectedPipelineRow("External Plugin Routing", "SF2, SFZ, VST3, DLL, and SO files are not audio-routed or exportable")
        }
    }
}

@Composable
private fun UnconnectedPipelineRow(title: String, detail: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(StudioNavySurface.copy(alpha = 0.65f))
            .border(1.dp, StudioBorderSubtle.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary)
            Text(text = detail, style = MaterialTheme.typography.labelSmall, color = StudioTextMuted)
        }
    }
}

@Composable
private fun ArrangementTrackMixerStrip(
    track: ArrangementTrack,
    clipCount: Int,
    meter: studio.dxr.pluginstudio.audio.UnifiedChannelMeter?,
    routingState: MixerRoutingState,
    busNameById: Map<String, String>,
    anySoloActive: Boolean,
    isEngineRunning: Boolean,
    onVolumeChange: (Float) -> Unit,
    onGainDbChange: (Float) -> Unit,
    onPanChange: (Float) -> Unit,
    onToggleMute: () -> Unit,
    onToggleSolo: () -> Unit,
    onSelectOutputBus: (String) -> Unit,
    onAddAuxSend: (String) -> Unit,
    onUpdateSendLevel: (String, Float) -> Unit,
    onToggleSendTapMode: (String) -> Unit,
    onToggleSendEnabled: (String) -> Unit,
    onRemoveAuxSend: (String) -> Unit,
    onRequestCreateAuxBus: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = remember(track.color) { arrangementTrackAccentColor(track.color) }
    val routeName = remember(track.outputBusId, busNameById) {
        if (track.outputBusId == MixerRoutingGraph.MASTER_BUS_ID) {
            MixerRoutingGraph.MASTER_BUS_LABEL
        } else {
            busNameById[track.outputBusId] ?: MixerRoutingGraph.MASTER_BUS_LABEL
        }
    }
    val channelConfig = remember(track) {
        MixerChannelConfig(
            id = track.id,
            name = "${track.number}. ${track.name}",
            volume = track.volume,
            gainDb = track.gainDb,
            balance = track.pan,
            muted = track.isMuted,
            soloed = track.isSoloed,
            isConnectedToDsp = true,
            outputBusId = track.outputBusId
        )
    }
    MixerChannelStripCard(
        channel = channelConfig,
        peakLevel = meter?.peakLeft ?: 0f,
        peakRightLevel = meter?.peakRight ?: 0f,
        anySoloActive = anySoloActive,
        isEngineRunning = isEngineRunning,
        subtitle = if (clipCount == 0) {
            "Audio Track · No clips · → $routeName"
        } else {
            "Audio Track · $clipCount WAV clip${if (clipCount == 1) "" else "s"} · → $routeName"
        },
        sourceBadge = "AUDIO",
        accentColor = accent,
        onVolumeChange = onVolumeChange,
        onGainDbChange = onGainDbChange,
        onBalanceChange = onPanChange,
        onToggleMute = onToggleMute,
        onToggleSolo = onToggleSolo,
        routingFooter = {
            ChannelRoutingAndSendsFooter(
                channelId = track.id,
                currentOutputBusId = track.outputBusId,
                routingState = routingState,
                onSelectOutputBus = onSelectOutputBus,
                onAddAuxSend = onAddAuxSend,
                onUpdateSendLevel = onUpdateSendLevel,
                onToggleSendTapMode = onToggleSendTapMode,
                onToggleSendEnabled = onToggleSendEnabled,
                onRemoveAuxSend = onRemoveAuxSend,
                onRequestCreateAuxBus = onRequestCreateAuxBus
            )
        },
        modifier = modifier
    )
}

private fun arrangementTrackAccentColor(color: ArrangementTrackColor): Color = when (color) {
    ArrangementTrackColor.ELECTRIC_BLUE -> ElectricBlueBright
    ArrangementTrackColor.VIVID_VIOLET -> VividVioletBright
    ArrangementTrackColor.CYAN -> Color(0xFF22D3EE)
    ArrangementTrackColor.EMERALD -> Color(0xFF34D399)
    ArrangementTrackColor.AMBER -> Color(0xFFFBBF24)
    ArrangementTrackColor.ROSE -> Color(0xFFFB7185)
}
