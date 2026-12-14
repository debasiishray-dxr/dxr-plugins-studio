package studio.dxr.pluginstudio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.dxr.pluginstudio.arrangement.ArrangementPlaybackState
import studio.dxr.pluginstudio.arrangement.ArrangementPlaybackStatus
import studio.dxr.pluginstudio.model.ArrangementClip
import studio.dxr.pluginstudio.model.ArrangementSnapMode
import studio.dxr.pluginstudio.model.ArrangementTimelineMath
import studio.dxr.pluginstudio.model.ArrangementTrack
import studio.dxr.pluginstudio.model.ArrangementTrackColor
import studio.dxr.pluginstudio.model.ArrangementViewport
import studio.dxr.pluginstudio.model.ClipViewportSlice
import studio.dxr.pluginstudio.model.ClipWaveformState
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
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

fun ArrangementTrackColor.toAccentColor(): Color = when (this) {
    ArrangementTrackColor.ELECTRIC_BLUE -> ElectricBlue
    ArrangementTrackColor.VIVID_VIOLET -> VividViolet
    ArrangementTrackColor.CYAN -> Color(0xFF06B6D4)
    ArrangementTrackColor.EMERALD -> StatusSupported
    ArrangementTrackColor.AMBER -> StatusUnverified
    ArrangementTrackColor.ROSE -> Color(0xFFF43F5E)
}

