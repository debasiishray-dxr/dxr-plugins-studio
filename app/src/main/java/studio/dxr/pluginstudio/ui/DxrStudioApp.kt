package studio.dxr.pluginstudio.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import studio.dxr.pluginstudio.audio.decoder.DxrSharedAudioDecoder
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Piano
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Piano
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import studio.dxr.pluginstudio.data.PluginEntity
import studio.dxr.pluginstudio.model.AppDestination
import studio.dxr.pluginstudio.playback.PlaybackSource
import studio.dxr.pluginstudio.ui.components.GlobalTransportBar
import studio.dxr.pluginstudio.ui.components.ScreenModeQuickDialog
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
import studio.dxr.pluginstudio.ui.responsive.ScreenModeResolver
import studio.dxr.pluginstudio.ui.screens.ArrangementScreen
import studio.dxr.pluginstudio.ui.screens.AutoTuneTunerScreen
import studio.dxr.pluginstudio.ui.screens.HomeScreen
import studio.dxr.pluginstudio.ui.screens.InstrumentsScreen
import studio.dxr.pluginstudio.ui.screens.MidiStudioScreen
import studio.dxr.pluginstudio.ui.screens.MixerScreen
import studio.dxr.pluginstudio.ui.screens.PluginsScreen
import studio.dxr.pluginstudio.ui.screens.ProjectBrowserScreen
import studio.dxr.pluginstudio.ui.screens.SettingsScreen
import studio.dxr.pluginstudio.ui.theme.DxrStudioTheme
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyDeep
import studio.dxr.pluginstudio.ui.theme.StudioObsidian
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.viewmodel.StudioViewModel

