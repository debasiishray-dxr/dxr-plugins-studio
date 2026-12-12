package studio.dxr.pluginstudio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.autotune.AutoTuneQuantizerConfig
import studio.dxr.pluginstudio.autotune.AutoTuneScaleType
import studio.dxr.pluginstudio.autotune.PitchDetectionResult
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.StatusSupported
import studio.dxr.pluginstudio.ui.theme.StatusSupportedBg
import studio.dxr.pluginstudio.ui.theme.StudioBorderStrong
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyDeep
import studio.dxr.pluginstudio.ui.theme.StudioTextMuted
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import studio.dxr.pluginstudio.ui.theme.VividVioletContainer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val INTERVAL_DEGREE_LABELS = listOf(
    "R", "m2", "M2", "m3", "M3", "P4", "TT", "P5", "m6", "M6", "m7", "M7"
)

private val A4_PRESETS = listOf(432.0f, 440.0f, 442.0f, 444.0f)

/**
 * Stage 2 Musical Key, Scale, Custom Scale, Tuning Reference & Octave Range Control Panel
 * shared across BOTH Live Microphone and Audio File modes inside DXR Custom AutoTune.
 *
 * Strictly Stage 2 scope: note-target quantization configuration ONLY (no pitch shifting,
 * retune-speed, formant, or audio modification controls).
 */
