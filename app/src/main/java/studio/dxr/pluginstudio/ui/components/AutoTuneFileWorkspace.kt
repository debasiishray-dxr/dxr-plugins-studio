package studio.dxr.pluginstudio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.autotune.AudioFilePitchAnalysis
import studio.dxr.pluginstudio.autotune.AutoTuneCorrectionStatus
import studio.dxr.pluginstudio.autotune.AutoTuneExportStatus
import studio.dxr.pluginstudio.autotune.AutoTuneFileAnalysisStatus
import studio.dxr.pluginstudio.autotune.AutoTuneFileUiState
import studio.dxr.pluginstudio.autotune.AutoTunePreviewSource
import studio.dxr.pluginstudio.autotune.AutoTuneQuickPickFile
import studio.dxr.pluginstudio.autotune.DetectedNoteSegment
import studio.dxr.pluginstudio.autotune.PitchDetectionResult
import studio.dxr.pluginstudio.autotune.PitchTimelinePoint
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.StatusSupported
import studio.dxr.pluginstudio.ui.theme.StatusSupportedBg
import studio.dxr.pluginstudio.ui.theme.StatusUnsupported
import studio.dxr.pluginstudio.ui.theme.StatusUnsupportedBg
import studio.dxr.pluginstudio.ui.theme.StudioBorderStrong
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyContainer
import studio.dxr.pluginstudio.ui.theme.StudioNavyDeep
import studio.dxr.pluginstudio.ui.theme.StudioTextMuted
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import studio.dxr.pluginstudio.ui.theme.VividVioletContainer
import java.util.Locale
import kotlin.math.abs

/**
 * Audio File Mode workspace for DXR Custom AutoTune (Stage 1).
 *
 * Provides:
 * - SAF WAV file import & quick-pick from existing project/library WAVs (zero mic permission needed)
 * - Progressive analysis progress bar & cooperative cancellation
 * - Interactive synchronized PCM Waveform (mono/stereo) + Native Pitch Contour Timeline with tap/drag seek
 * - Play / Pause / Stop / Restart preview playback routed through the existing StudioPlaybackHost.wavPlayer
 * - Detected note transition chips (tap to seek) & Stage 2 processing/export preparation readout
 */
