package studio.dxr.pluginstudio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
import studio.dxr.pluginstudio.ui.responsive.ScreenModePreset
import studio.dxr.pluginstudio.ui.responsive.ScreenModeResolver
import studio.dxr.pluginstudio.ui.responsive.StudioScreenConfig
import studio.dxr.pluginstudio.ui.responsive.UiScaleOptions
import studio.dxr.pluginstudio.ui.theme.DxrStudioTheme
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.StatusSupported
import studio.dxr.pluginstudio.ui.theme.StatusSupportedBg
import studio.dxr.pluginstudio.ui.theme.StudioBorderStrong
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyDeep
import studio.dxr.pluginstudio.ui.theme.StudioNavySurface
import studio.dxr.pluginstudio.ui.theme.StudioObsidian
import studio.dxr.pluginstudio.ui.theme.StudioTextPrimary
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import studio.dxr.pluginstudio.ui.theme.VividVioletContainer
import kotlin.math.roundToInt

/**
 * Shared Screen Mode & Custom UI Scaling control panel rendered inside both the
 * Settings screen and the quick workspace Display/Layout dialog.
 *
 * Preset selection (`Auto`, `Phone`, `Phone XL`, `Tablet`, `Tablet XL`) and custom
 * UI scale percentage (`50%`..`150%`) operate independently — changing one never
 * resets the other.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScreenModeControlPanel(
    selectedPreset: ScreenModePreset,
    uiScalePercent: Int,
    screenConfig: StudioScreenConfig,
    onSelectPreset: (ScreenModePreset) -> Unit,
    onSelectScalePercent: (Int) -> Unit,
    onResetToAuto: () -> Unit,
    onResetScaleToDefault: () -> Unit,
    modifier: Modifier = Modifier
) {
    val snappedPercent = UiScaleOptions.snapToSupported(uiScalePercent)
    val sliderIndex = UiScaleOptions.indexOf(snappedPercent)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Active status banner
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(StudioObsidian)
                .border(1.dp, StudioBorderStrong, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = screenConfig.activeSummaryLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = ElectricBlueBright,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("screen_mode_active_summary")
                )
                Text(
                    text = "Window ${screenConfig.availableWidthDp.toInt()}×${screenConfig.availableHeightDp.toInt()} dp · " +
                        "${if (screenConfig.isLandscape) "Landscape" else "Portrait"} · " +
                        if (screenConfig.useNavigationRail) "Side Rail" else "Bottom Bar",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Surface(
                color = StatusSupportedBg,
                border = BorderStroke(1.dp, StatusSupported.copy(alpha = 0.55f)),
                shape = RoundedCornerShape(6.dp)
            ) {
                Text(
                    text = "$snappedPercent%",
                    style = MaterialTheme.typography.labelMedium,
                    color = StatusSupported,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .testTag("screen_mode_scale_label")
                )
            }
        }

        // Preset selector section
        Text(
            text = "Workspace Layout Preset",
            style = MaterialTheme.typography.labelLarge,
            color = StudioTextSecondary
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ScreenModePreset.entries.forEach { preset ->
                val isSelected = selectedPreset == preset
                Surface(
                    onClick = { onSelectPreset(preset) },
                    color = if (isSelected) ElectricBlueContainer else StudioNavyDeep,
                    border = BorderStroke(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) ElectricBlueBright else StudioBorderSubtle
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .heightIn(min = screenConfig.minTouchTarget)
                        .testTag("screen_mode_preset_${preset.storageKey}")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = presetIcon(preset),
                            contentDescription = null,
                            tint = if (isSelected) ElectricBlueBright else StudioTextSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = preset.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isSelected) ElectricBlueBright else StudioTextPrimary,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }
        }
        Text(
            text = selectedPreset.description,
            style = MaterialTheme.typography.bodySmall,
            color = StudioTextSecondary
        )

        // Independent Custom UI Scaling Slider
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Custom UI Scaling",
                style = MaterialTheme.typography.labelLarge,
                color = StudioTextSecondary
            )
            Text(
                text = if (snappedPercent == UiScaleOptions.DEFAULT_PERCENT) "100% (Default)" else "$snappedPercent%",
                style = MaterialTheme.typography.labelMedium,
                color = VividVioletBright,
                fontWeight = FontWeight.Bold
            )
        }

        Slider(
            value = sliderIndex.toFloat(),
            onValueChange = { raw ->
                val idx = raw.roundToInt().coerceIn(0, UiScaleOptions.SUPPORTED_PERCENTS.lastIndex)
                val targetPercent = UiScaleOptions.percentAtIndex(idx)
                if (targetPercent != snappedPercent) {
                    onSelectScalePercent(targetPercent)
                }
            },
            valueRange = 0f..UiScaleOptions.SUPPORTED_PERCENTS.lastIndex.toFloat(),
            steps = UiScaleOptions.SUPPORTED_PERCENTS.size - 2,
            colors = SliderDefaults.colors(
                thumbColor = VividVioletBright,
                activeTrackColor = VividViolet,
                inactiveTrackColor = StudioBorderSubtle,
                activeTickColor = ElectricBlueBright,
                inactiveTickColor = StudioTextSecondary.copy(alpha = 0.45f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("screen_mode_scale_slider")
        )

        // Visible percentage labels (directly tappable with accessible >= 48dp touch height)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            UiScaleOptions.SUPPORTED_PERCENTS.forEach { pct ->
                val isSelected = snappedPercent == pct
                Box(
                    modifier = Modifier
                        .heightIn(min = screenConfig.minTouchTarget)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isSelected) VividVioletContainer else StudioObsidian)
                        .border(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) VividVioletBright else StudioBorderSubtle,
                            shape = RoundedCornerShape(8.dp)
                        )
                        .clickable { onSelectScalePercent(pct) }
                        .padding(horizontal = 10.dp, vertical = 10.dp)
                        .testTag("screen_mode_scale_chip_$pct"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "$pct%",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isSelected) VividVioletBright else StudioTextSecondary,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }

        // Reset actions row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onResetToAuto,
                enabled = selectedPreset != ScreenModePreset.AUTO,
                border = BorderStroke(
                    1.dp,
                    if (selectedPreset != ScreenModePreset.AUTO) ElectricBlue.copy(alpha = 0.7f) else StudioBorderSubtle
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = screenConfig.minTouchTarget)
                    .testTag("screen_mode_reset_auto")
            ) {
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = if (selectedPreset != ScreenModePreset.AUTO) ElectricBlueBright else StudioTextSecondary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "Reset to Auto",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (selectedPreset != ScreenModePreset.AUTO) ElectricBlueBright else StudioTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            OutlinedButton(
                onClick = onResetScaleToDefault,
                enabled = snappedPercent != UiScaleOptions.DEFAULT_PERCENT,
                border = BorderStroke(
                    1.dp,
                    if (snappedPercent != UiScaleOptions.DEFAULT_PERCENT) VividViolet.copy(alpha = 0.7f) else StudioBorderSubtle
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = screenConfig.minTouchTarget)
                    .testTag("screen_mode_reset_scale")
            ) {
                Icon(
                    imageVector = Icons.Filled.RestartAlt,
                    contentDescription = null,
                    tint = if (snappedPercent != UiScaleOptions.DEFAULT_PERCENT) VividVioletBright else StudioTextSecondary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "Reset 100%",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (snappedPercent != UiScaleOptions.DEFAULT_PERCENT) VividVioletBright else StudioTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Text(
            text = "Adjusts DXR workspace layout density and typography internally without changing Android display resolution or system font settings. MIDI notes, clips, and playback stay untouched.",
            style = MaterialTheme.typography.labelSmall,
            color = StudioTextSecondary
        )
    }
}

/**
 * Quick workspace Screen Mode switcher dialog accessible from any major studio toolbar.
 */
