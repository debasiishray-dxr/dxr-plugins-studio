package studio.dxr.pluginstudio.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Loop
import androidx.compose.material.icons.filled.Piano
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.ViewTimeline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.data.MidiProjectEntity
import studio.dxr.pluginstudio.midi.MidiWorkspaceState
import studio.dxr.pluginstudio.model.AudioEngineState
import studio.dxr.pluginstudio.model.AudioEngineStatus
import studio.dxr.pluginstudio.model.MidiDeviceUiInfo
import studio.dxr.pluginstudio.model.MidiNoteUtils
import studio.dxr.pluginstudio.model.MidiQuantization
import studio.dxr.pluginstudio.model.VelocityMode
import studio.dxr.pluginstudio.ui.components.PianoRollView
import studio.dxr.pluginstudio.ui.components.VirtualPianoKeyboard
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.StatusSupported
import studio.dxr.pluginstudio.ui.theme.StatusUnsupported
import studio.dxr.pluginstudio.ui.theme.StatusUnverified
import studio.dxr.pluginstudio.ui.theme.StudioBorderStrong
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyContainer
import studio.dxr.pluginstudio.ui.theme.StudioNavyDeep
import studio.dxr.pluginstudio.ui.theme.StudioNavySurface
import studio.dxr.pluginstudio.ui.theme.StudioObsidian
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import studio.dxr.pluginstudio.ui.theme.VividVioletContainer

