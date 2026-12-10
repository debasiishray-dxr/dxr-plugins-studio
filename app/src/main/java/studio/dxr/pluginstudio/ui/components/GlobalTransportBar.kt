package studio.dxr.pluginstudio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.ViewTimeline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.playback.GlobalTransportMath
import studio.dxr.pluginstudio.playback.GlobalTransportState
import studio.dxr.pluginstudio.playback.PlaybackSource
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.StatusSupported
import studio.dxr.pluginstudio.ui.theme.StatusSupportedBg
import studio.dxr.pluginstudio.ui.theme.StatusUnsupported
import studio.dxr.pluginstudio.ui.theme.StudioBorderStrong
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyContainer
import studio.dxr.pluginstudio.ui.theme.StudioNavyDeep
import studio.dxr.pluginstudio.ui.theme.StudioNavySurface
import studio.dxr.pluginstudio.ui.theme.StudioObsidian
import studio.dxr.pluginstudio.ui.theme.StudioTextPrimary
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import studio.dxr.pluginstudio.ui.theme.VividVioletContainer
import kotlin.math.roundToLong

/**
 * Persistent cross-screen Global Transport Bar driven strictly by [GlobalTransportState].
 * Allows Play, Pause, Stop, Restart, live Seeking, and one-tap jump to the Arrangement timeline
 * from Home, MIDI Studio, Mixer, Instruments, Plugins, and Settings without interrupting playback.
 */
