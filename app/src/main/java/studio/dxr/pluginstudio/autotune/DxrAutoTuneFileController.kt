package studio.dxr.pluginstudio.autotune

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import studio.dxr.pluginstudio.arrangement.ArrangementWavImporter
import studio.dxr.pluginstudio.audio.WavPlaybackStatus
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioDecoderFactory
import studio.dxr.pluginstudio.playback.StudioPlaybackHost
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.InputStream

/**
 * Coordinates Path 2 of DXR Custom AutoTune (Stage 1): Imported & Previously Recorded Audio Files.
 *
 * Architectural guarantees:
 * - Zero microphone permission required to import, analyze, inspect, or preview audio files.
 * - Uses Android Storage Access Framework (SAF) URIs with persistable read permission retention,
 *   plus direct selection of existing project / library WAV sources.
 * - Executes progressive, constant-memory streaming WAV decoding + native C++ FFT-YIN pitch
 *   analysis via [DxrAutoTuneFileAnalyzer] off the UI thread on [Dispatchers.IO].
 * - Never modifies the original source file.
 * - Reuses the single existing [StudioPlaybackHost] (`wavPlayer`) for preview Play/Pause/Seek/Stop
 *   so zero duplicate playback engines are created.
 * - Keeps analyses strictly associated with `(projectId, sourceUri, fileSize, lastModified)` inside
 *   a bounded [AutoTuneFileAnalysisCache].
 */
