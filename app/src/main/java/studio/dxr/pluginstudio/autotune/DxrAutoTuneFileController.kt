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

    @Volatile
    private var currentQuantizerConfig: AutoTuneQuantizerConfig = AutoTuneQuantizerConfig()

    @Volatile
    private var lastCacheKey: AutoTuneFileAnalysisCache.CacheKey? = null

    init {
        // Synchronize preview playback position & status strictly from the existing StudioPlaybackHost.wavPlayer
        controllerScope.launch {
            playbackHost.wavPlayer.playbackState.collect { wav ->
                _uiState.update { st ->
                    val selectedUri = st.selectedSourceUri
                    if (selectedUri != null && wav.uriString == selectedUri) {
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
                    st.copy(
                        analysis = updated,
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

    // ---- Preview Playback via Existing StudioPlaybackHost.wavPlayer (Zero Duplicate Engines) ----

    fun togglePreviewPlayPause() {
        val st = _uiState.value
        val uri = st.selectedSourceUri ?: return
        val name = st.selectedFileName ?: st.analysis?.displayName ?: "Audio File"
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
        val uri = st.selectedSourceUri ?: return
        val wav = playbackHost.wavPlayer.playbackState.value
        if (wav.uriString == uri && wav.status == WavPlaybackStatus.PLAYING) {
            playbackHost.pauseWavFromUi()
        }
    }

    fun stopPreview() {
        val st = _uiState.value
        val uri = st.selectedSourceUri
        if (uri != null && playbackHost.wavPlayer.playbackState.value.uriString == uri) {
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

        val uri = st.selectedSourceUri ?: return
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
        controllerScope.cancel()
    }

    private fun analyzeSource(
        sourceUri: String,
        displayName: String,
        hasPersistablePermission: Boolean,
        forceReanalyze: Boolean
    ) {
        activeAnalysisJob?.cancel()
        val projectId = _uiState.value.activeProjectId

        // Pause any preview of a different file cleanly
        val currentWav = playbackHost.wavPlayer.playbackState.value
        if (currentWav.status == WavPlaybackStatus.PLAYING && currentWav.uriString != sourceUri) {
            playbackHost.pauseWavFromUi()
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
