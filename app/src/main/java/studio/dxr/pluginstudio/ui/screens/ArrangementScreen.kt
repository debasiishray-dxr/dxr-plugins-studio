package studio.dxr.pluginstudio.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.ViewTimeline
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import studio.dxr.pluginstudio.arrangement.ArrangementExportPlan
import studio.dxr.pluginstudio.arrangement.ArrangementExportSettings
import studio.dxr.pluginstudio.arrangement.ArrangementPlaybackState
import studio.dxr.pluginstudio.arrangement.ArrangementPlaybackStatus
import studio.dxr.pluginstudio.data.PluginEntity
import studio.dxr.pluginstudio.data.ProjectSaveStatus
import studio.dxr.pluginstudio.data.ProjectSaveUiState
import studio.dxr.pluginstudio.model.ArrangementImportFeedback
import studio.dxr.pluginstudio.model.ArrangementSnapMode
import studio.dxr.pluginstudio.model.ArrangementState
import studio.dxr.pluginstudio.model.ArrangementTimelineMath
import studio.dxr.pluginstudio.model.ArrangementViewport
import studio.dxr.pluginstudio.model.ClipWaveformState
import studio.dxr.pluginstudio.playback.GlobalTransportMath
import studio.dxr.pluginstudio.ui.components.ArrangementClipBlock
import studio.dxr.pluginstudio.ui.components.ArrangementSelectedClipBar
import studio.dxr.pluginstudio.ui.components.ArrangementSelectedExportDialog
import studio.dxr.pluginstudio.ui.components.ArrangementSelectedExportUiState
import studio.dxr.pluginstudio.ui.components.ArrangementTimelineRuler
import studio.dxr.pluginstudio.ui.components.ArrangementToolbar
import studio.dxr.pluginstudio.ui.components.ArrangementTrackHeader
import studio.dxr.pluginstudio.ui.components.toAccentColor
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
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
import studio.dxr.pluginstudio.ui.theme.StudioNavySurface
import studio.dxr.pluginstudio.ui.theme.StudioObsidian
import studio.dxr.pluginstudio.ui.theme.StudioTextMuted
import studio.dxr.pluginstudio.ui.theme.StudioTextPrimary
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import studio.dxr.pluginstudio.ui.theme.VividVioletContainer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private data class ActiveClipDragPreview(
    val clipId: String,
    val initialTrackIndex: Int,
    val initialStartBeat: Double,
    val previewTrackIndex: Int,
    val previewStartBeat: Double,
    val durationBeats: Double
)

/**
 * DXR Plugin Studio — Audio Arrangement / Playlist Timeline Screen.
 *
 * Supports multi-WAV SAF import with streaming header-only metadata extraction, persistable
 * URI permissions, real PCM waveform rendering, clip selection/move/cross-track move/duplicate/delete,
 * snap-to-grid, horizontal zoom/pan/fit, and Phase 3.4 shared multi-clip real-time audio playback.
 */