@Composable
fun ArrangementToolbar(
    viewport: ArrangementViewport,
    snapMode: ArrangementSnapMode,
    totalBars: Int,
    isImportingWavs: Boolean,
    onImportWavs: () -> Unit,
    onZoomOut: () -> Unit,
    onZoomIn: () -> Unit,
    onFitProject: () -> Unit,
    onResetZoom: () -> Unit,
    onSnapModeChange: (ArrangementSnapMode) -> Unit,
    onTotalBarsChange: (Int) -> Unit,
    onAddTrack: () -> Unit,
    onOpenLibraryPicker: () -> Unit,
    autoFollowPlayhead: Boolean = true,
    onToggleAutoFollow: () -> Unit = {},
    timeSignatureLabel: String = "4/4",
    onTimeSignatureChange: (Int, Int) -> Unit = { _, _ -> },
    onOpenExportSelectedTracks: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    var snapMenuExpanded by remember { mutableStateOf(false) }
    var barsMenuExpanded by remember { mutableStateOf(false) }
    var timeSigMenuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(StudioNavyDeep)
            .border(1.dp, StudioBorderSubtle)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = screenConfig.toolbarHorizontalPadding, vertical = screenConfig.toolbarVerticalPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing)
    ) {
        // Primary SAF Multi-WAV Import
        ToolbarChipButton(
            label = if (isImportingWavs) "Importing..." else "Import WAVs",
            icon = Icons.Filled.UploadFile,
            accentColor = Color.White,
            containerColor = ElectricBlue,
            onClick = { if (!isImportingWavs) onImportWavs() },
            testTag = "arrangement_import_wavs_button"
        )

        // Horizontal Zoom Group
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(StudioObsidian)
                .border(1.dp, StudioBorderSubtle, RoundedCornerShape(8.dp))
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = "H",
                style = MaterialTheme.typography.labelSmall,
                color = ElectricBlueBright,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
            ToolbarIconButton(
                onClick = onZoomOut,
                contentDescription = "Zoom out timeline horizontally",
                testTag = "arrangement_zoom_out"
            ) {
                Icon(Icons.Filled.ZoomOut, contentDescription = null, tint = StudioTextPrimary, modifier = Modifier.size(screenConfig.smallIconSize + 1.dp))
            }
            Text(
                text = "${viewport.zoomXPercent}%",
                style = MaterialTheme.typography.labelSmall,
                color = StudioTextSecondary,
                modifier = Modifier
                    .padding(horizontal = 2.dp)
                    .testTag("arrangement_zoom_label")
            )
            ToolbarIconButton(
                onClick = onZoomIn,
                contentDescription = "Zoom in timeline horizontally",
                testTag = "arrangement_zoom_in"
            ) {
                Icon(Icons.Filled.ZoomIn, contentDescription = null, tint = StudioTextPrimary, modifier = Modifier.size(screenConfig.smallIconSize + 1.dp))
            }
        }

        // Fit-to-Project & Reset Zoom
        ToolbarChipButton(
            label = "Fit",
            icon = Icons.Filled.FitScreen,
            accentColor = ElectricBlueBright,
            onClick = onFitProject,
            testTag = "arrangement_fit_project"
        )
        ToolbarChipButton(
            label = "100%",
            icon = Icons.Filled.RestartAlt,
            accentColor = StudioTextSecondary,
            onClick = onResetZoom,
            testTag = "arrangement_reset_zoom"
        )

        // Playhead Auto-Follow Toggle
        ToolbarChipButton(
            label = if (autoFollowPlayhead) "Follow ON" else "Follow",
            icon = Icons.Filled.MyLocation,
            accentColor = if (autoFollowPlayhead) StatusSupported else StudioTextSecondary,
            containerColor = if (autoFollowPlayhead) StatusSupported.copy(alpha = 0.16f) else StudioNavyContainer,
            onClick = onToggleAutoFollow,
            testTag = "arrangement_follow_toggle"
        )

        // Snap-to-grid selector
        Box {
            ToolbarChipButton(
                label = "Snap ${snapMode.label}",
                icon = Icons.Filled.GridOn,
                accentColor = VividVioletBright,
                onClick = { snapMenuExpanded = true },
                testTag = "arrangement_snap_selector"
            )
            DropdownMenu(
                expanded = snapMenuExpanded,
                onDismissRequest = { snapMenuExpanded = false }
            ) {
                ArrangementSnapMode.entries.forEach { mode ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "${mode.label}${if (mode == snapMode) " ✓" else ""}",
                                color = if (mode == snapMode) ElectricBlueBright else StudioTextPrimary
                            )
                        },
                        onClick = {
                            snapMenuExpanded = false
                            onSnapModeChange(mode)
                        }
                    )
                }
            }
        }

        // Project bar length selector
        Box {
            ToolbarChipButton(
                label = "$totalBars Bars",
                icon = null,
                accentColor = StudioTextPrimary,
                onClick = { barsMenuExpanded = true },
                testTag = "arrangement_bars_selector"
            )
            DropdownMenu(
                expanded = barsMenuExpanded,
                onDismissRequest = { barsMenuExpanded = false }
            ) {
                listOf(8, 16, 32, 64, 128, 256).forEach { bars ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "$bars Bars (${bars * 4} beats)${if (bars == totalBars) " ✓" else ""}",
                                color = if (bars == totalBars) ElectricBlueBright else StudioTextPrimary
                            )
                        },
                        onClick = {
                            barsMenuExpanded = false
                            onTotalBarsChange(bars)
                        }
                    )
                }
            }
        }

        // Time signature selector
        Box {
            ToolbarChipButton(
                label = timeSignatureLabel,
                icon = null,
                accentColor = VividVioletBright,
                onClick = { timeSigMenuExpanded = true },
                testTag = "arrangement_time_sig_selector"
            )
            DropdownMenu(
                expanded = timeSigMenuExpanded,
                onDismissRequest = { timeSigMenuExpanded = false }
            ) {
                listOf(4 to 4, 3 to 4, 6 to 8).forEach { (num, den) ->
                    val label = "$num/$den"
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "$label${if (label == timeSignatureLabel) " ✓" else ""}",
                                color = if (label == timeSignatureLabel) ElectricBlueBright else StudioTextPrimary
                            )
                        },
                        onClick = {
                            timeSigMenuExpanded = false
                            onTimeSignatureChange(num, den)
                        }
                    )
                }
            }
        }

        // Add Track & Library WAV Picker
        ToolbarChipButton(
            label = "+ Track",
            icon = Icons.Filled.Add,
            accentColor = ElectricBlueBright,
            containerColor = ElectricBlueContainer,
            onClick = onAddTrack,
            testTag = "arrangement_add_track_button"
        )
        ToolbarChipButton(
            label = "Library",
            icon = Icons.Filled.LibraryMusic,
            accentColor = VividVioletBright,
            containerColor = VividVioletContainer,
            onClick = onOpenLibraryPicker,
            testTag = "arrangement_add_clip_button"
        )
        ToolbarChipButton(
            label = "Export Tracks",
            icon = Icons.Filled.Download,
            accentColor = StatusSupported,
            containerColor = StatusSupported.copy(alpha = 0.16f),
            onClick = onOpenExportSelectedTracks,
            testTag = "arrangement_export_tracks_button"
        )
    }
}

