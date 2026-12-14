package studio.dxr.pluginstudio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import studio.dxr.pluginstudio.arrangement.ArrangementExportPlan
import studio.dxr.pluginstudio.arrangement.ArrangementExportProgress
import studio.dxr.pluginstudio.arrangement.ArrangementExportRangeMode
import studio.dxr.pluginstudio.arrangement.ArrangementExportResult
import studio.dxr.pluginstudio.arrangement.ArrangementExportSettings
import studio.dxr.pluginstudio.arrangement.ArrangementExportTrackOption
import studio.dxr.pluginstudio.audio.encoder.DxrExportAudioFormat
import studio.dxr.pluginstudio.audio.encoder.DxrExportChannelLayout
import studio.dxr.pluginstudio.model.ArrangementTimelineMath
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.StatusSupported
import studio.dxr.pluginstudio.ui.theme.StatusSupportedBg
import studio.dxr.pluginstudio.ui.theme.StatusUnsupported
import studio.dxr.pluginstudio.ui.theme.StatusUnsupportedBg
import studio.dxr.pluginstudio.ui.theme.StatusUnverified
import studio.dxr.pluginstudio.ui.theme.StatusUnverifiedBg
import studio.dxr.pluginstudio.ui.theme.StudioBorderStrong
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyContainer
import studio.dxr.pluginstudio.ui.theme.StudioNavyDeep
import studio.dxr.pluginstudio.ui.theme.StudioNavyElevated
import studio.dxr.pluginstudio.ui.theme.StudioNavySurface
import studio.dxr.pluginstudio.ui.theme.StudioObsidian
import studio.dxr.pluginstudio.ui.theme.StudioTextMuted
import studio.dxr.pluginstudio.ui.theme.StudioTextPrimary
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import studio.dxr.pluginstudio.ui.theme.VividVioletContainer
import java.util.Locale

/**
 * Independent UI state for Selected Arrangement Tracks Export.
 * Selection in [selectedTrackIds] is strictly independent of the Arrangement timeline's
 * active editing selection so exporting never mutates live workspace state.
 */
data class ArrangementSelectedExportUiState(
    val isDialogOpen: Boolean = false,
    val selectedTrackIds: Set<String> = emptySet(),
    val settings: ArrangementExportSettings = ArrangementExportSettings(),
    val isExporting: Boolean = false,
    val progress: ArrangementExportProgress? = null,
    val lastResult: ArrangementExportResult? = null,
    val errorMessage: String? = null,
    val wasCancelled: Boolean = false
)

