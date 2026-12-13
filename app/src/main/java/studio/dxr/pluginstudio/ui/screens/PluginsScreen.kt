package studio.dxr.pluginstudio.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Piano
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.audio.WavPlaybackState
import studio.dxr.pluginstudio.audio.WavPlaybackStatus
import studio.dxr.pluginstudio.data.PluginEntity
import studio.dxr.pluginstudio.model.CompatibilityStatus
import studio.dxr.pluginstudio.model.MidiNoteUtils
import studio.dxr.pluginstudio.ui.components.CompatibilityBadge
import studio.dxr.pluginstudio.ui.components.StudioPanel
import studio.dxr.pluginstudio.ui.components.WavPlayerDeck
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.StatusSupported
import studio.dxr.pluginstudio.ui.theme.StatusUnsupported
import studio.dxr.pluginstudio.ui.theme.StatusUnverified
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyContainer
import studio.dxr.pluginstudio.ui.theme.StudioObsidian
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividViolet
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import studio.dxr.pluginstudio.ui.theme.VividVioletContainer
import studio.dxr.pluginstudio.viewmodel.PluginFilter
import studio.dxr.pluginstudio.viewmodel.PluginSortOption

@Composable
fun PluginsScreen(
    allPlugins: List<PluginEntity>,
    filteredPlugins: List<PluginEntity>,
    searchQuery: String,
    activeFilter: PluginFilter,
    activeSort: PluginSortOption,
    isScanning: Boolean,
    wavPlaybackState: WavPlaybackState,
    onSearchChange: (String) -> Unit,
    onFilterChange: (PluginFilter) -> Unit,
    onSortChange: (PluginSortOption) -> Unit,
    onImportFileClick: () -> Unit,
    onInspectBundleClick: () -> Unit,
    onToggleFavorite: (PluginEntity) -> Unit,
    onPreviewWav: (PluginEntity) -> Unit,
    onToggleWavPlayPause: () -> Unit,
    onStopWavPlayback: () -> Unit,
    onSeekWavTo: (Long) -> Unit,
    onWavVolumeChange: (Float) -> Unit,
    onLoadInSampler: (PluginEntity) -> Unit,
    onDeletePlugin: (PluginEntity) -> Unit,
    onOpenScreenMode: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    var inspectedPlugin by remember { mutableStateOf<PluginEntity?>(null) }
    var sortMenuExpanded by remember { mutableStateOf(false) }

    val supportedCount = allPlugins.count { it.statusName == "SUPPORTED" }
    val recognizedCount = allPlugins.count { it.statusName == "RECOGNIZED" }
    val unsupportedCount = allPlugins.count { it.statusName == "UNSUPPORTED" }
    val notTestedCount = allPlugins.count { it.statusName == "NOT_TESTED" }

    Column(modifier = modifier.fillMaxSize()) {
        // Pinned compact Header + SAF Import CTA + VST3 Bundle Scanner + Screen Mode
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = screenConfig.contentPadding,
                    vertical = if (screenConfig.isCompactHeight) 6.dp else 10.dp
                ),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Plugin Manager",
                    style = if (screenConfig.isCompactHeight) {
                        MaterialTheme.typography.titleLarge
                    } else {
                        MaterialTheme.typography.headlineMedium
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!screenConfig.isCompactHeight) {
                    Text(
                        text = ".wav · .mp3 · .flac · .sf2 · .sfz · .dll · .vst3 · .so Scanner",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = onOpenScreenMode,
                    modifier = Modifier.testTag("plugins_screen_mode_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.AspectRatio,
                        contentDescription = "Screen Mode and UI Scaling",
                        tint = ElectricBlueBright
                    )
                }
                OutlinedButton(
                    onClick = onInspectBundleClick,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    border = BorderStroke(1.dp, StudioBorderSubtle),
                    modifier = Modifier.testTag("plugins_inspect_bundle_button")
                ) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = "Inspect VST3 bundle folder", modifier = Modifier.size(18.dp), tint = VividVioletBright)
                }
                Button(
                    onClick = onImportFileClick,
                    modifier = Modifier.testTag("plugins_import_saf_button"),
                    colors = ButtonDefaults.buttonColors(containerColor = ElectricBlue)
                ) {
                    Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import", maxLines = 1)
                }
            }
        }

        if (isScanning) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = screenConfig.contentPadding),
                color = ElectricBlueBright,
                trackColor = StudioBorderSubtle
            )
            Spacer(Modifier.height(6.dp))
        }

        // Scrollable controls + catalog list so landscape phones NEVER starve the plugin cards
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(
                start = screenConfig.contentPadding,
                end = screenConfig.contentPadding,
                bottom = 20.dp
            ),
            verticalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)
        ) {
            // Security & honesty notice banner
            item(key = "security_banner") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(StudioNavyContainer)
                        .border(1.dp, StudioBorderSubtle, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Security,
                        contentDescription = null,
                        tint = ElectricBlueBright,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Read-only SAF scanner. Imported .dll, .vst3, and .so files are inspected statically and never loaded or executed automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioTextSecondary
                    )
                }
            }

            // Summary counters matching exact status labels
            item(key = "scanner_stats") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ScannerStatPill("SUPPORTED", supportedCount, StatusSupported, Modifier.weight(1f))
                    ScannerStatPill("RECOGNIZED", recognizedCount, StatusUnverified, Modifier.weight(1f))
                    ScannerStatPill("UNSUPPORTED", unsupportedCount, StatusUnsupported, Modifier.weight(1f))
                    ScannerStatPill("NOT TESTED", notTestedCount, VividVioletBright, Modifier.weight(1f))
                }
            }

            // Search input + Sort selector
            item(key = "search_sort_row") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = onSearchChange,
                        placeholder = { Text("Search name, extension, status...", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "Search") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("plugins_search_input"),
                        shape = RoundedCornerShape(12.dp)
                    )

                    Box {
                        OutlinedButton(
                            onClick = { sortMenuExpanded = true },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 14.dp),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, StudioBorderSubtle),
                            modifier = Modifier.testTag("plugins_sort_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Sort,
                                contentDescription = "Sort plugins",
                                tint = ElectricBlueBright,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = activeSort.label.substringBefore(" "),
                                style = MaterialTheme.typography.labelMedium,
                                color = ElectricBlueBright
                            )
                        }
                        DropdownMenu(
                            expanded = sortMenuExpanded,
                            onDismissRequest = { sortMenuExpanded = false },
                            containerColor = StudioNavyContainer
                        ) {
                            PluginSortOption.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = option.label,
                                            color = if (option == activeSort) ElectricBlueBright else MaterialTheme.colorScheme.onSurface
                                        )
                                    },
                                    onClick = {
                                        onSortChange(option)
                                        sortMenuExpanded = false
                                    },
                                    modifier = Modifier.testTag("plugin_sort_${option.name.lowercase()}")
                                )
                            }
                        }
                    }
                }
            }

            // Filter chips
            item(key = "filter_chips_row") {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(PluginFilter.entries) { filter ->
                        FilterChip(
                            selected = activeFilter == filter,
                            onClick = { onFilterChange(filter) },
                            label = { Text(filter.label) },
                            modifier = Modifier.testTag("plugin_filter_${filter.name.lowercase()}"),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ElectricBlueContainer,
                                selectedLabelColor = ElectricBlueBright
                            )
                        )
                    }
                }
            }

            if (wavPlaybackState.status != WavPlaybackStatus.IDLE && wavPlaybackState.trackName != null) {
                item(key = "wav_player_deck") {
                    WavPlayerDeck(
                        state = wavPlaybackState,
                        onTogglePlayPause = onToggleWavPlayPause,
                        onStop = onStopWavPlayback,
                        onSeekTo = onSeekWavTo,
                        onVolumeChange = onWavVolumeChange
                    )
                }
            }

            if (filteredPlugins.isEmpty()) {
                item(key = "empty_plugins") {
                    StudioPanel(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "No matching files in library",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Tap Import to scan .wav, .sf2, .sfz, .dll, .vst3, or .so files via Android Storage Access Framework, or tap the folder icon to inspect a .vst3 bundle.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = StudioTextSecondary
                        )
                    }
                }
            } else if (screenConfig.useTwoColumnCards) {
                val rows = filteredPlugins.chunked(2)
                items(rows, key = { row -> row.joinToString("_") { it.id.toString() } }) { rowPlugins ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)
                    ) {
                        rowPlugins.forEach { plugin ->
                            val isCurrent = wavPlaybackState.uriString == plugin.uriString
                            val isPlayingThis = isCurrent && wavPlaybackState.status == WavPlaybackStatus.PLAYING
                            val isPausedThis = isCurrent && wavPlaybackState.status == WavPlaybackStatus.PAUSED
                            Box(modifier = Modifier.weight(1f)) {
                                PluginCatalogCard(
                                    plugin = plugin,
                                    isPlayingThis = isPlayingThis,
                                    isPausedThis = isPausedThis,
                                    onToggleFavorite = { onToggleFavorite(plugin) },
                                    onPreviewWav = { onPreviewWav(plugin) },
                                    onLoadInSampler = { onLoadInSampler(plugin) },
                                    onInspect = { inspectedPlugin = plugin },
                                    onDelete = { onDeletePlugin(plugin) }
                                )
                            }
                        }
                        if (rowPlugins.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            } else {
                items(filteredPlugins, key = { it.id }) { plugin ->
                    val isCurrent = wavPlaybackState.uriString == plugin.uriString
                    val isPlayingThis = isCurrent && wavPlaybackState.status == WavPlaybackStatus.PLAYING
                    val isPausedThis = isCurrent && wavPlaybackState.status == WavPlaybackStatus.PAUSED
                    PluginCatalogCard(
                        plugin = plugin,
                        isPlayingThis = isPlayingThis,
                        isPausedThis = isPausedThis,
                        onToggleFavorite = { onToggleFavorite(plugin) },
                        onPreviewWav = { onPreviewWav(plugin) },
                        onLoadInSampler = { onLoadInSampler(plugin) },
                        onInspect = { inspectedPlugin = plugin },
                        onDelete = { onDeletePlugin(plugin) }
                    )
                }
            }
        }
    }

    inspectedPlugin?.let { plugin ->
        PluginInspectDialog(
            plugin = plugin,
            onDismiss = { inspectedPlugin = null }
        )
    }
}

