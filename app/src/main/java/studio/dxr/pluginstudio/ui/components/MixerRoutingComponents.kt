package studio.dxr.pluginstudio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.audio.MixerAuxSend
import studio.dxr.pluginstudio.audio.MixerBusConfig
import studio.dxr.pluginstudio.audio.MixerBusType
import studio.dxr.pluginstudio.audio.MixerRoutingGraph
import studio.dxr.pluginstudio.audio.MixerRoutingState
import studio.dxr.pluginstudio.audio.SendTapMode
import studio.dxr.pluginstudio.audio.UnifiedChannelMeter
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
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
import studio.dxr.pluginstudio.ui.theme.StudioNavyDeep
import studio.dxr.pluginstudio.ui.theme.StudioNavySurface
import studio.dxr.pluginstudio.ui.theme.StudioObsidian
import studio.dxr.pluginstudio.ui.theme.StudioTextMuted
import studio.dxr.pluginstudio.ui.theme.StudioTextPrimary
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import java.util.Locale

private val SubBusAccent = Color(0xFF22D3EE)      // Crisp Cyan for Sub-Bus groups
private val AuxBusAccent = Color(0xFFC084FC)      // Vivid Orchid/Violet for Aux Sends & Returns

/**
 * Compact studio Bus Routing & Aux Send overview banner showing active bus counts,
 * quick creation triggers, and live signal-flow connection pills.
 */
@Composable
fun BusRoutingOverviewCard(
    routingState: MixerRoutingState,
    channelRouteSummaries: List<String>,
    onCreateSubBusClick: () -> Unit,
    onCreateAuxBusClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    val subCount = routingState.subBuses.size
    val auxCount = routingState.auxBuses.size
    val enabledSendCount = routingState.auxSends.count { it.enabled }

    StudioPanel(modifier = modifier.fillMaxWidth().testTag("mixer_routing_overview_card")) {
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
                    imageVector = Icons.AutoMirrored.Filled.CallSplit,
                    contentDescription = null,
                    tint = SubBusAccent,
                    modifier = Modifier.size(screenConfig.smallIconSize + 2.dp)
                )
                Column {
                    Text(
                        text = "BUS ROUTING & AUX SENDS",
                        style = MaterialTheme.typography.labelMedium,
                        color = SubBusAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "$subCount Sub-Bus${if (subCount == 1) "" else "es"} · $auxCount Aux Return${if (auxCount == 1) "" else "s"} · $enabledSendCount Active Send${if (enabledSendCount == 1) "" else "s"} · Acyclic DAG → Master",
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onCreateSubBusClick,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    border = BorderStroke(1.dp, SubBusAccent.copy(alpha = 0.65f)),
                    modifier = Modifier.testTag("mixer_add_sub_bus_button")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, tint = SubBusAccent, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Sub-Bus", style = MaterialTheme.typography.labelSmall, color = SubBusAccent)
                }
                OutlinedButton(
                    onClick = onCreateAuxBusClick,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    border = BorderStroke(1.dp, AuxBusAccent.copy(alpha = 0.65f)),
                    modifier = Modifier.testTag("mixer_add_aux_bus_button")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, tint = AuxBusAccent, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Aux", style = MaterialTheme.typography.labelSmall, color = AuxBusAccent)
                }
            }
        }

        if (channelRouteSummaries.isNotEmpty()) {
            Spacer(Modifier.height(screenConfig.controlSpacing))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                channelRouteSummaries.forEach { summary ->
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = StudioObsidian,
                        border = BorderStroke(1.dp, StudioBorderSubtle)
                    ) {
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextSecondary,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Reusable Output Route Selector dropdown chip used on Regular Channels, Sub-Buses, and Aux Returns.
 */
@Composable
fun OutputRouteSelectorChip(
    currentBusId: String,
    destinations: List<Pair<String, String>>,
    onSelectDestination: (String) -> Unit,
    accentColor: Color,
    testTag: String,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val currentLabel = destinations.firstOrNull { it.first == currentBusId }?.second
        ?: MixerRoutingGraph.MASTER_BUS_LABEL
    val isMaster = currentBusId == MixerRoutingGraph.MASTER_BUS_ID

    Box(modifier = modifier) {
        Surface(
            modifier = Modifier
                .clip(RoundedCornerShape(7.dp))
                .clickable { expanded = true }
                .testTag(testTag),
            shape = RoundedCornerShape(7.dp),
            color = if (isMaster) StudioObsidian else accentColor.copy(alpha = 0.14f),
            border = BorderStroke(
                1.dp,
                if (isMaster) StudioBorderStrong else accentColor.copy(alpha = 0.65f)
            )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "OUT →",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextMuted,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = currentLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isMaster) ElectricBlueBright else accentColor,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowDown,
                    contentDescription = "Choose output bus",
                    tint = if (isMaster) StudioTextSecondary else accentColor,
                    modifier = Modifier.size(14.dp)
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(StudioNavyDeep)
        ) {
            destinations.forEach { (destId, destName) ->
                val selected = destId == currentBusId
                DropdownMenuItem(
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            selected -> StatusSupported
                                            destId == MixerRoutingGraph.MASTER_BUS_ID -> ElectricBlueBright
                                            else -> SubBusAccent
                                        }
                                    )
                            )
                            Text(
                                text = destName,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (selected) StatusSupported else StudioTextPrimary,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelectDestination(destId)
                    }
                )
            }
        }
    }
}