@Composable
fun ArrangementScreen(
    state: ArrangementState,
    playbackState: ArrangementPlaybackState = ArrangementPlaybackState(),
    playableWavs: List<PluginEntity>,
    onBackClick: () -> Unit,
    onTogglePlayPause: () -> Unit = {},
    onStopPlayback: () -> Unit = {},
    onRestartPlayback: () -> Unit = {},
    onSeekToMs: (Long) -> Unit = {},
    onImportWavsClick: () -> Unit,
    onAddTrack: () -> Unit,
    onRemoveEmptyTrack: (String) -> Unit,
    onSelectTrack: (String) -> Unit,
    onToggleTrackMute: (String) -> Unit,
    onToggleTrackSolo: (String) -> Unit,
    onAddWavClip: (trackId: String?, wav: PluginEntity) -> Unit,
    onSelectClip: (String?) -> Unit,
    onMoveClip: (clipId: String, targetTrackId: String, targetStartBeat: Double) -> Unit,
    onNudgeSelectedClip: (Double) -> Unit,
    onDuplicateSelectedClip: () -> Unit,
    onDeleteSelectedClip: () -> Unit,
    onVerifySources: () -> Unit,
    onDismissImportFeedback: () -> Unit,
    onSetPlayheadBeat: (Double) -> Unit,
    onSetSnapMode: (ArrangementSnapMode) -> Unit,
    onSetTotalBars: (Int) -> Unit,
    onUpdateViewport: ((ArrangementViewport) -> ArrangementViewport) -> Unit,
    saveState: ProjectSaveUiState = ProjectSaveUiState(),
    onSaveProjectNow: () -> Unit = {},
    onOpenProjectsBrowser: () -> Unit = {},
    onSetTimeSignature: (Int, Int) -> Unit = { _, _ -> },
    onRelinkClip: (String) -> Unit = {},
    onOpenScreenMode: () -> Unit = {},
    exportUiState: ArrangementSelectedExportUiState = ArrangementSelectedExportUiState(),
    exportPlan: ArrangementExportPlan? = null,
    onOpenExportSelectedTracks: () -> Unit = {},
    onDismissExportSelectedTracks: () -> Unit = {},
    onToggleExportTrack: (String) -> Unit = {},
    onSelectAllExportTracks: () -> Unit = {},
    onDeselectAllExportTracks: () -> Unit = {},
    onUpdateExportSettings: ((ArrangementExportSettings) -> ArrangementExportSettings) -> Unit = {},
    onConfirmExportSelectedTracks: () -> Unit = {},
    onCancelExportSelectedTracks: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val screenConfig = LocalStudioScreenConfig.current
    val trackHeaderWidthDp = screenConfig.arrangementTrackHeaderWidth
    val trackHeightDp = screenConfig.arrangementTrackHeight
    val trackSpacingDp = screenConfig.arrangementTrackSpacing
    val rulerHeightDp = screenConfig.arrangementRulerHeight
    val baseBeatWidthPx = remember(density) {
        with(density) { ArrangementTimelineMath.BASE_BEAT_WIDTH_DP.dp.toPx() }
    }
    val trackHeightPx = remember(density, trackHeightDp) {
        with(density) { trackHeightDp.toPx() }
    }
    val trackSpacingPx = remember(density, trackSpacingDp) {
        with(density) { trackSpacingDp.toPx() }
    }
    val trackPitchPx = trackHeightPx + trackSpacingPx

    var timelineWidthPx by remember { mutableFloatStateOf(0f) }
    var showLibraryPickerDialog by remember { mutableStateOf(false) }
    var autoFollowPlayhead by remember { mutableStateOf(true) }
    var isUserTimelineGestureActive by remember { mutableStateOf(false) }

    val verticalScrollState = rememberScrollState()

    val selectedClip = remember(state.clips, state.selectedClipId) {
        state.clips.firstOrNull { it.id == state.selectedClipId }
    }
    val selectedTrackName = remember(state.tracks, selectedClip) {
        selectedClip?.let { clip -> state.tracks.firstOrNull { it.id == clip.trackId }?.name }
    }

    // Re-verify source accessibility off the main thread whenever returning to the Arrangement screen
    LaunchedEffect(Unit) {
        onVerifySources()
    }

    // Re-clamp viewport smoothly whenever project bar length or timeline width changes
    LaunchedEffect(state.totalBars, timelineWidthPx) {
        if (timelineWidthPx > 0f) {
            onUpdateViewport { vp ->
                ArrangementTimelineMath.clampViewport(
                    viewport = vp,
                    totalBars = state.totalBars,
                    baseBeatWidthPx = baseBeatWidthPx,
                    viewportWidthPx = timelineWidthPx
                )
            }
        }
    }

    val latestState by rememberUpdatedState(state)
    val latestPlaybackState by rememberUpdatedState(playbackState)
    val latestOnUpdateViewport by rememberUpdatedState(onUpdateViewport)
    val latestOnSetPlayhead by rememberUpdatedState(onSetPlayheadBeat)
    val latestOnSelectClip by rememberUpdatedState(onSelectClip)
    val latestOnMoveClip by rememberUpdatedState(onMoveClip)
    var activeDragPreview by remember { mutableStateOf<ActiveClipDragPreview?>(null) }

    // Phase 3.5: Smooth Playhead Auto-Follow derived directly from authoritative engine position.
    // Never mutates zoom or playhead position, and never fights manual user panning or clip drags.
    LaunchedEffect(
        playbackState.positionBeat,
        playbackState.isPlaying,
        autoFollowPlayhead,
        timelineWidthPx,
        isUserTimelineGestureActive,
        activeDragPreview
    ) {
        if (playbackState.isPlaying &&
            autoFollowPlayhead &&
            !isUserTimelineGestureActive &&
            activeDragPreview == null &&
            timelineWidthPx > 0f
        ) {
            onUpdateViewport { vp ->
                val nextScrollX = GlobalTransportMath.computeAutoFollowScrollX(
                    playheadBeat = playbackState.positionBeat,
                    viewport = vp,
                    totalBars = latestState.totalBars,
                    baseBeatWidthPx = baseBeatWidthPx,
                    viewportWidthPx = timelineWidthPx,
                    beatsPerBar = latestState.safeBeatsPerBar
                )
                if (abs(nextScrollX - vp.scrollX) > 1f) {
                    vp.copy(scrollX = nextScrollX)
                } else {
                    vp
                }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(StudioObsidian)
    ) {
        // Top Header Bar
        val headerBackBtnSize = screenConfig.scaledDp(36f, minDp = 30f, maxDp = 46f)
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
                modifier = Modifier.weight(1f)
            ) {
                IconButton(
                    onClick = onBackClick,
                    modifier = Modifier.size(headerBackBtnSize).testTag("arrangement_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back to previous screen",
                        tint = StudioTextPrimary,
                        modifier = Modifier.size(screenConfig.iconSize)
                    )
                }
                Icon(
                    imageVector = Icons.Filled.ViewTimeline,
                    contentDescription = null,
                    tint = ElectricBlueBright,
                    modifier = Modifier.size(screenConfig.iconSize)
                )
                Spacer(Modifier.width(screenConfig.controlSpacing))
                Column {
                    Text(
                        text = state.projectName,
                        style = MaterialTheme.typography.titleMedium,
                        color = StudioTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("arrangement_project_title")
                    )
                    Text(
                        text = "${state.bpm} BPM · ${state.timeSignatureLabel} · ${ArrangementTimelineMath.formatBarBeat(state.playheadBeat, state.safeBeatsPerBar)} · ${state.clips.size} clips",
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing)
            ) {
                // Quick Screen Mode & UI Scaling Trigger
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .clickable(onClick = onOpenScreenMode)
                        .testTag("arrangement_screen_mode_button"),
                    color = StudioNavyContainer,
                    border = BorderStroke(1.dp, StudioBorderStrong),
                    shape = RoundedCornerShape(7.dp)
                ) {
                    Box(modifier = Modifier.padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding)) {
                        Icon(
                            imageVector = Icons.Filled.AspectRatio,
                            contentDescription = "Screen Mode & UI Scaling",
                            tint = VividVioletBright,
                            modifier = Modifier.size(screenConfig.smallIconSize)
                        )
                    }
                }

                // Projects Browser Trigger
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .clickable(onClick = onOpenProjectsBrowser)
                        .testTag("arrangement_projects_button"),
                    color = StudioNavyContainer,
                    border = BorderStroke(1.dp, StudioBorderStrong),
                    shape = RoundedCornerShape(7.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.FolderOpen,
                            contentDescription = "Open Projects Browser",
                            tint = ElectricBlueBright,
                            modifier = Modifier.size(screenConfig.smallIconSize)
                        )
                        Text(
                            text = "Projects",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                // Manual Save & Live Autosave Feedback Pill
                val (saveLabel, saveColor, saveBg) = when (saveState.status) {
                    ProjectSaveStatus.SAVING -> Triple("Saving…", ElectricBlueBright, ElectricBlueContainer)
                    ProjectSaveStatus.SAVED -> Triple("Saved", StatusSupported, StatusSupportedBg)
                    ProjectSaveStatus.UNSAVED_CHANGES -> Triple("Save*", StatusUnverified, StatusUnverifiedBg)
                    ProjectSaveStatus.ERROR -> Triple("Retry", StatusUnsupported, StatusUnsupportedBg)
                    ProjectSaveStatus.IDLE -> Triple("Save", StudioTextSecondary, StudioNavyContainer)
                }
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = saveState.status != ProjectSaveStatus.SAVING, onClick = onSaveProjectNow)
                        .testTag("arrangement_save_button"),
                    color = saveBg,
                    border = BorderStroke(1.dp, saveColor.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Save,
                            contentDescription = "Save arrangement project",
                            tint = saveColor,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = saveLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = saveColor,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                val statusPillBg = when (playbackState.status) {
                    ArrangementPlaybackStatus.PLAYING -> StatusSupportedBg
                    ArrangementPlaybackStatus.ERROR -> StatusUnsupportedBg
                    else -> VividVioletContainer
                }
                val statusPillColor = when (playbackState.status) {
                    ArrangementPlaybackStatus.PLAYING -> StatusSupported
                    ArrangementPlaybackStatus.ERROR -> StatusUnsupported
                    else -> VividVioletBright
                }
                val statusPillText = when (playbackState.status) {
                    ArrangementPlaybackStatus.PLAYING -> "LIVE · ${playbackState.activeClipCount}"
                    ArrangementPlaybackStatus.PAUSED -> "PAUSED"
                    ArrangementPlaybackStatus.ERROR -> "ERR"
                    else -> "READY"
                }

                Surface(
                    color = statusPillBg,
                    border = BorderStroke(1.dp, statusPillColor.copy(alpha = 0.45f)),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = statusPillText,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusPillColor,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // Phase 3.4 & 3.5 Shared Multi-Clip Global Transport Strip (compact single row in short landscape or ultra-compact density)
        ArrangementTransportBar(
            playbackState = playbackState,
            playheadBeat = state.playheadBeat,
            compactSingleRow = screenConfig.isCompactHeight || screenConfig.isUltraCompactDensity,
            onTogglePlayPause = onTogglePlayPause,
            onStopPlayback = onStopPlayback,
            onRestartPlayback = {
                autoFollowPlayhead = true
                onRestartPlayback()
            },
            onSeekToMs = onSeekToMs
        )

        // Toolbar (Import WAVs, Horizontal Zoom, Fit, Reset, Follow, Snap, Bars, + Track, Library)
        ArrangementToolbar(
            viewport = state.viewport,
            snapMode = state.snapMode,
            totalBars = state.totalBars,
            isImportingWavs = state.isImportingWavs,
            onImportWavs = onImportWavsClick,
            onZoomOut = {
                val center = (timelineWidthPx * 0.5f).coerceAtLeast(0f)
                onUpdateViewport { vp ->
                    ArrangementTimelineMath.zoomHorizontalAroundFocal(
                        viewport = vp,
                        scaleX = 1f / ArrangementTimelineMath.BUTTON_ZOOM_FACTOR,
                        prevFocalX = center,
                        currFocalX = center,
                        totalBars = state.totalBars,
                        baseBeatWidthPx = baseBeatWidthPx,
                        viewportWidthPx = timelineWidthPx
                    )
                }
            },
            onZoomIn = {
                val center = (timelineWidthPx * 0.5f).coerceAtLeast(0f)
                onUpdateViewport { vp ->
                    ArrangementTimelineMath.zoomHorizontalAroundFocal(
                        viewport = vp,
                        scaleX = ArrangementTimelineMath.BUTTON_ZOOM_FACTOR,
                        prevFocalX = center,
                        currFocalX = center,
                        totalBars = state.totalBars,
                        baseBeatWidthPx = baseBeatWidthPx,
                        viewportWidthPx = timelineWidthPx
                    )
                }
            },
            onFitProject = {
                onUpdateViewport {
                    ArrangementTimelineMath.fitToProject(
                        clips = state.clips,
                        totalBars = state.totalBars,
                        baseBeatWidthPx = baseBeatWidthPx,
                        viewportWidthPx = timelineWidthPx
                    )
                }
            },
            onResetZoom = {
                onUpdateViewport {
                    ArrangementTimelineMath.resetZoom(
                        totalBars = state.totalBars,
                        baseBeatWidthPx = baseBeatWidthPx,
                        viewportWidthPx = timelineWidthPx
                    )
                }
            },
            onSnapModeChange = onSetSnapMode,
            onTotalBarsChange = onSetTotalBars,
            onAddTrack = onAddTrack,
            onOpenLibraryPicker = { showLibraryPickerDialog = true },
            autoFollowPlayhead = autoFollowPlayhead,
            onToggleAutoFollow = { autoFollowPlayhead = !autoFollowPlayhead },
            timeSignatureLabel = state.timeSignatureLabel,
            onTimeSignatureChange = onSetTimeSignature,
            onOpenExportSelectedTracks = onOpenExportSelectedTracks
        )

        if (state.isImportingWavs) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = ElectricBlueBright,
                trackColor = StudioNavyDeep
            )
        }

        // Dismissible Import Success / Warning / Error Banner
        state.importFeedback?.let { feedback ->
            ArrangementImportFeedbackBanner(
                feedback = feedback,
                onDismiss = onDismissImportFeedback
            )
        }

        // Phase 3.6 Missing / Revoked SAF Audio File Warning & Relink Banner
        val firstMissingClip = remember(state.clips) {
            state.clips.firstOrNull { !it.isSourceAccessible }
        }
        if (state.missingSourceClipCount > 0 && firstMissingClip != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("arrangement_missing_files_banner"),
                color = StatusUnverifiedBg,
                border = BorderStroke(1.dp, StatusUnverified.copy(alpha = 0.55f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = "Missing audio files warning",
                            tint = StatusUnverified,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (state.missingSourceClipCount == 1) {
                                "1 audio clip source is missing or revoked (${firstMissingClip.name})."
                            } else {
                                "${state.missingSourceClipCount} audio clips have missing or revoked source files."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .clickable { onRelinkClip(firstMissingClip.id) }
                            .testTag("arrangement_banner_relink_button"),
                        color = StatusUnverified.copy(alpha = 0.22f),
                        border = BorderStroke(1.dp, StatusUnverified),
                        shape = RoundedCornerShape(7.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Link,
                                contentDescription = null,
                                tint = StatusUnverified,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "Relink WAV",
                                style = MaterialTheme.typography.labelSmall,
                                color = StatusUnverified,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }

        // Ruler Row: Corner Track Column Header + Synchronized Bar/Beat Ruler
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(rulerHeightDp)
                .background(StudioNavyDeep)
        ) {
            Box(
                modifier = Modifier
                    .width(trackHeaderWidthDp)
                    .fillMaxHeight()
                    .background(StudioNavyDeep)
                    .border(0.5.dp, StudioBorderSubtle)
                    .padding(horizontal = screenConfig.chipHorizontalPadding),
                contentAlignment = Alignment.CenterStart
            ) {
                Text(
                    text = "TRACKS (${state.tracks.size})",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextSecondary,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(StudioBorderStrong)
            )
            ArrangementTimelineRuler(
                viewport = state.viewport,
                bpm = state.bpm,
                beatsPerBar = state.safeBeatsPerBar,
                totalBars = state.totalBars,
                totalBeats = state.totalBeats,
                playheadBeat = state.playheadBeat,
                baseBeatWidthPx = baseBeatWidthPx,
                onWidthMeasured = { w -> timelineWidthPx = w },
                onSetPlayheadBeat = onSetPlayheadBeat,
                onViewportTransform = onUpdateViewport,
                modifier = Modifier.weight(1f)
            )
        }

        // Main Vertically Synchronized Track Headers + Timeline Lanes
        val trackCount = state.tracks.size
        val contentHeightDp = remember(trackCount, trackHeightDp, trackSpacingDp) {
            trackHeightDp * trackCount +
                trackSpacingDp * (trackCount - 1).coerceAtLeast(0) + 12.dp
        }
        val trackIndexById = remember(state.tracks) {
            state.tracks.mapIndexed { idx, tr -> tr.id to idx }.toMap()
        }
        val trackById = remember(state.tracks) {
            state.tracks.associateBy { it.id }
        }
        val clipCountByTrack = remember(state.clips) {
            state.clips.groupingBy { it.trackId }.eachCount()
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(verticalScrollState)
                    .padding(top = 3.dp, bottom = 6.dp)
            ) {
                // Left Track Header Column
                Column(
                    modifier = Modifier
                        .width(trackHeaderWidthDp)
                        .padding(horizontal = 3.dp),
                    verticalArrangement = Arrangement.spacedBy(trackSpacingDp)
                ) {
                    state.tracks.forEach { track ->
                        ArrangementTrackHeader(
                            track = track,
                            clipCount = clipCountByTrack[track.id] ?: 0,
                            isSelected = state.selectedTrackId == track.id,
                            isAudible = state.isTrackAudible(track),
                            canRemoveTrack = state.tracks.size > 1,
                            onSelectTrack = { onSelectTrack(track.id) },
                            onToggleMute = { onToggleTrackMute(track.id) },
                            onToggleSolo = { onToggleTrackSolo(track.id) },
                            onRemoveEmptyTrack = { onRemoveEmptyTrack(track.id) },
                            trackHeaderWidthDp = (trackHeaderWidthDp - 6.dp).coerceAtLeast(60.dp),
                            trackHeightDp = trackHeightDp
                        )
                    }
                }

                // Divider between track headers and timeline canvas
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(contentHeightDp)
                        .background(StudioBorderStrong)
                )

                // Right Timeline Lanes + Clips Overlay + Playhead
                // Centralized gesture handling in this stationary container eliminates `.offset`
                // pointer feedback loops and cleanly separates single-finger clip dragging from
                // horizontal timeline panning, vertical track scrolling, and two-finger pinch zoom.
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(contentHeightDp)
                        .clipToBounds()
                        .pointerInput(baseBeatWidthPx, timelineWidthPx, trackHeightPx, trackPitchPx) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val downState = latestState
                                val viewportW = timelineWidthPx.coerceAtLeast(size.width.toFloat())

                                val hitClip = ArrangementTimelineMath.hitTestClip(
                                    screenX = down.position.x,
                                    screenY = down.position.y,
                                    clips = downState.clips,
                                    tracks = downState.tracks,
                                    selectedClipId = downState.selectedClipId,
                                    viewport = downState.viewport,
                                    baseBeatWidthPx = baseBeatWidthPx,
                                    viewportWidthPx = viewportW,
                                    trackHeightPx = trackHeightPx,
                                    trackPitchPx = trackPitchPx
                                )
                                val hitTrackIdx = if (hitClip != null) {
                                    downState.tracks.indexOfFirst { it.id == hitClip.trackId }.coerceAtLeast(0)
                                } else {
                                    -1
                                }

                                var hadMultiTouch = false
                                var isDraggingClip = false
                                var hasPannedTimeline = false
                                var totalDragDist = 0f
                                var prevSingleX = down.position.x
                                var prevFocalX = down.position.x
                                var prevSpanX = 0f
                                val dragTouchSlopPx = 8f

                                while (true) {
                                    val event = awaitPointerEvent()
                                    val pressed = event.changes.filter { it.pressed }
                                    if (pressed.isEmpty()) break

                                    // 1. Two-finger pinch zoom & centroid pan — ALWAYS cancels any clip drag
                                    if (pressed.size >= 2) {
                                        if (isDraggingClip || activeDragPreview != null) {
                                            isDraggingClip = false
                                            activeDragPreview = null
                                        }
                                        val p1 = pressed[0].position
                                        val p2 = pressed[1].position
                                        val currFocalX = (p1.x + p2.x) * 0.5f
                                        val currSpanX = abs(p1.x - p2.x).coerceAtLeast(16f)
                                        if (hadMultiTouch && prevSpanX > 0f) {
                                            val scaleX = (currSpanX / prevSpanX).coerceIn(0.6f, 1.6f)
                                            latestOnUpdateViewport { vp ->
                                                ArrangementTimelineMath.zoomHorizontalAroundFocal(
                                                    viewport = vp,
                                                    scaleX = scaleX,
                                                    prevFocalX = prevFocalX,
                                                    currFocalX = currFocalX,
                                                    totalBars = latestState.totalBars,
                                                    baseBeatWidthPx = baseBeatWidthPx,
                                                    viewportWidthPx = viewportW,
                                                    beatsPerBar = latestState.safeBeatsPerBar
                                                )
                                            }
                                        }
                                        hadMultiTouch = true
                                        prevFocalX = currFocalX
                                        prevSpanX = currSpanX
                                        pressed.forEach { it.consume() }
                                        continue
                                    }

                                    if (hadMultiTouch) continue

                                    val change = pressed.first()
                                    val dxStep = change.position.x - prevSingleX
                                    val dyStep = change.position.y - change.previousPosition.y
                                    prevSingleX = change.position.x
                                    totalDragDist += hypot(dxStep, dyStep)

                                    if (hitClip != null) {
                                        // 2. Single-finger drag on a clip -> move horizontally & vertically
                                        val totalDx = change.position.x - down.position.x
                                        val totalDy = change.position.y - down.position.y
                                        if (!isDraggingClip && hypot(totalDx, totalDy) >= dragTouchSlopPx) {
                                            isDraggingClip = true
                                            latestOnSelectClip(hitClip.id)
                                        }

                                        if (isDraggingClip) {
                                            // Consume both X and Y immediately so parent verticalScroll
                                            // cannot steal cross-track vertical clip drags.
                                            change.consume()

                                            val curState = latestState
                                            val bw = ArrangementTimelineMath.beatWidthPxDouble(
                                                baseBeatWidthPx = baseBeatWidthPx,
                                                zoomX = curState.viewport.zoomX
                                            ).coerceAtLeast(0.5)
                                            val deltaBeats = totalDx.toDouble() / bw
                                            val rawStartBeat = (hitClip.startBeat + deltaBeats).coerceAtLeast(0.0)
                                            val maxAllowedStart = (ArrangementTimelineMath.MAX_TOTAL_BARS *
                                                curState.safeBeatsPerBar.toDouble() - hitClip.durationBeats)
                                                .coerceAtLeast(0.0)
                                            val snappedBeat = ArrangementTimelineMath.snapBeat(
                                                rawBeat = rawStartBeat,
                                                snapMode = curState.snapMode,
                                                beatsPerBar = curState.safeBeatsPerBar
                                            ).coerceIn(0.0, maxAllowedStart)

                                            val trackDelta = if (trackPitchPx > 0f) {
                                                (totalDy / trackPitchPx).roundToInt()
                                            } else {
                                                0
                                            }
                                            val targetTrackIdx = (hitTrackIdx + trackDelta)
                                                .coerceIn(0, (curState.tracks.size - 1).coerceAtLeast(0))

                                            activeDragPreview = ActiveClipDragPreview(
                                                clipId = hitClip.id,
                                                initialTrackIndex = hitTrackIdx,
                                                initialStartBeat = hitClip.startBeat,
                                                previewTrackIndex = targetTrackIdx,
                                                previewStartBeat = snappedBeat,
                                                durationBeats = hitClip.durationBeats
                                            )
                                        }
                                    } else {
                                        // 3. Single-finger drag on empty timeline -> horizontal pan
                                        //    (vertical drags left unconsumed for smooth track list scroll)
                                        if (abs(dxStep) > 2f && abs(dxStep) >= abs(dyStep) * 0.85f) {
                                            hasPannedTimeline = true
                                            isUserTimelineGestureActive = true
                                            if (latestPlaybackState.isPlaying) {
                                                // Pause auto-follow when user manually pans away during playback
                                                autoFollowPlayhead = false
                                            }
                                            latestOnUpdateViewport { vp ->
                                                ArrangementTimelineMath.panHorizontal(
                                                    viewport = vp,
                                                    deltaScreenX = dxStep,
                                                    totalBars = latestState.totalBars,
                                                    baseBeatWidthPx = baseBeatWidthPx,
                                                    viewportWidthPx = viewportW,
                                                    beatsPerBar = latestState.safeBeatsPerBar
                                                )
                                            }
                                            change.consume()
                                        }
                                    }
                                }
                                isUserTimelineGestureActive = false

                                // Gesture release: commit clip move OR perform clean tap action
                                val pendingPreview = activeDragPreview
                                if (isDraggingClip && !hadMultiTouch && pendingPreview != null && hitClip != null) {
                                    val targetTrackId = latestState.tracks
                                        .getOrNull(pendingPreview.previewTrackIndex)?.id
                                        ?: hitClip.trackId
                                    activeDragPreview = null
                                    latestOnMoveClip(
                                        hitClip.id,
                                        targetTrackId,
                                        pendingPreview.previewStartBeat
                                    )
                                } else {
                                    activeDragPreview = null
                                    if (!hadMultiTouch && !isDraggingClip && !hasPannedTimeline && totalDragDist < 12f) {
                                        if (hitClip != null) {
                                            // Clean tap on clip -> select ONLY (never starts playback or deletes)
                                            latestOnSelectClip(hitClip.id)
                                        } else {
                                            // Clean tap on empty timeline -> deselect clip & move playhead
                                            val tappedBeat = ArrangementTimelineMath.screenXToBeat(
                                                screenX = down.position.x,
                                                viewport = latestState.viewport,
                                                totalBeats = latestState.totalBeats,
                                                baseBeatWidthPx = baseBeatWidthPx
                                            )
                                            latestOnSelectClip(null)
                                            latestOnSetPlayhead(tappedBeat)
                                        }
                                    }
                                }
                            }
                        }
                        .testTag("arrangement_timeline_grid")
                ) {
                    val effectiveViewportW = timelineWidthPx.coerceAtLeast(1f)
                    val safeBpb = state.safeBeatsPerBar

                    // Background Grid Canvas (shares exact ArrangementTimelineMath coordinate system)
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val beatW = ArrangementTimelineMath.beatWidthPxDouble(baseBeatWidthPx, state.viewport.zoomX)
                        val barW = (beatW * safeBpb.toDouble()).toFloat()
                        val totalBeatsInt = state.totalBeats.toInt()
                        val firstBeat = (state.viewport.scrollX.toDouble() / beatW).toInt().coerceAtLeast(0)
                        val lastBeat = ((state.viewport.scrollX.toDouble() + size.width.toDouble()) / beatW)
                            .toInt()
                            .coerceAtMost(totalBeatsInt)

                        // Alternating bar shading
                        val firstBar = (firstBeat / safeBpb).coerceAtLeast(0)
                        val lastBar = (lastBeat / safeBpb).coerceAtMost(state.totalBars - 1)
                        val barStride = when {
                            barW >= 12f -> 1
                            barW >= 4f -> 4
                            else -> 16
                        }
                        for (bar in firstBar..lastBar step barStride) {
                            if ((bar / barStride) % 2 == 1) {
                                val left = ArrangementTimelineMath.beatToScreenX(
                                    beat = bar * safeBpb.toDouble(),
                                    viewport = state.viewport,
                                    baseBeatWidthPx = baseBeatWidthPx
                                )
                                drawRect(
                                    color = StudioNavyDeep.copy(alpha = 0.55f),
                                    topLeft = Offset(left, 0f),
                                    size = Size(barW * barStride, size.height)
                                )
                            }
                        }

                        // Track lane backgrounds & lane separators (highlight drop target track while dragging)
                        val dragTargetTrackIdx = activeDragPreview?.previewTrackIndex
                        state.tracks.forEachIndexed { index, track ->
                            val topY = index * trackPitchPx
                            val isDragTarget = dragTargetTrackIdx == index
                            val isSelectedTrack = track.id == state.selectedTrackId
                            drawRect(
                                color = when {
                                    isDragTarget -> ElectricBlueBright.copy(alpha = 0.20f)
                                    isSelectedTrack -> ElectricBlueContainer.copy(alpha = 0.16f)
                                    index % 2 == 0 -> StudioNavySurface.copy(alpha = 0.28f)
                                    else -> Color.Transparent
                                },
                                topLeft = Offset(0f, topY),
                                size = Size(size.width, trackHeightPx)
                            )
                            drawLine(
                                color = if (isDragTarget) ElectricBlueBright.copy(alpha = 0.65f)
                                else StudioBorderSubtle.copy(alpha = 0.55f),
                                start = Offset(0f, topY + trackHeightPx),
                                end = Offset(size.width, topY + trackHeightPx),
                                strokeWidth = if (isDragTarget) 1.5f else 1f
                            )
                        }

                        // Adaptive vertical bar, beat & 1/8th gridlines (never dense-cluttered at wide zoom-out)
                        val barLineStep = when {
                            barW >= 24f -> 1
                            barW >= 10f -> 2
                            barW >= 5f -> 4
                            barW >= 2.5f -> 8
                            else -> 16
                        }
                        for (beat in firstBeat..lastBeat) {
                            val isBar = beat % safeBpb == 0
                            if (isBar) {
                                val barIdx = beat / safeBpb
                                if (barIdx % barLineStep != 0) continue
                            } else if (beatW < 18.0) {
                                continue
                            }
                            val x = ArrangementTimelineMath.beatToScreenX(
                                beat = beat.toDouble(),
                                viewport = state.viewport,
                                baseBeatWidthPx = baseBeatWidthPx
                            )
                            drawLine(
                                color = if (isBar) StudioBorderStrong.copy(alpha = 0.72f)
                                else StudioBorderSubtle.copy(alpha = 0.42f),
                                start = Offset(x, 0f),
                                end = Offset(x, size.height),
                                strokeWidth = if (isBar) 1.35f else 0.9f
                            )
                            if (beatW >= 68.0 && beat < totalBeatsInt) {
                                val halfX = (x + beatW * 0.5).toFloat()
                                drawLine(
                                    color = StudioBorderSubtle.copy(alpha = 0.22f),
                                    start = Offset(halfX, 0f),
                                    end = Offset(halfX, size.height),
                                    strokeWidth = 0.75f
                                )
                            }
                        }
                    }

                    // Single Overlay Layer for All Clips — rendered strictly over viewport-clipped slices
                    val clipTopInsetPx = with(density) { 2.dp.toPx() }
                    val dragPreview = activeDragPreview
                    state.clips.forEach { clip ->
                        val trIndex = trackIndexById[clip.trackId] ?: return@forEach
                        val parentTrack = trackById[clip.trackId] ?: return@forEach
                        val isSelected = clip.id == state.selectedClipId
                        val isBeingDragged = dragPreview?.clipId == clip.id
                        val waveformState = clip.sourceUri?.let { state.waveformsByUri[it] }
                            ?: ClipWaveformState.Idle

                        // Render origin ghost when dragging so user can compare original vs destination
                        val originSlice = ArrangementTimelineMath.clipVisualSlice(
                            clipStartBeat = clip.startBeat,
                            clipDurationBeats = clip.durationBeats,
                            viewport = state.viewport,
                            baseBeatWidthPx = baseBeatWidthPx,
                            viewportWidthPx = effectiveViewportW
                        )
                        if (originSlice != null) {
                            val originY = trIndex * trackPitchPx + clipTopInsetPx
                            key(if (isBeingDragged) "ghost_${clip.id}" else clip.id) {
                                ArrangementClipBlock(
                                    clip = clip,
                                    slice = originSlice,
                                    waveformState = waveformState,
                                    trackAccent = parentTrack.color.toAccentColor(),
                                    isSelected = isSelected && !isBeingDragged,
                                    isTrackAudible = state.isTrackAudible(parentTrack),
                                    isDragging = false,
                                    isGhostOrigin = isBeingDragged,
                                    beatsPerBar = safeBpb,
                                    trackHeightDp = trackHeightDp,
                                    modifier = Modifier
                                        .offset { IntOffset(originSlice.screenLeftPx.roundToInt(), originY.roundToInt()) }
                                        .zIndex(if (isSelected && !isBeingDragged) 2f else 1f)
                                )
                            }
                        }

                        // Render live prospective destination clip & position badge during active drag
                        if (isBeingDragged && dragPreview != null) {
                            val previewTrack = state.tracks.getOrNull(dragPreview.previewTrackIndex) ?: parentTrack
                            val previewSlice = ArrangementTimelineMath.clipVisualSlice(
                                clipStartBeat = dragPreview.previewStartBeat,
                                clipDurationBeats = dragPreview.durationBeats,
                                viewport = state.viewport,
                                baseBeatWidthPx = baseBeatWidthPx,
                                viewportWidthPx = effectiveViewportW
                            )
                            if (previewSlice != null) {
                                val previewY = dragPreview.previewTrackIndex * trackPitchPx + clipTopInsetPx
                                key("drag_${clip.id}") {
                                    ArrangementClipBlock(
                                        clip = clip.copy(
                                            trackId = previewTrack.id,
                                            startBeat = dragPreview.previewStartBeat
                                        ),
                                        slice = previewSlice,
                                        waveformState = waveformState,
                                        trackAccent = previewTrack.color.toAccentColor(),
                                        isSelected = true,
                                        isTrackAudible = state.isTrackAudible(previewTrack),
                                        isDragging = true,
                                        isGhostOrigin = false,
                                        beatsPerBar = safeBpb,
                                        trackHeightDp = trackHeightDp,
                                        modifier = Modifier
                                            .offset {
                                                IntOffset(
                                                    previewSlice.screenLeftPx.roundToInt(),
                                                    previewY.roundToInt()
                                                )
                                            }
                                            .zIndex(4f)
                                    )
                                }
                                // Floating live destination HUD pill (Track · Bar/Beat · Seconds)
                                val secPos = ArrangementTimelineMath.beatsToSeconds(
                                    dragPreview.previewStartBeat,
                                    state.bpm
                                )
                                val hudX = previewSlice.screenLeftPx
                                    .coerceIn(6f, (effectiveViewportW - 190f).coerceAtLeast(6f))
                                val hudY = (previewY - with(density) { 24.dp.toPx() }).coerceAtLeast(4f)
                                Surface(
                                    color = StudioObsidian.copy(alpha = 0.94f),
                                    border = BorderStroke(1.dp, ElectricBlueBright),
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier
                                        .offset { IntOffset(hudX.roundToInt(), hudY.roundToInt()) }
                                        .zIndex(5f)
                                        .testTag("arrangement_drag_preview_hud")
                                ) {
                                    Text(
                                        text = "${previewTrack.name} · ${
                                            ArrangementTimelineMath.formatBarBeat(
                                                dragPreview.previewStartBeat,
                                                safeBpb
                                            )
                                        } (${ArrangementTimelineMath.formatTimeSeconds(secPos, showTenths = true)})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ElectricBlueBright,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Full-height Playhead Line Overlay
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(6f)
                    ) {
                        val phX = ArrangementTimelineMath.beatToScreenX(
                            beat = state.playheadBeat,
                            viewport = state.viewport,
                            baseBeatWidthPx = baseBeatWidthPx
                        )
                        if (phX in -4f..(size.width + 4f)) {
                            drawLine(
                                color = ElectricBlueBright,
                                start = Offset(phX, 0f),
                                end = Offset(phX, size.height),
                                strokeWidth = 2.2f
                            )
                        }
                    }
                }
            }

            // Clear Empty State Card when no clips are placed yet
            if (state.clips.isEmpty() && !state.isImportingWavs) {
                ArrangementEmptyStateCard(
                    hasLibraryWavs = playableWavs.isNotEmpty(),
                    onImportWavsClick = onImportWavsClick,
                    onPickLibraryClick = { showLibraryPickerDialog = true },
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(start = trackHeaderWidthDp + 12.dp, end = 16.dp)
                )
            }
        }

        // Contextual Bottom Inspector / Duplicate / Delete Bar
        val nudgeDelta = when (state.snapMode) {
            ArrangementSnapMode.BAR -> 4.0
            ArrangementSnapMode.BEAT -> 1.0
            ArrangementSnapMode.HALF_BEAT -> 0.5
            ArrangementSnapMode.QUARTER_BEAT -> 0.25
            ArrangementSnapMode.NONE -> 0.5
        }
        ArrangementSelectedClipBar(
            selectedClip = selectedClip,
            selectedTrackName = selectedTrackName,
            playheadBeat = state.playheadBeat,
            trackCount = state.tracks.size,
            clipCount = state.clips.size,
            snapMode = state.snapMode,
            playbackState = playbackState,
            onNudgeLeft = { onNudgeSelectedClip(-nudgeDelta) },
            onNudgeRight = { onNudgeSelectedClip(nudgeDelta) },
            onDuplicateSelectedClip = onDuplicateSelectedClip,
            onDeleteSelectedClip = onDeleteSelectedClip,
            onRelinkSelectedClip = onRelinkClip
        )
    }

    if (showLibraryPickerDialog) {
        LibraryWavPickerDialog(
            state = state,
            playableWavs = playableWavs,
            onDismiss = { showLibraryPickerDialog = false },
            onImportFromDevice = {
                showLibraryPickerDialog = false
                onImportWavsClick()
            },
            onSelectLibraryWav = { trackId, wav ->
                onAddWavClip(trackId, wav)
                showLibraryPickerDialog = false
            }
        )
    }

    if (exportUiState.isDialogOpen && exportPlan != null) {
        ArrangementSelectedExportDialog(
            uiState = exportUiState,
            plan = exportPlan,
            onDismiss = onDismissExportSelectedTracks,
            onToggleTrack = onToggleExportTrack,
            onSelectAll = onSelectAllExportTracks,
            onDeselectAll = onDeselectAllExportTracks,
            onUpdateSettings = onUpdateExportSettings,
            onStartExport = onConfirmExportSelectedTracks,
            onCancelExport = onCancelExportSelectedTracks
        )
    }
}

@Composable
private fun ArrangementTransportBar(
    playbackState: ArrangementPlaybackState,
    playheadBeat: Double,
    compactSingleRow: Boolean = false,
    onTogglePlayPause: () -> Unit,
    onStopPlayback: () -> Unit,
    onRestartPlayback: () -> Unit,
    onSeekToMs: (Long) -> Unit
) {
    val screenConfig = LocalStudioScreenConfig.current
    val isPlaying = playbackState.isPlaying
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }

    val durationMs = playbackState.durationMs.coerceAtLeast(0L)
    val liveFraction = if (durationMs > 0L) {
        (playbackState.positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val displayFraction = if (isScrubbing) scrubFraction else liveFraction
    val displayPosMs = if (isScrubbing && durationMs > 0L) {
        (scrubFraction * durationMs).roundToLong().coerceIn(0L, durationMs)
    } else {
        playbackState.positionMs
    }

    if (compactSingleRow) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(StudioNavyDeep)
                .border(0.5.dp, StudioBorderSubtle)
                .padding(horizontal = screenConfig.toolbarHorizontalPadding, vertical = screenConfig.toolbarVerticalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing)
        ) {
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .clickable(onClick = onTogglePlayPause)
                    .testTag("arrangement_play_pause_button"),
                color = if (isPlaying) StatusSupported else ElectricBlue,
                shape = RoundedCornerShape(7.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = screenConfig.chipHorizontalPadding + 1.dp, vertical = screenConfig.chipVerticalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (isPlaying) "Pause arrangement playback" else "Play arrangement",
                        tint = StudioObsidian,
                        modifier = Modifier.size(screenConfig.smallIconSize + 1.dp)
                    )
                    Text(
                        text = if (isPlaying) "Pause" else "Play",
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioObsidian,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .clickable(onClick = onStopPlayback)
                    .testTag("arrangement_stop_button"),
                color = StudioNavyContainer,
                border = BorderStroke(1.dp, StudioBorderStrong),
                shape = RoundedCornerShape(7.dp)
            ) {
                Box(modifier = Modifier.padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding)) {
                    Icon(Icons.Filled.Stop, contentDescription = "Stop arrangement playback", tint = StudioTextPrimary, modifier = Modifier.size(screenConfig.smallIconSize + 1.dp))
                }
            }
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .clickable(onClick = onRestartPlayback)
                    .testTag("arrangement_restart_button"),
                color = StudioNavyContainer,
                border = BorderStroke(1.dp, StudioBorderStrong),
                shape = RoundedCornerShape(7.dp)
            ) {
                Box(modifier = Modifier.padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding)) {
                    Icon(Icons.Filled.Replay, contentDescription = "Restart arrangement from beginning", tint = ElectricBlueBright, modifier = Modifier.size(screenConfig.smallIconSize + 1.dp))
                }
            }
            if (durationMs > 0L) {
                Slider(
                    value = displayFraction.coerceIn(0f, 1f),
                    onValueChange = { frac ->
                        isScrubbing = true
                        scrubFraction = frac.coerceIn(0f, 1f)
                    },
                    onValueChangeFinished = {
                        val targetMs = (scrubFraction * durationMs).roundToLong().coerceIn(0L, durationMs)
                        isScrubbing = false
                        onSeekToMs(targetMs)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(screenConfig.scaledDp(20f, minDp = 16f, maxDp = 28f))
                        .testTag("arrangement_seek_slider"),
                    colors = SliderDefaults.colors(
                        thumbColor = if (isPlaying) StatusSupported else ElectricBlueBright,
                        activeTrackColor = if (isPlaying) StatusSupported else ElectricBlue,
                        inactiveTrackColor = StudioBorderStrong
                    )
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            Text(
                text = "${formatArrangementTime(displayPosMs)} / ${formatArrangementTime(durationMs)}",
                style = MaterialTheme.typography.labelSmall,
                color = if (isPlaying) StatusSupported else StudioTextPrimary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(StudioNavyDeep)
            .border(0.5.dp, StudioBorderSubtle)
            .padding(horizontal = screenConfig.toolbarHorizontalPadding, vertical = screenConfig.toolbarVerticalPadding + 1.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Play / Pause Primary Transport Button
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onTogglePlayPause)
                        .testTag("arrangement_play_pause_button"),
                    color = if (isPlaying) StatusSupported else ElectricBlue,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (isPlaying) "Pause arrangement playback" else "Play arrangement",
                            tint = StudioObsidian,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (isPlaying) "Pause" else "Play",
                            style = MaterialTheme.typography.labelMedium,
                            color = StudioObsidian,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Stop Button
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onStopPlayback)
                        .testTag("arrangement_stop_button"),
                    color = StudioNavyContainer,
                    border = BorderStroke(1.dp, StudioBorderStrong),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Stop,
                            contentDescription = "Stop arrangement playback",
                            tint = StudioTextPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // Restart Button
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onRestartPlayback)
                        .testTag("arrangement_restart_button"),
                    color = StudioNavyContainer,
                    border = BorderStroke(1.dp, StudioBorderStrong),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Replay,
                            contentDescription = "Restart arrangement from beginning",
                            tint = ElectricBlueBright,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "${formatArrangementTime(displayPosMs)} / ${formatArrangementTime(durationMs)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isPlaying) StatusSupported else StudioTextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Text(
                    text = playbackState.errorMessage
                        ?: "${ArrangementTimelineMath.formatBarBeat(playheadBeat)} · ${
                            String.format(Locale.US, "%.1f kHz", playbackState.outputSampleRate / 1000.0)
                        }",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (playbackState.errorMessage != null) StatusUnsupported else StudioTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (durationMs > 0L) {
            Slider(
                value = displayFraction.coerceIn(0f, 1f),
                onValueChange = { frac ->
                    isScrubbing = true
                    scrubFraction = frac.coerceIn(0f, 1f)
                },
                onValueChangeFinished = {
                    val targetMs = (scrubFraction * durationMs).roundToLong().coerceIn(0L, durationMs)
                    isScrubbing = false
                    onSeekToMs(targetMs)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(24.dp)
                    .padding(top = 2.dp)
                    .testTag("arrangement_seek_slider"),
                colors = SliderDefaults.colors(
                    thumbColor = if (isPlaying) StatusSupported else ElectricBlueBright,
                    activeTrackColor = if (isPlaying) StatusSupported else ElectricBlue,
                    inactiveTrackColor = StudioBorderStrong
                )
            )
        }
    }
}

