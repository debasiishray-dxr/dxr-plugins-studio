package studio.dxr.pluginstudio.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.autotune.AutoTuneFileUiState
import studio.dxr.pluginstudio.autotune.AutoTuneInputMode
import studio.dxr.pluginstudio.autotune.AutoTunePreviewSource
import studio.dxr.pluginstudio.autotune.AutoTuneQuantizerConfig
import studio.dxr.pluginstudio.autotune.AutoTuneQuickPickFile
import studio.dxr.pluginstudio.autotune.AutoTuneScaleType
import studio.dxr.pluginstudio.autotune.AutoTuneTunerStatus
import studio.dxr.pluginstudio.autotune.AutoTuneTunerUiState
import studio.dxr.pluginstudio.ui.components.AutoTuneFileWorkspaceSection
import studio.dxr.pluginstudio.ui.components.AutoTuneQuantizerControlPanel
import studio.dxr.pluginstudio.ui.components.StudioPanel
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
 * DXR Custom AutoTune — Stage 1 & Stage 2 Native Pitch Detection + Musical Note-Target Quantization Screen.
 *
 * Displays real-time pitch & Stage 2 quantization telemetry produced by the native C++17 FFT-YIN
 * and Note-Quantizer engine across BOTH Live Microphone and Audio File inputs:
 * - Key, Scale (10 scales + Custom 12-semitone scale), A4 tuning reference, and Octave range
 * - Original detected musical note, frequency (Hz), and original cents deviation
 * - Quantized target note, target frequency (Hz), and required pitch correction in cents
 * - Voiced / Unvoiced status, pitch confidence, and Stage 3 Natural/Hard readiness metadata
 *
 * Strictly Stage 2 scope: note-target quantization ONLY (no pitch shifting, TD-PSOLA,
 * formant preservation, or audio modification).
 */