@Composable
fun ScreenModeQuickDialog(
    selectedPreset: ScreenModePreset,
    uiScalePercent: Int,
    screenConfig: StudioScreenConfig,
    onSelectPreset: (ScreenModePreset) -> Unit,
    onSelectScalePercent: (Int) -> Unit,
    onResetToAuto: () -> Unit,
    onResetScaleToDefault: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioNavySurface,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.AspectRatio,
                    contentDescription = null,
                    tint = ElectricBlueBright,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Screen Mode & UI Scale",
                    style = MaterialTheme.typography.titleMedium,
                    color = StudioTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                ScreenModeControlPanel(
                    selectedPreset = selectedPreset,
                    uiScalePercent = uiScalePercent,
                    screenConfig = screenConfig,
                    onSelectPreset = onSelectPreset,
                    onSelectScalePercent = onSelectScalePercent,
                    onResetToAuto = onResetToAuto,
                    onResetScaleToDefault = onResetScaleToDefault
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("screen_mode_dialog_done")
            ) {
                Text("Done", color = ElectricBlueBright, fontWeight = FontWeight.Bold)
            }
        }
    )
}

private fun presetIcon(preset: ScreenModePreset): ImageVector = when (preset) {
    ScreenModePreset.AUTO -> Icons.Filled.AutoAwesome
    ScreenModePreset.PHONE -> Icons.Filled.PhoneAndroid
    ScreenModePreset.PHONE_XL -> Icons.Filled.PhoneAndroid
    ScreenModePreset.TABLET -> Icons.Filled.TabletAndroid
    ScreenModePreset.TABLET_XL -> Icons.Filled.TabletAndroid
}