@Composable
fun AutoTuneFileWorkspaceSection(
    state: AutoTuneFileUiState,
    quickPickFiles: List<AutoTuneQuickPickFile>,
    onImportFileClick: () -> Unit,
    onSelectQuickPick: (AutoTuneQuickPickFile) -> Unit,
    onReanalyzeClick: () -> Unit,
    onCancelAnalysisClick: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onStopPlayback: () -> Unit,
    onSeekToMs: (Long) -> Unit,
    onSelectPreviewSource: (AutoTunePreviewSource) -> Unit = {},
    onProcessPitchCorrectionClick: () -> Unit = {},
    onCancelPitchCorrectionClick: () -> Unit = {},
    onExportCorrectedWavClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    val analysis = state.analysis
    val isBusy = state.status == AutoTuneFileAnalysisStatus.VALIDATING ||
        state.status == AutoTuneFileAnalysisStatus.ANALYZING

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("autotune_file_workspace"),
        verticalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)
    ) {
        // 1. Import & Source Selection Panel
        StudioPanel(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.AudioFile,
                        contentDescription = null,
                        tint = ElectricBlueBright,
                        modifier = Modifier.size(screenConfig.scaledDp(18f, minDp = 14f, maxDp = 22f))
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = state.selectedFileName ?: "AUDIO FILE PITCH ANALYZER",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("autotune_selected_file_name")
                        )
                        Text(
                            text = analysis?.formatMetadataSummary()
                                ?: "SAF WAV · MP3 · FLAC · Mono & Stereo · No mic required",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                FileStatusChip(status = state.status)
            }

            Spacer(Modifier.height(screenConfig.scaledDp(10f, minDp = 6f, maxDp = 14f)))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onImportFileClick,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("autotune_import_file_button"),
                    colors = ButtonDefaults.buttonColors(containerColor = ElectricBlue)
                ) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import Audio (WAV/MP3/FLAC)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }

                if (isBusy) {
                    OutlinedButton(
                        onClick = onCancelAnalysisClick,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("autotune_cancel_analysis_button"),
                        border = BorderStroke(1.dp, StatusUnsupported.copy(alpha = 0.7f))
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "Cancel Analysis",
                            tint = StatusUnsupported,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Cancel", color = StatusUnsupported, maxLines = 1)
                    }
                } else if (state.selectedSourceUri != null) {
                    OutlinedButton(
                        onClick = onReanalyzeClick,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("autotune_reanalyze_button"),
                        border = BorderStroke(1.dp, StudioBorderStrong)
                    ) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = "Re-Analyze",
                            tint = ElectricBlueBright,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Re-Analyze", color = ElectricBlueBright, maxLines = 1)
                    }
                }
            }

            // Progressive analysis progress bar
            if (isBusy) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = state.statusMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = ElectricBlueBright,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    val liveNote = state.liveDetectedPitch?.takeIf { it.isVoiced }?.noteWithOctave ?: "--"
                    Text(
                        text = "${(state.progress * 100f).toInt()}% · $liveNote",
                        style = MaterialTheme.typography.labelSmall,
                        color = StatusSupported
                    )
                }
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { state.progress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .testTag("autotune_file_progress_bar"),
                    color = ElectricBlueBright,
                    trackColor = StudioNavyDeep
                )
            }

            // Error display
            if (state.status == AutoTuneFileAnalysisStatus.ERROR && !state.errorMessage.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("autotune_file_error_banner"),
                    color = StatusUnsupportedBg,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, StatusUnsupported.copy(alpha = 0.55f))
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = "Error",
                            tint = StatusUnsupported,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = state.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White
                        )
                    }
                }
            }

            // Quick-pick existing project clips & library WAVs
            if (quickPickFiles.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "PROJECT & LIBRARY WAVS",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextMuted
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .testTag("autotune_quickpick_row"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    quickPickFiles.take(10).forEach { file ->
                        val isSelected = file.sourceUri == state.selectedSourceUri
                        Surface(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onSelectQuickPick(file) },
                            color = if (isSelected) ElectricBlueContainer else StudioNavyDeep,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) ElectricBlueBright else StudioBorderSubtle
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = file.displayName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = buildString {
                                        append(file.originLabel)
                                        file.durationMs?.takeIf { it > 0L }?.let {
                                            append(" · ${formatTimeMs(it)}")
                                        }
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isSelected) ElectricBlueBright else StudioTextMuted,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2. Empty state when no analysis is loaded yet
        if (analysis == null && !isBusy) {
            StudioPanel(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.GraphicEq,
                        contentDescription = null,
                        tint = VividVioletBright,
                        modifier = Modifier.size(32.dp)
                    )
                    Text(
                        text = "Import or select a WAV, MP3, or FLAC file to inspect its pitch timeline",
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White
                    )
                    Text(
                        text = "Supports mono & stereo WAV (PCM/Float), MP3, and lossless FLAC. Files stream incrementally through the native C++ FFT-YIN & Quantizer engine without modifying the original source.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioTextSecondary
                    )
                }
            }
            return
        }

        // 3. Synchronized Waveform + Dual Pitch Contour Timeline Canvas + Controls
        if (analysis != null) {
            val activePoint = remember(analysis, state.previewPositionMs) {
                analysis.findPitchPointAt(state.previewPositionMs)
            }
            val activeSegment = remember(analysis, state.previewPositionMs) {
                analysis.findNoteSegmentAt(state.previewPositionMs)
            }
            var timelineZoom by rememberSaveable { mutableFloatStateOf(1f) }

            // Full-width Waveform + Dual Original/Quantized Pitch Contour Timeline Panel
            StudioPanel(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("autotune_file_timeline_panel")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "WAVEFORM · ORIGINAL vs QUANTIZED TARGET CONTOUR",
                            style = MaterialTheme.typography.labelMedium,
                            color = StudioTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${analysis.quantizerConfig.displayKeyScaleLabel} · Tap/drag to seek · Zoom ${timelineZoom.toInt()}x",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        IconButton(
                            onClick = { timelineZoom = (timelineZoom / 2f).coerceAtLeast(1f) },
                            enabled = timelineZoom > 1f,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("autotune_timeline_zoom_out")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ZoomOut,
                                contentDescription = "Zoom Out Timeline",
                                tint = if (timelineZoom > 1f) ElectricBlueBright else StudioTextMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = { timelineZoom = (timelineZoom * 2f).coerceAtMost(8f) },
                            enabled = timelineZoom < 8f,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("autotune_timeline_zoom_in")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ZoomIn,
                                contentDescription = "Zoom In Timeline",
                                tint = if (timelineZoom < 8f) ElectricBlueBright else StudioTextMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Text(
                            text = "${formatTimeMs(state.previewPositionMs)} / ${formatTimeMs(analysis.durationMs)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = ElectricBlueBright,
                            modifier = Modifier.testTag("autotune_file_time_readout")
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))

                WaveformAndPitchTimelineCanvas(
                    analysis = analysis,
                    playheadMs = state.previewPositionMs,
                    zoomFactor = timelineZoom,
                    onSeekToMs = onSeekToMs,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(screenConfig.scaledDp(204f, minDp = 148f, maxDp = 248f))
                        .testTag("autotune_waveform_pitch_canvas")
                )

                Spacer(Modifier.height(6.dp))

                // Legend row distinguishing Original Pitch, Quantized Target, and Unvoiced/Gated regions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        LegendDot(color = ElectricBlueBright, label = "Original Pitch")
                        LegendDot(color = StatusSupported, label = "Target Note")
                        LegendDot(color = StudioTextMuted.copy(alpha = 0.65f), label = "Unvoiced")
                    }
                    Text(
                        text = if (analysis.summary.minMidiNote >= 0) {
                            "Range: ${analysis.summary.minNoteLabel}–${analysis.summary.maxNoteLabel}"
                        } else {
                            "Range: Unvoiced"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioTextSecondary
                    )
                }

                Spacer(Modifier.height(8.dp))

                // Seek slider + Play / Pause / Stop / Restart controls
                val maxDur = analysis.durationMs.coerceAtLeast(1L).toFloat()
                Slider(
                    value = state.previewPositionMs.coerceIn(0L, analysis.durationMs).toFloat(),
                    onValueChange = { onSeekToMs(it.toLong()) },
                    valueRange = 0f..maxDur,
                    colors = SliderDefaults.colors(
                        thumbColor = ElectricBlueBright,
                        activeTrackColor = ElectricBlue,
                        inactiveTrackColor = StudioNavyDeep
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("autotune_file_seek_slider")
                )

                // Stage 3 A-B Original vs Corrected Audition Switcher
                val hasCorrectedReady = state.correctionResult != null &&
                    state.correctionStatus != AutoTuneCorrectionStatus.PROCESSING
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("autotune_ab_switcher_row"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val isOrig = state.previewSource == AutoTunePreviewSource.ORIGINAL
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSelectPreviewSource(AutoTunePreviewSource.ORIGINAL) }
                            .testTag("autotune_ab_original_button"),
                        color = if (isOrig) ElectricBlueContainer else StudioNavyDeep,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(
                            1.2.dp,
                            if (isOrig) ElectricBlueBright else StudioBorderSubtle
                        )
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
                            Text(
                                text = "A · Original (${analysis.sourceFormat.displayLabel})",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (isOrig) FontWeight.Bold else FontWeight.Medium
                                ),
                                color = if (isOrig) Color.White else StudioTextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    val isCorr = state.previewSource == AutoTunePreviewSource.CORRECTED
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = hasCorrectedReady) {
                                onSelectPreviewSource(AutoTunePreviewSource.CORRECTED)
                            }
                            .testTag("autotune_ab_corrected_button"),
                        color = when {
                            isCorr && hasCorrectedReady -> StatusSupportedBg
                            else -> StudioNavyDeep
                        },
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(
                            1.2.dp,
                            when {
                                isCorr && hasCorrectedReady -> StatusSupported
                                hasCorrectedReady -> StatusSupported.copy(alpha = 0.45f)
                                else -> StudioBorderSubtle.copy(alpha = 0.5f)
                            }
                        )
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
                            Text(
                                text = if (hasCorrectedReady) "B · Corrected (WAV)" else "B · Corrected (Render First)",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (isCorr) FontWeight.Bold else FontWeight.Medium
                                ),
                                color = when {
                                    isCorr && hasCorrectedReady -> StatusSupported
                                    hasCorrectedReady -> Color.White
                                    else -> StudioTextMuted
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val playLabelPrefix = if (state.previewSource == AutoTunePreviewSource.CORRECTED) {
                        "Corrected"
                    } else {
                        "Original"
                    }
                    Button(
                        onClick = onTogglePlayPause,
                        modifier = Modifier
                            .weight(1.3f)
                            .heightIn(min = 48.dp)
                            .testTag("autotune_file_play_pause_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = when {
                                state.isPreviewPlaying -> VividViolet
                                state.previewSource == AutoTunePreviewSource.CORRECTED -> StatusSupported.copy(alpha = 0.85f)
                                else -> ElectricBlue
                            }
                        )
                    ) {
                        Icon(
                            imageVector = if (state.isPreviewPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (state.isPreviewPlaying) "Pause Preview" else "Play Preview",
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = when {
                                state.isPreviewPlaying -> "Pause $playLabelPrefix"
                                state.isPreviewPaused -> "Resume $playLabelPrefix"
                                else -> "Play $playLabelPrefix"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    OutlinedButton(
                        onClick = { onSeekToMs(0L) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("autotune_file_restart_button"),
                        border = BorderStroke(1.dp, StudioBorderStrong)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Replay,
                            contentDescription = "Return to Start",
                            tint = ElectricBlueBright,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    OutlinedButton(
                        onClick = onStopPlayback,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("autotune_file_stop_button"),
                        border = BorderStroke(1.dp, StudioBorderStrong)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Stop,
                            contentDescription = "Stop Preview",
                            tint = StatusUnsupported,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            // 4. Playhead Pitch Readout + Stage 3 Native Pitch Correction & Export Panel
            if (screenConfig.useMultiPanelLayout) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)
                ) {
                    PlayheadPitchReadoutPanel(
                        point = activePoint,
                        segment = activeSegment,
                        analysis = analysis,
                        modifier = Modifier.weight(1.05f)
                    )
                    Stage3PitchCorrectionPanel(
                        state = state,
                        analysis = analysis,
                        onProcessClick = onProcessPitchCorrectionClick,
                        onCancelClick = onCancelPitchCorrectionClick,
                        onExportWavClick = onExportCorrectedWavClick,
                        modifier = Modifier.weight(1.1f)
                    )
                }
            } else {
                PlayheadPitchReadoutPanel(
                    point = activePoint,
                    segment = activeSegment,
                    analysis = analysis,
                    modifier = Modifier.fillMaxWidth()
                )
                Stage3PitchCorrectionPanel(
                    state = state,
                    analysis = analysis,
                    onProcessClick = onProcessPitchCorrectionClick,
                    onCancelClick = onCancelPitchCorrectionClick,
                    onExportWavClick = onExportCorrectedWavClick,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // 5. Note Transitions Strip (tappable to jump straight to any detected note)
            if (analysis.noteSegments.isNotEmpty()) {
                StudioPanel(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "DETECTED NOTE TRANSITIONS (${analysis.noteSegments.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = StudioTextSecondary
                        )
                        Text(
                            text = "Tap any note to seek",
                            style = MaterialTheme.typography.labelSmall,
                            color = ElectricBlueBright
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .testTag("autotune_note_transitions_row"),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        analysis.noteSegments.take(48).forEach { seg ->
                            val isCurrent = activeSegment == seg
                            val accent = centsAccentColor(seg.averageCentsDeviation, isVoiced = true)
                            Surface(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onSeekToMs(seg.startTimeMs) },
                                color = if (isCurrent) ElectricBlueContainer else StudioNavyDeep,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (isCurrent) ElectricBlueBright else accent.copy(alpha = 0.45f)
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        val noteMapping = if (seg.dominantTargetMidiNote >= 0 &&
                                            seg.dominantTargetMidiNote != seg.midiNote
                                        ) {
                                            "${seg.noteWithOctave}→${seg.targetNoteWithOctave}"
                                        } else {
                                            seg.noteWithOctave
                                        }
                                        Text(
                                            text = noteMapping,
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                            color = if (seg.dominantTargetMidiNote >= 0) StatusSupported else accent
                                        )
                                        val delta = if (seg.dominantTargetMidiNote >= 0) {
                                            seg.averageCorrectionCents
                                        } else {
                                            seg.averageCentsDeviation
                                        }
                                        val sign = if (delta >= 0f) "+" else ""
                                        Text(
                                            text = String.format(Locale.US, "%s%.0fc", sign, delta),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color.White
                                        )
                                    }
                                    Text(
                                        text = "${formatTimeMs(seg.startTimeMs)} · ${seg.durationMs}ms",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = StudioTextMuted
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WaveformAndPitchTimelineCanvas(
    analysis: AudioFilePitchAnalysis,
    playheadMs: Long,
    zoomFactor: Float,
    onSeekToMs: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val durationMs = analysis.durationMs.coerceAtLeast(1L)
    val minDetected = if (analysis.summary.minMidiNote >= 0) analysis.summary.minMidiNote else 48
    val maxDetected = if (analysis.summary.maxMidiNote >= 0) analysis.summary.maxMidiNote else 72
    val targetMin = analysis.pitchPoints.asSequence()
        .filter { it.isTargetValid && it.targetMidiNote >= 0 }
        .minOfOrNull { it.targetMidiNote } ?: minDetected
    val targetMax = analysis.pitchPoints.asSequence()
        .filter { it.isTargetValid && it.targetMidiNote >= 0 }
        .maxOfOrNull { it.targetMidiNote } ?: maxDetected
    val minMidi = (minOf(minDetected, targetMin) - 3).coerceAtLeast(24)
    val maxMidi = (maxOf(maxDetected, targetMax) + 3).coerceAtLeast(minMidi + 12)
    val midiSpan = (maxMidi - minMidi).toFloat()

    val horizontalScrollState = rememberScrollState()
    val safeZoom = zoomFactor.coerceIn(1f, 8f)

    BoxWithConstraints(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(StudioNavyDeep)
            .border(1.dp, StudioBorderSubtle, RoundedCornerShape(10.dp))
    ) {
        val contentWidth = maxWidth * safeZoom
        val scrollMod = if (safeZoom > 1f) {
            Modifier.horizontalScroll(horizontalScrollState)
        } else {
            Modifier
        }

        Box(modifier = scrollMod.fillMaxHeight()) {
            Box(
                modifier = Modifier
                    .width(contentWidth)
                    .fillMaxHeight()
                    .pointerInput(durationMs, safeZoom) {
                        detectTapGestures { offset ->
                            val frac = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            onSeekToMs((frac * durationMs).toLong())
                        }
                    }
                    .pointerInput(durationMs, safeZoom) {
                        if (safeZoom <= 1f) {
                            detectHorizontalDragGestures { change, _ ->
                                change.consume()
                                val frac = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                onSeekToMs((frac * durationMs).toLong())
                            }
                        }
                    }
            ) {
                Canvas(modifier = Modifier.matchParentSize()) {
                    val w = size.width
                    val h = size.height
                    val waveformHeight = h * 0.40f
                    val pitchTop = waveformHeight + 6f
                    val pitchHeight = (h - pitchTop - 6f).coerceAtLeast(24f)

                    // Divider between Waveform lane (top) and Pitch Contour lane (bottom)
                    drawLine(
                        color = StudioBorderSubtle,
                        start = Offset(0f, waveformHeight),
                        end = Offset(w, waveformHeight),
                        strokeWidth = 1.2f
                    )

                    // --- TOP LANE: Real PCM Waveform (Mono or Stereo L/R) ---
                    val peaks = analysis.waveformPeaks
                    val left = peaks.left
                    val right = peaks.right

                    if (right != null) {
                        val laneH = waveformHeight * 0.5f
                        drawWaveformLane(left.mins, left.maxs, 0f, laneH, w, ElectricBlueBright.copy(alpha = 0.72f))
                        drawWaveformLane(right.mins, right.maxs, laneH, laneH, w, VividVioletBright.copy(alpha = 0.65f))
                        drawLine(
                            color = StudioBorderSubtle.copy(alpha = 0.5f),
                            start = Offset(0f, laneH),
                            end = Offset(w, laneH),
                            strokeWidth = 0.8f
                        )
                    } else {
                        drawWaveformLane(left.mins, left.maxs, 0f, waveformHeight, w, ElectricBlueBright.copy(alpha = 0.78f))
                    }

                    // --- BOTTOM LANE: Unvoiced Regions + Quantized Target Contour + Original Pitch Contour ---
                    val gridSteps = 4
                    for (g in 0..gridSteps) {
                        val y = pitchTop + (pitchHeight * g / gridSteps.toFloat())
                        drawLine(
                            color = StudioBorderSubtle.copy(alpha = 0.35f),
                            start = Offset(0f, y),
                            end = Offset(w, y),
                            strokeWidth = 0.9f
                        )
                    }

                    val pts = analysis.pitchPoints
                    if (pts.isNotEmpty()) {
                        val avgGapMs = ((durationMs / pts.size.coerceAtLeast(1)) * 3L).coerceAtLeast(140L)

                        // Layer 1: Shade unvoiced / low-confidence invalid regions clearly
                        var unvoicedStartX: Float? = null
                        var lastUnvoicedX = 0f
                        for (pt in pts) {
                            val x = ((pt.timeMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)) * w
                            if (!pt.isTargetValid) {
                                if (unvoicedStartX == null) unvoicedStartX = x
                                lastUnvoicedX = x
                            } else if (unvoicedStartX != null) {
                                drawRect(
                                    color = StudioTextMuted.copy(alpha = 0.13f),
                                    topLeft = Offset(unvoicedStartX, pitchTop),
                                    size = Size((lastUnvoicedX - unvoicedStartX).coerceAtLeast(2f), pitchHeight)
                                )
                                unvoicedStartX = null
                            }
                        }
                        if (unvoicedStartX != null) {
                            drawRect(
                                color = StudioTextMuted.copy(alpha = 0.13f),
                                topLeft = Offset(unvoicedStartX, pitchTop),
                                size = Size((lastUnvoicedX - unvoicedStartX).coerceAtLeast(2f), pitchHeight)
                            )
                        }

                        // Layer 2: Quantized Target Note stepped contour (Emerald green)
                        var prevTargetOffset: Offset? = null
                        var prevTargetMidi = -1
                        var prevTargetTimeMs = -1L
                        for (pt in pts) {
                            if (!pt.isTargetValid || pt.targetMidiNote < 0) {
                                prevTargetOffset = null
                                prevTargetMidi = -1
                                prevTargetTimeMs = -1L
                                continue
                            }
                            val x = ((pt.timeMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)) * w
                            val normTargetY = ((pt.targetMidiNote.toFloat() - minMidi) / midiSpan).coerceIn(0f, 1f)
                            val targetY = pitchTop + pitchHeight * (1f - normTargetY)
                            val currTarget = Offset(x, targetY)

                            // Subtle vertical correction guide connecting original pitch to target note
                            if (pt.isVoiced && pt.midiNote >= 0 && abs(pt.correctionCents) >= 12f) {
                                val contMidi = pt.midiNote.toFloat() + (pt.centsDeviation / 100f)
                                val origY = pitchTop + pitchHeight * (1f - ((contMidi - minMidi) / midiSpan).coerceIn(0f, 1f))
                                drawLine(
                                    color = StatusSupported.copy(alpha = 0.22f),
                                    start = Offset(x, origY),
                                    end = currTarget,
                                    strokeWidth = 1.2f
                                )
                            }

                            if (prevTargetOffset != null && prevTargetTimeMs >= 0L && (pt.timeMs - prevTargetTimeMs) <= avgGapMs) {
                                if (pt.targetMidiNote == prevTargetMidi) {
                                    // Crisp horizontal quantized target note plateau
                                    drawLine(
                                        color = StatusSupported.copy(alpha = 0.92f),
                                        start = prevTargetOffset,
                                        end = currTarget,
                                        strokeWidth = 4.2f,
                                        cap = StrokeCap.Round
                                    )
                                } else {
                                    // Clean stepped vertical transition to next quantized scale note
                                    val corner = Offset(x, prevTargetOffset.y)
                                    drawLine(
                                        color = StatusSupported.copy(alpha = 0.55f),
                                        start = prevTargetOffset,
                                        end = corner,
                                        strokeWidth = 2.4f
                                    )
                                    drawLine(
                                        color = StatusSupported.copy(alpha = 0.45f),
                                        start = corner,
                                        end = currTarget,
                                        strokeWidth = 1.6f
                                    )
                                }
                            } else {
                                drawCircle(color = StatusSupported, radius = 2.6f, center = currTarget)
                            }
                            prevTargetOffset = currTarget
                            prevTargetMidi = pt.targetMidiNote
                            prevTargetTimeMs = pt.timeMs
                        }

                        // Layer 3: Original Detected Pitch Contour (Electric Blue; violet where voiced but confidence-gated)
                        var prevOrigOffset: Offset? = null
                        var prevOrigTimeMs = -1L
                        for (pt in pts) {
                            if (!pt.isVoiced || pt.midiNote < 0) {
                                prevOrigOffset = null
                                prevOrigTimeMs = -1L
                                continue
                            }
                            val x = ((pt.timeMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)) * w
                            val continuousMidi = pt.midiNote.toFloat() + (pt.centsDeviation / 100f)
                            val normY = ((continuousMidi - minMidi) / midiSpan).coerceIn(0f, 1f)
                            val y = pitchTop + pitchHeight * (1f - normY)
                            val curr = Offset(x, y)
                            val col = if (pt.isTargetValid) ElectricBlueBright else VividVioletBright.copy(alpha = 0.7f)

                            if (prevOrigOffset != null && prevOrigTimeMs >= 0L && (pt.timeMs - prevOrigTimeMs) <= avgGapMs) {
                                drawLine(
                                    color = col,
                                    start = prevOrigOffset,
                                    end = curr,
                                    strokeWidth = 2.6f,
                                    cap = StrokeCap.Round
                                )
                            } else {
                                drawCircle(color = col, radius = 2.2f, center = curr)
                            }
                            prevOrigOffset = curr
                            prevOrigTimeMs = pt.timeMs
                        }
                    }

                    // --- PLAYHEAD CURSOR ---
                    val playheadX = ((playheadMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)) * w
                    drawLine(
                        color = Color.White,
                        start = Offset(playheadX, 0f),
                        end = Offset(playheadX, h),
                        strokeWidth = 2.5f
                    )
                    drawCircle(
                        color = ElectricBlueBright,
                        radius = 5f,
                        center = Offset(playheadX, waveformHeight)
                    )
                }
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawWaveformLane(
    mins: FloatArray,
    maxs: FloatArray,
    topY: Float,
    laneHeight: Float,
    widthPx: Float,
    color: Color
) {
    val count = minOf(mins.size, maxs.size)
    if (count <= 0) return
    val centerY = topY + laneHeight * 0.5f
    val halfAmp = (laneHeight * 0.44f).coerceAtLeast(2f)

    // Center axis line
    drawLine(
        color = StudioBorderSubtle.copy(alpha = 0.35f),
        start = Offset(0f, centerY),
        end = Offset(widthPx, centerY),
        strokeWidth = 0.8f
    )

    val stepX = widthPx / count.toFloat()
    val strokeW = (stepX * 0.85f).coerceIn(1.2f, 3.5f)
    for (i in 0 until count) {
        val x = (i + 0.5f) * stepX
        val yTop = centerY - (maxs[i].coerceIn(-1f, 1f) * halfAmp)
        val yBot = centerY - (mins[i].coerceIn(-1f, 1f) * halfAmp)
        drawLine(
            color = color,
            start = Offset(x, minOf(yTop, centerY - 0.8f)),
            end = Offset(x, maxOf(yBot, centerY + 0.8f)),
            strokeWidth = strokeW,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun PlayheadPitchReadoutPanel(
    point: PitchTimelinePoint?,
    segment: DetectedNoteSegment?,
    analysis: AudioFilePitchAnalysis,
    modifier: Modifier = Modifier
) {
    val isVoiced = point?.isVoiced == true
    val isTargetValid = point?.isTargetValid == true
    val accent = centsAccentColor(point?.centsDeviation ?: 0f, isVoiced)

    StudioPanel(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "AT PLAYHEAD · ORIG vs TARGET",
                style = MaterialTheme.typography.labelMedium,
                color = StudioTextSecondary
            )
            Surface(
                color = if (isTargetValid) StatusSupportedBg else StudioNavyDeep,
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(
                    1.dp,
                    if (isTargetValid) StatusSupported.copy(alpha = 0.5f) else StudioBorderSubtle
                )
            ) {
                Text(
                    text = when {
                        isTargetValid -> "QUANTIZED"
                        isVoiced -> "LOW CONF"
                        else -> "UNVOICED"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isTargetValid) StatusSupported else StudioTextMuted,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Original Pitch Column
            Surface(
                modifier = Modifier.weight(1f),
                color = StudioNavyDeep,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, StudioBorderSubtle)
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Text("ORIGINAL", style = MaterialTheme.typography.labelSmall, color = StudioTextMuted)
                    Text(
                        text = point?.noteWithOctave ?: "--",
                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (isVoiced) ElectricBlueBright else StudioTextMuted,
                        modifier = Modifier.testTag("autotune_file_playhead_note")
                    )
                    Text(
                        text = if (isVoiced && point != null) {
                            String.format(Locale.US, "%.2f Hz", point.frequencyHz)
                        } else {
                            "0.00 Hz"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White
                    )
                    val origCents = if (isVoiced && point != null) {
                        val sign = if (point.centsDeviation >= 0f) "+" else ""
                        String.format(Locale.US, "%s%.1fc · %d%%", sign, point.centsDeviation, (point.confidence * 100f).toInt())
                    } else {
                        "±0.0c · 0%"
                    }
                    Text(text = origCents, style = MaterialTheme.typography.labelSmall, color = accent)
                }
            }

            // Quantized Target Column
            Surface(
                modifier = Modifier.weight(1f),
                color = if (isTargetValid) StatusSupportedBg.copy(alpha = 0.35f) else StudioNavyDeep,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(
                    1.dp,
                    if (isTargetValid) StatusSupported.copy(alpha = 0.5f) else StudioBorderSubtle
                )
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Text(
                        text = "TARGET (${analysis.quantizerConfig.compactKeyScaleLabel})",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isTargetValid) StatusSupported else StudioTextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = point?.targetNoteWithOctave ?: "--",
                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (isTargetValid) StatusSupported else StudioTextMuted,
                        modifier = Modifier.testTag("autotune_file_playhead_target_note")
                    )
                    Text(
                        text = if (isTargetValid && point != null) {
                            String.format(Locale.US, "%.2f Hz", point.targetFrequencyHz)
                        } else {
                            "-- Hz"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White
                    )
                    val corrText = if (isTargetValid && point != null) {
                        val sign = if (point.correctionCents >= 0f) "+" else ""
                        String.format(Locale.US, "Shift %s%.1fc", sign, point.correctionCents)
                    } else {
                        "Shift ±0.0c"
                    }
                    Text(
                        text = corrText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isTargetValid) StatusSupported else StudioTextMuted,
                        modifier = Modifier.testTag("autotune_file_playhead_correction")
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            text = if (segment != null) {
                val targetSuffix = if (segment.dominantTargetMidiNote >= 0) {
                    " → Target ${segment.targetNoteWithOctave}"
                } else {
                    ""
                }
                "Segment: ${segment.noteWithOctave}$targetSuffix (${formatTimeMs(segment.startTimeMs)} – ${formatTimeMs(segment.endTimeMs)})"
            } else {
                "Quantized: ${analysis.summary.quantizedPointCount}/${analysis.summary.totalPointCount} pts · Avg |Shift|: ${String.format(Locale.US, "%.1f", analysis.summary.averageAbsCorrectionCents)}c"
            },
            style = MaterialTheme.typography.bodySmall,
            color = StudioTextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun Stage3PitchCorrectionPanel(
    state: AutoTuneFileUiState,
    analysis: AudioFilePitchAnalysis,
    onProcessClick: () -> Unit,
    onCancelClick: () -> Unit,
    onExportWavClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isProcessing = state.correctionStatus == AutoTuneCorrectionStatus.PROCESSING
    val isExporting = state.exportStatus == AutoTuneExportStatus.EXPORTING
    val corr = state.correctionResult
    val canExport = corr != null && !isProcessing && !isExporting

    val (chipBg, chipFg) = when (state.correctionStatus) {
        AutoTuneCorrectionStatus.READY -> StatusSupportedBg to StatusSupported
        AutoTuneCorrectionStatus.PROCESSING -> ElectricBlueContainer to ElectricBlueBright
        AutoTuneCorrectionStatus.STALE -> VividVioletContainer to VividVioletBright
        AutoTuneCorrectionStatus.ERROR -> StatusUnsupportedBg to StatusUnsupported
        AutoTuneCorrectionStatus.CANCELLED -> VividVioletContainer to VividVioletBright
        AutoTuneCorrectionStatus.IDLE -> StudioNavyContainer to StudioTextSecondary
    }

    StudioPanel(
        modifier = modifier.testTag("autotune_stage3_correction_panel")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Filled.AutoFixHigh,
                    contentDescription = null,
                    tint = StatusSupported,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "PITCH CORRECTION & WAV EXPORT",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Surface(
                color = chipBg,
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(1.dp, chipFg.copy(alpha = 0.5f))
            ) {
                Text(
                    text = state.correctionStatus.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = chipFg,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = state.correctionMessage,
            style = MaterialTheme.typography.bodySmall,
            color = StudioTextSecondary
        )

        if (isProcessing) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { state.correctionProgress.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .testTag("autotune_correction_progress_bar"),
                color = StatusSupported,
                trackColor = StudioNavyDeep
            )
        }

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isProcessing) {
                OutlinedButton(
                    onClick = onCancelClick,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("autotune_cancel_correction_button"),
                    border = BorderStroke(1.dp, StatusUnsupported.copy(alpha = 0.7f))
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Cancel Pitch Correction",
                        tint = StatusUnsupported,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Cancel Processing", color = StatusUnsupported, maxLines = 1)
                }
            } else {
                Button(
                    onClick = onProcessClick,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("autotune_process_correction_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (state.correctionStatus == AutoTuneCorrectionStatus.STALE) {
                            VividViolet
                        } else {
                            ElectricBlue
                        }
                    )
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoFixHigh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = when (state.correctionStatus) {
                            AutoTuneCorrectionStatus.READY -> "Re-Process (${analysis.quantizerConfig.compactKeyScaleLabel})"
                            AutoTuneCorrectionStatus.STALE -> "Update (${analysis.quantizerConfig.compactKeyScaleLabel})"
                            else -> "Process Pitch Correction"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        OutlinedButton(
            onClick = onExportWavClick,
            enabled = canExport,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("autotune_export_wav_button"),
            border = BorderStroke(
                1.dp,
                if (canExport) StatusSupported.copy(alpha = 0.7f) else StudioBorderSubtle
            )
        ) {
            Icon(
                imageVector = Icons.Filled.Download,
                contentDescription = "Export Corrected WAV",
                tint = if (canExport) StatusSupported else StudioTextMuted,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (isExporting) "Exporting WAV..." else "Export Corrected WAV (SAF)",
                color = if (canExport) StatusSupported else StudioTextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (corr != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "${corr.channelLabel} ${corr.sampleRate} Hz 16-bit WAV · ${corr.outputFrames} frames (${formatTimeMs(corr.durationMs)}) · " +
                    "Peak ${String.format(Locale.US, "%.1f", corr.peakDb)} dBFS · ${corr.elapsedMs} ms",
                style = MaterialTheme.typography.labelSmall,
                color = StudioTextMuted
            )
        }

        if (!state.correctionError.isNullOrBlank() && state.correctionStatus == AutoTuneCorrectionStatus.ERROR) {
            Spacer(Modifier.height(6.dp))
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("autotune_correction_error_banner"),
                color = StatusUnsupportedBg,
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(1.dp, StatusUnsupported.copy(alpha = 0.55f))
            ) {
                Text(
                    text = state.correctionError,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier.padding(8.dp)
                )
            }
        }

        if (!state.exportMessage.isNullOrBlank() && state.exportStatus != AutoTuneExportStatus.IDLE) {
            val expOk = state.exportStatus == AutoTuneExportStatus.SUCCESS
            Spacer(Modifier.height(6.dp))
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("autotune_export_status_banner"),
                color = if (expOk) StatusSupportedBg else if (state.exportStatus == AutoTuneExportStatus.ERROR) StatusUnsupportedBg else ElectricBlueContainer,
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(
                    1.dp,
                    if (expOk) StatusSupported.copy(alpha = 0.55f) else if (state.exportStatus == AutoTuneExportStatus.ERROR) StatusUnsupported.copy(alpha = 0.55f) else ElectricBlueBright.copy(alpha = 0.5f)
                )
            ) {
                Row(
                    modifier = Modifier.padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = if (expOk) Icons.Filled.Verified else Icons.Filled.Warning,
                        contentDescription = null,
                        tint = if (expOk) StatusSupported else if (state.exportStatus == AutoTuneExportStatus.ERROR) StatusUnsupported else ElectricBlueBright,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = state.exportMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                }
            }
        }

        Spacer(Modifier.height(4.dp))
        Text(
            text = "Non-destructive: original ${analysis.sourceFormat.displayLabel} file is strictly read-only and never overwritten.",
            style = MaterialTheme.typography.labelSmall,
            color = StudioTextMuted
        )
    }
}

@Composable
private fun FileStatusChip(status: AutoTuneFileAnalysisStatus) {
    val (bg, fg) = when (status) {
        AutoTuneFileAnalysisStatus.READY -> StatusSupportedBg to StatusSupported
        AutoTuneFileAnalysisStatus.ANALYZING, AutoTuneFileAnalysisStatus.VALIDATING -> ElectricBlueContainer to ElectricBlueBright
        AutoTuneFileAnalysisStatus.ERROR -> StatusUnsupportedBg to StatusUnsupported
        AutoTuneFileAnalysisStatus.CANCELLED -> VividVioletContainer to VividVioletBright
        AutoTuneFileAnalysisStatus.IDLE -> StudioNavyContainer to StudioTextSecondary
    }
    Surface(
        color = bg,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, fg.copy(alpha = 0.5f))
    ) {
        Text(
            text = status.label,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(color)
        )
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = StudioTextMuted)
    }
}

private fun centsAccentColor(centsDeviation: Float, isVoiced: Boolean): Color {
    if (!isVoiced) return StudioTextMuted
    val a = abs(centsDeviation)
    return when {
        a <= 8f -> StatusSupported
        a <= 20f -> ElectricBlueBright
        else -> VividVioletBright
    }
}

private fun formatTimeMs(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val totalSeconds = safe / 1000L
    val mins = totalSeconds / 60L
    val secs = totalSeconds % 60L
    val tenths = (safe % 1000L) / 100L
    return String.format(Locale.US, "%d:%02d.%d", mins, secs, tenths)
}
