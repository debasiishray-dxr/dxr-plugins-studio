package studio.dxr.pluginstudio.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Piano
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.model.AudioEngineState
import studio.dxr.pluginstudio.model.CompatibilityStatus
import studio.dxr.pluginstudio.model.MidiDeviceUiInfo
import studio.dxr.pluginstudio.model.StudioSettings
import studio.dxr.pluginstudio.ui.components.CompatibilityBadge
import studio.dxr.pluginstudio.ui.components.EngineStatusPill
import studio.dxr.pluginstudio.ui.components.ScreenModeControlPanel
import studio.dxr.pluginstudio.ui.components.StudioPanel
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
import studio.dxr.pluginstudio.ui.responsive.ScreenModePreset
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.StatusSupported
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioObsidian
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import java.util.Locale

@Composable
fun SettingsScreen(
    settings: StudioSettings,
    engineState: AudioEngineState,
    midiSupported: Boolean,
    midiDevices: List<MidiDeviceUiInfo>,
    onMasterVolumeChange: (Float) -> Unit,
    onSampleRateChange: (Int) -> Unit,
    onBufferFramesChange: (Int) -> Unit,
    onMetronomeVolumeChange: (Float) -> Unit,
    onDefaultOctaveChange: (Int) -> Unit,
    onShowKeyLabelsChange: (Boolean) -> Unit,
    onPauseInBackgroundChange: (Boolean) -> Unit,
    onRestartEngine: () -> Unit,
    onRefreshMidi: () -> Unit,
    onSelectScreenModePreset: (ScreenModePreset) -> Unit = {},
    onSelectUiScalePercent: (Int) -> Unit = {},
    onResetScreenModeToAuto: () -> Unit = {},
    onResetUiScaleToDefault: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(screenConfig.contentPadding),
        verticalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)
    ) {
        item {
            Text("Settings", style = MaterialTheme.typography.headlineMedium)
            Text(
                text = "Screen Mode, Audio Engine, MIDI Hardware & Compatibility Policy",
                style = MaterialTheme.typography.bodySmall,
                color = StudioTextSecondary
            )
        }

        // Dedicated Screen Mode & Custom UI Scaling Section
        item(key = "settings_screen_mode_panel") {
            StudioPanel(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.AspectRatio,
                            contentDescription = null,
                            tint = ElectricBlueBright,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Screen Mode", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = screenConfig.compactBadgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = ElectricBlueBright
                    )
                }
                Spacer(Modifier.height(10.dp))
                ScreenModeControlPanel(
                    selectedPreset = settings.screenModePreset,
                    uiScalePercent = settings.uiScalePercent,
                    screenConfig = screenConfig,
                    onSelectPreset = onSelectScreenModePreset,
                    onSelectScalePercent = onSelectUiScalePercent,
                    onResetToAuto = onResetScreenModeToAuto,
                    onResetScaleToDefault = onResetUiScaleToDefault
                )
            }
        }

        // Audio Engine Configuration
        item {
            StudioPanel(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.GraphicEq, contentDescription = null, tint = ElectricBlueBright, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Audio Engine", style = MaterialTheme.typography.titleMedium)
                    }
                    EngineStatusPill(status = engineState.status)
                }

                Spacer(Modifier.height(12.dp))

                Text("Sample Rate", style = MaterialTheme.typography.labelLarge, color = StudioTextSecondary)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(44100 to "44.1 kHz", 48000 to "48.0 kHz").forEach { (rate, label) ->
                        FilterChip(
                            selected = settings.sampleRate == rate,
                            onClick = { onSampleRateChange(rate) },
                            label = { Text(label) },
                            modifier = Modifier.testTag("settings_sr_$rate"),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ElectricBlueContainer,
                                selectedLabelColor = ElectricBlueBright
                            )
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text("Buffer Size (Latency vs Stability)", style = MaterialTheme.typography.labelLarge, color = StudioTextSecondary)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(256, 512, 1024).forEach { frames ->
                        val ms = String.format(Locale.US, "%.1fms", (frames.toFloat() / settings.sampleRate) * 1000f)
                        FilterChip(
                            selected = settings.bufferFrames == frames,
                            onClick = { onBufferFramesChange(frames) },
                            label = { Text("$frames ($ms)") },
                            modifier = Modifier.testTag("settings_buf_$frames"),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ElectricBlueContainer,
                                selectedLabelColor = ElectricBlueBright
                            )
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                SettingsSliderRow(
                    label = "Master Output",
                    valueText = "${(settings.masterVolume * 100).toInt()}%",
                    value = settings.masterVolume,
                    onValueChange = onMasterVolumeChange,
                    accent = ElectricBlue
                )
                SettingsSliderRow(
                    label = "Metronome Click",
                    valueText = "${(settings.metronomeVolume * 100).toInt()}%",
                    value = settings.metronomeVolume,
                    onValueChange = onMetronomeVolumeChange,
                    accent = VividViolet
                )

                Spacer(Modifier.height(8.dp))
                SettingsSwitchRow(
                    title = "Pause Audio in Background",
                    subtitle = "Off: continue WAV, MIDI & instrument playback in background and on lock screen via media service",
                    checked = settings.pauseAudioInBackground,
                    onCheckedChange = onPauseInBackgroundChange
                )

                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onRestartEngine,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_restart_engine_button"),
                    border = BorderStroke(1.dp, ElectricBlue.copy(alpha = 0.7f))
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp), tint = ElectricBlueBright)
                    Spacer(Modifier.width(8.dp))
                    Text("Restart Audio Engine", color = ElectricBlueBright)
                }
            }
        }

        // Virtual Keyboard Settings
        item {
            StudioPanel(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Piano, contentDescription = null, tint = VividVioletBright, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Virtual Keyboard", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(12.dp))
                Text("Default Starting Octave", style = MaterialTheme.typography.labelLarge, color = StudioTextSecondary)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    (2..5).forEach { oct ->
                        FilterChip(
                            selected = settings.defaultOctave == oct,
                            onClick = { onDefaultOctaveChange(oct) },
                            label = { Text("C$oct") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ElectricBlueContainer,
                                selectedLabelColor = ElectricBlueBright
                            )
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                SettingsSwitchRow(
                    title = "Show Note Labels on Keys",
                    subtitle = "Display C4, D4, E4 pitch labels across the virtual piano keyboard",
                    checked = settings.showKeyLabels,
                    onCheckedChange = onShowKeyLabelsChange
                )
            }
        }

        // External MIDI Hardware Diagnostics
        item {
            StudioPanel(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Usb, contentDescription = null, tint = StatusSupported, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("External MIDI Hardware", style = MaterialTheme.typography.titleMedium)
                    }
                    IconButton(onClick = onRefreshMidi) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Scan MIDI devices", tint = ElectricBlueBright)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (midiSupported) {
                        "Android MIDI Service available. Connect a class-compliant USB or Bluetooth MIDI keyboard."
                    } else {
                        "This Android device does not advertise android.software.midi support."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = StudioTextSecondary
                )
                Spacer(Modifier.height(10.dp))
                if (midiDevices.isEmpty()) {
                    Text(
                        text = "No external MIDI controllers currently connected.",
                        style = MaterialTheme.typography.labelMedium,
                        color = StudioTextSecondary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(StudioObsidian)
                            .border(1.dp, StudioBorderSubtle, RoundedCornerShape(8.dp))
                            .padding(12.dp)
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        midiDevices.forEach { dev ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(StudioObsidian)
                                    .border(1.dp, StudioBorderSubtle, RoundedCornerShape(8.dp))
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${dev.name} (${dev.transportType})", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "${dev.manufacturer} · In:${dev.inputPortCount} Out:${dev.outputPortCount}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = StudioTextSecondary
                                    )
                                    Text(
                                        dev.connectionStatus,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (dev.isConnected) StatusSupported else StudioTextSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Format Compatibility & Security Policy
        item {
            StudioPanel(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Security, contentDescription = null, tint = ElectricBlueBright, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Plugin Compatibility Policy", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(10.dp))
                CompatibilityPolicyRow(
                    format = ".wav / .mp3 / .flac",
                    status = CompatibilityStatus.SUPPORTED,
                    detail = "Shared DXR streaming decoder (Mono & Stereo): Audio Arrangement, DXR Sampler, Unified Mixer & Bus Routing, AutoTune, and AudioTrack playback."
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = StudioBorderSubtle)
                CompatibilityPolicyRow(
                    format = ".ogg / .m4a / .aiff / .wma / .sf2 / .sfz",
                    status = CompatibilityStatus.RECOGNIZED,
                    detail = "Headers and metadata recognized and cataloged in the library. Playback is not claimed until a dedicated engine is integrated."
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = StudioBorderSubtle)
                CompatibilityPolicyRow(
                    format = ".so (Native Library)",
                    status = CompatibilityStatus.NOT_TESTED,
                    detail = "ELF architecture inspected statically. Arbitrary untrusted native libraries are never loaded or executed."
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = StudioBorderSubtle)
                CompatibilityPolicyRow(
                    format = ".dll / .vst3 / DRM",
                    status = CompatibilityStatus.UNSUPPORTED,
                    detail = "Windows DLL, desktop VST3 binaries/bundles, encrypted/DRM audio, and corrupted files cannot run on Android. Inspected statically only — never executed."
                )
            }
        }

        // About DXR Plugin Studio
        item {
            StudioPanel(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Info, contentDescription = null, tint = VividVioletBright, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("About DXR Plugin Studio", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(10.dp))
                AboutMetaRow("Application", "DXR Plugin Studio")
                AboutMetaRow("Developer", "DXR Studios")
                AboutMetaRow("Release", "Version 0.1.0 Alpha")
                AboutMetaRow("Package ID", "studio.dxr.pluginstudio")
                AboutMetaRow("Audio API", "Android AudioTrack (Low-Latency PCM16)")
            }
        }
    }
}

@Composable
private fun SettingsSliderRow(
    label: String,
    valueText: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    accent: androidx.compose.ui.graphics.Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary, modifier = Modifier.width(104.dp))
        Slider(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = StudioBorderSubtle
            )
        )
        Text(valueText, style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(42.dp))
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ElectricBlueBright,
                checkedTrackColor = ElectricBlueContainer
            )
        )
    }
}

@Composable
private fun CompatibilityPolicyRow(
    format: String,
    status: CompatibilityStatus,
    detail: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(format, style = MaterialTheme.typography.titleSmall)
            CompatibilityBadge(status = status)
        }
        Text(detail, style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
    }
}

@Composable
private fun AboutMetaRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
        Text(value, style = MaterialTheme.typography.labelMedium)
    }
}
