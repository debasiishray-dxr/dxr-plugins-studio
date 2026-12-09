package studio.dxr.pluginstudio.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.audio.WavPlaybackState
import studio.dxr.pluginstudio.audio.WavPlaybackStatus
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.StatusSupported
import studio.dxr.pluginstudio.ui.theme.StatusSupportedBg
import studio.dxr.pluginstudio.ui.theme.StatusUnsupported
import studio.dxr.pluginstudio.ui.theme.StatusUnsupportedBg
import studio.dxr.pluginstudio.ui.theme.StatusUnverified
import studio.dxr.pluginstudio.ui.theme.StatusUnverifiedBg
import studio.dxr.pluginstudio.ui.theme.StudioBorderStrong
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyContainer
import studio.dxr.pluginstudio.ui.theme.StudioObsidian
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import java.util.Locale

/**
 * Compact pro-audio WAV playback transport deck backed strictly by real Android AudioTrack state.
 * Displays actual playback progress, duration, PCM format metadata, play/pause/resume/stop,
 * volume control, and honest error/interruption notices.
 */
@Composable
fun WavPlayerDeck(
    state: WavPlaybackState,
    onTogglePlayPause: () -> Unit,
    onStop: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onVolumeChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    if (state.status == WavPlaybackStatus.IDLE && state.trackName == null) return

    val canSeek = state.durationMs > 0L &&
        state.status != WavPlaybackStatus.LOADING &&
        state.status != WavPlaybackStatus.ERROR
    var isDragging by remember(state.uriString) { mutableStateOf(false) }
    var dragPositionMs by remember(state.uriString) { mutableFloatStateOf(0f) }

    val maxDurationFloat = state.durationMs.coerceAtLeast(1L).toFloat()
    val displayedPositionMs = if (isDragging && canSeek) {
        dragPositionMs.toLong().coerceIn(0L, state.durationMs)
    } else {
        state.positionMs.coerceIn(0L, state.durationMs.coerceAtLeast(0L))
    }
    val sliderValue = if (isDragging && canSeek) {
        dragPositionMs.coerceIn(0f, maxDurationFloat)
    } else {
        state.positionMs.toFloat().coerceIn(0f, maxDurationFloat)
    }

    val (badgeBg, badgeFg) = when (state.status) {
        WavPlaybackStatus.PLAYING -> StatusSupportedBg to StatusSupported
        WavPlaybackStatus.PAUSED, WavPlaybackStatus.LOADING -> StatusUnverifiedBg to StatusUnverified
        WavPlaybackStatus.ERROR -> StatusUnsupportedBg to StatusUnsupported
        WavPlaybackStatus.COMPLETED -> StudioNavyContainer to VividVioletBright
        else -> StudioObsidian to StudioTextSecondary
    }

    StudioPanel(
        modifier = modifier
            .fillMaxWidth()
            .testTag("wav_player_deck"),
        containerColor = StudioNavyContainer,
        borderColor = if (state.status == WavPlaybackStatus.PLAYING) {
            ElectricBlue.copy(alpha = 0.7f)
        } else if (state.status == WavPlaybackStatus.ERROR) {
            StatusUnsupported.copy(alpha = 0.65f)
        } else {
            StudioBorderStrong
        }
    ) {
        // Track Header + Real AudioTrack State Badge
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = if (state.status == WavPlaybackStatus.ERROR) {
                        Icons.Filled.ErrorOutline
                    } else {
                        Icons.Filled.AudioFile
                    },
                    contentDescription = null,
                    tint = if (state.status == WavPlaybackStatus.ERROR) StatusUnsupported else ElectricBlueBright,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.trackName ?: "WAV Audio Player",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (state.sampleRate > 0) {
                        Text(
                            text = "${state.sampleRate} Hz · ${state.bitDepth}-bit PCM · ${state.channelLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(badgeBg)
                    .border(1.dp, badgeFg.copy(alpha = 0.4f), RoundedCornerShape(50))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(badgeFg)
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = state.status.label.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeFg
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // Real AudioTrack Interactive Seek Bar & Elapsed / Total Duration
        if (state.status == WavPlaybackStatus.LOADING) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
                color = ElectricBlueBright,
                trackColor = StudioObsidian
            )
            Spacer(Modifier.height(4.dp))
        } else {
            Slider(
                value = if (canSeek) sliderValue else 0f,
                onValueChange = { nextMs ->
                    if (canSeek) {
                        isDragging = true
                        dragPositionMs = nextMs.coerceIn(0f, maxDurationFloat)
                    }
                },
                onValueChangeFinished = {
                    if (isDragging && canSeek) {
                        val targetMs = dragPositionMs.toLong().coerceIn(0L, state.durationMs)
                        isDragging = false
                        onSeekTo(targetMs)
                    } else {
                        isDragging = false
                    }
                },
                valueRange = 0f..maxDurationFloat,
                enabled = canSeek,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("wav_player_seek_slider"),
                colors = SliderDefaults.colors(
                    thumbColor = if (isDragging || state.status == WavPlaybackStatus.PAUSED) {
                        VividVioletBright
                    } else {
                        ElectricBlueBright
                    },
                    activeTrackColor = if (isDragging || state.status == WavPlaybackStatus.PAUSED) {
                        VividViolet
                    } else {
                        ElectricBlueBright
                    },
                    inactiveTrackColor = StudioObsidian,
                    disabledThumbColor = StudioTextSecondary.copy(alpha = 0.4f),
                    disabledActiveTrackColor = StudioBorderSubtle,
                    disabledInactiveTrackColor = StudioObsidian
                )
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = formatPlaybackTime(displayedPositionMs),
                style = MaterialTheme.typography.labelSmall,
                color = if (isDragging) VividVioletBright else ElectricBlueBright,
                modifier = Modifier.testTag("wav_player_elapsed")
            )
            if (isDragging) {
                Text(
                    text = "SCRUBBING",
                    style = MaterialTheme.typography.labelSmall,
                    color = VividVioletBright
                )
            }
            Text(
                text = formatPlaybackTime(state.durationMs),
                style = MaterialTheme.typography.labelSmall,
                color = StudioTextSecondary,
                modifier = Modifier.testTag("wav_player_duration")
            )
        }

        Spacer(Modifier.height(8.dp))

        // Transport Buttons (Play / Pause / Resume + Stop) & Real-Time Volume Slider
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledIconButton(
                onClick = onTogglePlayPause,
                enabled = state.uriString != null && state.status != WavPlaybackStatus.LOADING,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = if (state.status == WavPlaybackStatus.PLAYING) VividViolet else ElectricBlue,
                    contentColor = Color.White
                ),
                modifier = Modifier
                    .size(48.dp)
                    .testTag("wav_player_play_pause_button")
            ) {
                Icon(
                    imageVector = if (state.status == WavPlaybackStatus.PLAYING) {
                        Icons.Filled.Pause
                    } else {
                        Icons.Filled.PlayArrow
                    },
                    contentDescription = when (state.status) {
                        WavPlaybackStatus.PLAYING -> "Pause WAV playback"
                        WavPlaybackStatus.PAUSED -> "Resume WAV playback"
                        else -> "Play WAV file"
                    }
                )
            }

            FilledIconButton(
                onClick = onStop,
                enabled = state.status in setOf(
                    WavPlaybackStatus.PLAYING,
                    WavPlaybackStatus.PAUSED,
                    WavPlaybackStatus.LOADING
                ),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = StudioObsidian,
                    contentColor = MaterialTheme.colorScheme.onSurface
                ),
                modifier = Modifier
                    .size(48.dp)
                    .testTag("wav_player_stop_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Stop,
                    contentDescription = "Stop WAV playback"
                )
            }

            Icon(
                imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                contentDescription = "WAV volume",
                tint = StudioTextSecondary,
                modifier = Modifier.size(18.dp)
            )
            Slider(
                value = state.volume,
                onValueChange = onVolumeChange,
                modifier = Modifier
                    .weight(1f)
                    .testTag("wav_player_volume_slider"),
                colors = SliderDefaults.colors(
                    thumbColor = ElectricBlueBright,
                    activeTrackColor = ElectricBlue,
                    inactiveTrackColor = StudioBorderSubtle
                )
            )
            Text(
                text = "${(state.volume * 100).toInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = StudioTextSecondary,
                modifier = Modifier.width(34.dp)
            )
        }

        // Honest Interruption / Audio Focus Notice or Error Banner
        state.statusNote?.let { note ->
            Spacer(Modifier.height(6.dp))
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = StatusUnverified
            )
        }

        state.errorMessage?.let { err ->
            Spacer(Modifier.height(6.dp))
            Text(
                text = err,
                style = MaterialTheme.typography.bodySmall,
                color = StatusUnsupported,
                modifier = Modifier.testTag("wav_player_error_text")
            )
        }
    }
}

private fun formatPlaybackTime(ms: Long): String {
    val safeMs = ms.coerceAtLeast(0L)
    val totalSeconds = safeMs / 1000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    val tenths = (safeMs % 1000L) / 100L
    return String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, tenths)
}