/**
 * Attached to every regular Mixer Channel Strip (MIDI, Metronome, Audio Tracks):
 * - Primary Output Route selector (Master Bus or any Sub-Bus)
 * - Compact Auxiliary Sends rack (+ Send dropdown, Pre/Post toggle, Enable toggle, Level slider, Remove)
 */
@Composable
fun ChannelRoutingAndSendsFooter(
    channelId: String,
    currentOutputBusId: String,
    routingState: MixerRoutingState,
    onSelectOutputBus: (String) -> Unit,
    onAddAuxSend: (targetAuxBusId: String) -> Unit,
    onUpdateSendLevel: (sendId: String, level: Float) -> Unit,
    onToggleSendTapMode: (sendId: String) -> Unit,
    onToggleSendEnabled: (sendId: String) -> Unit,
    onRemoveAuxSend: (sendId: String) -> Unit,
    onRequestCreateAuxBus: () -> Unit,
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    val destinations = remember(routingState.buses) {
        MixerRoutingGraph.validDestinationsForChannel(routingState.buses)
    }
    val channelSends = remember(routingState.auxSends, channelId) {
        routingState.auxSends.filter { it.sourceChannelId == channelId }
    }
    val auxById = remember(routingState.buses) {
        routingState.auxBuses.associateBy { it.id }
    }
    val connectedAuxIds = remember(channelSends) {
        channelSends.map { it.targetAuxBusId }.toSet()
    }
    val availableAuxBuses = remember(routingState.buses, connectedAuxIds) {
        routingState.auxBuses.filter { it.id !in connectedAuxIds }
    }

    var addSendMenuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing)
    ) {
        HorizontalDivider(color = StudioBorderSubtle.copy(alpha = 0.7f))

        // Row 1: Primary Output Bus selector + Add Send trigger
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutputRouteSelectorChip(
                currentBusId = currentOutputBusId,
                destinations = destinations,
                onSelectDestination = onSelectOutputBus,
                accentColor = SubBusAccent,
                testTag = "mixer_route_selector_$channelId"
            )

            Box {
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .clickable {
                            if (routingState.auxBuses.isEmpty()) {
                                onRequestCreateAuxBus()
                            } else if (availableAuxBuses.isNotEmpty()) {
                                addSendMenuExpanded = true
                            }
                        }
                        .testTag("mixer_add_send_$channelId"),
                    shape = RoundedCornerShape(7.dp),
                    color = if (availableAuxBuses.isNotEmpty() || routingState.auxBuses.isEmpty()) {
                        AuxBusAccent.copy(alpha = 0.14f)
                    } else {
                        StudioObsidian
                    },
                    border = BorderStroke(
                        1.dp,
                        if (availableAuxBuses.isNotEmpty() || routingState.auxBuses.isEmpty()) {
                            AuxBusAccent.copy(alpha = 0.55f)
                        } else {
                            StudioBorderSubtle
                        }
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = "Add Aux Send",
                            tint = if (availableAuxBuses.isNotEmpty() || routingState.auxBuses.isEmpty()) AuxBusAccent else StudioTextMuted,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = when {
                                routingState.auxBuses.isEmpty() -> "New Aux"
                                availableAuxBuses.isEmpty() -> "All Aux Linked"
                                else -> "Send"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (availableAuxBuses.isNotEmpty() || routingState.auxBuses.isEmpty()) AuxBusAccent else StudioTextMuted
                        )
                    }
                }

                DropdownMenu(
                    expanded = addSendMenuExpanded,
                    onDismissRequest = { addSendMenuExpanded = false },
                    modifier = Modifier.background(StudioNavyDeep)
                ) {
                    availableAuxBuses.forEach { aux ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Send → ${aux.name}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = StudioTextPrimary
                                )
                            },
                            onClick = {
                                addSendMenuExpanded = false
                                onAddAuxSend(aux.id)
                            }
                        )
                    }
                }
            }
        }

        // Row 2+: Active Auxiliary Send strips for this channel
        if (channelSends.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                channelSends.forEach { send ->
                    val auxName = auxById[send.targetAuxBusId]?.name ?: "Aux"
                    AuxSendRowItem(
                        send = send,
                        targetAuxName = auxName,
                        onLevelChange = { lvl -> onUpdateSendLevel(send.id, lvl) },
                        onToggleTapMode = { onToggleSendTapMode(send.id) },
                        onToggleEnabled = { onToggleSendEnabled(send.id) },
                        onRemove = { onRemoveAuxSend(send.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun AuxSendRowItem(
    send: MixerAuxSend,
    targetAuxName: String,
    onLevelChange: (Float) -> Unit,
    onToggleTapMode: () -> Unit,
    onToggleEnabled: () -> Unit,
    onRemove: () -> Unit
) {
    val isPre = send.tapMode == SendTapMode.PRE_FADER
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("mixer_send_row_${send.id}"),
        shape = RoundedCornerShape(7.dp),
        color = StudioObsidian,
        border = BorderStroke(
            1.dp,
            if (send.enabled) AuxBusAccent.copy(alpha = 0.42f) else StudioBorderSubtle
        )
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                // Enable / bypass dot toggle
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .clickable(onClick = onToggleEnabled)
                        .testTag("mixer_send_enable_${send.id}"),
                    shape = RoundedCornerShape(5.dp),
                    color = if (send.enabled) StatusSupportedBg else StudioNavySurface,
                    border = BorderStroke(1.dp, if (send.enabled) StatusSupported else StudioBorderSubtle)
                ) {
                    Text(
                        text = if (send.enabled) "ON" else "OFF",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (send.enabled) StatusSupported else StudioTextMuted,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                    )
                }

                Text(
                    text = "→ $targetAuxName",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (send.enabled) AuxBusAccent else StudioTextMuted,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                // Pre-Fader / Post-Fader toggle pill
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .clickable(onClick = onToggleTapMode)
                        .testTag("mixer_send_tap_${send.id}"),
                    shape = RoundedCornerShape(5.dp),
                    color = if (isPre) StatusUnverifiedBg else StudioNavySurface,
                    border = BorderStroke(1.dp, if (isPre) StatusUnverified else ElectricBlue.copy(alpha = 0.6f))
                ) {
                    Text(
                        text = send.tapMode.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isPre) StatusUnverified else ElectricBlueBright,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }

                Text(
                    text = "${(send.level * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (send.enabled) StudioTextPrimary else StudioTextMuted
                )

                IconButton(
                    onClick = onRemove,
                    modifier = Modifier
                        .size(22.dp)
                        .testTag("mixer_send_remove_${send.id}")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Remove Aux Send",
                        tint = StudioTextMuted,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }

            Slider(
                value = send.level.coerceIn(0f, 1f),
                onValueChange = onLevelChange,
                enabled = send.enabled,
                valueRange = 0f..1f,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
                    .testTag("mixer_send_level_${send.id}"),
                colors = SliderDefaults.colors(
                    thumbColor = if (send.enabled) AuxBusAccent else StudioTextMuted,
                    activeTrackColor = if (send.enabled) AuxBusAccent else StudioBorderSubtle,
                    inactiveTrackColor = StudioBorderSubtle
                )
            )
        }
    }
}

/**
 * Dedicated Studio Channel Strip for a Sub-Bus (Group) or Auxiliary Return Bus.
 * Includes live dual stereo meters, input/feeder count badge, output destination selector
 * (guaranteed cycle-free), Gain/Pan/Volume controls, Mute/Solo toggles, Rename & Delete.
 */
@Composable
fun MixerBusStripCard(
    bus: MixerBusConfig,
    allBuses: List<MixerBusConfig>,
    meter: UnifiedChannelMeter?,
    inputCount: Int,
    anySoloActive: Boolean,
    isEngineRunning: Boolean,
    onVolumeChange: (Float) -> Unit,
    onGainDbChange: (Float) -> Unit,
    onPanChange: (Float) -> Unit,
    onToggleMute: () -> Unit,
    onToggleSolo: () -> Unit,
    onSelectOutputBus: (String) -> Unit,
    onRenameClick: () -> Unit,
    onDeleteClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    val isAux = bus.type == MixerBusType.AUX_BUS
    val accentColor = if (isAux) AuxBusAccent else SubBusAccent
    val validDestinations = remember(allBuses, bus.id) {
        MixerRoutingGraph.validDestinationsForBus(allBuses, bus.id)
    }
    val peakL = if (isEngineRunning) meter?.peakLeft ?: 0f else 0f
    val peakR = if (isEngineRunning) meter?.peakRight ?: 0f else 0f
    val hasSignal = maxOf(peakL, peakR) > 0.008f
    val isAudible = meter?.isAudible ?: (!bus.muted && (!anySoloActive || bus.soloed))
    val countLabel = if (isAux) {
        "$inputCount send${if (inputCount == 1) "" else "s"}"
    } else {
        "$inputCount input${if (inputCount == 1) "" else "s"}"
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("mixer_bus_strip_${bus.id}"),
        shape = RoundedCornerShape(10.dp),
        color = StudioNavyContainer,
        border = BorderStroke(
            1.dp,
            when {
                bus.soloed -> StatusUnverified.copy(alpha = 0.85f)
                bus.muted -> StatusUnsupported.copy(alpha = 0.65f)
                else -> accentColor.copy(alpha = 0.50f)
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(screenConfig.panelPadding),
            verticalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing)
        ) {
            // Header: accent bar, bus name, type badge, signal activity LED, count pill, rename/delete
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .height(screenConfig.scaledDp(28f, minDp = 18f, maxDp = 36f))
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (bus.muted) StatusUnsupported.copy(alpha = 0.65f) else accentColor)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            // Signal activity LED
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            bus.muted -> StatusUnsupported.copy(alpha = 0.5f)
                                            hasSignal -> StatusSupported
                                            else -> StudioBorderStrong
                                        }
                                    )
                            )
                            Text(
                                text = bus.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = StudioTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = accentColor.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.5f))
                            ) {
                                Text(
                                    text = bus.type.badgeLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = accentColor,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        }
                        Text(
                            text = if (isAux) {
                                "$countLabel · Clean Aux Return (Phase 4.3 FX Ready)"
                            } else {
                                "$countLabel · Group Sub-Bus"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onRenameClick,
                        modifier = Modifier
                            .size(30.dp)
                            .testTag("mixer_bus_rename_${bus.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = "Rename ${bus.name}",
                            tint = StudioTextSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    IconButton(
                        onClick = onDeleteClick,
                        modifier = Modifier
                            .size(30.dp)
                            .testTag("mixer_bus_delete_${bus.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = "Delete ${bus.name}",
                            tint = StatusUnsupported.copy(alpha = 0.85f),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            // Live Stereo L/R Bus Meter + Mute / Solo Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    BusStereoMeterBar(level = peakL, accentColor = accentColor)
                    BusStereoMeterBar(level = peakR, accentColor = accentColor)
                }

                BusToggleButton(
                    label = "M",
                    active = bus.muted,
                    activeBg = StatusUnsupportedBg,
                    activeFg = StatusUnsupported,
                    onClick = onToggleMute,
                    testTag = "mixer_bus_mute_${bus.id}"
                )
                BusToggleButton(
                    label = "S",
                    active = bus.soloed,
                    activeBg = StatusUnverifiedBg,
                    activeFg = StatusUnverified,
                    onClick = onToggleSolo,
                    testTag = "mixer_bus_solo_${bus.id}"
                )
            }

            if (bus.muted || (!isAudible && anySoloActive)) {
                Text(
                    text = if (bus.muted) "Bus Muted" else "Silenced by Solo on another channel/bus",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (bus.muted) StatusUnsupported else StatusUnverified
                )
            }

            // Output Route Selector (Master or valid non-cyclic Sub-Bus)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutputRouteSelectorChip(
                    currentBusId = bus.outputBusId,
                    destinations = validDestinations,
                    onSelectDestination = onSelectOutputBus,
                    accentColor = accentColor,
                    testTag = "mixer_bus_route_${bus.id}"
                )
                Text(
                    text = formatDb(meter?.peakDb ?: -60f),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (hasSignal) accentColor else StudioTextMuted
                )
            }

            // Gain dB + Pan + Volume Fader
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(screenConfig.controlSpacing + 2.dp)
            ) {
                StudioRotaryKnob(
                    label = "Gain",
                    valueText = String.format(Locale.US, "%+.1fdB", bus.gainDb),
                    value = bus.gainDb,
                    valueRange = -24f..12f,
                    defaultValue = 0f,
                    accentColor = VividVioletBright,
                    onValueChange = onGainDbChange,
                    bipolar = true,
                    knobSize = screenConfig.mixerCompactKnobSize,
                    testTag = "mixer_bus_gain_${bus.id}"
                )
                val panText = when {
                    bus.pan < -0.04f -> "L ${(-bus.pan * 100).toInt()}"
                    bus.pan > 0.04f -> "R ${(bus.pan * 100).toInt()}"
                    else -> "C"
                }
                StudioRotaryKnob(
                    label = "Pan",
                    valueText = panText,
                    value = bus.pan,
                    valueRange = -1f..1f,
                    defaultValue = 0f,
                    accentColor = accentColor,
                    onValueChange = onPanChange,
                    bipolar = true,
                    knobSize = screenConfig.mixerCompactKnobSize,
                    testTag = "mixer_bus_pan_${bus.id}"
                )
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (isAux) "RETURN" else "BUS FADER",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextSecondary
                        )
                        Text(
                            text = "${(bus.volume * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = accentColor
                        )
                    }
                    Slider(
                        value = bus.volume.coerceIn(0f, 1f),
                        onValueChange = onVolumeChange,
                        valueRange = 0f..1f,
                        modifier = Modifier.testTag("mixer_bus_fader_${bus.id}"),
                        colors = SliderDefaults.colors(
                            thumbColor = accentColor,
                            activeTrackColor = accentColor,
                            inactiveTrackColor = StudioBorderSubtle
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun BusStereoMeterBar(level: Float, accentColor: Color) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(5.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(StudioObsidian)
    ) {
        val litW = size.width * level.coerceIn(0f, 1f)
        if (litW > 1f) {
            drawRoundRect(
                brush = Brush.horizontalGradient(listOf(accentColor, ElectricBlueBright, VividVioletBright)),
                size = Size(litW, size.height),
                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
            )
        }
    }
}

@Composable
private fun BusToggleButton(
    label: String,
    active: Boolean,
    activeBg: Color,
    activeFg: Color,
    onClick: () -> Unit,
    testTag: String
) {
    val screenConfig = LocalStudioScreenConfig.current
    Surface(
        modifier = Modifier
            .size(screenConfig.scaledDp(32f, minDp = 26f, maxDp = 42f))
            .clip(RoundedCornerShape(7.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
        shape = RoundedCornerShape(7.dp),
        color = if (active) activeBg else StudioNavySurface,
        border = BorderStroke(1.dp, if (active) activeFg else StudioBorderSubtle)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (active) activeFg else StudioTextSecondary,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun CreateMixerBusDialog(
    busType: MixerBusType,
    existingCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    val defaultName = if (busType == MixerBusType.SUB_BUS) "Sub-Bus ${existingCount + 1}" else "Aux ${existingCount + 1}"
    val presets = if (busType == MixerBusType.SUB_BUS) {
        MixerRoutingGraph.PRESET_SUB_BUS_NAMES
    } else {
        MixerRoutingGraph.PRESET_AUX_BUS_NAMES
    }
    val accent = if (busType == MixerBusType.SUB_BUS) SubBusAccent else AuxBusAccent
    var nameInput by remember { mutableStateOf(defaultName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioNavyDeep,
        title = {
            Text(
                text = if (busType == MixerBusType.SUB_BUS) "Create Sub-Bus" else "Create Auxiliary Return",
                style = MaterialTheme.typography.titleMedium,
                color = StudioTextPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (busType == MixerBusType.SUB_BUS) {
                        "Group multiple audio or MIDI channels together for shared level, pan, mute, and solo control."
                    } else {
                        "Create a shared auxiliary return bus fed by pre-fader or post-fader channel sends."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = StudioTextSecondary
                )
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text("Bus Name") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("mixer_create_bus_name_input")
                )
                Text("Quick Presets", style = MaterialTheme.typography.labelSmall, color = StudioTextMuted)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    presets.forEach { preset ->
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { nameInput = preset },
                            shape = RoundedCornerShape(6.dp),
                            color = if (nameInput == preset) accent.copy(alpha = 0.2f) else StudioObsidian,
                            border = BorderStroke(
                                1.dp,
                                if (nameInput == preset) accent else StudioBorderSubtle
                            )
                        ) {
                            Text(
                                text = preset,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (nameInput == preset) accent else StudioTextSecondary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(nameInput.trim().ifEmpty { defaultName }) },
                colors = ButtonDefaults.buttonColors(containerColor = if (busType == MixerBusType.SUB_BUS) ElectricBlue else VividViolet),
                modifier = Modifier.testTag("mixer_create_bus_confirm")
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = StudioTextSecondary)
            }
        }
    )
}

@Composable
fun RenameMixerBusDialog(
    bus: MixerBusConfig,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var nameInput by remember(bus.id) { mutableStateOf(bus.name) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioNavyDeep,
        title = {
            Text("Rename ${bus.type.badgeLabel} Bus", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
        },
        text = {
            OutlinedTextField(
                value = nameInput,
                onValueChange = { nameInput = it },
                label = { Text("Bus Name") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("mixer_rename_bus_input")
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(nameInput) },
                enabled = nameInput.trim().isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = ElectricBlue),
                modifier = Modifier.testTag("mixer_rename_bus_confirm")
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = StudioTextSecondary)
            }
        }
    )
}

@Composable
fun DeleteMixerBusRerouteDialog(
    bus: MixerBusConfig,
    allBuses: List<MixerBusConfig>,
    connectedCount: Int,
    onDismiss: () -> Unit,
    onConfirmDelete: (rerouteDestinationId: String) -> Unit
) {
    val destinations = remember(allBuses, bus.id) {
        MixerRoutingGraph.validRerouteDestinationsOnDelete(allBuses, bus.id)
    }
    var selectedDest by remember(bus.id) { mutableStateOf(MixerRoutingGraph.MASTER_BUS_ID) }
    val isSubBus = bus.type == MixerBusType.SUB_BUS

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioNavyDeep,
        title = {
            Text(
                text = "Delete \"${bus.name}\"?",
                style = MaterialTheme.typography.titleMedium,
                color = StudioTextPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (isSubBus) {
                        if (connectedCount > 0) {
                            "$connectedCount channel/bus connection(s) currently route into \"${bus.name}\". Choose where to safely reroute them so no audio is lost:"
                        } else {
                            "Remove empty Sub-Bus \"${bus.name}\"? No channels are currently routed into it."
                        }
                    } else {
                        if (connectedCount > 0) {
                            "$connectedCount active channel send(s) currently feed \"${bus.name}\". Deleting this Aux Bus removes those sends while keeping all original dry channel routes untouched."
                        } else {
                            "Remove Auxiliary Return \"${bus.name}\"?"
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = StudioTextSecondary
                )

                if (isSubBus && connectedCount > 0) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        destinations.forEach { (destId, destName) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(7.dp))
                                    .clickable { selectedDest = destId }
                                    .background(if (selectedDest == destId) StudioNavySurface else StudioObsidian)
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = selectedDest == destId,
                                    onClick = { selectedDest = destId }
                                )
                                Text(
                                    text = destName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = StudioTextPrimary
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirmDelete(selectedDest) },
                colors = ButtonDefaults.buttonColors(containerColor = StatusUnsupported),
                modifier = Modifier.testTag("mixer_delete_bus_confirm")
            ) {
                Text("Delete Bus")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = StudioTextSecondary)
            }
        }
    )
}