@Composable
fun MidiStudioScreen(
    midiState: MidiWorkspaceState,
    engineState: AudioEngineState,
    activeInstrumentName: String,
    projects: List<MidiProjectEntity>,
    activeNotes: Set<Int>,
    midiSupported: Boolean,
    midiDevices: List<MidiDeviceUiInfo>,
    lastMidiActivity: String?,
    showKeyLabels: Boolean,
    onTogglePlay: () -> Unit,
    onToggleLoop: () -> Unit,
    onToggleRecord: () -> Unit,
    onToggleMetronome: () -> Unit,
    onBpmChange: (Int) -> Unit,
    onQuantizationChange: (MidiQuantization) -> Unit,
    onQuantizeAll: () -> Unit,
    onStepCountChange: (Int) -> Unit,
    onRollOctaveShift: (Int) -> Unit,
    onKeyboardOctaveCountChange: (Int) -> Unit,
    onVelocityModeChange: (VelocityMode) -> Unit,
    onFixedVelocityChange: (Int) -> Unit,
    onPlaceOrSelectNote: (midiNote: Int, step: Int) -> Unit,
    onSelectNote: (String) -> Unit,
    onMoveNote: (noteId: String, targetMidiNote: Int, targetStartStep: Int) -> Unit,
    onResizeNote: (noteId: String, targetDurationSteps: Int) -> Unit,
    onNudgeSelectedNote: (deltaStep: Int, deltaPitch: Int) -> Unit,
    onVelocityChange: (Int) -> Unit,
    onDurationChange: (Int) -> Unit,
    onDeleteSelectedNote: () -> Unit,
    onClearAll: () -> Unit,
    onSaveProject: () -> Unit,
    onCreateProject: (String) -> Unit,
    onLoadProject: (MidiProjectEntity) -> Unit,
    onImportMidiClick: () -> Unit,
    onExportMidiClick: () -> Unit,
    onRefreshMidiDevices: () -> Unit,
    onToggleAudioEngine: () -> Unit,
    onKeyboardNoteOn: (Int, Int) -> Unit,
    onKeyboardNoteOff: (Int) -> Unit,
    onAuditionPitch: (Int) -> Unit = {},
    onOpenArrangement: () -> Unit = {},
    onOpenScreenMode: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    var showProjectDialog by remember { mutableStateOf(false) }
    var showNewProjectDialog by remember { mutableStateOf(false) }
    var showDevicesDialog by remember { mutableStateOf(false) }
    var showTempoDialog by remember { mutableStateOf(false) }
    var quantizeMenuExpanded by remember { mutableStateOf(false) }
    var stepCountMenuExpanded by remember { mutableStateOf(false) }
    var showPerformanceKeyboard by rememberSaveable { mutableStateOf(true) }

    val selectedNote = midiState.notes.firstOrNull { it.id == midiState.selectedNoteId }
    val connectedDeviceCount = midiDevices.count { it.isConnected }
    val audioEngineActive = engineState.status == AudioEngineStatus.RUNNING

    Column(modifier = modifier.fillMaxSize()) {
        val headerIconBtnSize = screenConfig.scaledDp(38f, minDp = 32f, maxDp = 48f)
        val compactBarIconBtnSize = screenConfig.scaledDp(34f, minDp = 30f, maxDp = 44f)

        // In portrait / tall screens show full Project Header; in short-height landscape collapse
        // project + transport + routing into ONE sleek horizontally scrollable strip so Piano Roll
        // always receives abundant vertical space.
        if (!screenConfig.isCompactHeight) {
            // Project + MIDI File (.mid) I/O Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(StudioNavySurface)
                    .padding(horizontal = screenConfig.toolbarHorizontalPadding, vertical = screenConfig.toolbarVerticalPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showProjectDialog = true }
                        .padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding)
                ) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = "Switch project", tint = ElectricBlueBright, modifier = Modifier.size(screenConfig.iconSize))
                    Spacer(Modifier.width(screenConfig.controlSpacing))
                    Column {
                        Text(
                            text = midiState.projectName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = midiState.lastEventSummary,
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onOpenScreenMode,
                        modifier = Modifier.size(headerIconBtnSize).testTag("midi_screen_mode_button")
                    ) {
                        Icon(Icons.Filled.AspectRatio, contentDescription = "Screen Mode & UI Scaling", tint = VividVioletBright, modifier = Modifier.size(screenConfig.iconSize))
                    }
                    IconButton(
                        onClick = onOpenArrangement,
                        modifier = Modifier.size(headerIconBtnSize).testTag("midi_open_arrangement_button")
                    ) {
                        Icon(Icons.Filled.ViewTimeline, contentDescription = "Open Audio Arrangement timeline", tint = ElectricBlueBright, modifier = Modifier.size(screenConfig.iconSize))
                    }
                    IconButton(
                        onClick = onSaveProject,
                        modifier = Modifier.size(headerIconBtnSize).testTag("midi_save_project_button")
                    ) {
                        Icon(Icons.Filled.Save, contentDescription = "Save MIDI project", tint = ElectricBlueBright, modifier = Modifier.size(screenConfig.iconSize))
                    }
                    IconButton(
                        onClick = onImportMidiClick,
                        modifier = Modifier.size(headerIconBtnSize).testTag("midi_import_button")
                    ) {
                        Icon(Icons.Filled.FileUpload, contentDescription = "Import .mid file", tint = VividVioletBright, modifier = Modifier.size(screenConfig.iconSize))
                    }
                    IconButton(
                        onClick = onExportMidiClick,
                        modifier = Modifier.size(headerIconBtnSize).testTag("midi_export_button")
                    ) {
                        Icon(Icons.Filled.FileDownload, contentDescription = "Export .mid file", tint = StatusSupported, modifier = Modifier.size(screenConfig.iconSize))
                    }
                    IconButton(
                        onClick = onClearAll,
                        modifier = Modifier.size(headerIconBtnSize).testTag("midi_clear_button")
                    ) {
                        Icon(Icons.Filled.ClearAll, contentDescription = "Clear all MIDI notes", tint = StudioTextSecondary, modifier = Modifier.size(screenConfig.iconSize))
                    }
                }
            }
        }

        // Transport, Tempo, Quantization & Step Controls (unified single bar in compact landscape)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(StudioNavyDeep)
                .border(1.dp, StudioBorderSubtle)
                .padding(horizontal = screenConfig.toolbarHorizontalPadding, vertical = screenConfig.toolbarVerticalPadding)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing)
        ) {
            if (screenConfig.isCompactHeight) {
                // Compact Project Switcher Pill inline in landscape
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .clickable { showProjectDialog = true }
                        .testTag("midi_compact_project_button"),
                    color = StudioNavyContainer,
                    border = BorderStroke(1.dp, ElectricBlue.copy(alpha = 0.45f)),
                    shape = RoundedCornerShape(7.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = "Switch project", tint = ElectricBlueBright, modifier = Modifier.size(screenConfig.smallIconSize))
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = midiState.projectName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Button(
                onClick = onTogglePlay,
                contentPadding = PaddingValues(
                    horizontal = screenConfig.scaledDp(10f, minDp = 7f, maxDp = 15f),
                    vertical = screenConfig.chipVerticalPadding
                ),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (midiState.isPlaying) StatusUnsupported else ElectricBlue
                ),
                modifier = Modifier
                    .heightIn(min = screenConfig.scaledDp(32f, minDp = 26f, maxDp = 42f))
                    .testTag("midi_play_stop_button")
            ) {
                Icon(
                    imageVector = if (midiState.isPlaying) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                    contentDescription = if (midiState.isPlaying) "Stop playback" else "Play sequence",
                    modifier = Modifier.size(screenConfig.smallIconSize + 2.dp)
                )
                Spacer(Modifier.width(3.dp))
                Text(if (midiState.isPlaying) "Stop" else "Play", style = MaterialTheme.typography.labelSmall)
            }

            TransportToggleChip(
                active = midiState.isRecording,
                activeColor = StatusUnsupported,
                icon = Icons.Filled.FiberManualRecord,
                label = "REC",
                onClick = onToggleRecord,
                testTag = "midi_record_toggle"
            )

            TransportToggleChip(
                active = midiState.isLooping,
                activeColor = ElectricBlueBright,
                icon = Icons.Filled.Loop,
                label = "LOOP",
                onClick = onToggleLoop,
                testTag = "midi_loop_toggle"
            )

            TransportToggleChip(
                active = midiState.metronomeEnabled,
                activeColor = VividVioletBright,
                icon = Icons.Filled.Timer,
                label = "CLICK",
                onClick = onToggleMetronome,
                testTag = "midi_metronome_toggle"
            )

            // BPM Control (stepper + tap for slider dialog)
            val bpmBtnSize = screenConfig.scaledDp(28f, minDp = 24f, maxDp = 38f)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(StudioNavyContainer)
                    .border(1.dp, StudioBorderSubtle, RoundedCornerShape(7.dp))
                    .padding(horizontal = 1.dp)
            ) {
                IconButton(
                    onClick = { onBpmChange(midiState.bpm - 5) },
                    modifier = Modifier
                        .size(bpmBtnSize)
                        .testTag("midi_bpm_down")
                ) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Decrease BPM", modifier = Modifier.size(screenConfig.smallIconSize + 2.dp))
                }
                Text(
                    text = "${midiState.bpm} BPM",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricBlueBright,
                    modifier = Modifier
                        .clickable { showTempoDialog = true }
                        .padding(horizontal = 3.dp, vertical = screenConfig.chipVerticalPadding)
                )
                IconButton(
                    onClick = { onBpmChange(midiState.bpm + 5) },
                    modifier = Modifier
                        .size(bpmBtnSize)
                        .testTag("midi_bpm_up")
                ) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Increase BPM", modifier = Modifier.size(screenConfig.smallIconSize + 2.dp))
                }
            }

            // Quantization Grid Dropdown + Quantize Now Button
            Box {
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .clickable { quantizeMenuExpanded = true }
                        .testTag("midi_quantize_selector"),
                    color = StudioNavyContainer,
                    border = BorderStroke(1.dp, VividViolet.copy(alpha = 0.6f)),
                    shape = RoundedCornerShape(7.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.GridOn, contentDescription = "Quantization grid", tint = VividVioletBright, modifier = Modifier.size(screenConfig.smallIconSize))
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = "Q ${midiState.quantization.label}",
                            style = MaterialTheme.typography.labelSmall,
                            color = VividVioletBright
                        )
                    }
                }
                DropdownMenu(
                    expanded = quantizeMenuExpanded,
                    onDismissRequest = { quantizeMenuExpanded = false },
                    containerColor = StudioNavyContainer
                ) {
                    MidiQuantization.entries.forEach { q ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Snap ${q.label} (${q.stepDivision} step${if (q.stepDivision > 1) "s" else ""})",
                                    color = if (q == midiState.quantization) VividVioletBright else MaterialTheme.colorScheme.onSurface
                                )
                            },
                            onClick = {
                                onQuantizationChange(q)
                                quantizeMenuExpanded = false
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Quantize All Notes Now", color = ElectricBlueBright) },
                        onClick = {
                            onQuantizeAll()
                            quantizeMenuExpanded = false
                        }
                    )
                }
            }

            // Step Count Selector (16 / 32 / 64 / 128 steps — supports 1 to 8 bars)
            Box {
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .clickable { stepCountMenuExpanded = true }
                        .testTag("midi_steps_toggle"),
                    color = StudioNavyContainer,
                    border = BorderStroke(1.dp, StudioBorderSubtle),
                    shape = RoundedCornerShape(7.dp)
                ) {
                    Text(
                        text = "${midiState.stepCount} STEPS",
                        style = MaterialTheme.typography.labelSmall,
                        color = ElectricBlueBright,
                        modifier = Modifier.padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding)
                    )
                }
                DropdownMenu(
                    expanded = stepCountMenuExpanded,
                    onDismissRequest = { stepCountMenuExpanded = false },
                    containerColor = StudioNavyContainer
                ) {
                    listOf(16 to "1 Bar", 32 to "2 Bars", 64 to "4 Bars", 128 to "8 Bars").forEach { (steps, bars) ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "$steps Steps ($bars)",
                                    color = if (midiState.stepCount == steps) ElectricBlueBright else MaterialTheme.colorScheme.onSurface
                                )
                            },
                            onClick = {
                                onStepCountChange(steps)
                                stepCountMenuExpanded = false
                            },
                            modifier = Modifier.testTag("midi_steps_option_$steps")
                        )
                    }
                }
            }

            // Toggle Playable Bottom Keyboard Dock (always accessible, defaults visible)
            TransportToggleChip(
                active = showPerformanceKeyboard,
                activeColor = ElectricBlueBright,
                icon = Icons.Filled.Piano,
                label = if (showPerformanceKeyboard) "KEYS" else "KEYS OFF",
                onClick = { showPerformanceKeyboard = !showPerformanceKeyboard },
                testTag = "midi_toggle_keyboard_button"
            )

            if (screenConfig.isCompactHeight) {
                // Inline Audio Routing, MIDI Devices, File I/O & Screen Mode in landscape
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .clickable(onClick = onToggleAudioEngine)
                        .testTag("midi_audio_routing_pill"),
                    color = if (audioEngineActive) StudioNavyContainer else StatusUnsupported.copy(alpha = 0.16f),
                    border = BorderStroke(
                        1.dp,
                        if (audioEngineActive) StatusSupported.copy(alpha = 0.45f) else StatusUnsupported.copy(alpha = 0.5f)
                    ),
                    shape = RoundedCornerShape(7.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.GraphicEq,
                            contentDescription = "Audio instrument output status",
                            tint = if (audioEngineActive) StatusSupported else StatusUnsupported,
                            modifier = Modifier.size(screenConfig.smallIconSize)
                        )
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = if (audioEngineActive) activeInstrumentName else "No Audio",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (audioEngineActive) StatusSupported else StatusUnsupported,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                IconButton(
                    onClick = { showDevicesDialog = true },
                    modifier = Modifier.size(compactBarIconBtnSize).testTag("midi_devices_status_button")
                ) {
                    Icon(
                        Icons.Filled.Usb,
                        contentDescription = "MIDI input devices",
                        tint = if (connectedDeviceCount > 0) StatusSupported else StudioTextSecondary,
                        modifier = Modifier.size(screenConfig.iconSize)
                    )
                }
                IconButton(
                    onClick = onOpenArrangement,
                    modifier = Modifier.size(compactBarIconBtnSize).testTag("midi_open_arrangement_button")
                ) {
                    Icon(Icons.Filled.ViewTimeline, contentDescription = "Open Audio Arrangement timeline", tint = ElectricBlueBright, modifier = Modifier.size(screenConfig.iconSize))
                }
                IconButton(
                    onClick = onSaveProject,
                    modifier = Modifier.size(compactBarIconBtnSize).testTag("midi_save_project_button")
                ) {
                    Icon(Icons.Filled.Save, contentDescription = "Save MIDI project", tint = ElectricBlueBright, modifier = Modifier.size(screenConfig.iconSize))
                }
                IconButton(
                    onClick = onImportMidiClick,
                    modifier = Modifier.size(compactBarIconBtnSize).testTag("midi_import_button")
                ) {
                    Icon(Icons.Filled.FileUpload, contentDescription = "Import .mid file", tint = VividVioletBright, modifier = Modifier.size(screenConfig.iconSize))
                }
                IconButton(
                    onClick = onExportMidiClick,
                    modifier = Modifier.size(compactBarIconBtnSize).testTag("midi_export_button")
                ) {
                    Icon(Icons.Filled.FileDownload, contentDescription = "Export .mid file", tint = StatusSupported, modifier = Modifier.size(screenConfig.iconSize))
                }
                IconButton(
                    onClick = onClearAll,
                    modifier = Modifier.size(compactBarIconBtnSize).testTag("midi_clear_button")
                ) {
                    Icon(Icons.Filled.ClearAll, contentDescription = "Clear all MIDI notes", tint = StudioTextSecondary, modifier = Modifier.size(screenConfig.iconSize))
                }
                IconButton(
                    onClick = onOpenScreenMode,
                    modifier = Modifier.size(compactBarIconBtnSize).testTag("midi_screen_mode_button")
                ) {
                    Icon(Icons.Filled.AspectRatio, contentDescription = "Screen Mode & UI Scaling", tint = VividVioletBright, modifier = Modifier.size(screenConfig.iconSize))
                }
            }
        }

        // Honest Audio Routing + Real External USB/BT MIDI Device Status Strip (portrait / tall viewports)
        if (!screenConfig.isCompactHeight) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(StudioObsidian)
                    .padding(horizontal = screenConfig.toolbarHorizontalPadding, vertical = screenConfig.toolbarVerticalPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Real External MIDI Hardware Status Chip
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { showDevicesDialog = true }
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                        .testTag("midi_devices_status_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Usb,
                        contentDescription = "MIDI input devices",
                        tint = if (connectedDeviceCount > 0) StatusSupported else StudioTextSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    val deviceText = when {
                        !midiSupported -> "Android MIDI API unavailable"
                        connectedDeviceCount > 0 -> "MIDI In: ${midiDevices.first { it.isConnected }.name} ($connectedDeviceCount)"
                        midiDevices.isNotEmpty() -> "${midiDevices.size} MIDI device(s) detected"
                        else -> "External USB/BT MIDI: None connected"
                    }
                    Text(
                        text = deviceText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (connectedDeviceCount > 0) StatusSupported else StudioTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Honest Sound Engine Routing Indicator (never claims sound when engine is off)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onToggleAudioEngine)
                        .background(if (audioEngineActive) StudioNavyContainer else StatusUnsupported.copy(alpha = 0.16f))
                        .border(
                            1.dp,
                            if (audioEngineActive) StatusSupported.copy(alpha = 0.45f) else StatusUnsupported.copy(alpha = 0.5f),
                            RoundedCornerShape(6.dp)
                        )
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                        .testTag("midi_audio_routing_pill")
                ) {
                    Icon(
                        imageVector = Icons.Filled.GraphicEq,
                        contentDescription = "Audio instrument output status",
                        tint = if (audioEngineActive) StatusSupported else StatusUnsupported,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (audioEngineActive) activeInstrumentName else "No Audio (${engineState.status.displayName})",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (audioEngineActive) StatusSupported else StatusUnsupported,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // FL Studio-Style Zoomable, Pannable & Resizable Piano Roll (always guaranteed space)
        PianoRollView(
            notes = midiState.notes,
            selectedNoteId = midiState.selectedNoteId,
            stepCount = midiState.stepCount,
            baseOctave = midiState.rollBaseOctave,
            currentStep = midiState.currentStep,
            isRecording = midiState.isRecording,
            stepRecordCursor = midiState.stepRecordCursor,
            onPlaceOrSelectNote = onPlaceOrSelectNote,
            onSelectNote = onSelectNote,
            onMoveNote = onMoveNote,
            onResizeNote = onResizeNote,
            activeNotes = activeNotes,
            onAuditionPitch = onAuditionPitch,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 124.dp)
        )

        // Selected Note Precision Inspector (always shown when a note is selected; hint hidden in short landscape to maximize grid space)
        if (selectedNote != null || !screenConfig.isCompactHeight) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = StudioNavySurface,
                border = BorderStroke(1.dp, StudioBorderSubtle)
            ) {
                if (selectedNote != null) {
                    val inspectorBtnSize = screenConfig.scaledDp(28f, minDp = 24f, maxDp = 36f)
                    Column(modifier = Modifier.padding(horizontal = screenConfig.toolbarHorizontalPadding, vertical = screenConfig.toolbarVerticalPadding)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing)
                        ) {
                            Text(
                                text = "${MidiNoteUtils.noteName(selectedNote.midiNote)} @${selectedNote.startStep + 1}",
                                style = MaterialTheme.typography.labelMedium,
                                color = VividVioletBright
                            )
                            Text("VEL", style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary)
                            Slider(
                                value = selectedNote.velocity.toFloat(),
                                onValueChange = { onVelocityChange(it.toInt()) },
                                valueRange = 1f..127f,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(screenConfig.scaledDp(24f, minDp = 18f, maxDp = 32f))
                                    .testTag("midi_velocity_slider"),
                                colors = SliderDefaults.colors(
                                    thumbColor = VividVioletBright,
                                    activeTrackColor = VividViolet,
                                    inactiveTrackColor = StudioBorderSubtle
                                )
                            )
                            Text(
                                text = "${selectedNote.velocity}",
                                style = MaterialTheme.typography.labelSmall,
                                color = ElectricBlueBright,
                                modifier = Modifier.width(24.dp)
                            )
                            // Precision duration resize stepper
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable {
                                        val maxDuration = (midiState.stepCount - selectedNote.startStep).coerceIn(1, 16)
                                        val next = if (selectedNote.durationSteps >= maxDuration) 1 else selectedNote.durationSteps + 1
                                        onDurationChange(next)
                                    }
                                    .testTag("midi_duration_button"),
                                color = StudioNavyContainer,
                                border = BorderStroke(1.dp, StudioBorderStrong)
                            ) {
                                Text(
                                    text = "LEN ${selectedNote.durationSteps}",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding)
                                )
                            }
                            IconButton(
                                onClick = { onNudgeSelectedNote(0, 1) },
                                modifier = Modifier.size(inspectorBtnSize)
                            ) {
                                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Move note up 1 semitone", modifier = Modifier.size(screenConfig.smallIconSize + 1.dp))
                            }
                            IconButton(
                                onClick = { onNudgeSelectedNote(0, -1) },
                                modifier = Modifier.size(inspectorBtnSize)
                            ) {
                                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Move note down 1 semitone", modifier = Modifier.size(screenConfig.smallIconSize + 1.dp))
                            }
                            IconButton(
                                onClick = onDeleteSelectedNote,
                                modifier = Modifier.size(inspectorBtnSize)
                            ) {
                                Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete selected note", tint = StatusUnsupported, modifier = Modifier.size(screenConfig.smallIconSize + 2.dp))
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = screenConfig.toolbarHorizontalPadding, vertical = screenConfig.toolbarVerticalPadding),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Tap to add · Pinch H/V to zoom · 2-finger pan · Drag note/edge to edit",
                            style = MaterialTheme.typography.bodySmall,
                            color = StudioTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(screenConfig.controlSpacing))
                        Text(
                            text = "${midiState.notes.size} notes",
                            style = MaterialTheme.typography.labelSmall,
                            color = ElectricBlueBright
                        )
                    }
                }
            }
        }

        // Responsive 2-to-5 Octave Velocity-Sensitive Piano Keyboard (adaptive height in landscape, never crushes Piano Roll)
        if (showPerformanceKeyboard) {
            VirtualPianoKeyboard(
                baseOctave = midiState.rollBaseOctave,
                activeNotes = activeNotes,
                showLabels = showKeyLabels,
                onNoteOn = onKeyboardNoteOn,
                onNoteOff = onKeyboardNoteOff,
                onOctaveShift = onRollOctaveShift,
                keyHeight = screenConfig.midiKeyboardHeight,
                octaveCount = midiState.keyboardOctaveCount,
                onOctaveCountChange = onKeyboardOctaveCountChange,
                velocityMode = midiState.velocityMode,
                fixedVelocity = midiState.fixedVelocity,
                onVelocityModeChange = onVelocityModeChange,
                onFixedVelocityChange = onFixedVelocityChange,
                compactHeader = screenConfig.isCompactHeight,
                modifier = Modifier.padding(
                    horizontal = if (screenConfig.isCompactHeight) 4.dp else 8.dp,
                    vertical = if (screenConfig.isCompactHeight) 2.dp else 6.dp
                )
            )
        }
    }

    // External Hardware MIDI Devices Inspector Dialog (Actual Android MidiManager status only)
    if (showDevicesDialog) {
        AlertDialog(
            onDismissRequest = { showDevicesDialog = false },
            containerColor = StudioNavyContainer,
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("MIDI Input Devices", style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = onRefreshMidiDevices) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Rescan MIDI devices", tint = ElectricBlueBright)
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = if (midiSupported) {
                            "Android MIDI Service active. Connect a class-compliant USB-OTG or Bluetooth MIDI keyboard to send real-time notes."
                        } else {
                            "This Android device does not expose android.software.midi hardware support."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioTextSecondary
                    )
                    lastMidiActivity?.let { msg ->
                        Text(
                            text = "Last message: $msg",
                            style = MaterialTheme.typography.labelSmall,
                            color = ElectricBlueBright
                        )
                    }
                    if (midiDevices.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(StudioObsidian)
                                .border(1.dp, StudioBorderSubtle, RoundedCornerShape(10.dp))
                                .padding(12.dp)
                        ) {
                            Text(
                                text = "No external USB or Bluetooth MIDI devices are currently connected.",
                                style = MaterialTheme.typography.bodySmall,
                                color = StudioTextSecondary
                            )
                        }
                    } else {
                        midiDevices.forEach { dev ->
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                color = StudioObsidian,
                                border = BorderStroke(
                                    1.dp,
                                    if (dev.isConnected) StatusSupported.copy(alpha = 0.5f) else StudioBorderSubtle
                                ),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(dev.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                        Text(
                                            text = dev.transportType,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ElectricBlueBright
                                        )
                                    }
                                    Text(
                                        text = "${dev.manufacturer} · In:${dev.inputPortCount} Out:${dev.outputPortCount}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = StudioTextSecondary
                                    )
                                    Spacer(Modifier.height(3.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(if (dev.isConnected) StatusSupported else StatusUnverified)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = dev.connectionStatus,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (dev.isConnected) StatusSupported else StatusUnverified
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showDevicesDialog = false }) { Text("Close", color = ElectricBlueBright) }
            }
        )
    }

    // Fine Tempo Slider Dialog
    if (showTempoDialog) {
        AlertDialog(
            onDismissRequest = { showTempoDialog = false },
            containerColor = StudioNavyContainer,
            title = { Text("Tempo · ${midiState.bpm} BPM") },
            text = {
                Column {
                    Slider(
                        value = midiState.bpm.toFloat(),
                        onValueChange = { onBpmChange(it.toInt()) },
                        valueRange = 40f..240f,
                        colors = SliderDefaults.colors(
                            thumbColor = ElectricBlueBright,
                            activeTrackColor = ElectricBlue,
                            inactiveTrackColor = StudioBorderSubtle
                        )
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("40 BPM", style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary)
                        Text("120 BPM", style = MaterialTheme.typography.labelSmall, color = ElectricBlueBright)
                        Text("240 BPM", style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showTempoDialog = false }) { Text("Done", color = ElectricBlueBright) }
            }
        )
    }

    if (showProjectDialog) {
        AlertDialog(
            onDismissRequest = { showProjectDialog = false },
            containerColor = StudioNavyContainer,
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("MIDI Projects")
                    TextButton(onClick = {
                        showProjectDialog = false
                        showNewProjectDialog = true
                    }) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("New")
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    projects.forEach { proj ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    onLoadProject(proj)
                                    showProjectDialog = false
                                },
                            color = if (proj.id == midiState.currentProjectId) ElectricBlueContainer else StudioNavySurface,
                            border = BorderStroke(1.dp, StudioBorderSubtle)
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(proj.name, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "${proj.bpm} BPM · ${proj.stepCount} steps",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StudioTextSecondary
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showProjectDialog = false }) { Text("Close") }
            }
        )
    }

    if (showNewProjectDialog) {
        var newName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewProjectDialog = false },
            containerColor = StudioNavyContainer,
            title = { Text("New MIDI Project") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Project Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onCreateProject(newName)
                        showNewProjectDialog = false
                    },
                    enabled = newName.isNotBlank()
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showNewProjectDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun TransportToggleChip(
    active: Boolean,
    activeColor: Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    testTag: String
) {
    val screenConfig = LocalStudioScreenConfig.current
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
        color = if (active) activeColor.copy(alpha = 0.22f) else StudioNavyContainer,
        border = BorderStroke(1.dp, if (active) activeColor else StudioBorderSubtle),
        shape = RoundedCornerShape(7.dp)
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = screenConfig.chipHorizontalPadding,
                vertical = screenConfig.chipVerticalPadding
            ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (active) activeColor else StudioTextSecondary,
                modifier = Modifier.size(screenConfig.smallIconSize)
            )
            Spacer(Modifier.width(3.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (active) activeColor else StudioTextSecondary
            )
        }
    }
}