@Composable
fun AutoTuneTunerScreen(
    inputMode: AutoTuneInputMode,
    quantizerConfig: AutoTuneQuantizerConfig,
    state: AutoTuneTunerUiState,
    fileState: AutoTuneFileUiState,
    quickPickFiles: List<AutoTuneQuickPickFile>,
    onSelectInputMode: (AutoTuneInputMode) -> Unit,
    onSelectRootNote: (Int) -> Unit,
    onSelectScaleType: (AutoTuneScaleType) -> Unit,
    onToggleCustomScaleInterval: (Int) -> Unit,
    onUpdateA4Reference: (Float) -> Unit,
    onUpdateOctaveRange: (Int, Int) -> Unit,
    onUpdateMinConfidence: (Float) -> Unit,
    onResetQuantizerDefaults: () -> Unit,
    onBackClick: () -> Unit,
    onStartClick: () -> Unit,
    onStopClick: () -> Unit,
    onImportFileClick: () -> Unit,
    onSelectQuickPickFile: (AutoTuneQuickPickFile) -> Unit,
    onReanalyzeFileClick: () -> Unit,
    onCancelFileAnalysisClick: () -> Unit,
    onToggleFilePreviewPlayPause: () -> Unit,
    onStopFilePreview: () -> Unit,
    onSeekFilePreviewToMs: (Long) -> Unit,
    onSelectPreviewSource: (AutoTunePreviewSource) -> Unit = {},
    onProcessPitchCorrectionClick: () -> Unit = {},
    onCancelPitchCorrectionClick: () -> Unit = {},
    onExportCorrectedWavClick: () -> Unit = {},
    onOpenScreenMode: () -> Unit,
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    val result = state.latestResult
    val isInTune = result.isTargetValid && abs(result.correctionCents) <= 6.0f

    val animatedCents by animateFloatAsState(
        targetValue = if (result.isVoiced) result.centsDeviation.coerceIn(-50f, 50f) else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 360f),
        label = "tuner_cents_needle"
    )
    val animatedConfidence by animateFloatAsState(
        targetValue = result.confidence.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 320f),
        label = "tuner_confidence"
    )
    val levelNormalized = ((result.levelDb + 72f) / 72f).coerceIn(0f, 1f)
    val animatedLevel by animateFloatAsState(
        targetValue = if (state.isRunning) levelNormalized else 0f,
        animationSpec = spring(dampingRatio = 0.9f, stiffness = 420f),
        label = "tuner_input_level"
    )

    val noteAccentColor = when {
        !result.isVoiced -> StudioTextMuted
        isInTune -> StatusSupported
        abs(result.centsDeviation) <= 20f -> ElectricBlueBright
        else -> VividVioletBright
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("autotune_tuner_screen"),
        contentPadding = PaddingValues(screenConfig.contentPadding),
        verticalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)
    ) {
        // Header bar
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    IconButton(
                        onClick = onBackClick,
                        modifier = Modifier.testTag("tuner_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = ElectricBlueBright
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "DXR CUSTOM AUTOTUNE",
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Stage 3 · Pitch Detection, Quantization & Native Pitch Shifting",
                            style = MaterialTheme.typography.labelSmall,
                            color = ElectricBlueBright,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (inputMode == AutoTuneInputMode.MICROPHONE) {
                        TunerStatusChip(status = state.status)
                    }
                    IconButton(
                        onClick = onOpenScreenMode,
                        modifier = Modifier.testTag("tuner_screen_mode_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AspectRatio,
                            contentDescription = "Screen Mode and UI Scaling",
                            tint = ElectricBlueBright,
                            modifier = Modifier.size(screenConfig.iconSize)
                        )
                    }
                }
            }
        }

        // Dual-Mode Switcher: Microphone vs Audio File
        item {
            AutoTuneInputModeSwitcher(
                selectedMode = inputMode,
                onSelectMode = onSelectInputMode
            )
        }

        // Shared Stage 2 Key, Scale, Custom Scale, A4 Tuning & Octave Range Control Panel
        item {
            AutoTuneQuantizerControlPanel(
                config = quantizerConfig,
                onSelectRootNote = onSelectRootNote,
                onSelectScaleType = onSelectScaleType,
                onToggleCustomScaleInterval = onToggleCustomScaleInterval,
                onUpdateA4Reference = onUpdateA4Reference,
                onUpdateOctaveRange = onUpdateOctaveRange,
                onUpdateMinConfidence = onUpdateMinConfidence,
                onResetDefaults = onResetQuantizerDefaults
            )
        }

        if (inputMode == AutoTuneInputMode.MICROPHONE) {
            // Path 1: Live Microphone Tuner Display + Controls
            item {
                if (screenConfig.useMultiPanelLayout) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)
                    ) {
                        TunerPrimaryReadoutCard(
                            state = state,
                            quantizerConfig = quantizerConfig,
                            noteAccentColor = noteAccentColor,
                            isInTune = isInTune,
                            animatedCents = animatedCents,
                            modifier = Modifier.weight(1.25f)
                        )
                        TunerControlsAndMetersCard(
                            state = state,
                            animatedConfidence = animatedConfidence,
                            animatedLevel = animatedLevel,
                            onStartClick = onStartClick,
                            onStopClick = onStopClick,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)) {
                        TunerPrimaryReadoutCard(
                            state = state,
                            quantizerConfig = quantizerConfig,
                            noteAccentColor = noteAccentColor,
                            isInTune = isInTune,
                            animatedCents = animatedCents,
                            modifier = Modifier.fillMaxWidth()
                        )
                        TunerControlsAndMetersCard(
                            state = state,
                            animatedConfidence = animatedConfidence,
                            animatedLevel = animatedLevel,
                            onStartClick = onStartClick,
                            onStopClick = onStopClick,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        } else {
            // Path 2: Imported & Previously Recorded Audio File Pitch Analysis Workspace
            item {
                AutoTuneFileWorkspaceSection(
                    state = fileState,
                    quickPickFiles = quickPickFiles,
                    onImportFileClick = onImportFileClick,
                    onSelectQuickPick = onSelectQuickPickFile,
                    onReanalyzeClick = onReanalyzeFileClick,
                    onCancelAnalysisClick = onCancelFileAnalysisClick,
                    onTogglePlayPause = onToggleFilePreviewPlayPause,
                    onStopPlayback = onStopFilePreview,
                    onSeekToMs = onSeekFilePreviewToMs,
                    onSelectPreviewSource = onSelectPreviewSource,
                    onProcessPitchCorrectionClick = onProcessPitchCorrectionClick,
                    onCancelPitchCorrectionClick = onCancelPitchCorrectionClick,
                    onExportCorrectedWavClick = onExportCorrectedWavClick
                )
            }
        }

        // Native DSP Foundation Telemetry Strip
        item {
            StudioPanel(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.GraphicEq,
                            contentDescription = null,
                            tint = VividVioletBright,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Native C++17 DSP Pipeline",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White
                        )
                    }
                    Surface(
                        color = if (state.isNativeLoaded) StatusSupportedBg else StatusUnsupportedBg,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(
                            1.dp,
                            if (state.isNativeLoaded) StatusSupported.copy(alpha = 0.5f) else StatusUnsupported.copy(alpha = 0.5f)
                        )
                    ) {
                        Text(
                            text = if (state.isNativeLoaded) "NDK ACTIVE" else "NDK UNAVAILABLE",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.isNativeLoaded) StatusSupported else StatusUnsupported,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                val activeAnalysis = fileState.analysis
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (inputMode == AutoTuneInputMode.AUDIO_FILE && activeAnalysis != null) {
                        TelemetryStatPill(
                            label = "File Rate",
                            value = "${activeAnalysis.sampleRate / 1000.0} kHz",
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryStatPill(
                            label = "Analysis Time",
                            value = "${activeAnalysis.summary.analysisElapsedMs} ms",
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryStatPill(
                            label = "Hops Analyzed",
                            value = "${activeAnalysis.summary.totalHopsAnalyzed}",
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryStatPill(
                            label = "DSP + Stream",
                            value = "${(activeAnalysis.summary.nativeEngineMemoryBytes + activeAnalysis.summary.streamingBufferBytes) / 1024L} KB",
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        TelemetryStatPill(
                            label = "Sample Rate",
                            value = "${state.sampleRate / 1000.0} kHz",
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryStatPill(
                            label = "Window Latency",
                            value = String.format(Locale.US, "%.1f ms", result.algorithmicLatencyMs),
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryStatPill(
                            label = "Hop Cost",
                            value = if (result.analysisHopsCompleted > 0L) {
                                String.format(Locale.US, "%.0f µs", result.lastAnalysisTimeUs)
                            } else {
                                "-- µs"
                            },
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryStatPill(
                            label = "DSP RAM",
                            value = if (result.engineMemoryBytes > 0L) {
                                String.format(Locale.US, "%.0f KB", result.engineMemoryBytes / 1024.0)
                            } else {
                                "Bounded"
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                Text(
                    text = if (inputMode == AutoTuneInputMode.MICROPHONE) {
                        state.statusMessage
                    } else {
                        fileState.statusMessage
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = StudioTextSecondary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Stage 2 Scope: Native C++17 FFT-YIN pitch analysis + Musical Key/Scale note-target quantization for Live Microphone and Audio File modes. Pitch shifting, TD-PSOLA, formant preservation, and audio modification are reserved for Stage 3+.",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextMuted
                )
            }
        }
    }
}

@Composable
private fun AutoTuneInputModeSwitcher(
    selectedMode: AutoTuneInputMode,
    onSelectMode: (AutoTuneInputMode) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = StudioNavyDeep,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, StudioBorderSubtle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AutoTuneInputMode.entries.forEach { mode ->
                val isSelected = mode == selectedMode
                val icon = if (mode == AutoTuneInputMode.MICROPHONE) Icons.Filled.Mic else Icons.Filled.AudioFile
                val tag = if (mode == AutoTuneInputMode.MICROPHONE) "autotune_mode_microphone" else "autotune_mode_audio_file"
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .clickable { onSelectMode(mode) }
                        .testTag(tag),
                    color = if (isSelected) ElectricBlueContainer else Color.Transparent,
                    shape = RoundedCornerShape(9.dp),
                    border = if (isSelected) BorderStroke(1.dp, ElectricBlueBright) else null
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = mode.label,
                            tint = if (isSelected) ElectricBlueBright else StudioTextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = mode.label,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = if (isSelected) Color.White else StudioTextSecondary,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TunerPrimaryReadoutCard(
    state: AutoTuneTunerUiState,
    quantizerConfig: AutoTuneQuantizerConfig,
    noteAccentColor: Color,
    isInTune: Boolean,
    animatedCents: Float,
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    val result = state.latestResult

    StudioPanel(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "DETECTED → QUANTIZED TARGET",
                style = MaterialTheme.typography.labelMedium,
                color = StudioTextSecondary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Surface(
                    color = ElectricBlueContainer,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, ElectricBlueBright.copy(alpha = 0.55f))
                ) {
                    Text(
                        text = quantizerConfig.compactKeyScaleLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = ElectricBlueBright,
                        modifier = Modifier
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                            .testTag("tuner_key_scale_badge")
                    )
                }
                Surface(
                    color = if (result.isVoiced) StatusSupportedBg else StudioNavyDeep,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(
                        1.dp,
                        if (result.isVoiced) StatusSupported.copy(alpha = 0.55f) else StudioBorderSubtle
                    )
                ) {
                    Text(
                        text = if (result.isVoiced) "VOICED" else "UNVOICED",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (result.isVoiced) StatusSupported else StudioTextMuted,
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                            .testTag("tuner_voicing_badge")
                    )
                }
            }
        }

        Spacer(Modifier.height(screenConfig.scaledDp(10f, minDp = 4f, maxDp = 14f)))

        // Separated Original Detected Pitch vs Quantized Target Note cards
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Original Detected Pitch Block
            Surface(
                modifier = Modifier.weight(1f),
                color = StudioNavyDeep,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, StudioBorderSubtle)
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = "ORIGINAL PITCH",
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioTextMuted
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = result.noteName,
                            style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold),
                            color = noteAccentColor,
                            modifier = Modifier.testTag("tuner_detected_note")
                        )
                        if (result.isVoiced && result.octave >= -1) {
                            Text(
                                text = "${result.octave}",
                                style = MaterialTheme.typography.titleLarge,
                                color = noteAccentColor.copy(alpha = 0.85f),
                                modifier = Modifier.padding(bottom = 4.dp, start = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = if (result.isVoiced && result.frequencyHz > 0f) {
                            String.format(Locale.US, "%.2f Hz", result.frequencyHz)
                        } else {
                            "0.00 Hz"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                        modifier = Modifier.testTag("tuner_frequency_hz")
                    )
                    val centsText = if (result.isVoiced) {
                        val sign = if (result.centsDeviation >= 0f) "+" else ""
                        String.format(Locale.US, "Orig %s%.1fc", sign, result.centsDeviation)
                    } else {
                        "Orig ±0.0c"
                    }
                    Text(
                        text = centsText,
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioTextSecondary,
                        modifier = Modifier.testTag("tuner_cents_readout")
                    )
                }
            }

            // Quantized Target Note Block
            val targetColor = when {
                !result.isTargetValid -> StudioTextMuted
                abs(result.correctionCents) <= 6f -> StatusSupported
                abs(result.correctionCents) <= 35f -> ElectricBlueBright
                else -> VividVioletBright
            }
            Surface(
                modifier = Modifier.weight(1f),
                color = if (result.isTargetValid) StatusSupportedBg.copy(alpha = 0.35f) else StudioNavyDeep,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(
                    1.dp,
                    if (result.isTargetValid) StatusSupported.copy(alpha = 0.55f) else StudioBorderSubtle
                )
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = "TARGET NOTE",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (result.isTargetValid) StatusSupported else StudioTextMuted
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = result.targetNoteName,
                            style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold),
                            color = if (result.isTargetValid) StatusSupported else StudioTextMuted,
                            modifier = Modifier.testTag("tuner_target_note")
                        )
                        if (result.isTargetValid && result.targetOctave >= -1) {
                            Text(
                                text = "${result.targetOctave}",
                                style = MaterialTheme.typography.titleLarge,
                                color = StatusSupported.copy(alpha = 0.85f),
                                modifier = Modifier.padding(bottom = 4.dp, start = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = if (result.isTargetValid && result.targetFrequencyHz > 0f) {
                            String.format(Locale.US, "%.2f Hz", result.targetFrequencyHz)
                        } else {
                            "-- Hz"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                        modifier = Modifier.testTag("tuner_target_frequency_hz")
                    )
                    val correctionText = if (result.isTargetValid) {
                        val sign = if (result.correctionCents >= 0f) "+" else ""
                        val statusTag = if (abs(result.correctionCents) <= 6f) " · ON TARGET" else ""
                        String.format(Locale.US, "Shift %s%.1fc%s", sign, result.correctionCents, statusTag)
                    } else if (result.isVoiced) {
                        "Low confidence gate"
                    } else {
                        "Shift ±0.0c"
                    }
                    Text(
                        text = correctionText,
                        style = MaterialTheme.typography.labelSmall,
                        color = targetColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("tuner_correction_cents")
                    )
                }
            }
        }

        Spacer(Modifier.height(screenConfig.scaledDp(12f, minDp = 8f, maxDp = 16f)))

        // Precision Cents Deviation Canvas Gauge (-50c .. 0 .. +50c)
        CentsDeviationGauge(
            cents = animatedCents,
            isVoiced = result.isVoiced,
            isInTune = isInTune,
            modifier = Modifier
                .fillMaxWidth()
                .height(screenConfig.scaledDp(44f, minDp = 32f, maxDp = 54f))
                .testTag("tuner_cents_gauge")
        )

        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("-50c FLAT", style = MaterialTheme.typography.labelSmall, color = StudioTextMuted)
            val readiness = if (result.isTargetValid) {
                String.format(
                    Locale.US,
                    "A4=%.0f Hz · Nat %.0f%% · %s",
                    quantizerConfig.a4ReferenceHz,
                    result.naturalTuneWeight * 100f,
                    if (result.isHardTuneReady) "Hard Ready" else "Soft"
                )
            } else {
                "A4 = ${String.format(Locale.US, "%.1f", quantizerConfig.a4ReferenceHz)} Hz"
            }
            Text(readiness, style = MaterialTheme.typography.labelSmall, color = ElectricBlueBright)
            Text("+50c SHARP", style = MaterialTheme.typography.labelSmall, color = StudioTextMuted)
        }
    }
}

@Composable
private fun CentsDeviationGauge(
    cents: Float,
    isVoiced: Boolean,
    isInTune: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val trackTop = h * 0.34f
        val trackHeight = h * 0.32f
        val centerX = w * 0.5f

        // Base track
        drawRoundRect(
            color = StudioNavyDeep,
            topLeft = Offset(0f, trackTop),
            size = Size(w, trackHeight),
            cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f)
        )

        // Center in-tune sweet spot band (±6 cents -> 12% of 100c span)
        val sweetWidth = w * 0.12f
        drawRoundRect(
            color = StatusSupported.copy(alpha = 0.24f),
            topLeft = Offset(centerX - sweetWidth / 2f, trackTop),
            size = Size(sweetWidth, trackHeight),
            cornerRadius = CornerRadius(4f, 4f)
        )

        // Scale ticks every 10 cents
        for (tickCents in -50..50 step 10) {
            val norm = (tickCents + 50f) / 100f
            val x = norm * w
            val isZero = tickCents == 0
            drawLine(
                color = if (isZero) StatusSupported else StudioBorderStrong,
                start = Offset(x, if (isZero) h * 0.14f else h * 0.24f),
                end = Offset(x, if (isZero) h * 0.86f else h * 0.76f),
                strokeWidth = if (isZero) 3f else 1.5f,
                cap = StrokeCap.Round
            )
        }

        // Active deviation fill & needle
        if (isVoiced) {
            val normPos = ((cents.coerceIn(-50f, 50f) + 50f) / 100f)
            val needleX = normPos * w
            val activeColor = when {
                isInTune -> StatusSupported
                abs(cents) <= 20f -> ElectricBlueBright
                else -> VividVioletBright
            }

            val barLeft = minOf(centerX, needleX)
            val barWidth = abs(needleX - centerX).coerceAtLeast(3f)
            drawRoundRect(
                color = activeColor.copy(alpha = 0.65f),
                topLeft = Offset(barLeft, trackTop + 2f),
                size = Size(barWidth, (trackHeight - 4f).coerceAtLeast(2f)),
                cornerRadius = CornerRadius(4f, 4f)
            )

            // Crisp indicator needle
            drawLine(
                color = Color.White,
                start = Offset(needleX, h * 0.10f),
                end = Offset(needleX, h * 0.90f),
                strokeWidth = 4.5f,
                cap = StrokeCap.Round
            )
            drawCircle(
                color = activeColor,
                radius = (h * 0.16f).coerceAtLeast(5f),
                center = Offset(needleX, h * 0.50f)
            )
        }
    }
}

@Composable
private fun TunerControlsAndMetersCard(
    state: AutoTuneTunerUiState,
    animatedConfidence: Float,
    animatedLevel: Float,
    onStartClick: () -> Unit,
    onStopClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val result = state.latestResult

    StudioPanel(modifier = modifier) {
        Text(
            text = "INPUT & CONFIDENCE",
            style = MaterialTheme.typography.labelMedium,
            color = StudioTextSecondary
        )
        Spacer(Modifier.height(10.dp))

        // Pitch Confidence bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Pitch Confidence", style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
            Text(
                text = "${(result.confidence * 100f).toInt()}%",
                style = MaterialTheme.typography.labelMedium,
                color = ElectricBlueBright,
                modifier = Modifier.testTag("tuner_confidence_value")
            )
        }
        Spacer(Modifier.height(4.dp))
        MeterBar(
            fraction = animatedConfidence,
            brush = Brush.horizontalGradient(listOf(VividViolet, ElectricBlueBright, StatusSupported)),
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
        )

        Spacer(Modifier.height(12.dp))

        // Input Level meter
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Input Level", style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
            Text(
                text = String.format(Locale.US, "%.1f dBFS", result.levelDb),
                style = MaterialTheme.typography.labelMedium,
                color = if (result.peakLevel > 0.92f) StatusUnsupported else StatusSupported,
                modifier = Modifier.testTag("tuner_input_level_value")
            )
        }
        Spacer(Modifier.height(4.dp))
        MeterBar(
            fraction = animatedLevel,
            brush = Brush.horizontalGradient(listOf(ElectricBlue, StatusSupported, StatusUnsupported)),
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
        )

        Spacer(Modifier.height(16.dp))

        // Start / Stop Controls
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onStartClick,
                enabled = !state.isRunning,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("tuner_start_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ElectricBlue,
                    disabledContainerColor = ElectricBlueContainer.copy(alpha = 0.45f)
                )
            ) {
                Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Start", maxLines = 1)
            }
            Button(
                onClick = onStopClick,
                enabled = state.isRunning,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("tuner_stop_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = StatusUnsupported,
                    disabledContainerColor = StudioNavyContainer
                )
            ) {
                Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Stop", maxLines = 1)
            }
        }
    }
}

@Composable
private fun MeterBar(
    fraction: Float,
    brush: Brush,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(5.dp))
            .background(StudioNavyDeep)
            .border(1.dp, StudioBorderSubtle, RoundedCornerShape(5.dp))
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .background(brush)
        )
    }
}

@Composable
private fun TelemetryStatPill(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = StudioNavyDeep,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, StudioBorderSubtle)
    ) {
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = StudioTextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TunerStatusChip(status: AutoTuneTunerStatus) {
    val (bg, fg) = when (status) {
        AutoTuneTunerStatus.LISTENING -> StatusSupportedBg to StatusSupported
        AutoTuneTunerStatus.IDLE -> ElectricBlueContainer to ElectricBlueBright
        AutoTuneTunerStatus.PERMISSION_REQUIRED -> VividVioletContainer to VividVioletBright
        AutoTuneTunerStatus.NATIVE_UNAVAILABLE, AutoTuneTunerStatus.ERROR -> StatusUnsupportedBg to StatusUnsupported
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
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