private fun formatArrangementTime(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val totalTenths = safe / 100L
    val tenths = totalTenths % 10L
    val totalSec = totalTenths / 10L
    val sec = totalSec % 60L
    val min = totalSec / 60L
    return String.format(Locale.US, "%02d:%02d.%d", min, sec, tenths)
}

@Composable
private fun ArrangementImportFeedbackBanner(
    feedback: ArrangementImportFeedback,
    onDismiss: () -> Unit
) {
    val bgColor = when {
        feedback.isError -> StatusUnsupportedBg
        feedback.isWarning -> StatusUnverifiedBg
        else -> StatusSupportedBg
    }
    val accentColor = when {
        feedback.isError -> StatusUnsupported
        feedback.isWarning -> StatusUnverified
        else -> StatusSupported
    }
    val icon = when {
        feedback.isError -> Icons.Filled.ErrorOutline
        feedback.isWarning -> Icons.Filled.Warning
        else -> Icons.Filled.CheckCircle
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(bgColor)
            .border(0.5.dp, accentColor.copy(alpha = 0.55f))
            .padding(horizontal = 12.dp, vertical = 7.dp)
            .testTag("arrangement_import_feedback_banner"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(icon, contentDescription = null, tint = accentColor, modifier = Modifier.size(18.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = feedback.title,
                style = MaterialTheme.typography.labelMedium,
                color = StudioTextPrimary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            feedback.detail?.let { detail ->
                Text(
                    text = detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        IconButton(
            onClick = onDismiss,
            modifier = Modifier
                .size(28.dp)
                .testTag("arrangement_dismiss_feedback")
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "Dismiss import status",
                tint = StudioTextSecondary,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun ArrangementEmptyStateCard(
    hasLibraryWavs: Boolean,
    onImportWavsClick: () -> Unit,
    onPickLibraryClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.testTag("arrangement_empty_state"),
        color = StudioNavySurface.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, StudioBorderStrong),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.AudioFile,
                contentDescription = null,
                tint = ElectricBlueBright,
                modifier = Modifier.size(28.dp)
            )
            Text(
                text = "No WAV Clips on Timeline",
                style = MaterialTheme.typography.titleSmall,
                color = StudioTextPrimary,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Import one or multiple .wav files from storage to arrange clips across tracks. Metadata is streamed from headers without loading full files into RAM.",
                style = MaterialTheme.typography.bodySmall,
                color = StudioTextSecondary,
                textAlign = TextAlign.Center
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onImportWavsClick,
                    colors = ButtonDefaults.buttonColors(containerColor = ElectricBlue),
                    modifier = Modifier.testTag("arrangement_empty_import_button")
                ) {
                    Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import Audio")
                }
                if (hasLibraryWavs) {
                    OutlinedButton(
                        onClick = onPickLibraryClick,
                        border = BorderStroke(1.dp, VividVioletBright.copy(alpha = 0.6f)),
                        modifier = Modifier.testTag("arrangement_empty_library_button")
                    ) {
                        Icon(
                            Icons.Filled.LibraryMusic,
                            contentDescription = null,
                            tint = VividVioletBright,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text("Library", color = VividVioletBright)
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryWavPickerDialog(
    state: ArrangementState,
    playableWavs: List<PluginEntity>,
    onDismiss: () -> Unit,
    onImportFromDevice: () -> Unit,
    onSelectLibraryWav: (trackId: String?, wav: PluginEntity) -> Unit
) {
    val targetTrack = state.tracks.firstOrNull { it.id == state.selectedTrackId } ?: state.tracks.firstOrNull()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioNavySurface,
        title = {
            Text(
                text = "Add Audio from Library",
                style = MaterialTheme.typography.titleMedium,
                color = StudioTextPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Target: ${targetTrack?.name ?: "Track 1"} at ${ArrangementTimelineMath.formatBarBeat(state.playheadBeat)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricBlueBright
                )

                if (playableWavs.isEmpty()) {
                    Text(
                        text = "No supported WAV, MP3, or FLAC files in the studio library yet. Use Import Audio to select one or multiple .wav, .mp3, or .flac files from your device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioTextSecondary
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        playableWavs.take(6).forEach { wav ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onSelectLibraryWav(targetTrack?.id, wav) }
                                    .testTag("arrangement_library_wav_${wav.id}"),
                                color = StudioNavyContainer,
                                border = BorderStroke(1.dp, StudioBorderSubtle),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.AudioFile,
                                        contentDescription = null,
                                        tint = VividVioletBright,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = wav.name,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = StudioTextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val metaText = buildList {
                                            wav.durationMs?.let { ms ->
                                                val beats = ArrangementTimelineMath.durationMsToBeats(ms, state.bpm)
                                                add(ArrangementTimelineMath.formatClipDuration(ms, beats))
                                            }
                                            wav.sampleRate?.let { sr ->
                                                add(String.format(Locale.US, "%.1f kHz", sr / 1000.0))
                                            }
                                            wav.channels?.let { ch ->
                                                add(if (ch == 1) "Mono" else if (ch == 2) "Stereo" else "${ch}ch")
                                            }
                                            wav.bitDepth?.let { bits -> add("${bits}-bit") }
                                        }.joinToString(" · ")
                                        Text(
                                            text = metaText.ifEmpty { "${wav.formatName} audio file" },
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
        },
        confirmButton = {
            Button(
                onClick = onImportFromDevice,
                colors = ButtonDefaults.buttonColors(containerColor = ElectricBlue),
                modifier = Modifier.testTag("arrangement_dialog_import_wavs")
            ) {
                Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text("Import Audio")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = StudioTextSecondary)
            }
        }
    )
}