@Composable
private fun ScannerStatPill(
    label: String,
    count: Int,
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(StudioObsidian)
            .border(1.dp, StudioBorderSubtle, RoundedCornerShape(10.dp))
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(text = "$count", style = MaterialTheme.typography.titleMedium, color = color)
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = StudioTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PluginCatalogCard(
    plugin: PluginEntity,
    isPlayingThis: Boolean,
    isPausedThis: Boolean,
    onToggleFavorite: () -> Unit,
    onPreviewWav: () -> Unit,
    onLoadInSampler: () -> Unit,
    onInspect: () -> Unit,
    onDelete: () -> Unit
) {
    val status = runCatching { CompatibilityStatus.valueOf(plugin.statusName) }
        .getOrDefault(CompatibilityStatus.NOT_TESTED)
    val isSupportedAudioFormat = plugin.formatName in setOf("WAV", "MP3", "FLAC")
    val isPlayableWav = isSupportedAudioFormat && status == CompatibilityStatus.SUPPORTED
    val extDisplay = plugin.fileExtension.ifBlank { ".${plugin.formatName.lowercase()}" }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("plugin_card_${plugin.id}"),
        shape = MaterialTheme.shapes.medium,
        color = StudioNavyContainer,
        border = BorderStroke(1.dp, StudioBorderSubtle)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (isPlayableWav) ElectricBlueContainer else VividVioletContainer
                            )
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = plugin.formatName,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isPlayableWav) ElectricBlueBright else VividVioletBright
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = plugin.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val metaLine = buildString {
                            append(extDisplay)
                            append("  ·  ")
                            append(MidiNoteUtils.formatFileSize(plugin.fileSizeBytes))
                            append("  ·  ")
                            append(plugin.architecture)
                            if (plugin.isBundled) {
                                append("  ·  Factory")
                            } else if (plugin.hasPersistablePermission) {
                                append("  ·  SAF Saved")
                            }
                        }
                        Text(
                            text = metaLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = StudioTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = onToggleFavorite,
                    modifier = Modifier.testTag("plugin_fav_${plugin.id}")
                ) {
                    Icon(
                        imageVector = if (plugin.isFavorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                        contentDescription = "Toggle favorite",
                        tint = if (plugin.isFavorite) StatusUnverified else StudioTextSecondary
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                CompatibilityBadge(status = status)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (isPlayableWav) {
                        OutlinedButton(
                            onClick = onPreviewWav,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            border = BorderStroke(
                                1.dp,
                                if (isPlayingThis) VividVioletBright else ElectricBlue.copy(alpha = 0.6f)
                            )
                        ) {
                            Icon(
                                imageVector = if (isPlayingThis) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (isPlayingThis) "Pause audio" else "Play audio",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                when {
                                    isPlayingThis -> "Pause"
                                    isPausedThis -> "Resume"
                                    else -> "Play"
                                }
                            )
                        }
                    }
                    if (isPlayableWav) {
                        Button(
                            onClick = onLoadInSampler,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = VividViolet)
                        ) {
                            Icon(Icons.Filled.Piano, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Sampler")
                        }
                    }
                    IconButton(onClick = onInspect) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = "Inspect compatibility report",
                            tint = ElectricBlueBright
                        )
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.testTag("plugin_remove_${plugin.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = "Remove from library",
                            tint = StudioTextSecondary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PluginInspectDialog(plugin: PluginEntity, onDismiss: () -> Unit) {
    val status = runCatching { CompatibilityStatus.valueOf(plugin.statusName) }
        .getOrDefault(CompatibilityStatus.NOT_TESTED)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioNavyContainer,
        title = {
            Column {
                Text(plugin.name, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                CompatibilityBadge(status = status)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                InspectRow("Format", plugin.formatName)
                InspectRow("Extension", plugin.fileExtension.ifBlank { "N/A" })
                InspectRow("File Size", MidiNoteUtils.formatFileSize(plugin.fileSizeBytes))
                InspectRow("Architecture", plugin.architecture)
                InspectRow(
                    "SAF Access",
                    when {
                        plugin.isBundled -> "Bundled Factory Sample"
                        plugin.hasPersistablePermission -> "Persisted Read Permission"
                        else -> "Session Grant Only"
                    }
                )
                if (plugin.sampleRate != null) {
                    InspectRow("Audio Spec", "${plugin.sampleRate} Hz · ${plugin.bitDepth ?: 16}-bit · ${plugin.channels ?: 1}ch")
                }
                if (plugin.durationMs != null) {
                    InspectRow("Duration", "${plugin.durationMs} ms")
                }
                InspectRow("Header Sig", plugin.headerSignatureHex.ifBlank { "N/A" })
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "URI: ${plugin.uriString}",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = plugin.scanNotes,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = ElectricBlueBright)
            }
        }
    )
}

@Composable
private fun InspectRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary)
        Spacer(Modifier.width(12.dp))
        Text(value, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
