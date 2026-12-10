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
 * Shared Screen Mode & Fine-Grained UI Scaling control panel rendered inside both the
 * Settings screen and the quick workspace Display/Layout dialog.
 *
 * Supports all 5 layout presets (`Auto`, `Phone`, `Phone XL`, `Tablet`, `Tablet XL`)
 * independently of all 9 density scaling levels (`50% Ultra Compact` through `150% Maximum`).
 * Uses separate visual vs. touch bounds where needed so compact pills remain easy to tap (~48dp).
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
    val densityLabel = UiScaleOptions.labelFor(snappedPercent)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)
    ) {
        // Active status banner
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(StudioObsidian)
                .border(1.dp, StudioBorderStrong, RoundedCornerShape(8.dp))
                .padding(
                    horizontal = screenConfig.panelPadding,
                    vertical = screenConfig.chipVerticalPadding + 2.dp
                ),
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
            Spacer(Modifier.width(screenConfig.controlSpacing))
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
                        .padding(
                            horizontal = screenConfig.chipHorizontalPadding,
                            vertical = screenConfig.chipVerticalPadding
                        )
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
            horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing),
            verticalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing)
        ) {
            ScreenModePreset.entries.forEach { preset ->
                val isSelected = selectedPreset == preset
                // Separate touch target (~48dp min height) from crisp compact visual pill
                Box(
                    modifier = Modifier
                        .heightIn(min = screenConfig.minTouchTarget)
                        .clickable { onSelectPreset(preset) }
                        .testTag("screen_mode_preset_${preset.storageKey}"),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isSelected) ElectricBlueContainer else StudioNavyDeep)
                            .border(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) ElectricBlueBright else StudioBorderSubtle,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .padding(
                                horizontal = screenConfig.chipHorizontalPadding + 3.dp,
                                vertical = screenConfig.chipVerticalPadding + 3.dp
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = presetIcon(preset),
                            contentDescription = null,
                            tint = if (isSelected) ElectricBlueBright else StudioTextSecondary,
                            modifier = Modifier.size(screenConfig.smallIconSize)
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

        // Independent Fine-Grained Compact UI Scaling Slider (9 levels: 50%..150%)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "UI Density Scale",
                style = MaterialTheme.typography.labelLarge,
                color = StudioTextSecondary
            )
            Text(
                text = "$snappedPercent% · $densityLabel",
                style = MaterialTheme.typography.labelMedium,
                color = VividVioletBright,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("screen_mode_scale_description")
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

        // All 9 percentage labels directly tappable (separate compact pill inside 48dp touch height)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing),
            verticalAlignment = Alignment.CenterVertically
        ) {
            UiScaleOptions.SUPPORTED_PERCENTS.forEach { pct ->
                val isSelected = snappedPercent == pct
                Box(
                    modifier = Modifier
                        .heightIn(min = screenConfig.minTouchTarget)
                        .clickable { onSelectScalePercent(pct) }
                        .testTag("screen_mode_scale_chip_$pct"),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (isSelected) VividVioletContainer else StudioObsidian)
                            .border(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) VividVioletBright else StudioBorderSubtle,
                                shape = RoundedCornerShape(7.dp)
                            )
                            .padding(
                                horizontal = screenConfig.chipHorizontalPadding + 2.dp,
                                vertical = screenConfig.chipVerticalPadding + 2.dp
                            ),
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
        }

        // Reset actions row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing)
        ) {
            OutlinedButton(
                onClick = onResetToAuto,
                enabled = selectedPreset != ScreenModePreset.AUTO,
                border = BorderStroke(
                    1.dp,
                    if (selectedPreset != ScreenModePreset.AUTO) ElectricBlue.copy(alpha = 0.7f) else StudioBorderSubtle
                ),
                contentPadding = PaddingValues(
                    horizontal = screenConfig.chipHorizontalPadding + 2.dp,
                    vertical = screenConfig.chipVerticalPadding + 2.dp
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = screenConfig.minTouchTarget)
                    .testTag("screen_mode_reset_auto")
            ) {
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = if (selectedPreset != ScreenModePreset.AUTO) ElectricBlueBright else StudioTextSecondary,
                    modifier = Modifier.size(screenConfig.smallIconSize)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "Reset Auto",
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
                contentPadding = PaddingValues(
                    horizontal = screenConfig.chipHorizontalPadding + 2.dp,
                    vertical = screenConfig.chipVerticalPadding + 2.dp
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = screenConfig.minTouchTarget)
                    .testTag("screen_mode_reset_scale")
            ) {
                Icon(
                    imageVector = Icons.Filled.RestartAlt,
                    contentDescription = null,
                    tint = if (snappedPercent != UiScaleOptions.DEFAULT_PERCENT) VividVioletBright else StudioTextSecondary,
                    modifier = Modifier.size(screenConfig.smallIconSize)
                )
                Spacer(Modifier.width(4.dp))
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
            text = "Scales DXR typography, toolbars, track headers, piano-roll density, and panels internally without altering Android system resolution, MIDI timing, or playback.",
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
                horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing)
            ) {
                Icon(
                    imageVector = Icons.Filled.AspectRatio,
                    contentDescription = null,
                    tint = ElectricBlueBright,
                    modifier = Modifier.size(screenConfig.iconSize)
                )
                Text(
                    text = "Screen Mode & UI Density",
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
                    .heightIn(min = screenConfig.minTouchTarget)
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
            StudioPanel(modifier = Modifier.padding(10.dp)) {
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

@Preview(name = "ScreenMode Phone Landscape 60% Very Compact", widthDp = 844, heightDp = 390, showBackground = true)
@Composable
private fun PreviewScreenModePhoneLandscapeCompact() {
    val cfg = ScreenModeResolver.resolve(844f, 390f, ScreenModePreset.AUTO, 60)
    CompositionLocalProvider(LocalStudioScreenConfig provides cfg) {
        DxrStudioTheme(fontScale = cfg.fontScaleFactor) {
            StudioPanel(modifier = Modifier.padding(8.dp)) {
                ScreenModeControlPanel(
                    selectedPreset = ScreenModePreset.AUTO,
                    uiScalePercent = 60,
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