@Composable
fun ArrangementSelectedExportDialog(
    uiState: ArrangementSelectedExportUiState,
    plan: ArrangementExportPlan,
    onDismiss: () -> Unit,
    onToggleTrack: (String) -> Unit,
    onSelectAll: () -> Unit,
    onDeselectAll: () -> Unit,
    onUpdateSettings: ((ArrangementExportSettings) -> ArrangementExportSettings) -> Unit,
    onStartExport: () -> Unit,
    onCancelExport: () -> Unit
) {
    Dialog(
        onDismissRequest = { if (!uiState.isExporting) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !uiState.isExporting,
            dismissOnClickOutside = !uiState.isExporting
        )
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .widthIn(max = 580.dp)
                .testTag("export_selected_tracks_dialog"),
            color = StudioNavySurface,
            border = BorderStroke(1.dp, StudioBorderStrong),
            shape = RoundedCornerShape(16.dp),
            tonalElevation = 6.dp
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(StudioNavyDeep)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(ElectricBlueContainer)
                                .border(1.dp, ElectricBlue.copy(alpha = 0.5f), RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Download,
                                contentDescription = null,
                                tint = ElectricBlueBright,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "Export Selected Audio Tracks",
                                style = MaterialTheme.typography.titleMedium,
                                color = StudioTextPrimary,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Mix selected arrangement audio tracks into one combined file",
                                style = MaterialTheme.typography.bodySmall,
                                color = StudioTextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(
                        onClick = { if (!uiState.isExporting) onDismiss() },
                        enabled = !uiState.isExporting,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("export_dialog_close")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Close export dialog",
                            tint = if (uiState.isExporting) StudioTextMuted else StudioTextSecondary
                        )
                    }
                }

                HorizontalDivider(color = StudioBorderSubtle)

                // Scrollable Body
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = 520.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // 1. Track Selection Checklist
                    ExportSectionHeader(
                        title = "1. Arrangement Audio Tracks",
                        trailing = {
                            Surface(
                                color = ElectricBlueContainer,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, ElectricBlue.copy(alpha = 0.4f))
                            ) {
                                Text(
                                    text = "${plan.selectedTrackCount} / ${plan.eligibleTracks.size} selected",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ElectricBlueBright,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                        .testTag("export_selected_count_badge")
                                )
                            }
                        }
                    )

                    if (plan.eligibleTracks.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onSelectAll,
                                enabled = !uiState.isExporting && plan.selectedTrackCount < plan.eligibleTracks.size,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("export_select_all_button"),
                                border = BorderStroke(1.dp, StudioBorderStrong)
                            ) {
                                Text("Select All", color = ElectricBlueBright, style = MaterialTheme.typography.labelMedium)
                            }
                            OutlinedButton(
                                onClick = onDeselectAll,
                                enabled = !uiState.isExporting && plan.selectedTrackCount > 0,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("export_deselect_all_button"),
                                border = BorderStroke(1.dp, StudioBorderStrong)
                            ) {
                                Text("Deselect All", color = StudioTextSecondary, style = MaterialTheme.typography.labelMedium)
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            plan.eligibleTracks.forEach { option ->
                                ExportTrackRow(
                                    option = option,
                                    checked = option.trackId in plan.selectedTrackIds,
                                    enabled = !uiState.isExporting,
                                    onToggle = { onToggleTrack(option.trackId) }
                                )
                            }
                        }
                    } else {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = StudioObsidian,
                            border = BorderStroke(1.dp, StudioBorderSubtle),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AudioFile,
                                    contentDescription = null,
                                    tint = StudioTextMuted,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = "No arrangement audio tracks contain playable WAV, MP3, or FLAC clips. Import audio clips into the Arrangement first.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = StudioTextSecondary
                                )
                            }
                        }
                    }

                    Text(
                        text = buildString {
                            append("Only checked Arrangement audio tracks are rendered. Unselected tracks, MIDI sequences, Sampler, metronome, and live mic are excluded.")
                            if (plan.excludedEmptyTrackCount > 0) {
                                append(" (${plan.excludedEmptyTrackCount} empty track(s) hidden.)")
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioTextMuted
                    )

                    HorizontalDivider(color = StudioBorderSubtle)

                    // 2. Export Range Selector
                    ExportSectionHeader(title = "2. Export Timeline Range")

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ArrangementExportRangeMode.entries.forEach { mode ->
                            val selected = uiState.settings.rangeMode == mode
                            val tag = if (mode == ArrangementExportRangeMode.SELECTED_CLIPS) {
                                "export_range_selected_clips"
                            } else {
                                "export_range_entire_arrangement"
                            }
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = !uiState.isExporting) {
                                        onUpdateSettings { it.copy(rangeMode = mode) }
                                    }
                                    .testTag(tag),
                                color = if (selected) ElectricBlueContainer.copy(alpha = 0.55f) else StudioNavyContainer,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) ElectricBlue else StudioBorderSubtle
                                ),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = selected,
                                        onClick = { if (!uiState.isExporting) onUpdateSettings { it.copy(rangeMode = mode) } },
                                        enabled = !uiState.isExporting,
                                        colors = RadioButtonDefaults.colors(
                                            selectedColor = ElectricBlueBright,
                                            unselectedColor = StudioTextMuted
                                        )
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = mode.label,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = StudioTextPrimary,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = mode.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = StudioTextMuted
                                        )
                                    }
                                }
                            }
                        }
                    }

                    plan.range?.let { range ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("export_range_summary"),
                            color = StudioObsidian,
                            border = BorderStroke(1.dp, StudioBorderSubtle),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Render Span",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StudioTextMuted
                                )
                                Text(
                                    text = range.summaryLabel(),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ElectricBlueBright,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = StudioBorderSubtle)

                    // 3. Output Format & Settings
                    ExportSectionHeader(title = "3. Output File & Format")

                    OutlinedTextField(
                        value = uiState.settings.fileName,
                        onValueChange = { next ->
                            if (!uiState.isExporting) {
                                onUpdateSettings { it.copy(fileName = next) }
                            }
                        },
                        enabled = !uiState.isExporting,
                        singleLine = true,
                        label = { Text("Export File Name") },
                        suffix = {
                            Text(
                                text = ".${uiState.settings.format.extension}",
                                color = ElectricBlueBright,
                                fontWeight = FontWeight.Bold
                            )
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ElectricBlue,
                            unfocusedBorderColor = StudioBorderStrong,
                            focusedTextColor = StudioTextPrimary,
                            unfocusedTextColor = StudioTextPrimary,
                            focusedLabelColor = ElectricBlueBright,
                            unfocusedLabelColor = StudioTextMuted
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("export_filename_input")
                    )

                    // Format selector (WAV / FLAC / MP3)
                    ExportOptionGroup(label = "Audio Format") {
                        DxrExportAudioFormat.entries.forEach { fmt ->
                            ExportChoiceChip(
                                label = fmt.displayName,
                                selected = uiState.settings.format == fmt,
                                enabled = !uiState.isExporting,
                                accentColor = when (fmt) {
                                    DxrExportAudioFormat.WAV -> ElectricBlueBright
                                    DxrExportAudioFormat.FLAC -> StatusSupported
                                    DxrExportAudioFormat.MP3 -> VividVioletBright
                                },
                                onClick = {
                                    onUpdateSettings { it.normalizedForFormat(fmt) }
                                },
                                testTag = "export_format_${fmt.extension}"
                            )
                        }
                    }

                    // Sample rate selector (format-validated)
                    ExportOptionGroup(label = "Sample Rate") {
                        uiState.settings.format.supportedSampleRates.forEach { sr ->
                            val srLabel = if (sr % 1000 == 0) {
                                "${sr / 1000} kHz"
                            } else {
                                String.format(Locale.US, "%.2f kHz", sr / 1000.0)
                            }
                            ExportChoiceChip(
                                label = srLabel,
                                selected = uiState.settings.sampleRate == sr,
                                enabled = !uiState.isExporting,
                                accentColor = ElectricBlueBright,
                                onClick = { onUpdateSettings { it.copy(sampleRate = sr) } },
                                testTag = "export_sr_$sr"
                            )
                        }
                    }

                    // Bit Depth (WAV / FLAC) or Bitrate (MP3)
                    if (uiState.settings.format.supportedBitDepths.isNotEmpty()) {
                        ExportOptionGroup(label = "Bit Depth") {
                            uiState.settings.format.supportedBitDepths.forEach { bits ->
                                ExportChoiceChip(
                                    label = "$bits-bit PCM",
                                    selected = uiState.settings.bitDepth == bits,
                                    enabled = !uiState.isExporting,
                                    accentColor = StatusSupported,
                                    onClick = { onUpdateSettings { it.copy(bitDepth = bits) } },
                                    testTag = "export_bitdepth_$bits"
                                )
                            }
                        }
                    } else if (uiState.settings.format.supportedBitratesKbps.isNotEmpty()) {
                        ExportOptionGroup(label = "MP3 Bitrate (CBR)") {
                            uiState.settings.format.supportedBitratesKbps.forEach { kbps ->
                                ExportChoiceChip(
                                    label = "$kbps kbps",
                                    selected = uiState.settings.bitrateKbps == kbps,
                                    enabled = !uiState.isExporting,
                                    accentColor = VividVioletBright,
                                    onClick = { onUpdateSettings { it.copy(bitrateKbps = kbps) } },
                                    testTag = "export_bitrate_$kbps"
                                )
                            }
                        }
                    }

                    // Channel layout (Stereo / Mono)
                    ExportOptionGroup(label = "Channels") {
                        DxrExportChannelLayout.entries.forEach { layout ->
                            ExportChoiceChip(
                                label = layout.label,
                                selected = uiState.settings.channelLayout == layout,
                                enabled = !uiState.isExporting,
                                accentColor = ElectricBlueBright,
                                onClick = { onUpdateSettings { it.copy(channelLayout = layout) } },
                                testTag = "export_channels_${layout.name.lowercase(Locale.US)}"
                            )
                        }
                    }

                    // Audibility / Routing Warnings
                    if (plan.warnings.isNotEmpty()) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("export_warnings_banner"),
                            color = StatusUnverifiedBg,
                            border = BorderStroke(1.dp, StatusUnverified.copy(alpha = 0.55f)),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                plan.warnings.forEach { warn ->
                                    Row(
                                        verticalAlignment = Alignment.Top,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Warning,
                                            contentDescription = null,
                                            tint = StatusUnverified,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Text(
                                            text = warn,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = StudioTextPrimary
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Active Export Progress Panel
                    if (uiState.isExporting) {
                        val prog = uiState.progress
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("export_progress_panel"),
                            color = StudioObsidian,
                            border = BorderStroke(1.dp, ElectricBlue.copy(alpha = 0.6f)),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = prog?.phaseLabel ?: "Preparing export...",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = ElectricBlueBright,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "${prog?.percent ?: 0}%",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = StudioTextPrimary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                LinearProgressIndicator(
                                    progress = { prog?.fraction ?: 0f },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(RoundedCornerShape(4.dp)),
                                    color = ElectricBlueBright,
                                    trackColor = StudioNavyContainer
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    val elapsedSec = (prog?.elapsedMs ?: 0L) / 1000.0
                                    Text(
                                        text = "Elapsed: ${ArrangementTimelineMath.formatTimeSeconds(elapsedSec, showTenths = true)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = StudioTextMuted
                                    )
                                    val etaLabel = prog?.estimatedRemainingMs?.let { eta ->
                                        "ETA: ${ArrangementTimelineMath.formatTimeSeconds(eta / 1000.0, showTenths = true)}"
                                    } ?: "Estimating..."
                                    Text(
                                        text = etaLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = StudioTextMuted
                                    )
                                }
                            }
                        }
                    }

                    // Success Result Card (displayed only after finalization & flush)
                    uiState.lastResult?.takeIf { !uiState.isExporting }?.let { res ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("export_success_card"),
                            color = StatusSupportedBg,
                            border = BorderStroke(1.dp, StatusSupported.copy(alpha = 0.6f)),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                    tint = StatusSupported,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "Export Complete — ${res.displayFileName}",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = StatusSupported,
                                        fontWeight = FontWeight.Bold
                                    )
                                    val detailSpec = when (res.format) {
                                        DxrExportAudioFormat.MP3 -> "${res.bitrateKbps} kbps CBR"
                                        else -> "${res.bitDepth}-bit"
                                    }
                                    val chLabel = if (res.channels == 1) "Mono" else "Stereo"
                                    val sizeKb = res.bytesWritten / 1024.0
                                    val sizeText = if (sizeKb >= 1024.0) {
                                        String.format(Locale.US, "%.2f MB", sizeKb / 1024.0)
                                    } else {
                                        String.format(Locale.US, "%.1f KB", sizeKb)
                                    }
                                    Text(
                                        text = "${res.format.displayName} · ${res.sampleRate} Hz · $detailSpec · $chLabel · $sizeText",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = StudioTextPrimary
                                    )
                                    Text(
                                        text = "${res.selectedTrackCount} track(s) · ${res.includedClipCount} clip(s) · " +
                                            "${ArrangementTimelineMath.formatTimeSeconds(res.durationMs / 1000.0, showTenths = true)} · " +
                                            String.format(Locale.US, "Peak %.1f dBFS", res.peakDb),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = StudioTextSecondary
                                    )
                                }
                            }
                        }
                    }

                    // Error / Cancelled Banner
                    if (!uiState.isExporting && (uiState.errorMessage != null || uiState.wasCancelled)) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("export_error_card"),
                            color = if (uiState.wasCancelled) StatusUnverifiedBg else StatusUnsupportedBg,
                            border = BorderStroke(
                                1.dp,
                                if (uiState.wasCancelled) StatusUnverified.copy(alpha = 0.55f) else StatusUnsupported.copy(alpha = 0.6f)
                            ),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (uiState.wasCancelled) Icons.Filled.Warning else Icons.Filled.ErrorOutline,
                                    contentDescription = null,
                                    tint = if (uiState.wasCancelled) StatusUnverified else StatusUnsupported,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = uiState.errorMessage
                                        ?: "Export cancelled. Partial output was cleaned up.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = StudioTextPrimary
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = StudioBorderSubtle)

                // Footer Buttons
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(StudioNavyDeep)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (uiState.isExporting) {
                        Button(
                            onClick = onCancelExport,
                            colors = ButtonDefaults.buttonColors(containerColor = StatusUnsupported),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("export_cancel_button")
                        ) {
                            Text("Cancel Export", color = Color.White, fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("export_dismiss_button")
                        ) {
                            Text("Close", color = StudioTextSecondary)
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = onStartExport,
                            enabled = plan.canExport,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ElectricBlue,
                                disabledContainerColor = StudioNavyContainer
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("export_confirm_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Download,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Export ${uiState.settings.format.displayName}",
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExportSectionHeader(
    title: String,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = StudioTextPrimary,
            fontWeight = FontWeight.Bold
        )
        trailing?.invoke()
    }
}

@Composable
private fun ExportTrackRow(
    option: ArrangementExportTrackOption,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit
) {
    val accent = option.color.toAccentColor()
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onToggle)
            .testTag("export_track_row_${option.trackId}"),
        color = if (checked) StudioNavyElevated else StudioNavyContainer,
        border = BorderStroke(
            width = 1.dp,
            color = if (checked) accent.copy(alpha = 0.75f) else StudioBorderSubtle
        ),
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(36.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(accent)
            )
            Checkbox(
                checked = checked,
                onCheckedChange = { if (enabled) onToggle() },
                enabled = enabled,
                colors = CheckboxDefaults.colors(
                    checkedColor = ElectricBlue,
                    uncheckedColor = StudioTextMuted,
                    checkmarkColor = Color.White
                ),
                modifier = Modifier.testTag("export_track_checkbox_${option.trackId}")
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = String.format(Locale.US, "%02d", option.trackNumber),
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = option.trackName,
                        style = MaterialTheme.typography.labelLarge,
                        color = StudioTextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (option.isMuted) {
                        StatusMiniPill(label = "M", color = StatusUnsupported)
                    }
                    if (option.isSoloed) {
                        StatusMiniPill(label = "S", color = StatusUnverified)
                    }
                }
                Text(
                    text = "${option.formatSummary} · ${option.channelSummary} · " +
                        "${option.accessibleClipCount} clip${if (option.accessibleClipCount == 1) "" else "s"} · " +
                        "→ ${option.outputBusName}",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                option.audibilityWarning?.let { warn ->
                    Text(
                        text = warn,
                        style = MaterialTheme.typography.labelSmall,
                        color = StatusUnverified,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusMiniPill(label: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.2f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.65f)),
        shape = RoundedCornerShape(4.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
        )
    }
}

@Composable
private fun ExportOptionGroup(
    label: String,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = StudioTextSecondary,
            fontWeight = FontWeight.Medium
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            content()
        }
    }
}

@Composable
private fun ExportChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    testTag: String
) {
    Surface(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(testTag),
        color = if (selected) accentColor.copy(alpha = 0.2f) else StudioNavyContainer,
        border = BorderStroke(1.dp, if (selected) accentColor else StudioBorderSubtle),
        shape = RoundedCornerShape(10.dp)
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) accentColor else StudioTextSecondary,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            )
        }
    }
}
