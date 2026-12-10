package studio.dxr.pluginstudio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.StudioBorderStrong
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyContainer
import studio.dxr.pluginstudio.ui.theme.StudioNavyDeep
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import studio.dxr.pluginstudio.ui.theme.VividVioletContainer

/**
 * Compact FL Studio-inspired independent Horizontal & Vertical zoom toolbar for [PianoRollView].
 * Includes H (- / % / +), V (- / % / +), Fit Pattern, and Reset Zoom controls.
 */
@Composable
fun PianoRollZoomBar(
    viewport: PianoRollViewport,
    stepCount: Int,
    onZoomXIn: () -> Unit,
    onZoomXOut: () -> Unit,
    onZoomYIn: () -> Unit,
    onZoomYOut: () -> Unit,
    onFitPattern: () -> Unit,
    onResetZoom: () -> Unit,
    modifier: Modifier = Modifier
) {
    val barsCount = (stepCount / 16).coerceAtLeast(1)
    val screenConfig = LocalStudioScreenConfig.current
    val vPad = (screenConfig.toolbarVerticalPadding - 1.dp).coerceAtLeast(1.dp)
    val buttonVisualHeight = screenConfig.scaledDp(28f, minDp = 22f, maxDp = 38f)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(StudioNavyDeep)
            .border(0.5.dp, StudioBorderSubtle)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = screenConfig.toolbarHorizontalPadding, vertical = vPad)
            .testTag("piano_roll_zoom_bar"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing)
    ) {
        // Horizontal Zoom Group (Time / Bars)
        ZoomAxisStepper(
            axisTag = "H",
            percent = viewport.zoomXPercent,
            accentColor = ElectricBlueBright,
            accentContainer = ElectricBlueContainer,
            canZoomOut = viewport.zoomX > PianoRollViewportMath.MIN_ZOOM_X + 0.01f,
            canZoomIn = viewport.zoomX < PianoRollViewportMath.MAX_ZOOM_X - 0.01f,
            onZoomOut = onZoomXOut,
            onZoomIn = onZoomXIn,
            outTestTag = "piano_roll_zoom_x_out",
            inTestTag = "piano_roll_zoom_x_in",
            labelTestTag = "piano_roll_zoom_x_label",
            outDescription = "Zoom out horizontally",
            inDescription = "Zoom in horizontally"
        )

        // Vertical Zoom Group (Pitch / Key Height)
        ZoomAxisStepper(
            axisTag = "V",
            percent = viewport.zoomYPercent,
            accentColor = VividVioletBright,
            accentContainer = VividVioletContainer,
            canZoomOut = viewport.zoomY > PianoRollViewportMath.MIN_ZOOM_Y + 0.01f,
            canZoomIn = viewport.zoomY < PianoRollViewportMath.MAX_ZOOM_Y - 0.01f,
            onZoomOut = onZoomYOut,
            onZoomIn = onZoomYIn,
            outTestTag = "piano_roll_zoom_y_out",
            inTestTag = "piano_roll_zoom_y_in",
            labelTestTag = "piano_roll_zoom_y_label",
            outDescription = "Zoom out vertically",
            inDescription = "Zoom in vertically"
        )

        // Fit Pattern button
        Surface(
            modifier = Modifier
                .clip(RoundedCornerShape(7.dp))
                .clickable(role = Role.Button, onClick = onFitPattern)
                .testTag("piano_roll_fit_pattern"),
            color = StudioNavyContainer,
            border = BorderStroke(1.dp, ElectricBlue.copy(alpha = 0.55f)),
            shape = RoundedCornerShape(7.dp)
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = buttonVisualHeight)
                    .padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Filled.FitScreen,
                    contentDescription = "Fit pattern to viewport",
                    tint = ElectricBlueBright,
                    modifier = Modifier.size(screenConfig.smallIconSize)
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    text = "Fit",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricBlueBright
                )
            }
        }

        // Reset Zoom button
        Surface(
            modifier = Modifier
                .clip(RoundedCornerShape(7.dp))
                .clickable(role = Role.Button, onClick = onResetZoom)
                .testTag("piano_roll_reset_zoom"),
            color = StudioNavyContainer,
            border = BorderStroke(1.dp, StudioBorderStrong),
            shape = RoundedCornerShape(7.dp)
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = buttonVisualHeight)
                    .padding(horizontal = screenConfig.chipHorizontalPadding, vertical = screenConfig.chipVerticalPadding),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Filled.RestartAlt,
                    contentDescription = "Reset piano roll zoom",
                    tint = StudioTextSecondary,
                    modifier = Modifier.size(screenConfig.smallIconSize)
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    text = "Reset",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextSecondary
                )
            }
        }

        // Compact bars / grid span indicator
        Text(
            text = "${barsCount}B · ${stepCount}st",
            style = MaterialTheme.typography.labelSmall,
            color = StudioTextSecondary,
            modifier = Modifier.padding(start = 2.dp, end = 4.dp)
        )
    }
}

@Composable
private fun ZoomAxisStepper(
    axisTag: String,
    percent: Int,
    accentColor: Color,
    accentContainer: Color,
    canZoomOut: Boolean,
    canZoomIn: Boolean,
    onZoomOut: () -> Unit,
    onZoomIn: () -> Unit,
    outTestTag: String,
    inTestTag: String,
    labelTestTag: String,
    outDescription: String,
    inDescription: String
) {
    val screenConfig = LocalStudioScreenConfig.current
    val stepperSize = screenConfig.scaledDp(28f, minDp = 24f, maxDp = 38f)
    val iconSize = screenConfig.smallIconSize

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(StudioNavyContainer)
            .border(1.dp, accentColor.copy(alpha = 0.35f), RoundedCornerShape(7.dp)),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .background(accentContainer.copy(alpha = 0.65f))
                .heightIn(min = stepperSize)
                .padding(horizontal = screenConfig.scaledDp(5f, minDp = 4f, maxDp = 8f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = axisTag,
                style = MaterialTheme.typography.labelSmall,
                color = accentColor
            )
        }
        Box(
            modifier = Modifier
                .size(stepperSize)
                .clickable(enabled = canZoomOut, role = Role.Button, onClick = onZoomOut)
                .semantics { contentDescription = outDescription }
                .testTag(outTestTag),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.Remove,
                contentDescription = null,
                tint = if (canZoomOut) accentColor else StudioTextSecondary.copy(alpha = 0.35f),
                modifier = Modifier.size(iconSize)
            )
        }
        Text(
            text = "$percent%",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .padding(horizontal = 2.dp)
                .testTag(labelTestTag)
        )
        Box(
            modifier = Modifier
                .size(stepperSize)
                .clickable(enabled = canZoomIn, role = Role.Button, onClick = onZoomIn)
                .semantics { contentDescription = inDescription }
                .testTag(inTestTag),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = null,
                tint = if (canZoomIn) accentColor else StudioTextSecondary.copy(alpha = 0.35f),
                modifier = Modifier.size(iconSize)
            )
        }
    }
}