@Composable
fun AutoTuneQuantizerControlPanel(
    config: AutoTuneQuantizerConfig,
    onSelectRootNote: (Int) -> Unit,
    onSelectScaleType: (AutoTuneScaleType) -> Unit,
    onToggleCustomScaleInterval: (Int) -> Unit,
    onUpdateA4Reference: (Float) -> Unit,
    onUpdateOctaveRange: (Int, Int) -> Unit,
    onUpdateMinConfidence: (Float) -> Unit,
    onResetDefaults: () -> Unit,
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    var showAdvancedTuning by rememberSaveable { mutableStateOf(false) }

    val activeNotes = config.activeNoteNamesInKey()

    StudioPanel(
        modifier = modifier
            .fillMaxWidth()
            .testTag("autotune_quantizer_control_panel")
    ) {
        // Header: Title + Active Key/Scale pill + Advanced & Reset toggles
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
                    imageVector = Icons.Filled.MusicNote,
                    contentDescription = null,
                    tint = StatusSupported,
                    modifier = Modifier.size(screenConfig.scaledDp(18f, minDp = 14f, maxDp = 22f))
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "KEY & SCALE QUANTIZER",
                        style = MaterialTheme.typography.labelMedium,
                        color = StudioTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${config.displayKeyScaleLabel} · A4 ${String.format(Locale.US, "%.0f", config.a4ReferenceHz)} Hz · Oct ${config.minOctave}–${config.maxOctave}",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("autotune_active_key_scale_label")
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Surface(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showAdvancedTuning = !showAdvancedTuning }
                        .testTag("autotune_tuning_range_toggle"),
                    color = if (showAdvancedTuning) ElectricBlueContainer else StudioNavyDeep,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(
                        1.dp,
                        if (showAdvancedTuning) ElectricBlueBright else StudioBorderSubtle
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = "Tuning and Octave Range",
                            tint = if (showAdvancedTuning) ElectricBlueBright else StudioTextSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Tuning",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (showAdvancedTuning) Color.White else StudioTextSecondary,
                            maxLines = 1
                        )
                        Icon(
                            imageVector = if (showAdvancedTuning) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            contentDescription = null,
                            tint = StudioTextMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                IconButton(
                    onClick = onResetDefaults,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("autotune_quantizer_reset_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.RestartAlt,
                        contentDescription = "Reset Key and Scale Defaults",
                        tint = StudioTextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(screenConfig.scaledDp(8f, minDp = 4f, maxDp = 10f)))

        // Root Note Selector (all 12 musical roots)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "ROOT NOTE",
                style = MaterialTheme.typography.labelSmall,
                color = StudioTextMuted
            )
            Text(
                text = "Scale Notes: ${activeNotes.joinToString(" · ")}",
                style = MaterialTheme.typography.labelSmall,
                color = StatusSupported,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("autotune_scale_notes_preview")
            )
        }
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .testTag("autotune_root_selector_row"),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            PitchDetectionResult.NOTE_NAMES.forEachIndexed { noteIdx, label ->
                val isSelected = config.rootNote == noteIdx
                val isInCurrentScale = config.isAbsoluteNoteClassInScale(noteIdx)
                Surface(
                    modifier = Modifier
                        .widthIn(min = 48.dp)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onSelectRootNote(noteIdx) }
                        .testTag("autotune_root_note_$noteIdx"),
                    color = when {
                        isSelected -> ElectricBlue
                        isInCurrentScale -> StudioNavyDeep
                        else -> StudioNavyDeep.copy(alpha = 0.55f)
                    },
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(
                        1.dp,
                        when {
                            isSelected -> ElectricBlueBright
                            isInCurrentScale -> StatusSupported.copy(alpha = 0.45f)
                            else -> StudioBorderSubtle
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = when {
                                isSelected -> Color.White
                                isInCurrentScale -> Color.White
                                else -> StudioTextMuted
                            },
                            maxLines = 1
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(screenConfig.scaledDp(8f, minDp = 4f, maxDp = 10f)))

        // Scale Preset Selector (10 built-in scales + Custom Scale)
        Text(
            text = "MUSICAL SCALE",
            style = MaterialTheme.typography.labelSmall,
            color = StudioTextMuted
        )
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .testTag("autotune_scale_selector_row"),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AutoTuneScaleType.entries.forEach { scale ->
                val isSelected = config.scaleType == scale
                val isCustom = scale == AutoTuneScaleType.CUSTOM
                Surface(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onSelectScaleType(scale) }
                        .testTag("autotune_scale_${scale.name.lowercase(Locale.US)}"),
                    color = when {
                        isSelected && isCustom -> VividVioletContainer
                        isSelected -> StatusSupportedBg
                        else -> StudioNavyDeep
                    },
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(
                        1.dp,
                        when {
                            isSelected && isCustom -> VividVioletBright
                            isSelected -> StatusSupported
                            else -> StudioBorderSubtle
                        }
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = scale.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = when {
                                isSelected && isCustom -> VividVioletBright
                                isSelected -> StatusSupported
                                else -> StudioTextSecondary
                            },
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // Custom 12-Semitone Toggle Strip (visible when Custom Scale is selected)
        if (config.scaleType == AutoTuneScaleType.CUSTOM) {
            Spacer(Modifier.height(screenConfig.scaledDp(8f, minDp = 4f, maxDp = 10f)))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "CUSTOM SCALE NOTES (TAP TO TOGGLE)",
                    style = MaterialTheme.typography.labelSmall,
                    color = VividVioletBright
                )
                Text(
                    text = "${activeNotes.size} / 12 active",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextSecondary
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .testTag("autotune_custom_scale_strip"),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                for (semi in 0..11) {
                    val enabled = config.isRelativeIntervalEnabled(semi)
                    val noteLabel = PitchDetectionResult.NOTE_NAMES[(config.rootNote + semi) % 12]
                    val degreeLabel = INTERVAL_DEGREE_LABELS[semi]
                    Surface(
                        modifier = Modifier
                            .widthIn(min = 48.dp)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onToggleCustomScaleInterval(semi) }
                            .testTag("autotune_custom_interval_$semi"),
                        color = if (enabled) StatusSupportedBg else StudioNavyDeep,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(
                            1.dp,
                            if (enabled) StatusSupported else StudioBorderSubtle
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = noteLabel,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (enabled) FontWeight.Bold else FontWeight.Normal
                                ),
                                color = if (enabled) StatusSupported else StudioTextMuted,
                                maxLines = 1
                            )
                            Text(
                                text = degreeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (enabled) Color.White.copy(alpha = 0.8f) else StudioTextMuted.copy(alpha = 0.7f),
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        // Collapsible Tuning Reference (A4 Hz), Octave Range & Confidence Gate controls
        if (showAdvancedTuning) {
            Spacer(Modifier.height(10.dp))
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("autotune_advanced_tuning_section"),
                color = StudioNavyDeep,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, StudioBorderSubtle)
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // A4 Tuning Reference
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "TUNING REFERENCE",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextMuted
                        )
                        Text(
                            text = String.format(Locale.US, "A4 = %.1f Hz", config.a4ReferenceHz),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = ElectricBlueBright,
                            modifier = Modifier.testTag("autotune_a4_value_label")
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        A4_PRESETS.forEach { presetHz ->
                            val isActive = abs(config.a4ReferenceHz - presetHz) < 0.25f
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onUpdateA4Reference(presetHz) }
                                    .testTag("autotune_a4_preset_${presetHz.toInt()}"),
                                color = if (isActive) ElectricBlueContainer else Color.Transparent,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (isActive) ElectricBlueBright else StudioBorderSubtle
                                )
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = "${presetHz.toInt()} Hz",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isActive) Color.White else StudioTextSecondary,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                    Slider(
                        value = config.a4ReferenceHz.coerceIn(415f, 466f),
                        onValueChange = { raw ->
                            val stepped = (raw * 2f).roundToInt() / 2f
                            onUpdateA4Reference(stepped)
                        },
                        valueRange = 415f..466f,
                        colors = SliderDefaults.colors(
                            thumbColor = ElectricBlueBright,
                            activeTrackColor = ElectricBlue,
                            inactiveTrackColor = StudioBorderSubtle
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("autotune_a4_slider")
                    )

                    // Octave Range + Confidence Gate
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OctaveStepper(
                            label = "Min Oct",
                            value = config.minOctave,
                            onDecrement = {
                                if (config.minOctave > 0) {
                                    onUpdateOctaveRange(config.minOctave - 1, config.maxOctave)
                                }
                            },
                            onIncrement = {
                                if (config.minOctave < config.maxOctave) {
                                    onUpdateOctaveRange(config.minOctave + 1, config.maxOctave)
                                }
                            },
                            tagPrefix = "autotune_min_oct",
                            modifier = Modifier.weight(1f)
                        )
                        OctaveStepper(
                            label = "Max Oct",
                            value = config.maxOctave,
                            onDecrement = {
                                if (config.maxOctave > config.minOctave) {
                                    onUpdateOctaveRange(config.minOctave, config.maxOctave - 1)
                                }
                            },
                            onIncrement = {
                                if (config.maxOctave < 8) {
                                    onUpdateOctaveRange(config.minOctave, config.maxOctave + 1)
                                }
                            },
                            tagPrefix = "autotune_max_oct",
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // Confidence Gate Presets
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "CONFIDENCE GATE",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextMuted
                        )
                        Text(
                            text = "${(config.minConfidence * 100f).toInt()}% min",
                            style = MaterialTheme.typography.labelSmall,
                            color = StatusSupported
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val presets = listOf("Relaxed 55%" to 0.55f, "Balanced 72%" to 0.72f, "Strict 85%" to 0.85f)
                        presets.forEach { (label, conf) ->
                            val selected = abs(config.minConfidence - conf) < 0.04f
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onUpdateMinConfidence(conf) },
                                color = if (selected) StatusSupportedBg else Color.Transparent,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) StatusSupported else StudioBorderSubtle
                                )
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) StatusSupported else StudioTextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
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
private fun OctaveStepper(
    label: String,
    value: Int,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    tagPrefix: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = Color.Transparent,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, StudioBorderStrong.copy(alpha = 0.6f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = onDecrement,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("${tagPrefix}_dec")
            ) {
                Icon(
                    imageVector = Icons.Filled.Remove,
                    contentDescription = "Decrease $label",
                    tint = ElectricBlueBright,
                    modifier = Modifier.size(16.dp)
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextMuted,
                    maxLines = 1
                )
                Text(
                    text = "Oct $value",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    maxLines = 1
                )
            }
            IconButton(
                onClick = onIncrement,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("${tagPrefix}_inc")
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = "Increase $label",
                    tint = ElectricBlueBright,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