class DxrAutoTuneFileController(
    private val appContext: Context,
    private val playbackHost: StudioPlaybackHost,
    private val cache: AutoTuneFileAnalysisCache = AutoTuneFileAnalysisCache()
) {
    private val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _uiState = MutableStateFlow(AutoTuneFileUiState())
    val uiState: StateFlow<AutoTuneFileUiState> = _uiState.asStateFlow()

    private var activeAnalysisJob: Job? = null
    private var requantizeJob: Job? = null
    private var activeCorrectionJob: Job? = null
    private var activeExportJob: Job? = null

    @Volatile
    private var currentQuantizerConfig: AutoTuneQuantizerConfig = AutoTuneQuantizerConfig()

    @Volatile
    private var lastCacheKey: AutoTuneFileAnalysisCache.CacheKey? = null

    private val correctedCacheDir: File by lazy {
        File(appContext.cacheDir, "dxr_autotune_corrected").apply { mkdirs() }
    }

    init {
        // Synchronize preview playback position & status strictly from the existing StudioPlaybackHost.wavPlayer
        // for BOTH Original and Corrected (Stage 3 A-B preview) without creating duplicate players.
        controllerScope.launch {
            playbackHost.wavPlayer.playbackState.collect { wav ->
                _uiState.update { st ->
                    val activePreviewUri = activePreviewUriFor(st)
                    if (activePreviewUri != null && wav.uriString == activePreviewUri) {
                        val isPlaying = wav.status == WavPlaybackStatus.PLAYING ||
                            wav.status == WavPlaybackStatus.LOADING
                        val isPaused = wav.status == WavPlaybackStatus.PAUSED
                        val posMs = if (wav.status == WavPlaybackStatus.ERROR) {
                            st.previewPositionMs
                        } else {
                            val dur = st.analysis?.durationMs ?: wav.durationMs
                            if (dur > 0L) wav.positionMs.coerceIn(0L, dur) else wav.positionMs.coerceAtLeast(0L)
                        }
                        st.copy(
                            previewPositionMs = posMs,
                            isPreviewPlaying = isPlaying,
                            isPreviewPaused = isPaused,
                            errorMessage = if (wav.status == WavPlaybackStatus.ERROR) {
                                wav.errorMessage ?: st.errorMessage
                            } else {
                                st.errorMessage
                            }
                        )
                    } else if (st.isPreviewPlaying || st.isPreviewPaused) {
                        st.copy(isPreviewPlaying = false, isPreviewPaused = false)
                    } else {
                        st
                    }
                }
            }
        }
    }

    /**
     * Keeps AutoTune file analysis cleanly associated with the currently open Studio project.
     */
    fun syncActiveProject(projectId: String?, projectName: String) {
        val current = _uiState.value
        if (current.activeProjectId == projectId && current.activeProjectName == projectName) return

        val switchedProject = current.activeProjectId != null && current.activeProjectId != projectId
        if (switchedProject) {
            cancelAnalysis()
            cancelPitchCorrection()
            val cachedForNewProject = cache.findLatestForProject(projectId)
            if (cachedForNewProject != null) {
                val activeCfg = currentQuantizerConfig.sanitized()
                val synced = if (cachedForNewProject.quantizerConfig != activeCfg) {
                    DxrAutoTuneFileAnalyzer.requantizeAnalysis(cachedForNewProject, activeCfg)
                        .getOrDefault(cachedForNewProject)
                } else {
                    cachedForNewProject
                }
                _uiState.update {
                    it.copy(
                        activeProjectId = projectId,
                        activeProjectName = projectName,
                        status = AutoTuneFileAnalysisStatus.READY,
                        selectedSourceUri = synced.sourceUri,
                        selectedFileName = synced.displayName,
                        progress = 1f,
                        framesProcessed = synced.totalFrames,
                        totalFrames = synced.totalFrames,
                        analysis = synced,
                        previewPositionMs = 0L,
                        isPreviewPlaying = false,
                        isPreviewPaused = false,
                        previewSource = AutoTunePreviewSource.ORIGINAL,
                        correctionStatus = AutoTuneCorrectionStatus.IDLE,
                        correctionProgress = 0f,
                        correctionFramesProcessed = 0L,
                        correctionTotalFrames = 0L,
                        correctionResult = null,
                        correctionError = null,
                        exportStatus = AutoTuneExportStatus.IDLE,
                        exportMessage = null,
                        statusMessage = "Restored pitch analysis for ${synced.displayName} (${synced.quantizerConfig.compactKeyScaleLabel}).",
                        errorMessage = null
                    )
                }
            } else {
                _uiState.update {
                    AutoTuneFileUiState(
                        activeProjectId = projectId,
                        activeProjectName = projectName
                    )
                }
            }
        } else {
            _uiState.update {
                it.copy(
                    activeProjectId = projectId,
                    activeProjectName = projectName
                )
            }
        }
    }

    /**
     * Imports a SAF audio document [uri] (persisting read permission when granted) and launches
     * progressive native pitch analysis without requiring microphone access.
     */
    fun importSafDocumentAndAnalyze(uri: Uri) {
        val uriString = uri.toString()
        val persisted = takeOrVerifyPersistableReadPermission(uri)
        val displayName = queryDisplayName(uri)
        analyzeSource(
            sourceUri = uriString,
            displayName = displayName,
            hasPersistablePermission = persisted,
            forceReanalyze = false
        )
    }

    /**
     * Selects an already-imported project clip or library WAV and runs (or restores cached) pitch analysis.
     */
    fun selectExistingSourceAndAnalyze(
        sourceUri: String,
        displayName: String,
        forceReanalyze: Boolean = false
    ) {
        val persisted = if (sourceUri.startsWith("content://")) {
            takeOrVerifyPersistableReadPermission(Uri.parse(sourceUri))
        } else {
            true
        }
        analyzeSource(
            sourceUri = sourceUri,
            displayName = displayName,
            hasPersistablePermission = persisted,
            forceReanalyze = forceReanalyze
        )
    }

    fun reanalyzeCurrentFile() {
        val st = _uiState.value
        val uri = st.selectedSourceUri ?: return
        val name = st.selectedFileName ?: "Imported.wav"
        selectExistingSourceAndAnalyze(uri, name, forceReanalyze = true)
    }

    /**
     * Applies a new Stage 2 Key, Scale, Custom Mask, Tuning Reference, or Octave Range immediately
     * to any loaded audio file analysis using the native C++ quantizer without re-decoding or
     * interrupting preview playback.
     */
    fun updateQuantizerConfig(config: AutoTuneQuantizerConfig) {
        val clean = config.sanitized()
        if (currentQuantizerConfig == clean && _uiState.value.analysis?.quantizerConfig == clean) {
            return
        }
        currentQuantizerConfig = clean

        val existing = _uiState.value.analysis ?: return
        requantizeJob?.cancel()
        requantizeJob = controllerScope.launch {
            val result = DxrAutoTuneFileAnalyzer.requantizeAnalysis(existing, clean)
            if (!isActive) return@launch
            result.onSuccess { updated ->
                lastCacheKey?.let { key ->
                    if (key.sourceUri == updated.sourceUri && key.projectId == updated.projectId) {
                        cache.put(key, updated)
                    }
                }
                _uiState.update { st ->
                    if (st.selectedSourceUri != updated.sourceUri) return@update st
                    val existingCorr = st.correctionResult
                    val nextCorrStatus = when {
                        st.correctionStatus == AutoTuneCorrectionStatus.PROCESSING -> st.correctionStatus
                        existingCorr != null && existingCorr.quantizerConfig != clean -> AutoTuneCorrectionStatus.STALE
                        existingCorr != null -> AutoTuneCorrectionStatus.READY
                        else -> st.correctionStatus
                    }
                    val nextCorrMsg = if (nextCorrStatus == AutoTuneCorrectionStatus.STALE) {
                        "Key/Scale changed to ${clean.compactKeyScaleLabel}. Tap Process Pitch Correction to update corrected audio."
                    } else {
                        st.correctionMessage
                    }
                    st.copy(
                        analysis = updated,
                        correctionStatus = nextCorrStatus,
                        correctionMessage = nextCorrMsg,
                        statusMessage = "Quantized ${updated.displayName} to ${clean.displayKeyScaleLabel} (${updated.summary.quantizedPointCount} target points)."
                    )
                }
            }
        }
    }

    fun cancelAnalysis() {
        activeAnalysisJob?.cancel()
        activeAnalysisJob = null
        _uiState.update { st ->
            if (st.status == AutoTuneFileAnalysisStatus.ANALYZING || st.status == AutoTuneFileAnalysisStatus.VALIDATING) {
                st.copy(
                    status = if (st.analysis != null) AutoTuneFileAnalysisStatus.READY else AutoTuneFileAnalysisStatus.CANCELLED,
                    statusMessage = "Pitch analysis cancelled.",
                    errorMessage = null
                )
            } else {
                st
            }
        }
    }

    // ---- Stage 3: Offline Native Pitch Correction, A-B Preview & SAF WAV Export ----

    /**
     * Runs non-destructive Stage 3 native C++17 pitch correction off the UI thread on [Dispatchers.IO].
     * Reuses Stage 2.5 decoder, Stage 1+2 pitch contour, and writes a cached corrected WAV file
     * without ever modifying the original imported file.
     */
    fun processPitchCorrection() {
        val st = _uiState.value
        val analysis = st.analysis ?: return
        val sourceUri = st.selectedSourceUri ?: return
        val displayName = st.selectedFileName ?: analysis.displayName
        val quantCfg = analysis.quantizerConfig.sanitized()

        activeCorrectionJob?.cancel()
        val previousCorrectedPath = st.correctionResult?.correctedFilePath

        _uiState.update {
            it.copy(
                correctionStatus = AutoTuneCorrectionStatus.PROCESSING,
                correctionProgress = 0f,
                correctionFramesProcessed = 0L,
                correctionTotalFrames = analysis.totalFrames,
                correctionError = null,
                exportStatus = AutoTuneExportStatus.IDLE,
                exportMessage = null,
                correctionMessage = "Processing ${analysis.sourceFormat.displayLabel} pitch correction (${quantCfg.compactKeyScaleLabel})..."
            )
        }

        activeCorrectionJob = controllerScope.launch {
            try {
                // Pause corrected playback if we're replacing the active corrected file
                val currentWav = playbackHost.wavPlayer.playbackState.value
                if (previousCorrectedPath != null &&
                    currentWav.uriString == "file://$previousCorrectedPath" &&
                    currentWav.status == WavPlaybackStatus.PLAYING
                ) {
                    playbackHost.pauseWavFromUi()
                }

                val outFile = File(
                    correctedCacheDir,
                    "dxr_corrected_${System.currentTimeMillis()}.wav"
                )
                var lastUiNs = 0L
                val result = DxrAutoTuneOfflineProcessor.processUriToWav(
                    context = appContext,
                    sourceUri = sourceUri,
                    displayName = displayName,
                    outputWavFile = outFile,
                    quantizerConfig = quantCfg,
                    contourPoints = analysis.pitchPoints,
                    isCancelled = { !isActive },
                    onProgress = { prog ->
                        val now = System.nanoTime()
                        if (prog.progress >= 1f || (now - lastUiNs) >= PROGRESS_UI_THROTTLE_NS) {
                            lastUiNs = now
                            val pct = (prog.progress * 100f).toInt().coerceIn(0, 100)
                            _uiState.update { cur ->
                                if (cur.selectedSourceUri != sourceUri) return@update cur
                                cur.copy(
                                    correctionStatus = AutoTuneCorrectionStatus.PROCESSING,
                                    correctionProgress = prog.progress,
                                    correctionFramesProcessed = prog.framesProcessed,
                                    correctionTotalFrames = prog.totalFrames,
                                    correctionMessage = "Correcting pitch · $displayName · $pct%"
                                )
                            }
                        }
                    }
                )

                if (!isActive) {
                    outFile.delete()
                    return@launch
                }

                result.fold(
                    onSuccess = { corr ->
                        // Clean up previous cached corrected file once replacement succeeds
                        if (previousCorrectedPath != null && previousCorrectedPath != corr.correctedFilePath) {
                            runCatching { File(previousCorrectedPath).delete() }
                        }
                        val wasPlayingCorrected = playbackHost.wavPlayer.playbackState.value.status == WavPlaybackStatus.PLAYING &&
                            _uiState.value.previewSource == AutoTunePreviewSource.CORRECTED
                        val currentPos = _uiState.value.previewPositionMs
                        _uiState.update { cur ->
                            if (cur.selectedSourceUri != sourceUri) return@update cur
                            val nextStatus = if (cur.analysis?.quantizerConfig?.sanitized() == corr.quantizerConfig) {
                                AutoTuneCorrectionStatus.READY
                            } else {
                                AutoTuneCorrectionStatus.STALE
                            }
                            cur.copy(
                                correctionStatus = nextStatus,
                                correctionProgress = 1f,
                                correctionFramesProcessed = corr.outputFrames,
                                correctionTotalFrames = corr.outputFrames,
                                correctionResult = corr,
                                correctionError = null,
                                previewSource = AutoTunePreviewSource.CORRECTED,
                                correctionMessage = "Corrected ${corr.channelLabel} ${corr.sampleRate} Hz WAV ready in ${corr.elapsedMs} ms (${corr.voicedShiftedPercent}% voiced shifted · peak ${String.format(java.util.Locale.US, "%.1f", corr.peakDb)} dBFS)."
                            )
                        }
                        if (wasPlayingCorrected) {
                            playbackHost.playWavFromUi(
                                corr.correctedFileUri,
                                "$displayName (Corrected)",
                                startPositionMs = currentPos
                            )
                        }
                    },
                    onFailure = { err ->
                        outFile.delete()
                        _uiState.update { cur ->
                            if (cur.selectedSourceUri != sourceUri) return@update cur
                            cur.copy(
                                correctionStatus = AutoTuneCorrectionStatus.ERROR,
                                correctionProgress = 0f,
                                correctionError = err.message ?: "Pitch correction failed.",
                                correctionMessage = err.message ?: "Pitch correction failed."
                            )
                        }
                    }
                )
            } catch (_: CancellationException) {
                // Handled cleanly in cancelPitchCorrection()
            } catch (err: Exception) {
                _uiState.update { cur ->
                    if (cur.selectedSourceUri != sourceUri) return@update cur
                    cur.copy(
                        correctionStatus = AutoTuneCorrectionStatus.ERROR,
                        correctionProgress = 0f,
                        correctionError = err.message ?: "Pitch correction failed.",
                        correctionMessage = err.message ?: "Pitch correction failed."
                    )
                }
            }
        }
    }

    fun cancelPitchCorrection() {
        activeCorrectionJob?.cancel()
        activeCorrectionJob = null
        _uiState.update { st ->
            if (st.correctionStatus == AutoTuneCorrectionStatus.PROCESSING) {
                val hasPrior = st.correctionResult != null && File(st.correctionResult.correctedFilePath).isFile
                st.copy(
                    correctionStatus = if (hasPrior) AutoTuneCorrectionStatus.READY else AutoTuneCorrectionStatus.CANCELLED,
                    correctionProgress = if (hasPrior) 1f else 0f,
                    correctionError = null,
                    correctionMessage = "Pitch correction cancelled."
                )
            } else {
                st
            }
        }
    }

    /**
     * Seamless A-B preview switching between [AutoTunePreviewSource.ORIGINAL] and
     * [AutoTunePreviewSource.CORRECTED], preserving playhead position and reusing the single
     * existing [StudioPlaybackHost.wavPlayer].
     */
    fun selectPreviewSource(source: AutoTunePreviewSource) {
        val st = _uiState.value
        if (st.previewSource == source) return
        if (source == AutoTunePreviewSource.CORRECTED) {
            val corr = st.correctionResult ?: return
            if (!File(corr.correctedFilePath).isFile) return
        }
        val wasPlaying = st.isPreviewPlaying
        val posMs = st.previewPositionMs.coerceAtLeast(0L)

        _uiState.update { it.copy(previewSource = source) }

        val targetUri = when (source) {
            AutoTunePreviewSource.ORIGINAL -> st.selectedSourceUri
            AutoTunePreviewSource.CORRECTED -> st.correctionResult?.correctedFileUri
        } ?: return

        val label = when (source) {
            AutoTunePreviewSource.ORIGINAL -> st.selectedFileName ?: "Original Audio"
            AutoTunePreviewSource.CORRECTED -> "${st.selectedFileName ?: "Audio"} (Corrected)"
        }

        if (wasPlaying) {
            playbackHost.playWavFromUi(targetUri, label, startPositionMs = posMs)
        } else if (st.isPreviewPaused) {
            playbackHost.stopWavFromUi()
            _uiState.update { it.copy(previewPositionMs = posMs, isPreviewPlaying = false, isPreviewPaused = false) }
        }
    }

    fun suggestedCorrectedExportFileName(): String {
        val st = _uiState.value
        st.correctionResult?.let { return it.suggestedExportFileName() }
        val base = (st.selectedFileName ?: "dxr_vocal")
            .substringBeforeLast('.')
            .replace(Regex("[^A-Za-z0-9_\\-]+"), "_")
            .trim('_')
            .ifBlank { "dxr_vocal" }
        return "${base}_autotuned.wav"
    }

    /**
     * Exports the non-destructive corrected WAV file to a user-chosen Android SAF URI on
     * [Dispatchers.IO]. Strictly refuses to overwrite the original imported file.
     */
    fun exportCorrectedWavToSafUri(
        destinationUri: Uri,
        onComplete: (Result<String>) -> Unit = {}
    ) {
        val st = _uiState.value
        val corr = st.correctionResult
        if (corr == null || !File(corr.correctedFilePath).isFile) {
            val msg = "Process pitch correction first before exporting a corrected WAV."
            _uiState.update {
                it.copy(exportStatus = AutoTuneExportStatus.ERROR, exportMessage = msg)
            }
            onComplete(Result.failure(IllegalStateException(msg)))
            return
        }

        activeExportJob?.cancel()
        _uiState.update {
            it.copy(
                exportStatus = AutoTuneExportStatus.EXPORTING,
                exportMessage = "Exporting corrected WAV via SAF..."
            )
        }

        activeExportJob = controllerScope.launch {
            val res = DxrAutoTuneOfflineProcessor.exportCorrectedWavToSafUri(
                context = appContext,
                correctedWavFile = File(corr.correctedFilePath),
                destinationUri = destinationUri,
                originalSourceUri = st.selectedSourceUri
            )
            res.fold(
                onSuccess = { bytes ->
                    val kb = (bytes / 1024L).coerceAtLeast(1L)
                    val msg = "Exported corrected ${corr.channelLabel} ${corr.sampleRate} Hz WAV ($kb KB). Original source untouched."
                    _uiState.update {
                        it.copy(exportStatus = AutoTuneExportStatus.SUCCESS, exportMessage = msg)
                    }
                    onComplete(Result.success(msg))
                },
                onFailure = { err ->
                    val msg = err.message ?: "Failed to export corrected WAV."
                    _uiState.update {
                        it.copy(exportStatus = AutoTuneExportStatus.ERROR, exportMessage = msg)
                    }
                    onComplete(Result.failure(err))
                }
            )
        }
    }

    // ---- Preview Playback via Existing StudioPlaybackHost.wavPlayer (Zero Duplicate Engines) ----

    fun togglePreviewPlayPause() {
        val st = _uiState.value
        val uri = activePreviewUriFor(st) ?: return
        val baseName = st.selectedFileName ?: st.analysis?.displayName ?: "Audio File"
        val name = if (st.previewSource == AutoTunePreviewSource.CORRECTED) {
            "$baseName (Corrected)"
        } else {
            baseName
        }
        val wav = playbackHost.wavPlayer.playbackState.value

        if (wav.uriString == uri && wav.status == WavPlaybackStatus.PLAYING) {
            playbackHost.pauseWavFromUi()
        } else if (wav.uriString == uri && wav.status == WavPlaybackStatus.PAUSED) {
            playbackHost.resumeWavFromUi()
        } else {
            val dur = st.analysis?.durationMs ?: 0L
            val startPos = if (dur > 0L && st.previewPositionMs >= dur - 60L) {
                0L
            } else {
                st.previewPositionMs.coerceAtLeast(0L)
            }
            playbackHost.playWavFromUi(uri, name, startPositionMs = startPos)
        }
    }

    fun pausePreviewIfActive() {
        val st = _uiState.value
        val uri = activePreviewUriFor(st) ?: return
        val wav = playbackHost.wavPlayer.playbackState.value
        if (wav.uriString == uri && wav.status == WavPlaybackStatus.PLAYING) {
            playbackHost.pauseWavFromUi()
        }
    }

    fun stopPreview() {
        val st = _uiState.value
        val uri = activePreviewUriFor(st)
        val curUri = playbackHost.wavPlayer.playbackState.value.uriString
        if (curUri != null && (curUri == uri || curUri == st.selectedSourceUri || curUri == st.correctionResult?.correctedFileUri)) {
            playbackHost.stopWavFromUi()
        }
        _uiState.update {
            it.copy(previewPositionMs = 0L, isPreviewPlaying = false, isPreviewPaused = false)
        }
    }

    fun seekPreviewTo(positionMs: Long) {
        val st = _uiState.value
        val analysis = st.analysis
        val durationMs = analysis?.durationMs ?: playbackHost.wavPlayer.playbackState.value.durationMs
        val clamped = if (durationMs > 0L) positionMs.coerceIn(0L, durationMs) else positionMs.coerceAtLeast(0L)

        _uiState.update { it.copy(previewPositionMs = clamped) }

        val uri = activePreviewUriFor(st) ?: return
        val wav = playbackHost.wavPlayer.playbackState.value
        if (wav.uriString == uri && wav.status != WavPlaybackStatus.IDLE && wav.status != WavPlaybackStatus.ERROR) {
            playbackHost.wavPlayer.seekTo(clamped)
        }
    }

    fun release() {
        activeAnalysisJob?.cancel()
        activeAnalysisJob = null
        requantizeJob?.cancel()
        requantizeJob = null
        activeCorrectionJob?.cancel()
        activeCorrectionJob = null
        activeExportJob?.cancel()
        activeExportJob = null
        // Clean up temporary corrected preview cache files
        runCatching {
            correctedCacheDir.listFiles()?.forEach { it.delete() }
        }
        controllerScope.cancel()
    }

    private fun activePreviewUriFor(st: AutoTuneFileUiState): String? {
        return when (st.previewSource) {
            AutoTunePreviewSource.ORIGINAL -> st.selectedSourceUri
            AutoTunePreviewSource.CORRECTED -> st.correctionResult?.correctedFileUri ?: st.selectedSourceUri
        }
    }

    private fun analyzeSource(
        sourceUri: String,
        displayName: String,
        hasPersistablePermission: Boolean,
        forceReanalyze: Boolean
    ) {
        activeAnalysisJob?.cancel()
        activeCorrectionJob?.cancel()
        activeExportJob?.cancel()
        val projectId = _uiState.value.activeProjectId
        val oldCorrPath = _uiState.value.correctionResult?.correctedFilePath

        // Pause any preview of a different file cleanly
        val currentWav = playbackHost.wavPlayer.playbackState.value
        if (currentWav.status == WavPlaybackStatus.PLAYING && currentWav.uriString != sourceUri) {
            playbackHost.pauseWavFromUi()
        }
        if (oldCorrPath != null && sourceUri != _uiState.value.selectedSourceUri) {
            runCatching { File(oldCorrPath).delete() }
        }

        _uiState.update {
            it.copy(
                selectedSourceUri = sourceUri,
                selectedFileName = displayName,
                status = AutoTuneFileAnalysisStatus.VALIDATING,
                progress = 0f,
                framesProcessed = 0L,
                totalFrames = 0L,
                liveDetectedPitch = null,
                previewPositionMs = 0L,
                isPreviewPlaying = false,
                isPreviewPaused = false,
                previewSource = AutoTunePreviewSource.ORIGINAL,
                correctionStatus = AutoTuneCorrectionStatus.IDLE,
                correctionProgress = 0f,
                correctionFramesProcessed = 0L,
                correctionTotalFrames = 0L,
                correctionResult = null,
                correctionError = null,
                correctionMessage = "Analyze an audio file, then tap Process Pitch Correction to render a corrected preview & WAV export.",
                exportStatus = AutoTuneExportStatus.IDLE,
                exportMessage = null,
                statusMessage = "Inspecting audio format for $displayName...",
                errorMessage = null
            )
        }

        activeAnalysisJob = controllerScope.launch {
            try {
                // Step 1: Verify source accessibility without loading samples into RAM
                if (!ArrangementWavImporter.isSourceAccessibleSync(appContext, sourceUri)) {
                    cache.invalidateUri(sourceUri)
                    emitFileError(
                        "Unable to access $displayName. The file may have been moved, deleted, or SAF read permission was revoked."
                    )
                    return@launch
                }

                // Step 2: Check bounded project+file fingerprint cache
                val (fileSize, lastMod) = querySourceFingerprint(sourceUri)
                val cacheKey = AutoTuneFileAnalysisCache.CacheKey(
                    projectId = projectId,
                    sourceUri = sourceUri,
                    fileSizeBytes = fileSize,
                    lastModifiedMs = lastMod
                )
                if (!forceReanalyze) {
                    cache.get(cacheKey)?.let { cached ->
                        val activeCfg = currentQuantizerConfig.sanitized()
                        val synced = if (cached.quantizerConfig != activeCfg) {
                            DxrAutoTuneFileAnalyzer.requantizeAnalysis(cached, activeCfg)
                                .getOrDefault(cached)
                        } else {
                            cached
                        }
                        cache.put(cacheKey, synced)
                        lastCacheKey = cacheKey
                        _uiState.update {
                            it.copy(
                                status = AutoTuneFileAnalysisStatus.READY,
                                progress = 1f,
                                framesProcessed = synced.totalFrames,
                                totalFrames = synced.totalFrames,
                                analysis = synced,
                                statusMessage = "Loaded ${synced.sourceFormat.displayLabel} pitch contour for ${synced.displayName} · ${synced.quantizerConfig.compactKeyScaleLabel}.",
                                errorMessage = null
                            )
                        }
                        return@launch
                    }
                }

                // Step 3: Detect format & open unified streaming PCM decoder (WAV, MP3, or FLAC)
                val decoderResult = DxrAudioDecoderFactory.openFromUri(appContext, sourceUri)
                val decoder = decoderResult.getOrElse { err ->
                    emitFileError(err.message ?: "Unsupported or corrupt audio file.")
                    return@launch
                }

                val formatLabel = decoder.info.format.displayLabel
                _uiState.update {
                    it.copy(
                        status = AutoTuneFileAnalysisStatus.ANALYZING,
                        statusMessage = "Streaming $formatLabel ($displayName) through native C++ FFT-YIN & Quantizer..."
                    )
                }

                val activeQuantizer = currentQuantizerConfig.sanitized()
                var lastUiPublishNs = 0L
                val result = decoder.use { dec ->
                    DxrAutoTuneFileAnalyzer.analyzeDecodedStream(
                        decoder = dec,
                        sourceUri = sourceUri,
                        displayName = displayName,
                        projectId = projectId,
                        hasPersistablePermission = hasPersistablePermission,
                        options = DxrAutoTuneFileAnalyzer.AnalysisOptions(
                            a4ReferenceHz = activeQuantizer.a4ReferenceHz,
                            quantizerConfig = activeQuantizer
                        ),
                        isCancelled = { !isActive },
                        onProgress = { upd ->
                            val now = System.nanoTime()
                            if (upd.progress >= 1f || (now - lastUiPublishNs) >= PROGRESS_UI_THROTTLE_NS) {
                                lastUiPublishNs = now
                                val pct = (upd.progress * 100f).toInt().coerceIn(0, 100)
                                _uiState.update { st ->
                                    if (st.selectedSourceUri != sourceUri) return@update st
                                    st.copy(
                                        status = AutoTuneFileAnalysisStatus.ANALYZING,
                                        progress = upd.progress,
                                        framesProcessed = upd.framesProcessed,
                                        totalFrames = upd.totalFrames,
                                        liveDetectedPitch = upd.latestPitch,
                                        statusMessage = "Analyzing $formatLabel · $displayName · $pct%"
                                    )
                                }
                            }
                        }
                    )
                }

                if (!isActive) return@launch

                result.fold(
                    onSuccess = { analysis ->
                        val latestCfg = currentQuantizerConfig.sanitized()
                        val finalAnalysis = if (analysis.quantizerConfig != latestCfg) {
                            DxrAutoTuneFileAnalyzer.requantizeAnalysis(analysis, latestCfg)
                                .getOrDefault(analysis)
                        } else {
                            analysis
                        }
                        cache.put(cacheKey, finalAnalysis)
                        lastCacheKey = cacheKey
                        _uiState.update { st ->
                            if (st.selectedSourceUri != sourceUri) return@update st
                            st.copy(
                                status = AutoTuneFileAnalysisStatus.READY,
                                progress = 1f,
                                framesProcessed = finalAnalysis.totalFrames,
                                totalFrames = finalAnalysis.totalFrames,
                                analysis = finalAnalysis,
                                previewPositionMs = 0L,
                                statusMessage = "Analyzed ${finalAnalysis.displayName} in ${finalAnalysis.summary.analysisElapsedMs} ms · ${finalAnalysis.quantizerConfig.compactKeyScaleLabel} (${finalAnalysis.noteSegments.size} note segments).",
                                errorMessage = null
                            )
                        }
                    },
                    onFailure = { err ->
                        emitFileError(err.message ?: "Unsupported or corrupt audio file.")
                    }
                )
            } catch (_: CancellationException) {
                // Cooperative cancellation handled in cancelAnalysis() or superseded by newer file selection
            } catch (_: SecurityException) {
                cache.invalidateUri(sourceUri)
                emitFileError("SAF read permission denied or revoked for $displayName. Re-import via Import File.")
            } catch (_: FileNotFoundException) {
                cache.invalidateUri(sourceUri)
                emitFileError("$displayName could not be found (moved or deleted).")
            } catch (err: Exception) {
                emitFileError(err.message ?: "Failed to analyze audio file.")
            }
        }
    }

    private fun emitFileError(message: String) {
        _uiState.update {
            it.copy(
                status = AutoTuneFileAnalysisStatus.ERROR,
                progress = 0f,
                analysis = null,
                isPreviewPlaying = false,
                isPreviewPaused = false,
                statusMessage = message,
                errorMessage = message
            )
        }
    }

    private fun takeOrVerifyPersistableReadPermission(uri: Uri): Boolean {
        if (uri.scheme != "content") return true
        return try {
            appContext.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            true
        } catch (_: Exception) {
            try {
                appContext.contentResolver.persistedUriPermissions.any {
                    it.uri == uri && it.isReadPermission
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        val fallback = uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.substringAfterLast(':')
            ?.takeIf { it.isNotBlank() }
            ?: "Imported Audio"
        return try {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && idx >= 0) {
                    cursor.getString(idx)?.takeIf { it.isNotBlank() } ?: fallback
                } else {
                    fallback
                }
            } ?: fallback
        } catch (_: Exception) {
            fallback
        }
    }

    private fun querySourceFingerprint(sourceUri: String): Pair<Long, Long> {
        if (sourceUri.startsWith("file://")) {
            val path = Uri.parse(sourceUri).path
            val f = path?.let { File(it) }
            return if (f != null && f.exists()) f.length() to f.lastModified() else -1L to -1L
        }
        var size = -1L
        var mod = -1L
        try {
            appContext.contentResolver.query(
                Uri.parse(sourceUri),
                arrayOf(OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    val mIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    if (sIdx >= 0 && !c.isNull(sIdx)) size = c.getLong(sIdx)
                    if (mIdx >= 0 && !c.isNull(mIdx)) mod = c.getLong(mIdx)
                }
            }
        } catch (_: Exception) {
        }
        return size to mod
    }

    companion object {
        private const val PROGRESS_UI_THROTTLE_NS = 50_000_000L // ~20 Hz progress updates
    }
}
