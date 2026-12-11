package studio.dxr.pluginstudio.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Piano
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.ViewTimeline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import studio.dxr.pluginstudio.audio.WavPlaybackState
import studio.dxr.pluginstudio.audio.WavPlaybackStatus
import studio.dxr.pluginstudio.data.MidiProjectEntity
import studio.dxr.pluginstudio.model.AudioEngineState
import studio.dxr.pluginstudio.model.AudioEngineStatus
import studio.dxr.pluginstudio.model.BuiltInInstruments
import studio.dxr.pluginstudio.model.InstrumentSpec
import studio.dxr.pluginstudio.ui.components.EngineStatusPill
import studio.dxr.pluginstudio.ui.components.StereoLevelMeter
import studio.dxr.pluginstudio.ui.components.StudioPanel
import studio.dxr.pluginstudio.ui.components.WavPlayerDeck
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.StudioBorderStrong
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyContainer
import studio.dxr.pluginstudio.ui.theme.StudioObsidian
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import studio.dxr.pluginstudio.ui.theme.VividVioletContainer
import java.util.Locale

@Composable
fun HomeScreen(
    engineState: AudioEngineState,
    wavPlaybackState: WavPlaybackState,
    recentInstrumentIds: List<String>,
    recentProjects: List<MidiProjectEntity>,
    pluginCount: Int,
    supportedPluginCount: Int,
    onOpenVirtualKeyboard: () -> Unit,
    onImportPluginClick: () -> Unit,
    onOpenMidiStudio: () -> Unit,
    onOpenArrangement: () -> Unit,
    onOpenMixer: () -> Unit,
    onSelectInstrument: (InstrumentSpec) -> Unit,
    onOpenProject: (MidiProjectEntity) -> Unit,
    onToggleEngine: () -> Unit,
    onRestartEngine: () -> Unit,
    onMasterVolumeChange: (Float) -> Unit,
    onToggleWavPlayPause: () -> Unit,
    onStopWavPlayback: () -> Unit,
    onSeekWavTo: (Long) -> Unit,
    onWavVolumeChange: (Float) -> Unit,
    arrangementProjectCount: Int = 0,
    onOpenProjects: () -> Unit = {},
    onOpenAutoTuneTuner: () -> Unit = {},
    onOpenScreenMode: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    val recentInstruments = recentInstrumentIds.map { BuiltInInstruments.byId(it) }.distinctBy { it.id }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(screenConfig.contentPadding),
        verticalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)
    ) {
        // Brand Hero Banner
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (screenConfig.isCompactHeight) 142.dp else 176.dp)
                    .clip(MaterialTheme.shapes.large)
                    .border(1.dp, StudioBorderStrong, MaterialTheme.shapes.large)
            ) {
                Image(
                    painter = painterResource(id = R.drawable.img_dxr_studio_hero_1796708059645),
                    contentDescription = "DXR Plugin Studio header visual",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(
                                    StudioObsidian.copy(alpha = 0.94f),
                                    StudioObsidian.copy(alpha = 0.72f),
                                    StudioObsidian.copy(alpha = 0.35f)
                                )
                            )
                        )
                )
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_dxr_launcher_artwork_1796708060108),
                                contentDescription = "DXR Plugin Studio emblem",
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .border(1.dp, ElectricBlueBright.copy(alpha = 0.5f), RoundedCornerShape(10.dp)),
                                contentScale = ContentScale.Crop
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "DXR PLUGIN STUDIO",
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "DXR Studios  ·  v0.1.0 Alpha",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ElectricBlueBright,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Surface(
                            onClick = onOpenScreenMode,
                            color = StudioObsidian.copy(alpha = 0.78f),
                            border = BorderStroke(1.dp, ElectricBlueBright.copy(alpha = 0.55f)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.testTag("home_screen_mode_button")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AspectRatio,
                                    contentDescription = "Screen Mode and UI Scaling",
                                    tint = ElectricBlueBright,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = screenConfig.compactBadgeLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ElectricBlueBright,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onOpenVirtualKeyboard,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_virtual_keyboard_button"),
                            colors = ButtonDefaults.buttonColors(containerColor = ElectricBlue)
                        ) {
                            Icon(Icons.Filled.Piano, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Keyboard", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        FilledTonalButton(
                            onClick = onImportPluginClick,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_import_plugin_button"),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = VividVioletContainer,
                                contentColor = VividVioletBright
                            )
                        ) {
                            Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Import Plugin", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        // Audio Engine Telemetry Panel
        item {
            StudioPanel(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.GraphicEq,
                            contentDescription = null,
                            tint = ElectricBlueBright,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Audio Engine", style = MaterialTheme.typography.titleMedium)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        EngineStatusPill(status = engineState.status)
                        Spacer(Modifier.width(4.dp))
                        IconButton(
                            onClick = onToggleEngine,
                            modifier = Modifier.testTag("home_toggle_engine_button")
                        ) {
                            Icon(
                                imageVector = if (engineState.status == AudioEngineStatus.RUNNING) {
                                    Icons.Filled.Pause
                                } else {
                                    Icons.Filled.PlayArrow
                                },
                                contentDescription = if (engineState.status == AudioEngineStatus.RUNNING) {
                                    "Pause audio engine"
                                } else {
                                    "Start audio engine"
                                },
                                tint = ElectricBlueBright
                            )
                        }
                        IconButton(
                            onClick = onRestartEngine,
                            modifier = Modifier.testTag("home_restart_engine_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "Restart audio engine",
                                tint = StudioTextSecondary
                            )
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TelemetryChip(
                        label = "RATE",
                        value = "${engineState.sampleRate / 1000.0} kHz",
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryChip(
                        label = "BUFFER",
                        value = "${engineState.bufferFrames} smp",
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryChip(
                        label = "LATENCY",
                        value = String.format(Locale.US, "%.1f ms", engineState.estimatedLatencyMs),
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryChip(
                        label = "VOICES",
                        value = "${engineState.activeVoices}/12",
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(Modifier.height(12.dp))
                StereoLevelMeter(
                    leftLevel = engineState.peakLeft,
                    rightLevel = engineState.peakRight
                )

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "MASTER",
                        style = MaterialTheme.typography.labelMedium,
                        color = StudioTextSecondary,
                        modifier = Modifier.width(62.dp)
                    )
                    Slider(
                        value = engineState.masterVolume,
                        onValueChange = onMasterVolumeChange,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("home_master_volume_slider"),
                        colors = SliderDefaults.colors(
                            thumbColor = ElectricBlueBright,
                            activeTrackColor = ElectricBlue,
                            inactiveTrackColor = StudioBorderSubtle
                        )
                    )
                    Text(
                        text = "${(engineState.masterVolume * 100).toInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = ElectricBlueBright,
                        modifier = Modifier.width(42.dp)
                    )
                }

                engineState.errorMessage?.let { err ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                Spacer(Modifier.height(10.dp))
                if (screenConfig.useMultiPanelLayout) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onOpenMixer,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_open_mixer_button"),
                            border = BorderStroke(1.dp, VividViolet.copy(alpha = 0.7f)),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                        ) {
                            Icon(Icons.Filled.GraphicEq, contentDescription = null, modifier = Modifier.size(16.dp), tint = VividVioletBright)
                            Spacer(Modifier.width(5.dp))
                            Text("Mixer · EQ", color = VividVioletBright, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = onOpenArrangement,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_open_arrangement_button"),
                            border = BorderStroke(1.dp, ElectricBlue.copy(alpha = 0.7f)),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                        ) {
                            Icon(Icons.Filled.ViewTimeline, contentDescription = null, modifier = Modifier.size(16.dp), tint = ElectricBlueBright)
                            Spacer(Modifier.width(5.dp))
                            Text("Arrangement", color = ElectricBlueBright, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = onOpenProjects,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_open_projects_button"),
                            border = BorderStroke(1.dp, StudioBorderStrong),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                        ) {
                            Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp), tint = ElectricBlueBright)
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = if (arrangementProjectCount > 0) "Projects ($arrangementProjectCount)" else "Projects",
                                color = ElectricBlueBright,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = onOpenAutoTuneTuner,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_open_autotune_tuner_button"),
                            border = BorderStroke(1.dp, VividViolet.copy(alpha = 0.7f)),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                        ) {
                            Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(16.dp), tint = VividVioletBright)
                            Spacer(Modifier.width(5.dp))
                            Text("AutoTune", color = VividVioletBright, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                } else {
                    OutlinedButton(
                        onClick = onOpenMixer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_open_mixer_button"),
                        border = BorderStroke(1.dp, VividViolet.copy(alpha = 0.7f))
                    ) {
                        Icon(Icons.Filled.GraphicEq, contentDescription = null, modifier = Modifier.size(16.dp), tint = VividVioletBright)
                        Spacer(Modifier.width(6.dp))
                        Text("Open Audio Mixer · EQ & WAV Export", color = VividVioletBright, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }

                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onOpenArrangement,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_open_arrangement_button"),
                        border = BorderStroke(1.dp, ElectricBlue.copy(alpha = 0.7f))
                    ) {
                        Icon(Icons.Filled.ViewTimeline, contentDescription = null, modifier = Modifier.size(16.dp), tint = ElectricBlueBright)
                        Spacer(Modifier.width(6.dp))
                        Text("Audio Arrangement · Playlist Timeline", color = ElectricBlueBright, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }

                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onOpenProjects,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_open_projects_button"),
                        border = BorderStroke(1.dp, StudioBorderStrong)
                    ) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp), tint = ElectricBlueBright)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (arrangementProjectCount > 0) {
                                "Arrangement Projects ($arrangementProjectCount) · Save & Browse"
                            } else {
                                "Arrangement Projects · Create & Manage"
                            },
                            color = ElectricBlueBright,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onOpenAutoTuneTuner,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_open_autotune_tuner_button"),
                        border = BorderStroke(1.dp, VividViolet.copy(alpha = 0.7f))
                    ) {
                        Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(16.dp), tint = VividVioletBright)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "DXR Custom AutoTune · Native Pitch Tuner",
                            color = VividVioletBright,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Active WAV AudioTrack Player Deck (visible when a WAV file is loaded/playing/paused/errored)
        if (wavPlaybackState.status != WavPlaybackStatus.IDLE && wavPlaybackState.trackName != null) {
            item {
                WavPlayerDeck(
                    state = wavPlaybackState,
                    onTogglePlayPause = onToggleWavPlayPause,
                    onStop = onStopWavPlayback,
                    onSeekTo = onSeekWavTo,
                    onVolumeChange = onWavVolumeChange
                )
            }
        }

        // Studio Quick Metrics Row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                QuickStatCard(
                    title = "Scanned Files",
                    value = "$pluginCount",
                    subtitle = "$supportedPluginCount WAV playable",
                    icon = Icons.Filled.AudioFile,
                    accentColor = ElectricBlueBright,
                    onClick = onImportPluginClick,
                    modifier = Modifier.weight(1f)
                )
                QuickStatCard(
                    title = "MIDI Studio",
                    value = "${recentProjects.size}",
                    subtitle = "Saved patterns",
                    icon = Icons.Filled.LibraryMusic,
                    accentColor = VividVioletBright,
                    onClick = onOpenMidiStudio,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Recently Used Instruments
        item {
            SectionHeader(
                title = "Recently Used Instruments",
                actionLabel = "All Instruments",
                onAction = onOpenVirtualKeyboard
            )
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(recentInstruments, key = { it.id }) { spec ->
                    Surface(
                        modifier = Modifier
                            .width(172.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .clickable { onSelectInstrument(spec) }
                            .testTag("recent_instrument_${spec.id}"),
                        color = StudioNavyContainer,
                        border = BorderStroke(1.dp, StudioBorderSubtle),
                        shape = MaterialTheme.shapes.medium
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = spec.category.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = VividVioletBright
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = spec.name,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = spec.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = StudioTextSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // Recent Projects
        item {
            SectionHeader(
                title = "Recent MIDI Projects",
                actionLabel = "Open Studio",
                onAction = onOpenMidiStudio
            )
        }

        if (recentProjects.isEmpty()) {
            item {
                StudioPanel(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "No MIDI projects yet. Open MIDI Studio to create a sequence or import a .mid file.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = StudioTextSecondary
                    )
                }
            }
        } else {
            items(recentProjects.take(4), key = { it.id }) { project ->
                val instName = BuiltInInstruments.byId(project.instrumentId).name
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .clickable { onOpenProject(project) }
                        .testTag("recent_project_${project.id}"),
                    color = StudioNavyContainer,
                    border = BorderStroke(1.dp, StudioBorderSubtle),
                    shape = MaterialTheme.shapes.medium
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = project.name,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "$instName  ·  ${project.bpm} BPM  ·  ${project.stepCount} steps",
                                style = MaterialTheme.typography.labelMedium,
                                color = StudioTextSecondary
                            )
                        }
                        OutlinedButton(
                            onClick = { onOpenProject(project) },
                            border = BorderStroke(1.dp, ElectricBlue.copy(alpha = 0.6f))
                        ) {
                            Text("Open", color = ElectricBlueBright)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryChip(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(StudioObsidian)
            .border(1.dp, StudioBorderSubtle, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary)
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
    }
}

@Composable
private fun QuickStatCard(
    title: String,
    value: String,
    subtitle: String,
    icon: ImageVector,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick),
        color = StudioNavyContainer,
        border = BorderStroke(1.dp, StudioBorderSubtle),
        shape = MaterialTheme.shapes.medium
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(ElectricBlueContainer.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accentColor, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(text = value, style = MaterialTheme.typography.headlineSmall)
                Text(text = title, style = MaterialTheme.typography.labelLarge)
                Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, actionLabel: String, onAction: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = title, style = MaterialTheme.typography.titleMedium)
        Text(
            text = actionLabel,
            style = MaterialTheme.typography.labelLarge,
            color = ElectricBlueBright,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onAction)
                .padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
