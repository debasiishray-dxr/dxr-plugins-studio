package studio.dxr.pluginstudio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.data.PresetEntity
import studio.dxr.pluginstudio.model.BuiltInInstruments
import studio.dxr.pluginstudio.model.InstrumentSpec
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyContainer
import studio.dxr.pluginstudio.ui.theme.StudioNavyDeep
import studio.dxr.pluginstudio.ui.theme.StudioTextMuted
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import studio.dxr.pluginstudio.ui.theme.VividVioletContainer

/**
 * Reusable desktop-inspired Instrument & Preset Browser supporting search,
 * category filtering, built-in DSP instrument selection, and preset recall/deletion.
 */
@Composable
fun InstrumentPresetBrowser(
    selectedInstrument: InstrumentSpec,
    activePresetName: String,
    presets: List<PresetEntity>,
    isEngineRunning: Boolean,
    onSelectInstrument: (InstrumentSpec) -> Unit,
    onApplyPreset: (PresetEntity) -> Unit,
    onSavePresetClick: () -> Unit,
    onDeletePreset: (PresetEntity) -> Unit,
    modifier: Modifier = Modifier
) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("All") }
    var presetSourceFilter by remember { mutableStateOf("All") } // All | Factory | User

    val categories = remember {
        listOf("All") + BuiltInInstruments.all.map { it.category }.distinct()
    }

    val filteredInstruments = remember(searchQuery, selectedCategory) {
        BuiltInInstruments.all.filter { spec ->
            val matchesCat = selectedCategory == "All" || spec.category == selectedCategory
            val matchesQuery = searchQuery.isBlank() ||
                spec.name.contains(searchQuery, ignoreCase = true) ||
                spec.category.contains(searchQuery, ignoreCase = true) ||
                spec.description.contains(searchQuery, ignoreCase = true)
            matchesCat && matchesQuery
        }
    }

    val filteredPresets = remember(presets, searchQuery, selectedCategory, presetSourceFilter) {
        presets.filter { preset ->
            val spec = BuiltInInstruments.byId(preset.instrumentId)
            val matchesCat = selectedCategory == "All" || spec.category == selectedCategory
            val matchesSource = when (presetSourceFilter) {
                "Factory" -> preset.isFactory
                "User" -> !preset.isFactory
                else -> true
            }
            val matchesQuery = searchQuery.isBlank() ||
                preset.name.contains(searchQuery, ignoreCase = true) ||
                spec.name.contains(searchQuery, ignoreCase = true) ||
                spec.category.contains(searchQuery, ignoreCase = true)
            matchesCat && matchesSource && matchesQuery
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Search & Quick Save Row
        item(key = "browser_search_bar") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search instruments or presets...", style = MaterialTheme.typography.bodySmall) },
                    leadingIcon = {
                        Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Filled.Close, contentDescription = "Clear search", modifier = Modifier.size(16.dp))
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("instrument_browser_search"),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ElectricBlueBright,
                        unfocusedBorderColor = StudioBorderSubtle,
                        focusedContainerColor = StudioNavyDeep,
                        unfocusedContainerColor = StudioNavyDeep
                    )
                )
                OutlinedButton(
                    onClick = onSavePresetClick,
                    border = BorderStroke(1.dp, VividViolet.copy(alpha = 0.7f)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                    modifier = Modifier.testTag("browser_save_preset_button")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, tint = VividVioletBright, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Save", color = VividVioletBright)
                }
            }
        }

        // Category Filter Chips
        item(key = "browser_categories") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(categories, key = { it }) { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text(cat, style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricBlueContainer,
                            selectedLabelColor = ElectricBlueBright
                        )
                    )
                }
            }
        }

        // Section 1: Built-in DSP Instrument Engines
        item(key = "browser_instruments_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "INSTRUMENT ENGINES (${filteredInstruments.size})",
                    style = MaterialTheme.typography.labelMedium,
                    color = ElectricBlueBright
                )
                ModuleLinkBadge(
                    state = if (isEngineRunning) ControlEngineLinkState.DSP_LIVE else ControlEngineLinkState.ENGINE_DISCONNECTED
                )
            }
        }

        items(filteredInstruments, key = { "inst_${it.id}" }) { spec ->
            val isSelected = spec.id == selectedInstrument.id
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSelectInstrument(spec) }
                    .testTag("browser_instrument_${spec.id}"),
                shape = RoundedCornerShape(10.dp),
                color = if (isSelected) ElectricBlueContainer.copy(alpha = 0.85f) else StudioNavyContainer,
                border = BorderStroke(1.dp, if (isSelected) ElectricBlueBright else StudioBorderSubtle)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.GraphicEq,
                        contentDescription = null,
                        tint = if (isSelected) ElectricBlueBright else VividVioletBright,
                        modifier = Modifier.size(22.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = spec.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (isSelected) ElectricBlueBright else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = spec.category,
                                style = MaterialTheme.typography.labelSmall,
                                color = VividVioletBright,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(VividVioletContainer.copy(alpha = 0.8f))
                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                        Text(
                            text = spec.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = StudioTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (isSelected) {
                        Text(
                            text = "LOADED",
                            style = MaterialTheme.typography.labelSmall,
                            color = ElectricBlueBright
                        )
                    }
                }
            }
        }

        // Section 2: Presets Bank (Factory + User)
        item(key = "browser_presets_header") {
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "PRESET BANK (${filteredPresets.size})",
                    style = MaterialTheme.typography.labelMedium,
                    color = VividVioletBright
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("All", "Factory", "User").forEach { src ->
                        val active = presetSourceFilter == src
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { presetSourceFilter = src },
                            color = if (active) VividVioletContainer else StudioNavyDeep,
                            border = BorderStroke(1.dp, if (active) VividVioletBright else StudioBorderSubtle),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = src,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (active) VividVioletBright else StudioTextSecondary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }

        if (filteredPresets.isEmpty()) {
            item(key = "browser_presets_empty") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = StudioNavyDeep,
                    border = BorderStroke(1.dp, StudioBorderSubtle)
                ) {
                    Text(
                        text = "No presets match your filter. Adjust controls and tap Save to store a custom preset.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioTextMuted,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        } else {
            items(filteredPresets, key = { "preset_${it.id}" }) { preset ->
                val isActive = preset.name == activePresetName
                val instName = BuiltInInstruments.byId(preset.instrumentId).name
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onApplyPreset(preset) }
                        .testTag("preset_item_${preset.id}"),
                    color = if (isActive) ElectricBlueContainer else StudioNavyContainer,
                    border = BorderStroke(1.dp, if (isActive) ElectricBlueBright else StudioBorderSubtle),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = preset.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (isActive) ElectricBlueBright else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (preset.isFactory) "FACTORY" else "USER",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (preset.isFactory) StudioTextSecondary else VividVioletBright
                                )
                            }
                            Text(
                                text = "$instName · A ${preset.attackMs.toInt()}ms · D ${preset.decayMs.toInt()}ms · S ${(preset.sustainLevel * 100).toInt()}% · R ${preset.releaseMs.toInt()}ms",
                                style = MaterialTheme.typography.labelSmall,
                                color = StudioTextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (!preset.isFactory) {
                            IconButton(
                                onClick = { onDeletePreset(preset) },
                                modifier = Modifier.testTag("delete_preset_${preset.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.DeleteOutline,
                                    contentDescription = "Delete preset",
                                    tint = StudioTextSecondary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