@Composable
private fun ToolbarIconButton(
    onClick: () -> Unit,
    contentDescription: String,
    testTag: String,
    content: @Composable () -> Unit
) {
    val screenConfig = LocalStudioScreenConfig.current
    Box(
        modifier = Modifier
            .size(screenConfig.scaledDp(28f, minDp = 24f, maxDp = 38f))
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .semantics { this.contentDescription = contentDescription }
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
private fun ToolbarChipButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    accentColor: Color,
    containerColor: Color = StudioNavyContainer,
    onClick: () -> Unit,
    testTag: String
) {
    val screenConfig = LocalStudioScreenConfig.current
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
        color = containerColor,
        border = BorderStroke(1.dp, StudioBorderSubtle),
        shape = RoundedCornerShape(7.dp)
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = screenConfig.chipHorizontalPadding,
                vertical = screenConfig.chipVerticalPadding
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = accentColor, modifier = Modifier.size(screenConfig.smallIconSize))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = accentColor,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

/**
 * Synchronized dual-row timeline ruler displaying musical Bars/Beats (top row) and exact
 * elapsed Time in Seconds derived from project [bpm] & [beatsPerBar] (bottom row), sharing
 * the single [ArrangementTimelineMath] coordinate system with clips, waveforms, and playhead.
 */
@Composable
fun ArrangementTimelineRuler(
    viewport: ArrangementViewport,
    bpm: Int,
    beatsPerBar: Int,
    totalBars: Int,
    totalBeats: Double,
    playheadBeat: Double,
    baseBeatWidthPx: Float,
    onWidthMeasured: (Float) -> Unit,
    onSetPlayheadBeat: (Double) -> Unit,
    onViewportTransform: ((ArrangementViewport) -> ArrangementViewport) -> Unit,
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    val textMeasurer = rememberTextMeasurer()
    val latestViewport by rememberUpdatedState(viewport)
    val latestTotalBars by rememberUpdatedState(totalBars)
    val latestTotalBeats by rememberUpdatedState(totalBeats)
    val latestBeatsPerBar by rememberUpdatedState(beatsPerBar)
    var rulerWidthPx by remember { mutableStateOf(0f) }

    val barSp = (9.5f * screenConfig.fontScaleFactor).coerceIn(7.5f, 13f).sp
    val timeSp = (8.5f * screenConfig.fontScaleFactor).coerceIn(7f, 12f).sp
    val barLabelStyle = remember(barSp) {
        TextStyle(
            color = StudioTextPrimary,
            fontSize = barSp,
            fontWeight = FontWeight.SemiBold
        )
    }
    val timeLabelStyle = remember(timeSp) {
        TextStyle(
            color = ElectricBlueBright.copy(alpha = 0.82f),
            fontSize = timeSp,
            fontWeight = FontWeight.Medium
        )
    }

    Canvas(
        modifier = modifier
            .height(screenConfig.arrangementRulerHeight)
            .clipToBounds()
            .background(StudioNavyDeep)
            .onSizeChanged { size ->
                val w = size.width.toFloat()
                if (w != rulerWidthPx) {
                    rulerWidthPx = w
                    onWidthMeasured(w)
                }
            }
            .pointerInput(baseBeatWidthPx) {
                awaitEachGesture {
                    val firstDown = awaitFirstDown(requireUnconsumed = false)
                    var hadMultiTouch = false
                    var prevFocalX = firstDown.position.x
                    var prevSpanX = 0f

                    // Immediately position playhead on initial single touch
                    val initialBeat = ArrangementTimelineMath.screenXToBeat(
                        screenX = firstDown.position.x,
                        viewport = latestViewport,
                        totalBeats = latestTotalBeats,
                        baseBeatWidthPx = baseBeatWidthPx
                    )
                    onSetPlayheadBeat(initialBeat)

                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break

                        if (pressed.size >= 2) {
                            val p1 = pressed[0].position
                            val p2 = pressed[1].position
                            val currFocalX = (p1.x + p2.x) * 0.5f
                            val currSpanX = abs(p1.x - p2.x).coerceAtLeast(16f)
                            if (hadMultiTouch && prevSpanX > 0f) {
                                val scaleX = (currSpanX / prevSpanX).coerceIn(0.6f, 1.6f)
                                onViewportTransform { vp ->
                                    ArrangementTimelineMath.zoomHorizontalAroundFocal(
                                        viewport = vp,
                                        scaleX = scaleX,
                                        prevFocalX = prevFocalX,
                                        currFocalX = currFocalX,
                                        totalBars = latestTotalBars,
                                        baseBeatWidthPx = baseBeatWidthPx,
                                        viewportWidthPx = rulerWidthPx,
                                        beatsPerBar = latestBeatsPerBar
                                    )
                                }
                            }
                            hadMultiTouch = true
                            prevFocalX = currFocalX
                            prevSpanX = currSpanX
                            pressed.forEach { it.consume() }
                        } else if (!hadMultiTouch) {
                            val change = pressed.first()
                            val dragBeat = ArrangementTimelineMath.screenXToBeat(
                                screenX = change.position.x,
                                viewport = latestViewport,
                                totalBeats = latestTotalBeats,
                                baseBeatWidthPx = baseBeatWidthPx
                            )
                            onSetPlayheadBeat(dragBeat)
                            change.consume()
                        }
                    }
                }
            }
            .testTag("arrangement_timeline_ruler")
    ) {
        val safeBpb = beatsPerBar.coerceIn(2, 12)
        val beatW = ArrangementTimelineMath.beatWidthPxDouble(baseBeatWidthPx, viewport.zoomX)
        val barW = beatW * safeBpb.toDouble()
        val splitY = size.height * 0.50f

        // Subtle horizontal divider separating Bar row (top) from Seconds row (bottom)
        drawLine(
            color = StudioBorderSubtle.copy(alpha = 0.55f),
            start = Offset(0f, splitY),
            end = Offset(size.width, splitY),
            strokeWidth = 0.8f
        )

        // Adaptive bar label stride so bar numbers remain clean even at wide 182s+ zoom-out
        val barLabelStep = when {
            barW >= 54.0 -> 1
            barW >= 26.0 -> 2
            barW >= 13.0 -> 4
            barW >= 6.5 -> 8
            barW >= 3.2 -> 16
            else -> 32
        }

        val firstVisibleBeat = (viewport.scrollX.toDouble() / beatW).toInt().coerceAtLeast(0)
        val lastVisibleBeat = ((viewport.scrollX.toDouble() + size.width.toDouble()) / beatW).toInt()
            .coerceAtMost(totalBeats.toInt())

        // 1. Musical Bars & Beats (top band)
        for (beat in firstVisibleBeat..lastVisibleBeat) {
            val x = ArrangementTimelineMath.beatToScreenX(beat.toDouble(), viewport, baseBeatWidthPx)
            val isBar = beat % safeBpb == 0
            if (isBar) {
                val barNumber = (beat / safeBpb) + 1
                drawLine(
                    color = StudioBorderStrong,
                    start = Offset(x, 0f),
                    end = Offset(x, splitY),
                    strokeWidth = 1.35f
                )
                if ((barNumber - 1) % barLabelStep == 0 && x >= -4f && x < size.width - 16f) {
                    val result = textMeasurer.measure(
                        text = "$barNumber",
                        style = barLabelStyle
                    )
                    drawText(
                        textLayoutResult = result,
                        topLeft = Offset(x + 4f, 3f)
                    )
                }
            } else if (beatW >= 18.0) {
                drawLine(
                    color = StudioBorderSubtle.copy(alpha = 0.75f),
                    start = Offset(x, splitY * 0.45f),
                    end = Offset(x, splitY),
                    strokeWidth = 0.9f
                )
            }
        }

        // 2. Synchronized Seconds Timeline (bottom band, computed from actual project BPM)
        val pxPerSec = ArrangementTimelineMath.pixelsPerSecond(baseBeatWidthPx, viewport.zoomX, bpm)
        if (pxPerSec > 0.0) {
            val secIntervals = doubleArrayOf(0.5, 1.0, 2.0, 5.0, 10.0, 15.0, 30.0, 60.0, 120.0)
            val chosenStepSec = secIntervals.firstOrNull { it * pxPerSec >= 60.0 } ?: 120.0
            val showTenths = chosenStepSec < 1.0
            val totalSeconds = ArrangementTimelineMath.beatsToSeconds(totalBeats, bpm)
            val startSec = (viewport.scrollX.toDouble() / pxPerSec).coerceAtLeast(0.0)
            val endSec = ((viewport.scrollX.toDouble() + size.width.toDouble()) / pxPerSec)
                .coerceAtMost(totalSeconds)
            val firstTickIdx = kotlin.math.floor(startSec / chosenStepSec).toLong().coerceAtLeast(0L)
            val lastTickIdx = kotlin.math.ceil(endSec / chosenStepSec).toLong()

            for (idx in firstTickIdx..lastTickIdx) {
                val sec = idx * chosenStepSec
                if (sec > totalSeconds + 0.001) break
                val x = ArrangementTimelineMath.secondsToScreenX(sec, bpm, viewport, baseBeatWidthPx)
                if (x < -8f || x > size.width + 8f) continue
                drawLine(
                    color = ElectricBlueBright.copy(alpha = 0.45f),
                    start = Offset(x, splitY),
                    end = Offset(x, size.height),
                    strokeWidth = 1f
                )
                if (x >= -2f && x < size.width - 26f) {
                    val label = ArrangementTimelineMath.formatTimeSeconds(sec, showTenths = showTenths)
                    val measured = textMeasurer.measure(text = label, style = timeLabelStyle)
                    drawText(
                        textLayoutResult = measured,
                        topLeft = Offset(x + 3f, splitY + 3f)
                    )
                }
            }
        }

        // Bottom divider
        drawLine(
            color = StudioBorderSubtle,
            start = Offset(0f, size.height - 1f),
            end = Offset(size.width, size.height - 1f),
            strokeWidth = 1f
        )

        // Playhead triangle marker
        val phX = ArrangementTimelineMath.beatToScreenX(playheadBeat, viewport, baseBeatWidthPx)
        if (phX in -14f..(size.width + 14f)) {
            val tri = Path().apply {
                moveTo(phX - 7f, 1f)
                lineTo(phX + 7f, 1f)
                lineTo(phX, size.height - 2f)
                close()
            }
            drawPath(path = tri, color = ElectricBlueBright)
        }
    }
}