private data class NavTabSpec(
    val destination: AppDestination,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

private data class SafAudioExportRequest(
    val mimeType: String,
    val suggestedFileName: String
)

private class CreateAudioDocumentContract : ActivityResultContract<SafAudioExportRequest, Uri?>() {
    override fun createIntent(context: Context, input: SafAudioExportRequest): Intent {
        return Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(input.mimeType)
            .putExtra(Intent.EXTRA_TITLE, input.suggestedFileName)
    }

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? {
        return if (resultCode == Activity.RESULT_OK) intent?.data else null
    }
}

private val StudioNavTabs = listOf(
    NavTabSpec(AppDestination.HOME, "Home", Icons.Filled.Home, Icons.Outlined.Home),
    NavTabSpec(AppDestination.PLUGINS, "Plugins", Icons.Filled.Extension, Icons.Outlined.Extension),
    NavTabSpec(AppDestination.INSTRUMENTS, "Instruments", Icons.Filled.Piano, Icons.Outlined.Piano),
    NavTabSpec(AppDestination.MIDI_STUDIO, "MIDI", Icons.Filled.Tune, Icons.Outlined.Tune),
    NavTabSpec(AppDestination.SETTINGS, "Settings", Icons.Filled.Settings, Icons.Outlined.Settings)
)

@Composable
fun DxrStudioApp(viewModel: StudioViewModel) {
    var currentDestination by rememberSaveable { mutableStateOf(AppDestination.HOME) }
    var previousNonMixerDestination by rememberSaveable { mutableStateOf(AppDestination.HOME) }
    var pendingExportSourceWav by remember { mutableStateOf<PluginEntity?>(null) }
    var pendingRelinkClipId by remember { mutableStateOf<String?>(null) }
    var showScreenModeDialog by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    val engineState by viewModel.engineState.collectAsStateWithLifecycle()
    val mixerConfig by viewModel.mixerConfig.collectAsStateWithLifecycle()
    val mixerMeters by viewModel.mixerMeters.collectAsStateWithLifecycle()
    val unifiedMixerMeters by viewModel.unifiedMixerMeters.collectAsStateWithLifecycle()
    val mixerRoutingState by viewModel.mixerRoutingState.collectAsStateWithLifecycle()
    val isExportingWav by viewModel.isExportingWav.collectAsStateWithLifecycle()
    val lastWavExportReport by viewModel.lastWavExportReport.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val recentInstrumentIds by viewModel.recentInstrumentIds.collectAsStateWithLifecycle()
    val allPlugins by viewModel.allPlugins.collectAsStateWithLifecycle()
    val filteredPlugins by viewModel.filteredPlugins.collectAsStateWithLifecycle()
    val playableWavs by viewModel.playableWavs.collectAsStateWithLifecycle()
    val presets by viewModel.allPresets.collectAsStateWithLifecycle()
    val projects by viewModel.allProjects.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val pluginFilter by viewModel.pluginFilter.collectAsStateWithLifecycle()
    val pluginSort by viewModel.pluginSort.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val instrumentState by viewModel.instrumentState.collectAsStateWithLifecycle()
    val wavPlaybackState by viewModel.wavPlaybackState.collectAsStateWithLifecycle()
    val midiState by viewModel.midiState.collectAsStateWithLifecycle()
    val arrangementState by viewModel.arrangementState.collectAsStateWithLifecycle()
    val arrangementPlaybackState by viewModel.arrangementPlaybackState.collectAsStateWithLifecycle()
    val arrangementProjects by viewModel.arrangementProjects.collectAsStateWithLifecycle()
    val projectSaveState by viewModel.projectSaveState.collectAsStateWithLifecycle()
    val activeNotes by viewModel.activePressedNotes.collectAsStateWithLifecycle()
    val midiSupported by viewModel.midiSupported.collectAsStateWithLifecycle()
    val midiDevices by viewModel.midiDevices.collectAsStateWithLifecycle()
    val lastMidiActivity by viewModel.lastMidiActivity.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val playbackSessionState by viewModel.playbackSessionState.collectAsStateWithLifecycle()
    val globalTransportState by viewModel.globalTransportState.collectAsStateWithLifecycle()
    val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()
    val autoTuneInputMode by viewModel.autoTuneInputMode.collectAsStateWithLifecycle()
    val autoTuneQuantizerConfig by viewModel.autoTuneQuantizerConfig.collectAsStateWithLifecycle()
    val autoTuneTunerState by viewModel.autoTuneTunerState.collectAsStateWithLifecycle()
    val autoTuneFileState by viewModel.autoTuneFileState.collectAsStateWithLifecycle()
    val autoTuneQuickPickFiles by viewModel.autoTuneQuickPickFiles.collectAsStateWithLifecycle()
    val arrangementExportUiState by viewModel.arrangementExportUiState.collectAsStateWithLifecycle()
    val arrangementExportPlan by viewModel.arrangementExportPlan.collectAsStateWithLifecycle()
    var hasRequestedNotificationPermission by rememberSaveable { mutableStateOf(false) }

    // Runtime RECORD_AUDIO permission launcher for DXR Custom AutoTune Stage 1 (Live Microphone mode only)
    val recordAudioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.startAutoTuneTuner()
        } else {
            viewModel.notifyAutoTuneMicPermissionDenied()
        }
    }

    // SAF OpenDocument launcher for DXR Custom AutoTune Stage 1 (Audio File mode — zero mic permission needed)
    val autoTuneAudioFileSafLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importAutoTuneAudioFile(uri)
        }
    }

    // Android 13+ runtime POST_NOTIFICATIONS permission for persistent media controls
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            viewModel.postStatus("Background audio stays active; enable Notifications to see lock-screen controls.")
        }
    }

    LaunchedEffect(playbackSessionState.isSessionActive) {
        if (playbackSessionState.isSessionActive &&
            !hasRequestedNotificationPermission &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        ) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                hasRequestedNotificationPermission = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(statusBanner) {
        statusBanner?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusBanner()
        }
    }

    // Back press on Mixer/Arrangement/Projects/AutoTune returns to previous primary tab; on other tabs returns to Home
    BackHandler(enabled = currentDestination != AppDestination.HOME) {
        if (currentDestination == AppDestination.ARRANGEMENT) {
            viewModel.flushPendingArrangementSave()
        }
        if (currentDestination == AppDestination.AUTOTUNE_TUNER) {
            viewModel.stopAutoTuneTuner()
        }
        currentDestination = if (
            currentDestination == AppDestination.MIXER ||
            currentDestination == AppDestination.ARRANGEMENT ||
            currentDestination == AppDestination.PROJECTS ||
            currentDestination == AppDestination.AUTOTUNE_TUNER
        ) {
            previousNonMixerDestination
        } else {
            AppDestination.HOME
        }
    }

    fun navigateToTab(destination: AppDestination) {
        if (currentDestination == AppDestination.ARRANGEMENT && destination != AppDestination.ARRANGEMENT) {
            viewModel.flushPendingArrangementSave()
        }
        if (currentDestination == AppDestination.AUTOTUNE_TUNER && destination != AppDestination.AUTOTUNE_TUNER) {
            viewModel.stopAutoTuneTuner()
        }
        currentDestination = destination
    }

    fun openMixer() {
        if (currentDestination == AppDestination.ARRANGEMENT) {
            viewModel.flushPendingArrangementSave()
        }
        if (currentDestination != AppDestination.MIXER &&
            currentDestination != AppDestination.ARRANGEMENT &&
            currentDestination != AppDestination.PROJECTS &&
            currentDestination != AppDestination.AUTOTUNE_TUNER
        ) {
            previousNonMixerDestination = currentDestination
        }
        currentDestination = AppDestination.MIXER
    }

    fun openAutoTuneTuner() {
        if (currentDestination == AppDestination.ARRANGEMENT) {
            viewModel.flushPendingArrangementSave()
        }
        if (currentDestination != AppDestination.MIXER &&
            currentDestination != AppDestination.ARRANGEMENT &&
            currentDestination != AppDestination.PROJECTS &&
            currentDestination != AppDestination.AUTOTUNE_TUNER
        ) {
            previousNonMixerDestination = currentDestination
        }
        currentDestination = AppDestination.AUTOTUNE_TUNER
    }

    fun openArrangement() {
        if (currentDestination != AppDestination.ARRANGEMENT &&
            currentDestination != AppDestination.MIXER &&
            currentDestination != AppDestination.PROJECTS &&
            currentDestination != AppDestination.AUTOTUNE_TUNER
        ) {
            previousNonMixerDestination = currentDestination
        }
        currentDestination = AppDestination.ARRANGEMENT
    }

    fun openProjects() {
        if (currentDestination == AppDestination.ARRANGEMENT) {
            viewModel.flushPendingArrangementSave()
        }
        if (currentDestination != AppDestination.ARRANGEMENT &&
            currentDestination != AppDestination.MIXER &&
            currentDestination != AppDestination.PROJECTS
        ) {
            previousNonMixerDestination = currentDestination
        }
        currentDestination = AppDestination.PROJECTS
    }

    // SAF launcher for importing one or multiple WAV files directly into the Audio Arrangement
    val arrangementWavImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importArrangementWavUris(uris)
        }
    }

    // SAF launcher for relinking a missing or revoked WAV clip source file
    val relinkWavLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        val clipId = pendingRelinkClipId
        pendingRelinkClipId = null
        if (uri != null && clipId != null) {
            viewModel.relinkArrangementClip(clipId, uri)
        }
    }

    // SAF launcher for importing one or multiple plugins & samples (.wav, .sf2, .sfz, .dll, .vst3, .so)
    val pluginSafLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importPluginUris(uris)
            currentDestination = AppDestination.PLUGINS
        }
    }

    // SAF directory tree launcher for inspecting .vst3 bundle folders without executing any binary
    val bundleTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        treeUri?.let {
            viewModel.importBundleTreeUri(it)
            currentDestination = AppDestination.PLUGINS
        }
    }

    // SAF launcher for importing .mid Standard MIDI Files
    val midiImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.importMidiFile(it) }
    }

    // SAF launcher for exporting .mid Standard MIDI Files
    val midiExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("audio/midi")
    ) { uri ->
        uri?.let { viewModel.exportMidiFile(it) }
    }

    // SAF launcher for exporting 16-bit Stereo PCM .wav (MIDI Sequence Bounce)
    val wavSequenceExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("audio/wav")
    ) { uri ->
        uri?.let { viewModel.exportMidiSequenceToWav(it) }
    }

    // SAF launcher for exporting Mixer-processed 16-bit Stereo PCM .wav from a supported WAV source
    val wavProcessedExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("audio/wav")
    ) { uri ->
        val src = pendingExportSourceWav
        pendingExportSourceWav = null
        if (uri != null && src != null) {
            viewModel.exportProcessedWavToUri(src, uri)
        }
    }

    // SAF launcher for exporting DXR Custom AutoTune Stage 3 Corrected PCM .wav (non-destructive)
    val autoTuneCorrectedWavExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("audio/wav")
    ) { uri ->
        uri?.let { viewModel.exportAutoTuneCorrectedWavToSaf(it) }
    }

    // SAF launcher for Selected Arrangement Tracks Export (dynamic MIME: audio/wav, audio/flac, audio/mpeg)
    val arrangementSelectedTracksExportLauncher = rememberLauncherForActivityResult(
        contract = CreateAudioDocumentContract()
    ) { uri ->
        uri?.let { viewModel.startArrangementSelectedTracksExportToSaf(it) }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(StudioObsidian)
    ) {
        val screenConfig = remember(
            maxWidth,
            maxHeight,
            settings.screenModePreset,
            settings.uiScalePercent
        ) {
            ScreenModeResolver.resolve(
                availableWidthDp = maxWidth.value,
                availableHeightDp = maxHeight.value,
                selectedPreset = settings.screenModePreset,
                uiScalePercent = settings.uiScalePercent
            )
        }
        val useNavigationRail = screenConfig.useNavigationRail
        val showGlobalTransportBar = currentDestination != AppDestination.ARRANGEMENT && (
            globalTransportState.hasArrangementClips ||
                globalTransportState.isPlaying ||
                globalTransportState.isPaused ||
                globalTransportState.activeSource != PlaybackSource.NONE ||
                currentDestination == AppDestination.MIDI_STUDIO ||
                currentDestination == AppDestination.MIXER
            )

        CompositionLocalProvider(LocalStudioScreenConfig provides screenConfig) {
            DxrStudioTheme(fontScale = screenConfig.fontScaleFactor) {
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = StudioObsidian,
                    contentWindowInsets = WindowInsets.safeDrawing,
                    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                    bottomBar = {
                if (!useNavigationRail) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        if (showGlobalTransportBar) {
                            GlobalTransportBar(
                                state = globalTransportState,
                                onTogglePlayPause = { viewModel.toggleGlobalTransportPlayPause() },
                                onStop = { viewModel.stopGlobalTransport() },
                                onRestart = { viewModel.restartGlobalTransport() },
                                onSeekToMs = { viewModel.seekGlobalTransportToMs(it) },
                                onOpenArrangement = { openArrangement() }
                            )
                        }
                        NavigationBar(
                            containerColor = StudioNavyDeep,
                            tonalElevation = 0.dp
                        ) {
                            StudioNavTabs.forEach { tab ->
                                val selected = currentDestination == tab.destination
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateToTab(tab.destination) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = tab.label,
                                            modifier = Modifier.size(screenConfig.scaledDp(22f, minDp = 16f, maxDp = 26f))
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = tab.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1
                                        )
                                    },
                                    modifier = Modifier.testTag("nav_${tab.destination.route}"),
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = ElectricBlueBright,
                                        selectedTextColor = ElectricBlueBright,
                                        indicatorColor = ElectricBlueContainer,
                                        unselectedIconColor = StudioTextSecondary,
                                        unselectedTextColor = StudioTextSecondary
                                    )
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavigationRail) {
                    NavigationRail(
                        containerColor = StudioNavyDeep,
                        header = {
                            IconButton(
                                onClick = { showScreenModeDialog = true },
                                modifier = Modifier.testTag("workspace_screen_mode_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AspectRatio,
                                    contentDescription = "Screen Mode and UI Scaling",
                                    tint = ElectricBlueBright,
                                    modifier = Modifier.size(screenConfig.iconSize)
                                )
                            }
                        },
                        modifier = Modifier
                            .width(screenConfig.navRailWidth)
                            .fillMaxHeight()
                            .windowInsetsPadding(WindowInsets(0))
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            StudioNavTabs.forEach { tab ->
                                val selected = currentDestination == tab.destination
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { navigateToTab(tab.destination) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = tab.label,
                                            modifier = Modifier.size(screenConfig.scaledDp(20f, minDp = 15f, maxDp = 24f))
                                        )
                                    },
                                    label = if (!screenConfig.isCompactHeight && !screenConfig.isUltraCompactDensity) {
                                        { Text(tab.label, style = MaterialTheme.typography.labelSmall, maxLines = 1) }
                                    } else {
                                        null
                                    },
                                    alwaysShowLabel = !screenConfig.isCompactHeight && !screenConfig.isUltraCompactDensity,
                                    modifier = Modifier.testTag("nav_rail_${tab.destination.route}"),
                                    colors = NavigationRailItemDefaults.colors(
                                        selectedIconColor = ElectricBlueBright,
                                        selectedTextColor = ElectricBlueBright,
                                        indicatorColor = ElectricBlueContainer,
                                        unselectedIconColor = StudioTextSecondary,
                                        unselectedTextColor = StudioTextSecondary
                                    )
                                )
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(1.dp)
                            .background(StudioBorderSubtle)
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    Crossfade(
                        targetState = currentDestination,
                        animationSpec = tween(durationMillis = 180),
                        label = "studio_section_crossfade",
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) { destination ->
                    when (destination) {
                        AppDestination.HOME -> HomeScreen(
                            engineState = engineState,
                            wavPlaybackState = wavPlaybackState,
                            recentInstrumentIds = recentInstrumentIds,
                            recentProjects = projects,
                            pluginCount = allPlugins.size,
                            supportedPluginCount = playableWavs.size,
                            onOpenVirtualKeyboard = { currentDestination = AppDestination.INSTRUMENTS },
                            onImportPluginClick = { pluginSafLauncher.launch(arrayOf("*/*")) },
                            onOpenMidiStudio = { currentDestination = AppDestination.MIDI_STUDIO },
                            onOpenArrangement = { openArrangement() },
                            onOpenMixer = { openMixer() },
                            onSelectInstrument = { spec ->
                                viewModel.selectInstrument(spec)
                                currentDestination = AppDestination.INSTRUMENTS
                            },
                            onOpenProject = { project ->
                                viewModel.loadProject(project)
                                currentDestination = AppDestination.MIDI_STUDIO
                            },
                            onToggleEngine = { viewModel.toggleAudioEngine() },
                            onRestartEngine = { viewModel.restartAudioEngine() },
                            onMasterVolumeChange = { viewModel.updateMasterVolume(it) },
                            onToggleWavPlayPause = { viewModel.toggleWavPlayPause() },
                            onStopWavPlayback = { viewModel.stopWavPlayback() },
                            onSeekWavTo = { viewModel.seekWavTo(it) },
                            onWavVolumeChange = { viewModel.setWavPlayerVolume(it) },
                            arrangementProjectCount = arrangementProjects.size,
                            onOpenProjects = { openProjects() },
                            onOpenAutoTuneTuner = { openAutoTuneTuner() },
                            onOpenScreenMode = { showScreenModeDialog = true }
                        )

                        AppDestination.PLUGINS -> PluginsScreen(
                            allPlugins = allPlugins,
                            filteredPlugins = filteredPlugins,
                            searchQuery = searchQuery,
                            activeFilter = pluginFilter,
                            activeSort = pluginSort,
                            isScanning = isScanning,
                            wavPlaybackState = wavPlaybackState,
                            onSearchChange = { viewModel.updateSearchQuery(it) },
                            onFilterChange = { viewModel.updatePluginFilter(it) },
                            onSortChange = { viewModel.updatePluginSort(it) },
                            onImportFileClick = { pluginSafLauncher.launch(arrayOf("*/*")) },
                            onInspectBundleClick = { bundleTreeLauncher.launch(null) },
                            onToggleFavorite = { viewModel.togglePluginFavorite(it) },
                            onPreviewWav = { viewModel.previewWavPlugin(it) },
                            onToggleWavPlayPause = { viewModel.toggleWavPlayPause() },
                            onStopWavPlayback = { viewModel.stopWavPlayback() },
                            onSeekWavTo = { viewModel.seekWavTo(it) },
                            onWavVolumeChange = { viewModel.setWavPlayerVolume(it) },
                            onLoadInSampler = { plugin ->
                                viewModel.loadWavIntoSampler(plugin, switchToSampler = true)
                                currentDestination = AppDestination.INSTRUMENTS
                            },
                            onDeletePlugin = { viewModel.deletePlugin(it) },
                            onOpenScreenMode = { showScreenModeDialog = true }
                        )

                        AppDestination.INSTRUMENTS -> InstrumentsScreen(
                            instrumentState = instrumentState,
                            engineState = engineState,
                            wavPlaybackState = wavPlaybackState,
                            presets = presets,
                            wavSamples = playableWavs,
                            midiDevices = midiDevices,
                            activeNotes = activeNotes,
                            showKeyLabels = settings.showKeyLabels,
                            onSelectInstrument = { viewModel.selectInstrument(it) },
                            onMasterVolumeChange = { viewModel.updateMasterVolume(it) },
                            onVolumeChange = { viewModel.updateInstrumentVolume(it) },
                            onPanChange = { viewModel.updateInstrumentPan(it) },
                            onAdsrChange = { viewModel.updateAdsr(it) },
                            onPitchBendChange = { viewModel.updatePitchBend(it) },
                            onModWheelChange = { viewModel.updateModWheel(it) },
                            onStepPreset = { viewModel.stepPreset(it) },
                            onResetPreset = { viewModel.resetToActivePreset() },
                            onApplyPreset = { viewModel.applyPreset(it) },
                            onSavePreset = { viewModel.saveCurrentAsPreset(it) },
                            onDeletePreset = { viewModel.deletePreset(it) },
                            onToggleAudioEngine = { viewModel.toggleAudioEngine() },
                            onOpenMixer = { openMixer() },
                            onPreviewWav = { viewModel.previewWavPlugin(it) },
                            onToggleWavPlayPause = { viewModel.toggleWavPlayPause() },
                            onStopWavPlayback = { viewModel.stopWavPlayback() },
                            onSeekWavTo = { viewModel.seekWavTo(it) },
                            onWavVolumeChange = { viewModel.setWavPlayerVolume(it) },
                            onLoadWavSampler = { viewModel.loadWavIntoSampler(it, switchToSampler = true) },
                            onImportWavClick = {
                                pluginSafLauncher.launch(DxrSharedAudioDecoder.SAF_AUDIO_MIME_TYPES + "*/*")
                            },
                            onNoteOn = { note, vel -> viewModel.triggerNoteOn(note, vel, allowMidiRecord = false) },
                            onNoteOff = { note -> viewModel.triggerNoteOff(note) },
                            onOctaveShift = { viewModel.shiftKeyboardOctave(it) },
                            onSelectOctave = { viewModel.selectKeyboardOctave(it) },
                            onOctaveCountChange = { viewModel.updateInstrumentKeyboardOctaveCount(it) },
                            onVelocityModeChange = { viewModel.updateInstrumentVelocityMode(it) },
                            onFixedVelocityChange = { viewModel.updateInstrumentFixedVelocity(it) },
                            onOpenScreenMode = { showScreenModeDialog = true }
                        )

                        AppDestination.MIDI_STUDIO -> MidiStudioScreen(
                            midiState = midiState,
                            engineState = engineState,
                            activeInstrumentName = instrumentState.selectedInstrument.name,
                            projects = projects,
                            activeNotes = activeNotes,
                            midiSupported = midiSupported,
                            midiDevices = midiDevices,
                            lastMidiActivity = lastMidiActivity,
                            showKeyLabels = settings.showKeyLabels,
                            onTogglePlay = { viewModel.togglePlayback() },
                            onToggleLoop = { viewModel.toggleLoop() },
                            onToggleRecord = { viewModel.toggleRecording() },
                            onToggleMetronome = { viewModel.toggleMetronome() },
                            onBpmChange = { viewModel.updateBpm(it) },
                            onQuantizationChange = { viewModel.updateQuantization(it) },
                            onQuantizeAll = { viewModel.quantizeAllNotes() },
                            onStepCountChange = { viewModel.updateStepCount(it) },
                            onRollOctaveShift = { viewModel.shiftRollOctave(it) },
                            onKeyboardOctaveCountChange = { viewModel.updateMidiKeyboardOctaveCount(it) },
                            onVelocityModeChange = { viewModel.updateMidiVelocityMode(it) },
                            onFixedVelocityChange = { viewModel.updateMidiFixedVelocity(it) },
                            onPlaceOrSelectNote = { note, step -> viewModel.placeOrSelectMidiNote(note, step) },
                            onSelectNote = { viewModel.selectMidiNote(it) },
                            onMoveNote = { id, pitch, step -> viewModel.moveMidiNote(id, pitch, step) },
                            onResizeNote = { id, dur -> viewModel.resizeMidiNote(id, dur) },
                            onNudgeSelectedNote = { dStep, dPitch -> viewModel.nudgeSelectedMidiNote(dStep, dPitch) },
                            onVelocityChange = { viewModel.updateSelectedNoteVelocity(it) },
                            onDurationChange = { viewModel.updateSelectedNoteDuration(it) },
                            onDeleteSelectedNote = { viewModel.deleteSelectedNote() },
                            onClearAll = { viewModel.clearAllMidiNotes() },
                            onSaveProject = { viewModel.saveCurrentProject() },
                            onCreateProject = { viewModel.createNewProject(it) },
                            onLoadProject = { viewModel.loadProject(it) },
                            onImportMidiClick = { midiImportLauncher.launch(arrayOf("audio/midi", "audio/x-midi", "*/*")) },
                            onExportMidiClick = {
                                val safeName = midiState.projectName.replace(Regex("[^a-zA-Z0-9_-]"), "_")
                                midiExportLauncher.launch("${safeName}.mid")
                            },
                            onRefreshMidiDevices = { viewModel.refreshMidiDevices() },
                            onToggleAudioEngine = { viewModel.toggleAudioEngine() },
                            onKeyboardNoteOn = { note, vel -> viewModel.triggerNoteOn(note, vel, allowMidiRecord = true) },
                            onKeyboardNoteOff = { note -> viewModel.triggerNoteOff(note) },
                            onAuditionPitch = { pitch -> viewModel.auditionMidiPitch(pitch) },
                            onOpenArrangement = { openArrangement() },
                            onOpenScreenMode = { showScreenModeDialog = true }
                        )

                        AppDestination.ARRANGEMENT -> ArrangementScreen(
                            state = arrangementState,
                            playbackState = arrangementPlaybackState,
                            playableWavs = playableWavs,
                            onBackClick = {
                                viewModel.flushPendingArrangementSave()
                                currentDestination = previousNonMixerDestination
                            },
                            onTogglePlayPause = { viewModel.toggleArrangementPlayPause() },
                            onStopPlayback = { viewModel.stopArrangementPlayback() },
                            onRestartPlayback = { viewModel.restartArrangementPlayback() },
                            onSeekToMs = { viewModel.seekGlobalTransportToMs(it) },
                            onImportWavsClick = {
                                arrangementWavImportLauncher.launch(
                                    DxrSharedAudioDecoder.SAF_AUDIO_MIME_TYPES + "*/*"
                                )
                            },
                            onAddTrack = { viewModel.addArrangementTrack() },
                            onRemoveEmptyTrack = { viewModel.removeEmptyArrangementTrack(it) },
                            onSelectTrack = { viewModel.selectArrangementTrack(it) },
                            onToggleTrackMute = { viewModel.toggleArrangementTrackMute(it) },
                            onToggleTrackSolo = { viewModel.toggleArrangementTrackSolo(it) },
                            onAddWavClip = { trackId, wav ->
                                viewModel.addWavClipToArrangement(trackId, wav)
                            },
                            onSelectClip = { viewModel.selectArrangementClip(it) },
                            onMoveClip = { id, trackId, startBeat ->
                                viewModel.moveArrangementClip(id, trackId, startBeat)
                            },
                            onNudgeSelectedClip = { viewModel.nudgeSelectedArrangementClip(it) },
                            onDuplicateSelectedClip = { viewModel.duplicateSelectedArrangementClip() },
                            onDeleteSelectedClip = { viewModel.deleteSelectedArrangementClip() },
                            onVerifySources = { viewModel.verifyArrangementClipSources() },
                            onDismissImportFeedback = { viewModel.dismissArrangementImportFeedback() },
                            onSetPlayheadBeat = { viewModel.setArrangementPlayheadBeat(it) },
                            onSetSnapMode = { viewModel.setArrangementSnapMode(it) },
                            onSetTotalBars = { viewModel.setArrangementTotalBars(it) },
                            onUpdateViewport = { viewModel.updateArrangementViewport(it) },
                            saveState = projectSaveState,
                            onSaveProjectNow = { viewModel.saveCurrentArrangementProjectNow() },
                            onOpenProjectsBrowser = { openProjects() },
                            onSetTimeSignature = { bpb, unit ->
                                viewModel.updateArrangementTimeSignature(bpb, unit)
                            },
                            onRelinkClip = { clipId ->
                                pendingRelinkClipId = clipId
                                relinkWavLauncher.launch(
                                    DxrSharedAudioDecoder.SAF_AUDIO_MIME_TYPES + "*/*"
                                )
                            },
                            onOpenScreenMode = { showScreenModeDialog = true },
                            exportUiState = arrangementExportUiState,
                            exportPlan = arrangementExportPlan,
                            onOpenExportSelectedTracks = { viewModel.openArrangementTrackExportDialog() },
                            onDismissExportSelectedTracks = { viewModel.dismissArrangementTrackExportDialog() },
                            onToggleExportTrack = { viewModel.toggleArrangementExportTrack(it) },
                            onSelectAllExportTracks = { viewModel.selectAllArrangementExportTracks() },
                            onDeselectAllExportTracks = { viewModel.deselectAllArrangementExportTracks() },
                            onUpdateExportSettings = { viewModel.updateArrangementExportSettings(it) },
                            onConfirmExportSelectedTracks = {
                                val settings = arrangementExportUiState.settings
                                arrangementSelectedTracksExportLauncher.launch(
                                    SafAudioExportRequest(
                                        mimeType = settings.format.mimeType,
                                        suggestedFileName = settings.fullFileName()
                                    )
                                )
                            },
                            onCancelExportSelectedTracks = { viewModel.cancelArrangementSelectedTracksExport() }
                        )

                        AppDestination.PROJECTS -> ProjectBrowserScreen(
                            projects = arrangementProjects,
                            activeProjectId = arrangementState.projectId,
                            onBackClick = { currentDestination = previousNonMixerDestination },
                            onCreateProject = { name, bpm, bpb, unit ->
                                viewModel.createArrangementProject(name, bpm, bpb, unit)
                                openArrangement()
                            },
                            onOpenProject = { projectId ->
                                viewModel.openArrangementProject(projectId)
                                openArrangement()
                            },
                            onRenameProject = { projectId, newName ->
                                viewModel.renameArrangementProject(projectId, newName)
                            },
                            onDuplicateProject = { projectId ->
                                viewModel.duplicateArrangementProject(projectId)
                            },
                            onDeleteProject = { projectId ->
                                viewModel.deleteArrangementProject(projectId)
                            },
                            onOpenScreenMode = { showScreenModeDialog = true }
                        )

                        AppDestination.MIXER -> MixerScreen(
                            mixerConfig = mixerConfig,
                            meters = mixerMeters,
                            engineState = engineState,
                            activeInstrumentName = instrumentState.selectedInstrument.name,
                            activeSequenceName = midiState.projectName,
                            activeSequenceNoteCount = midiState.notes.size,
                            activeSequenceBpm = arrangementState.bpm,
                            isSequencePlaying = arrangementPlaybackState.isPlaying || midiState.isPlaying,
                            playableWavs = playableWavs,
                            isExportingWav = isExportingWav,
                            lastExportReport = lastWavExportReport,
                            onBackClick = { currentDestination = previousNonMixerDestination },
                            onToggleAudioEngine = { viewModel.toggleAudioEngine() },
                            onToggleSequencePlay = { viewModel.toggleGlobalTransportPlayPause() },
                            onUpdateMixer = { viewModel.updateMixerConfig(it) },
                            onMasterVolumeChange = { viewModel.updateMasterVolume(it) },
                            onResetClipIndicators = { viewModel.resetMixerClipIndicators() },
                            onExportSequenceWavClick = {
                                val safeName = midiState.projectName.replace(Regex("[^a-zA-Z0-9_-]"), "_")
                                wavSequenceExportLauncher.launch("${safeName}_mix.wav")
                            },
                            onExportProcessedWavClick = { wav ->
                                pendingExportSourceWav = wav
                                val base = wav.name.substringBeforeLast('.').replace(Regex("[^a-zA-Z0-9_-]"), "_")
                                wavProcessedExportLauncher.launch("${base}_mixed.wav")
                            },
                            onOpenScreenMode = { showScreenModeDialog = true },
                            unifiedMeters = unifiedMixerMeters,
                            arrangementTracks = arrangementState.tracks,
                            arrangementClips = arrangementState.clips,
                            onTrackVolumeChange = { id, v -> viewModel.updateArrangementTrackVolume(id, v) },
                            onTrackGainDbChange = { id, db -> viewModel.updateArrangementTrackGainDb(id, db) },
                            onTrackPanChange = { id, pan -> viewModel.updateArrangementTrackPan(id, pan) },
                            onToggleTrackMute = { id -> viewModel.toggleArrangementTrackMute(id) },
                            onToggleTrackSolo = { id -> viewModel.toggleArrangementTrackSolo(id) },
                            routingState = mixerRoutingState,
                            onCreateSubBus = { name -> viewModel.createSubBus(name) },
                            onCreateAuxBus = { name -> viewModel.createAuxBus(name) },
                            onRenameBus = { busId, newName -> viewModel.renameMixerBus(busId, newName) },
                            onDeleteBus = { busId, rerouteToId -> viewModel.deleteMixerBus(busId, rerouteToId) },
                            onBusVolumeChange = { busId, v -> viewModel.updateMixerBusVolume(busId, v) },
                            onBusGainDbChange = { busId, db -> viewModel.updateMixerBusGainDb(busId, db) },
                            onBusPanChange = { busId, pan -> viewModel.updateMixerBusPan(busId, pan) },
                            onToggleBusMute = { busId -> viewModel.toggleMixerBusMute(busId) },
                            onToggleBusSolo = { busId -> viewModel.toggleMixerBusSolo(busId) },
                            onSelectBusOutput = { busId, targetId -> viewModel.setMixerBusOutputDestination(busId, targetId) },
                            onSelectChannelOutput = { chId, targetId -> viewModel.setChannelOutputDestination(chId, targetId) },
                            onAddAuxSend = { chId, auxId -> viewModel.addAuxSend(chId, auxId) },
                            onUpdateAuxSendLevel = { sendId, lvl -> viewModel.updateAuxSendLevel(sendId, lvl) },
                            onToggleAuxSendTapMode = { sendId -> viewModel.toggleAuxSendTapMode(sendId) },
                            onToggleAuxSendEnabled = { sendId -> viewModel.toggleAuxSendEnabled(sendId) },
                            onRemoveAuxSend = { sendId -> viewModel.removeAuxSend(sendId) }
                        )

                        AppDestination.AUTOTUNE_TUNER -> AutoTuneTunerScreen(
                            inputMode = autoTuneInputMode,
                            quantizerConfig = autoTuneQuantizerConfig,
                            state = autoTuneTunerState,
                            fileState = autoTuneFileState,
                            quickPickFiles = autoTuneQuickPickFiles,
                            onSelectInputMode = { viewModel.selectAutoTuneInputMode(it) },
                            onSelectRootNote = { viewModel.updateAutoTuneRootNote(it) },
                            onSelectScaleType = { viewModel.updateAutoTuneScaleType(it) },
                            onToggleCustomScaleInterval = { viewModel.toggleAutoTuneCustomScaleInterval(it) },
                            onUpdateA4Reference = { viewModel.updateAutoTuneA4Reference(it) },
                            onUpdateOctaveRange = { minOct, maxOct ->
                                viewModel.updateAutoTuneOctaveRange(minOct, maxOct)
                            },
                            onUpdateMinConfidence = { viewModel.updateAutoTuneMinConfidence(it) },
                            onResetQuantizerDefaults = { viewModel.resetAutoTuneQuantizerDefaults() },
                            onBackClick = {
                                viewModel.stopAutoTuneTuner()
                                currentDestination = previousNonMixerDestination
                            },
                            onStartClick = {
                                if (viewModel.hasAutoTuneMicPermission()) {
                                    viewModel.startAutoTuneTuner()
                                } else {
                                    recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            },
                            onStopClick = { viewModel.stopAutoTuneTuner() },
                            onImportFileClick = {
                                autoTuneAudioFileSafLauncher.launch(
                                    studio.dxr.pluginstudio.autotune.decoder.DxrAudioFormat.SAF_SUPPORTED_MIME_TYPES
                                )
                            },
                            onSelectQuickPickFile = { file ->
                                viewModel.selectExistingAutoTuneAudioFile(file.sourceUri, file.displayName)
                            },
                            onReanalyzeFileClick = { viewModel.reanalyzeAutoTuneAudioFile() },
                            onCancelFileAnalysisClick = { viewModel.cancelAutoTuneFileAnalysis() },
                            onToggleFilePreviewPlayPause = { viewModel.toggleAutoTuneFilePreviewPlayPause() },
                            onStopFilePreview = { viewModel.stopAutoTuneFilePreview() },
                            onSeekFilePreviewToMs = { viewModel.seekAutoTuneFilePreviewTo(it) },
                            onSelectPreviewSource = { viewModel.selectAutoTunePreviewSource(it) },
                            onProcessPitchCorrectionClick = { viewModel.processAutoTuneFileCorrection() },
                            onCancelPitchCorrectionClick = { viewModel.cancelAutoTuneFileCorrection() },
                            onExportCorrectedWavClick = {
                                autoTuneCorrectedWavExportLauncher.launch(
                                    viewModel.suggestedAutoTuneExportFileName()
                                )
                            },
                            onOpenScreenMode = { showScreenModeDialog = true }
                        )

                        AppDestination.SETTINGS -> SettingsScreen(
                            settings = settings,
                            engineState = engineState,
                            midiSupported = midiSupported,
                            midiDevices = midiDevices,
                            onMasterVolumeChange = { viewModel.updateMasterVolume(it) },
                            onSampleRateChange = { viewModel.updateSampleRate(it) },
                            onBufferFramesChange = { viewModel.updateBufferFrames(it) },
                            onMetronomeVolumeChange = { viewModel.updateMetronomeVolume(it) },
                            onDefaultOctaveChange = { viewModel.updateDefaultOctave(it) },
                            onShowKeyLabelsChange = { viewModel.updateShowKeyLabels(it) },
                            onPauseInBackgroundChange = { viewModel.updatePauseInBackground(it) },
                            onRestartEngine = { viewModel.restartAudioEngine() },
                            onRefreshMidi = { viewModel.refreshMidiDevices() },
                            onSelectScreenModePreset = { viewModel.updateScreenModePreset(it) },
                            onSelectUiScalePercent = { viewModel.updateUiScalePercent(it) },
                            onResetScreenModeToAuto = { viewModel.resetScreenModeToAuto() },
                            onResetUiScaleToDefault = { viewModel.resetUiScaleToDefault() }
                        )
                    }
                    }
                    if (useNavigationRail && showGlobalTransportBar) {
                        GlobalTransportBar(
                            state = globalTransportState,
                            onTogglePlayPause = { viewModel.toggleGlobalTransportPlayPause() },
                            onStop = { viewModel.stopGlobalTransport() },
                            onRestart = { viewModel.restartGlobalTransport() },
                            onSeekToMs = { viewModel.seekGlobalTransportToMs(it) },
                            onOpenArrangement = { openArrangement() }
                        )
                    }
                }
            }
                }

                if (showScreenModeDialog) {
                    ScreenModeQuickDialog(
                        selectedPreset = settings.screenModePreset,
                        uiScalePercent = settings.uiScalePercent,
                        screenConfig = screenConfig,
                        onSelectPreset = { viewModel.updateScreenModePreset(it) },
                        onSelectScalePercent = { viewModel.updateUiScalePercent(it) },
                        onResetToAuto = { viewModel.resetScreenModeToAuto() },
                        onResetScaleToDefault = { viewModel.resetUiScaleToDefault() },
                        onDismiss = { showScreenModeDialog = false }
                    )
                }
            }
        }
    }
}
