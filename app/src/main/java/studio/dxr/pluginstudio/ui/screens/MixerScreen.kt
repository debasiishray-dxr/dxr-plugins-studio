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
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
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
import studio.dxr.pluginstudio.audio.AudioMixerConfig
import studio.dxr.pluginstudio.audio.MixerChannelConfig
import studio.dxr.pluginstudio.audio.MixerMeterSnapshot
import studio.dxr.pluginstudio.audio.ParametricEqConfig
import studio.dxr.pluginstudio.audio.WavExportReport
import studio.dxr.pluginstudio.data.PluginEntity
import studio.dxr.pluginstudio.model.AudioEngineState
import studio.dxr.pluginstudio.model.AudioEngineStatus
import studio.dxr.pluginstudio.model.MidiNoteUtils
import studio.dxr.pluginstudio.ui.components.ControlEngineLinkState
import studio.dxr.pluginstudio.ui.components.EngineStatusPill
import studio.dxr.pluginstudio.ui.components.InputOutputMeterRack
import studio.dxr.pluginstudio.ui.components.MixerChannelStripCard
import studio.dxr.pluginstudio.ui.components.ModuleLinkBadge
import studio.dxr.pluginstudio.ui.components.ParametricEqResponseCanvas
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
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    val isEngineRunning = engineState.status == AudioEngineStatus.RUNNING
    val anySoloActive = mixerConfig.instrumentChannel.soloed || mixerConfig.metronomeChannel.soloed

    var selectedWavId by remember(playableWavs) {
        mutableStateOf(playableWavs.firstOrNull()?.id)
    }
    val selectedWav = remember(playableWavs, selectedWavId) {
        playableWavs.firstOrNull { it.id == selectedWavId } ?: playableWavs.firstOrNull()
    }

    val unconnectedAuxChannel = remember {
        MixerChannelConfig(
            id = "ext_aux_bus",
            name = "External Input / Plugin Aux",
            volume = 0.75f,
            gainDb = 0f,
            balance = 0f,
            muted = false,
            soloed = false,
            isConnectedToDsp = false
        )
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isWide = screenConfig.useMultiPanelLayout || maxWidth >= 820.dp

        Column(modifier = Modifier.fillMaxSize()) {
            // Standalone Header when navigated to AppDestination.MIXER
            if (onBackClick != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = StudioNavyDeep,
                    border = BorderStroke(1.dp, StudioBorderSubtle)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            IconButton(
                                onClick = onBackClick,
                                modifier = Modifier.testTag("mixer_back_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = ElectricBlueBright
                                )
                            }
                            Icon(
                                imageVector = Icons.Filled.Equalizer,
                                contentDescription = null,
                                tint = VividVioletBright,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Column {
                                Text("Audio Mixer", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "${engineState.sampleRate / 1000.0} kHz · Real-Time Stereo DSP",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StudioTextSecondary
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
                                    text = if (isSequencePlaying) "Stop Seq" else "Play Seq",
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

                // 3. Active Bus Channel Strips (Instrument, Metronome) + Unconnected Aux Strip
                item(key = "mixer_channels_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "MIXER BUS CHANNELS",
                            style = MaterialTheme.typography.labelMedium,
                            color = ElectricBlueBright
                        )
                        if (anySoloActive) {
                            Text(
                                text = "SOLO ACTIVE",
                                style = MaterialTheme.typography.labelSmall,
                                color = VividVioletBright
                            )
                        }
                    }
                }

                item(key = "mixer_channel_strips") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        MixerChannelStripCard(
                            channel = mixerConfig.instrumentChannel,
                            peakLevel = meters.instrumentPeak,
                            anySoloActive = anySoloActive,
                            isEngineRunning = isEngineRunning,
                            subtitle = "Active Synth / Sampler · $activeInstrumentName",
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
                            }
                        )

                        MixerChannelStripCard(
                            channel = mixerConfig.metronomeChannel,
                            peakLevel = meters.metronomePeak,
                            anySoloActive = anySoloActive,
                            isEngineRunning = isEngineRunning,
                            subtitle = "Sequencer Click Track · MIDI Studio",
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
                            }
                        )

                        // Clearly distinguished unconnected hardware/plugin aux channel
                        MixerChannelStripCard(
                            channel = unconnectedAuxChannel,
                            peakLevel = 0f,
                            anySoloActive = false,
                            isEngineRunning = false,
                            subtitle = "Not connected to live audio input or plugin host",
                            onVolumeChange = {},
                            onGainDbChange = {},
                            onBalanceChange = {},
                            onToggleMute = {},
                            onToggleSolo = {}
                        )
                    }
                }

                // 4. Real WAV Export Panel (Supported Audio Sources processed through Mixer DSP)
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

                // 5. Explicit Transparency Card: Features Not Yet Connected to Audio Pipeline
                item(key = "mixer_unconnected_pipeline") {
                    UnconnectedPipelineCard()
                }
            }
        }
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
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ModuleLinkBadge(
                    state = if (isEngineRunning) ControlEngineLinkState.DSP_LIVE else ControlEngineLinkState.ENGINE_DISCONNECTED
                )
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onToggleMasterMute)
                        .testTag("mixer_master_mute_button"),
                    shape = RoundedCornerShape(8.dp),
                    color = if (config.masterMuted) StatusUnsupportedBg else StudioNavyContainer,
                    border = BorderStroke(
                        1.dp,
                        if (config.masterMuted) StatusUnsupported else StudioBorderSubtle
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = if (config.masterMuted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                            contentDescription = "Master mute",
                            tint = if (config.masterMuted) StatusUnsupported else ElectricBlueBright,
                            modifier = Modifier.size(14.dp)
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

        Spacer(Modifier.height(10.dp))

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
                knobSize = 58.dp,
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
                knobSize = 58.dp,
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
                knobSize = 58.dp,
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
                        .size(36.dp)
                        .testTag("mixer_eq_reset_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Reset EQ flat",
                        tint = StudioTextSecondary,
                        modifier = Modifier.size(18.dp)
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

        Spacer(Modifier.height(8.dp))
        ParametricEqResponseCanvas(config = eq, sampleRate = sampleRate)
        Spacer(Modifier.height(10.dp))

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
                knobSize = 48.dp,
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
                knobSize = 48.dp,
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
                knobSize = 48.dp,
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
                knobSize = 48.dp,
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
            modifier = Modifier.width(66.dp)
        )
        Slider(
            value = freqHz,
            onValueChange = onChange,
            valueRange = range,
            enabled = enabled,
            modifier = Modifier.weight(1f),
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
            modifier = Modifier.width(58.dp),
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
            UnconnectedPipelineRow("Bus Dynamics & Limiter", "No compressor or look-ahead brickwall limiter DSP active")
            UnconnectedPipelineRow("Send FX (Reverb / Delay)", "No auxiliary wet/dry convolution or delay return bus")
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