/**
 * Fixed-height DAW Track Header displaying track number, color strip, name, clip count,
 * Mute/Solo controls, and empty-track deletion.
 */
@Composable
fun ArrangementTrackHeader(
    track: ArrangementTrack,
    clipCount: Int,
    isSelected: Boolean,
    isAudible: Boolean,
    canRemoveTrack: Boolean,
    onSelectTrack: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSolo: () -> Unit,
    onRemoveEmptyTrack: () -> Unit,
    modifier: Modifier = Modifier,
    trackHeaderWidthDp: Dp = LocalStudioScreenConfig.current.arrangementTrackHeaderWidth,
    trackHeightDp: Dp = LocalStudioScreenConfig.current.arrangementTrackHeight
) {
    val screenConfig = LocalStudioScreenConfig.current
    val accent = track.color.toAccentColor()
    val canDeleteThisTrack = clipCount == 0 && canRemoveTrack
    val hPad = screenConfig.scaledDp(6f, minDp = 3.5f, maxDp = 9f)
    val vPad = screenConfig.scaledDp(4f, minDp = 2.5f, maxDp = 7f)

    Surface(
        modifier = modifier
            .width(trackHeaderWidthDp)
            .height(trackHeightDp)
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onSelectTrack)
            .testTag("arrangement_track_header_${track.id}"),
        color = if (isSelected) StudioNavyElevated else StudioNavySurface,
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = if (isSelected) accent else StudioBorderSubtle
        ),
        shape = RoundedCornerShape(6.dp)
    ) {
        Row(modifier = Modifier.fillMaxSize()) {
            // Left track color indicator bar
            Box(
                modifier = Modifier
                    .width(if (screenConfig.isUltraCompactDensity) 3.dp else 4.dp)
                    .fillMaxHeight()
                    .background(if (isAudible) accent else accent.copy(alpha = 0.28f))
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(horizontal = hPad, vertical = vPad),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Top row: Track number + Name + optional Delete button for empty tracks
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = String.format(Locale.US, "%02d", track.number),
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = track.name,
                        style = if (screenConfig.isCompactDensity) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium,
                        color = if (isAudible) StudioTextPrimary else StudioTextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (canDeleteThisTrack) {
                        Box(
                            modifier = Modifier
                                .size(screenConfig.scaledDp(20f, minDp = 16f, maxDp = 26f))
                                .clip(RoundedCornerShape(4.dp))
                                .clickable(onClick = onRemoveEmptyTrack)
                                .semantics { contentDescription = "Remove empty track ${track.name}" }
                                .testTag("arrangement_track_remove_${track.id}"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteOutline,
                                contentDescription = null,
                                tint = StudioTextSecondary,
                                modifier = Modifier.size(screenConfig.smallIconSize)
                            )
                        }
                    }
                }

                // Bottom row: Mute / Solo buttons + clip count indicator
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        TrackControlPill(
                            label = "M",
                            active = track.isMuted,
                            activeBg = StatusUnsupported.copy(alpha = 0.24f),
                            activeBorder = StatusUnsupported,
                            activeText = StatusUnsupported,
                            contentDescription = "Mute ${track.name}",
                            testTag = "arrangement_track_mute_${track.id}",
                            onClick = onToggleMute
                        )
                        TrackControlPill(
                            label = "S",
                            active = track.isSoloed,
                            activeBg = StatusUnverified.copy(alpha = 0.24f),
                            activeBorder = StatusUnverified,
                            activeText = StatusUnverified,
                            contentDescription = "Solo ${track.name}",
                            testTag = "arrangement_track_solo_${track.id}",
                            onClick = onToggleSolo
                        )
                    }

                    if (trackHeaderWidthDp >= 86.dp) {
                        Text(
                            text = if (clipCount == 0) "Empty" else "${clipCount}c",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextMuted,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackControlPill(
    label: String,
    active: Boolean,
    activeBg: Color,
    activeBorder: Color,
    activeText: Color,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit
) {
    val screenConfig = LocalStudioScreenConfig.current
    val pillW = screenConfig.scaledDp(24f, minDp = 19f, maxDp = 32f)
    val pillH = screenConfig.scaledDp(20f, minDp = 16f, maxDp = 28f)
    Box(
        modifier = Modifier
            .size(width = pillW, height = pillH)
            .clip(RoundedCornerShape(4.dp))
            .background(if (active) activeBg else StudioObsidian)
            .border(1.dp, if (active) activeBorder else StudioBorderSubtle, RoundedCornerShape(4.dp))
            .clickable(onClick = onClick)
            .semantics { this.contentDescription = contentDescription }
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = if (active) activeText else StudioTextSecondary
        )
    }
}

/**
 * Interactive audio clip visual block rendered on the arrangement timeline.
 *
 * Displays clip title, duration, WAV metadata, and real decoded mono/stereo PCM waveform peaks
 * via [ClipWaveformCanvas], with explicit loading and error/missing-source fallbacks (never
 * fabricating waveform graphics). Supports tap selection and smooth horizontal + cross-track drag.
 */
/**
 * Viewport-sliced DAW audio clip block.
 *
 * Renders strictly across its visible viewport intersection [slice] (`screenWidthPx <= viewportWidthPx`)
 * so arbitrarily long clips (e.g., a 182-second WAV spanning 45.5–91+ bars) NEVER clamp to screen width,
 * NEVER overflow Android HWUI texture sizes, NEVER vanish when scrolled left past the start of the clip,
 * and stay 1:1 synchronized with the timeline ruler and waveform peaks at every zoom level.
 *
 * Gesture handling (tap-to-select, horizontal/vertical drag, multi-touch pinch-zoom exclusion) is
 * coordinated centrally in the stationary parent timeline container to eliminate `.offset` pointer
 * feedback loops and parent scroll competition.
 */
@Composable
fun ArrangementClipBlock(
    clip: ArrangementClip,
    slice: ClipViewportSlice,
    waveformState: ClipWaveformState,
    trackAccent: Color,
    isSelected: Boolean,
    isTrackAudible: Boolean,
    isDragging: Boolean = false,
    isGhostOrigin: Boolean = false,
    beatsPerBar: Int = 4,
    modifier: Modifier = Modifier,
    trackHeightDp: Dp = LocalStudioScreenConfig.current.arrangementTrackHeight
) {
    val density = LocalDensity.current
    val screenConfig = LocalStudioScreenConfig.current
    val visibleWidthPx = slice.screenWidthPx.coerceAtLeast(4f)
    val visibleWidthDp = with(density) { visibleWidthPx.toDp() }
    val clipHeightDp = (trackHeightDp - 4.dp).coerceAtLeast(32.dp)
    val durationLabel = remember(clip.durationMs, clip.durationBeats, beatsPerBar) {
        ArrangementTimelineMath.formatClipDuration(clip.durationMs, clip.durationBeats, beatsPerBar)
    }
    val metadataSummary = remember(clip.sampleRate, clip.channels, clip.bitDepth) {
        clip.formatMetadataSummary()
    }

    val clipShape = RoundedCornerShape(
        topStart = if (slice.clippedLeft) 0.dp else 6.dp,
        bottomStart = if (slice.clippedLeft) 0.dp else 6.dp,
        topEnd = if (slice.clippedRight) 0.dp else 6.dp,
        bottomEnd = if (slice.clippedRight) 0.dp else 6.dp
    )

    val borderColor = when {
        !clip.isSourceAccessible -> StatusUnsupported
        isDragging -> ElectricBlueBright
        isSelected -> Color.White
        else -> trackAccent.copy(alpha = 0.72f)
    }
    val headerBg = when {
        !clip.isSourceAccessible -> StatusUnsupported.copy(alpha = 0.85f)
        isDragging -> ElectricBlueBright.copy(alpha = 0.95f)
        isSelected -> trackAccent.copy(alpha = 0.92f)
        else -> trackAccent.copy(alpha = 0.78f)
    }
    val effectiveAlpha = when {
        isGhostOrigin -> 0.28f
        isDragging -> 0.94f
        isTrackAudible -> 1f
        else -> 0.42f
    }

    Column(
        modifier = modifier
            .width(visibleWidthDp)
            .height(clipHeightDp)
            .alpha(effectiveAlpha)
            .clip(clipShape)
            .background(StudioNavyContainer)
            .border(
                width = if (isSelected || isDragging) 1.75.dp else 1.dp,
                color = borderColor,
                shape = clipShape
            )
            .testTag(if (isGhostOrigin) "arrangement_clip_ghost_${clip.id}" else "arrangement_clip_${clip.id}")
    ) {
        // Clip Header Strip (colored title + duration pinned inside visible slice)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(screenConfig.arrangementClipHeaderHeight)
                .background(headerBg)
                .padding(horizontal = if (visibleWidthDp >= 24.dp) 5.dp else 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            if (visibleWidthDp >= 26.dp) {
                if (!clip.isSourceAccessible) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = "Source file inaccessible",
                        tint = Color.White,
                        modifier = Modifier.size(screenConfig.smallIconSize - 2.dp)
                    )
                    Spacer(Modifier.width(2.dp))
                }
                Text(
                    text = if (slice.clippedLeft) "◀ ${clip.name}" else clip.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (clip.isSourceAccessible) StudioObsidian else Color.White,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (visibleWidthDp >= 112.dp) {
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (slice.clippedRight) "$durationLabel ▶" else durationLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (clip.isSourceAccessible) StudioObsidian.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.9f),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }

        // Real PCM Waveform Area rendered strictly over [slice.visibleStartFrac .. slice.visibleEndFrac]
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(
                    if ((isSelected || isDragging) && clip.isSourceAccessible) {
                        trackAccent.copy(alpha = 0.16f)
                    } else {
                        StudioObsidian.copy(alpha = 0.86f)
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            when {
                !clip.isSourceAccessible -> {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val midY = size.height * 0.5f
                        drawLine(
                            color = StatusUnsupported.copy(alpha = 0.35f),
                            start = Offset(0f, midY),
                            end = Offset(size.width, midY),
                            strokeWidth = 1f
                        )
                    }
                    if (visibleWidthDp >= 64.dp) {
                        Text(
                            text = "Source missing",
                            style = MaterialTheme.typography.labelSmall,
                            color = StatusUnsupported,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp)
                        )
                    }
                }

                waveformState is ClipWaveformState.Ready -> {
                    ClipWaveformCanvas(
                        peaks = waveformState.peaks,
                        accentColor = trackAccent,
                        isSelected = isSelected || isDragging,
                        visibleStartFrac = slice.visibleStartFrac,
                        visibleEndFrac = slice.visibleEndFrac,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("arrangement_clip_waveform_${clip.id}")
                    )
                    if (metadataSummary != null && visibleWidthDp >= 148.dp) {
                        Text(
                            text = metadataSummary,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isSelected) Color.White.copy(alpha = 0.78f) else StudioTextSecondary.copy(alpha = 0.78f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }

                waveformState is ClipWaveformState.Loading -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .padding(horizontal = 6.dp)
                            .testTag("arrangement_clip_waveform_loading_${clip.id}")
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.6.dp,
                            color = trackAccent
                        )
                        if (visibleWidthDp >= 96.dp) {
                            Text(
                                text = "Decoding...",
                                style = MaterialTheme.typography.labelSmall,
                                color = StudioTextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                waveformState is ClipWaveformState.Error -> {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val midY = size.height * 0.5f
                        drawLine(
                            color = StatusUnverified.copy(alpha = 0.35f),
                            start = Offset(0f, midY),
                            end = Offset(size.width, midY),
                            strokeWidth = 1f
                        )
                    }
                    if (visibleWidthDp >= 72.dp) {
                        Text(
                            text = "Waveform unavailable",
                            style = MaterialTheme.typography.labelSmall,
                            color = StatusUnverified,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .padding(horizontal = 6.dp)
                                .testTag("arrangement_clip_waveform_error_${clip.id}")
                        )
                    }
                }

                else -> {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val midY = size.height * 0.5f
                        drawLine(
                            color = trackAccent.copy(alpha = 0.25f),
                            start = Offset(0f, midY),
                            end = Offset(size.width, midY),
                            strokeWidth = 1f
                        )
                    }
                    if (visibleWidthDp >= 72.dp) {
                        Text(
                            text = metadataSummary ?: "No audio source",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Bottom contextual inspector bar for the selected clip (metadata, snap nudge, duplicate, delete)
 * or timeline overview status when no clip is selected.
 */
@Composable
fun ArrangementSelectedClipBar(
    selectedClip: ArrangementClip?,
    selectedTrackName: String?,
    playheadBeat: Double,
    trackCount: Int,
    clipCount: Int,
    snapMode: ArrangementSnapMode,
    playbackState: ArrangementPlaybackState = ArrangementPlaybackState(),
    onNudgeLeft: () -> Unit,
    onNudgeRight: () -> Unit,
    onDuplicateSelectedClip: () -> Unit,
    onDeleteSelectedClip: () -> Unit,
    onRelinkSelectedClip: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = StudioNavySurface,
        border = BorderStroke(1.dp, StudioBorderSubtle)
    ) {
        if (selectedClip != null) {
            val metaSummary = selectedClip.formatMetadataSummary()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = screenConfig.toolbarHorizontalPadding, vertical = screenConfig.toolbarVerticalPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = selectedClip.name,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selectedClip.isSourceAccessible) StudioTextPrimary else StatusUnsupported,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            if (selectedTrackName != null) append("$selectedTrackName · ")
                            append(ArrangementTimelineMath.formatBarBeat(selectedClip.startBeat))
                            append(" · ")
                            append(ArrangementTimelineMath.formatClipDuration(selectedClip.durationMs, selectedClip.durationBeats))
                            if (!selectedClip.isSourceAccessible) {
                                append(" · Missing source")
                            } else if (metaSummary != null) {
                                append(" · ")
                                append(metaSummary)
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selectedClip.isSourceAccessible) StudioTextSecondary else StatusUnsupported,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(Modifier.width(screenConfig.controlSpacing))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing)
                ) {
                    ToolbarIconButton(
                        onClick = onNudgeLeft,
                        contentDescription = "Nudge selected clip earlier by ${snapMode.label}",
                        testTag = "arrangement_nudge_left"
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                            contentDescription = null,
                            tint = ElectricBlueBright,
                            modifier = Modifier.size(screenConfig.iconSize)
                        )
                    }
                    ToolbarIconButton(
                        onClick = onNudgeRight,
                        contentDescription = "Nudge selected clip later by ${snapMode.label}",
                        testTag = "arrangement_nudge_right"
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = ElectricBlueBright,
                            modifier = Modifier.size(screenConfig.iconSize)
                        )
                    }
                    if (!selectedClip.isSourceAccessible) {
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .clickable { onRelinkSelectedClip(selectedClip.id) }
                                .testTag("arrangement_relink_clip_button"),
                            color = StatusUnverified.copy(alpha = 0.2f),
                            border = BorderStroke(1.dp, StatusUnverified.copy(alpha = 0.75f)),
                            shape = RoundedCornerShape(7.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Link,
                                    contentDescription = "Relink missing audio file",
                                    tint = StatusUnverified,
                                    modifier = Modifier.size(screenConfig.smallIconSize)
                                )
                                Text(
                                    text = "Relink",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StatusUnverified,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .clickable(onClick = onDuplicateSelectedClip)
                            .testTag("arrangement_duplicate_clip_button"),
                        color = ElectricBlueContainer,
                        border = BorderStroke(1.dp, ElectricBlue.copy(alpha = 0.65f)),
                        shape = RoundedCornerShape(7.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = "Duplicate selected clip",
                                tint = ElectricBlueBright,
                                modifier = Modifier.size(screenConfig.smallIconSize)
                            )
                            Text(
                                text = "Dup",
                                style = MaterialTheme.typography.labelSmall,
                                color = ElectricBlueBright,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .clickable(onClick = onDeleteSelectedClip)
                            .testTag("arrangement_delete_clip_button"),
                        color = StatusUnsupported.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, StatusUnsupported.copy(alpha = 0.6f)),
                        shape = RoundedCornerShape(7.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteOutline,
                                contentDescription = "Delete selected clip",
                                tint = StatusUnsupported,
                                modifier = Modifier.size(screenConfig.smallIconSize)
                            )
                            Text(
                                text = "Del",
                                style = MaterialTheme.typography.labelSmall,
                                color = StatusUnsupported,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = screenConfig.toolbarHorizontalPadding, vertical = screenConfig.toolbarVerticalPadding + 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Playhead ${ArrangementTimelineMath.formatBarBeat(playheadBeat)} · $trackCount tracks · $clipCount clips",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                val srKhz = String.format(Locale.US, "%.1f kHz", playbackState.outputSampleRate / 1000.0)
                val statusLabel = when (playbackState.status) {
                    ArrangementPlaybackStatus.PLAYING -> "Mixing ${playbackState.activeClipCount} active · $srKhz"
                    ArrangementPlaybackStatus.PAUSED -> "Paused · Shared Mix $srKhz"
                    ArrangementPlaybackStatus.COMPLETED -> "Completed · $srKhz"
                    ArrangementPlaybackStatus.ERROR -> playbackState.errorMessage ?: "Playback error"
                    else -> "Shared Mix · $srKhz Stereo"
                }
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = when (playbackState.status) {
                        ArrangementPlaybackStatus.PLAYING -> StatusSupported
                        ArrangementPlaybackStatus.ERROR -> StatusUnsupported
                        else -> ElectricBlueBright
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