@Preview(name = "ScreenMode Phone Portrait 100%", widthDp = 390, heightDp = 620, showBackground = true)
@Composable
private fun PreviewScreenModePhonePortrait() {
    val cfg = ScreenModeResolver.resolve(390f, 844f, ScreenModePreset.AUTO, 100)
    CompositionLocalProvider(LocalStudioScreenConfig provides cfg) {
        DxrStudioTheme(fontScale = cfg.fontScaleFactor) {
            StudioPanel(modifier = Modifier.padding(12.dp)) {
                ScreenModeControlPanel(
                    selectedPreset = ScreenModePreset.AUTO,
                    uiScalePercent = 100,
                    screenConfig = cfg,
                    onSelectPreset = {},
                    onSelectScalePercent = {},
                    onResetToAuto = {},
                    onResetScaleToDefault = {}
                )
            }
        }
    }
}

@Preview(name = "ScreenMode Phone Landscape 90%", widthDp = 844, heightDp = 390, showBackground = true)
@Composable
private fun PreviewScreenModePhoneLandscape() {
    val cfg = ScreenModeResolver.resolve(844f, 390f, ScreenModePreset.PHONE_XL, 90)
    CompositionLocalProvider(LocalStudioScreenConfig provides cfg) {
        DxrStudioTheme(fontScale = cfg.fontScaleFactor) {
            StudioPanel(modifier = Modifier.padding(12.dp)) {
                ScreenModeControlPanel(
                    selectedPreset = ScreenModePreset.PHONE_XL,
                    uiScalePercent = 90,
                    screenConfig = cfg,
                    onSelectPreset = {},
                    onSelectScalePercent = {},
                    onResetToAuto = {},
                    onResetScaleToDefault = {}
                )
            }
        }
    }
}

@Preview(name = "ScreenMode Tablet XL 125%", widthDp = 1024, heightDp = 640, showBackground = true)
@Composable
private fun PreviewScreenModeTabletXl() {
    val cfg = ScreenModeResolver.resolve(1024f, 640f, ScreenModePreset.TABLET_XL, 125)
    CompositionLocalProvider(LocalStudioScreenConfig provides cfg) {
        DxrStudioTheme(fontScale = cfg.fontScaleFactor) {
            StudioPanel(modifier = Modifier.padding(12.dp)) {
                ScreenModeControlPanel(
                    selectedPreset = ScreenModePreset.TABLET_XL,
                    uiScalePercent = 125,
                    screenConfig = cfg,
                    onSelectPreset = {},
                    onSelectScalePercent = {},
                    onResetToAuto = {},
                    onResetScaleToDefault = {}
                )
            }
        }
    }
}