@Composable
fun GlobalTransportBar(
    state: GlobalTransportState,
    onTogglePlayPause: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onSeekToMs: (Long) -> Unit,
    onOpenArrangement: () -> Unit,
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }

    val displayFraction = if (isScrubbing) scrubFraction else state.progressFraction
    val displayPosMs = if (isScrubbing && state.durationMs > 0L) {
        (scrubFraction * state.durationMs).roundToLong().coerceIn(0L, state.durationMs)
    } else {
        state.positionMs
    }

    val sourceBadgeText = when (state.activeSource) {
        PlaybackSource.ARRANGEMENT -> "ARR"
        PlaybackSource.WAV -> "WAV"
        PlaybackSource.MIDI_SEQUENCER -> "MIDI"
        else -> "SYNC"
    }
    val sourceBadgeBg = when {
        state.isPlaying -> StatusSupportedBg
        state.activeSource == PlaybackSource.MIDI_SEQUENCER -> VividVioletContainer
        else -> ElectricBlueContainer
    }
    val sourceBadgeTint = when {
        state.isPlaying -> StatusSupported
        state.activeSource == PlaybackSource.MIDI_SEQUENCER -> VividVioletBright
        else -> ElectricBlueBright
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("global_transport_bar"),
        color = StudioNavySurface,
        border = BorderStroke(1.dp, StudioBorderStrong)
    ) {
        if (screenConfig.isCompactHeight || screenConfig.isUltraCompactDensity) {
            // Ultra-compact single-row transport bar in landscape & 50%/60% density
            val btnPadH = screenConfig.chipHorizontalPadding
            val btnPadV = screenConfig.chipVerticalPadding
            val iconSz = screenConfig.smallIconSize
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = screenConfig.toolbarHorizontalPadding,
                        vertical = screenConfig.toolbarVerticalPadding
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing)
            ) {
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onOpenArrangement)
                        .testTag("global_transport_open_arrangement"),
                    color = sourceBadgeBg,
                    border = BorderStroke(1.dp, sourceBadgeTint.copy(alpha = 0.45f)),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = "$sourceBadgeText · ${state.positionBarBeat}",
                        style = MaterialTheme.typography.labelSmall,
                        color = sourceBadgeTint,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = btnPadH, vertical = btnPadV)
                    )
                }

                if (state.isSeekable && state.durationMs > 0L) {
                    Text(
                        text = GlobalTransportMath.formatTimeShort(displayPosMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.isPlaying) StatusSupported else StudioTextSecondary,
                        maxLines = 1
                    )
                    Slider(
                        value = displayFraction.coerceIn(0f, 1f),
                        onValueChange = { frac ->
                            isScrubbing = true
                            scrubFraction = frac.coerceIn(0f, 1f)
                        },
                        onValueChangeFinished = {
                            val targetMs = (scrubFraction * state.durationMs).roundToLong()
                                .coerceIn(0L, state.durationMs)
                            isScrubbing = false
                            onSeekToMs(targetMs)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(screenConfig.scaledDp(20f, minDp = 16f, maxDp = 28f))
                            .testTag("global_transport_seek_slider"),
                        colors = SliderDefaults.colors(
                            thumbColor = if (state.isPlaying) StatusSupported else ElectricBlueBright,
                            activeTrackColor = if (state.isPlaying) StatusSupported else ElectricBlue,
                            inactiveTrackColor = StudioBorderStrong
                        )
                    )
                    Text(
                        text = state.durationTimeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioTextSecondary,
                        maxLines = 1
                    )
                } else {
                    Text(
                        text = state.errorMessage ?: state.title,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.errorMessage != null) StatusUnsupported else StudioTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                Box(
                    modifier = Modifier
                        .heightIn(min = screenConfig.toolbarTouchTarget)
                        .clickable(onClick = onTogglePlayPause)
                        .testTag("global_transport_play_pause"),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (state.isPlaying) StatusSupported else ElectricBlue)
                            .padding(horizontal = btnPadH + 2.dp, vertical = btnPadV)
                    ) {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (state.isPlaying) "Pause playback" else "Play arrangement",
                            tint = StudioObsidian,
                            modifier = Modifier.size(iconSz)
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .heightIn(min = screenConfig.toolbarTouchTarget)
                        .clickable(onClick = onStop)
                        .testTag("global_transport_stop"),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(StudioNavyContainer)
                            .border(1.dp, StudioBorderSubtle, RoundedCornerShape(6.dp))
                            .padding(horizontal = btnPadH, vertical = btnPadV)
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = "Stop playback", tint = StudioTextPrimary, modifier = Modifier.size(iconSz))
                    }
                }
                Box(
                    modifier = Modifier
                        .heightIn(min = screenConfig.toolbarTouchTarget)
                        .clickable(onClick = onRestart)
                        .testTag("global_transport_restart"),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(StudioNavyContainer)
                            .border(1.dp, StudioBorderSubtle, RoundedCornerShape(6.dp))
                            .padding(horizontal = btnPadH, vertical = btnPadV)
                    ) {
                        Icon(Icons.Filled.Replay, contentDescription = "Restart playback from beginning", tint = ElectricBlueBright, modifier = Modifier.size(iconSz))
                    }
                }
                Box(
                    modifier = Modifier
                        .heightIn(min = screenConfig.toolbarTouchTarget)
                        .clickable(onClick = onOpenArrangement)
                        .testTag("global_transport_timeline_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(StudioNavyDeep)
                            .border(1.dp, ElectricBlue.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                            .padding(horizontal = btnPadH, vertical = btnPadV)
                    ) {
                        Icon(Icons.Filled.ViewTimeline, contentDescription = "Open Audio Arrangement timeline", tint = ElectricBlueBright, modifier = Modifier.size(iconSz))
                    }
                }
            }
        } else {
            val iconSz = screenConfig.iconSize
            val btnPadH = screenConfig.chipHorizontalPadding + 1.dp
            val btnPadV = screenConfig.chipVerticalPadding + 1.dp
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = screenConfig.toolbarHorizontalPadding,
                        vertical = screenConfig.toolbarVerticalPadding
                    )
            ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Left: Source badge + live position/status metadata
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onOpenArrangement)
                        .padding(end = 6.dp)
                        .testTag("global_transport_open_arrangement"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = sourceBadgeBg,
                        border = BorderStroke(1.dp, sourceBadgeTint.copy(alpha = 0.45f)),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = sourceBadgeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = sourceBadgeTint,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${state.title} · ${state.positionBarBeat}",
                            style = MaterialTheme.typography.labelMedium,
                            color = StudioTextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = state.errorMessage ?: state.subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.errorMessage != null) StatusUnsupported else StudioTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Right: Synchronized global transport controls
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing)
                ) {
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .clickable(onClick = onTogglePlayPause)
                            .testTag("global_transport_play_pause"),
                        color = if (state.isPlaying) StatusSupported else ElectricBlue,
                        shape = RoundedCornerShape(7.dp)
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = btnPadH + 2.dp, vertical = btnPadV),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (state.isPlaying) "Pause playback" else "Play arrangement",
                                tint = StudioObsidian,
                                modifier = Modifier.size(iconSz)
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .clickable(onClick = onStop)
                            .testTag("global_transport_stop"),
                        color = StudioNavyContainer,
                        border = BorderStroke(1.dp, StudioBorderSubtle),
                        shape = RoundedCornerShape(7.dp)
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = btnPadH, vertical = btnPadV),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Stop,
                                contentDescription = "Stop playback",
                                tint = StudioTextPrimary,
                                modifier = Modifier.size(iconSz)
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .clickable(onClick = onRestart)
                            .testTag("global_transport_restart"),
                        color = StudioNavyContainer,
                        border = BorderStroke(1.dp, StudioBorderSubtle),
                        shape = RoundedCornerShape(7.dp)
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = btnPadH, vertical = btnPadV),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Replay,
                                contentDescription = "Restart playback from beginning",
                                tint = ElectricBlueBright,
                                modifier = Modifier.size(iconSz)
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .clickable(onClick = onOpenArrangement)
                            .testTag("global_transport_timeline_button"),
                        color = StudioNavyDeep,
                        border = BorderStroke(1.dp, ElectricBlue.copy(alpha = 0.45f)),
                        shape = RoundedCornerShape(7.dp)
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = btnPadH, vertical = btnPadV),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ViewTimeline,
                                contentDescription = "Open Audio Arrangement timeline",
                                tint = ElectricBlueBright,
                                modifier = Modifier.size(iconSz)
                            )
                        }
                    }
                }
            }

            if (state.isSeekable && state.durationMs > 0L) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = GlobalTransportMath.formatTimeShort(displayPosMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.isPlaying) StatusSupported else StudioTextSecondary,
                        fontWeight = FontWeight.Medium
                    )
                    Slider(
                        value = displayFraction.coerceIn(0f, 1f),
                        onValueChange = { frac ->
                            isScrubbing = true
                            scrubFraction = frac.coerceIn(0f, 1f)
                        },
                        onValueChangeFinished = {
                            val targetMs = (scrubFraction * state.durationMs).roundToLong()
                                .coerceIn(0L, state.durationMs)
                            isScrubbing = false
                            onSeekToMs(targetMs)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(26.dp)
                            .testTag("global_transport_seek_slider"),
                        colors = SliderDefaults.colors(
                            thumbColor = if (state.isPlaying) StatusSupported else ElectricBlueBright,
                            activeTrackColor = if (state.isPlaying) StatusSupported else ElectricBlue,
                            inactiveTrackColor = StudioBorderStrong
                        )
                    )
                    Text(
                        text = state.durationTimeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioTextSecondary
                    )
                }
            }
        }
        }
    }
}
