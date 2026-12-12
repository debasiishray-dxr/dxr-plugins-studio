package studio.dxr.pluginstudio.autotune

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.max

/**
 * Decoupled real-time tuner capture & analysis coordinator for DXR Custom AutoTune (Stage 1).
 *
 * Architecture guarantees:
 * - Completely independent of [DspAudioEngine] and [UnifiedAudioMixer] so tuner operation never
 *   interrupts playback, background audio, or bus routing.
 * - Capture thread reads mono PCM16 blocks from Android [AudioRecord] and pushes them lock-free
 *   into the native C++ bounded SPSC ring buffer (`nativePushPcm16ToRing`).
 * - Dedicated analysis worker thread drains the native SPSC ring buffer (`nativeDrainRingAndAnalyze`)
 *   and publishes throttled (~30 Hz) snapshots to [uiState] without blocking audio capture.
 * - Requires runtime `RECORD_AUDIO` permission; never fabricates microphone input.
 */
class DxrAutoTuneTunerController(private val appContext: Context) {

    private val _uiState = MutableStateFlow(
        AutoTuneTunerUiState(
            isNativeLoaded = DxrAutoTuneNativeBridge.ensureLoaded()
        )
    )
    val uiState: StateFlow<AutoTuneTunerUiState> = _uiState.asStateFlow()

    @Volatile private var running = false
    @Volatile private var currentQuantizerConfig: AutoTuneQuantizerConfig = AutoTuneQuantizerConfig()
    @Volatile private var pendingQuantizerConfig: AutoTuneQuantizerConfig? = null

    private var nativeSession: NativeAutoTuneSession? = null
    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null
    private var analysisThread: Thread? = null

    fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun notifyPermissionDenied() {
        _uiState.update {
            it.copy(
                status = AutoTuneTunerStatus.PERMISSION_REQUIRED,
                isRunning = false,
                statusMessage = "Microphone permission is required to analyze live audio input."
            )
        }
    }

    @Synchronized
    fun startTuner(preferredSampleRate: Int = 48_000) {
        if (running) return

        if (!DxrAutoTuneNativeBridge.ensureLoaded()) {
            _uiState.update {
                it.copy(
                    status = AutoTuneTunerStatus.NATIVE_UNAVAILABLE,
                    isRunning = false,
                    isNativeLoaded = false,
                    statusMessage = DxrAutoTuneNativeBridge.lastLoadError
                        ?: "Native libdxr_autotune.so could not be loaded."
                )
            }
            return
        }

        if (!hasRecordAudioPermission()) {
            notifyPermissionDenied()
            return
        }

        val candidateRates = listOf(preferredSampleRate, 48_000, 44_100, 24_000, 16_000).distinct()
        var chosenRate = -1
        var minBufBytes = -1
        for (rate in candidateRates) {
            val minBytes = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBytes > 0) {
                chosenRate = rate
                minBufBytes = minBytes
                break
            }
        }

        if (chosenRate <= 0 || minBufBytes <= 0) {
            _uiState.update {
                it.copy(
                    status = AutoTuneTunerStatus.ERROR,
                    isRunning = false,
                    statusMessage = "No supported mono PCM16 microphone input sample rate found on this device."
                )
            }
            return
        }

        val blockFrames = if (chosenRate >= 44_100) 512 else 256
        val recordBufBytes = max(minBufBytes, blockFrames * 2 * 4)

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.UNPROCESSED,
                chosenRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                recordBufBytes
            ).let { candidate ->
                if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                    candidate
                } else {
                    runCatching { candidate.release() }
                    AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        chosenRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        recordBufBytes
                    )
                }
            }
        } catch (se: SecurityException) {
            notifyPermissionDenied()
            return
        } catch (e: Exception) {
            _uiState.update {
                it.copy(
                    status = AutoTuneTunerStatus.ERROR,
                    isRunning = false,
                    statusMessage = "Could not open AudioRecord: ${e.message ?: "unknown error"}"
                )
            }
            return
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder.release() }
            _uiState.update {
                it.copy(
                    status = AutoTuneTunerStatus.ERROR,
                    isRunning = false,
                    statusMessage = "Android AudioRecord failed to initialize on this device."
                )
            }
            return
        }

        val activeQuantizer = currentQuantizerConfig.sanitized()
        pendingQuantizerConfig = null
        val session = NativeAutoTuneSession(
            initialConfig = PitchEngineConfig(
                sampleRate = chosenRate,
                a4ReferenceHz = activeQuantizer.a4ReferenceHz
            ),
            initialQuantizerConfig = activeQuantizer
        )
        if (!session.isReady) {
            runCatching { recorder.release() }
            _uiState.update {
                it.copy(
                    status = AutoTuneTunerStatus.NATIVE_UNAVAILABLE,
                    isRunning = false,
                    statusMessage = "Failed to initialize native DXR pitch engine instance."
                )
            }
            return
        }

        try {
            recorder.startRecording()
        } catch (e: Exception) {
            session.close()
            runCatching { recorder.release() }
            _uiState.update {
                it.copy(
                    status = AutoTuneTunerStatus.ERROR,
                    isRunning = false,
                    statusMessage = "Unable to start microphone recording: ${e.message ?: "error"}"
                )
            }
            return
        }

        audioRecord = recorder
        nativeSession = session
        running = true

        val initialTelemetry = session.getLatestResult() ?: PitchDetectionResult()
        _uiState.update {
            it.copy(
                status = AutoTuneTunerStatus.LISTENING,
                isRunning = true,
                isNativeLoaded = true,
                sampleRate = chosenRate,
                captureBlockFrames = blockFrames,
                latestResult = initialTelemetry,
                statusMessage = "Analyzing live microphone input at $chosenRate Hz (native C++ FFT-YIN)."
            )
        }

        // Producer thread: strictly reads PCM16 from AudioRecord and pushes lock-free into C++ SPSC ring
        captureThread = Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            } catch (_: Throwable) {
            }
            val pcmBuf = ShortArray(blockFrames)
            var readFailureCode = 0
            while (running) {
                val readCount = try {
                    recorder.read(pcmBuf, 0, blockFrames, AudioRecord.READ_BLOCKING)
                } catch (_: Exception) {
                    AudioRecord.ERROR_INVALID_OPERATION
                }
                if (!running) break
                if (readCount > 0) {
                    session.pushPcm16ToRing(pcmBuf, 0, readCount)
                } else if (readCount < 0) {
                    readFailureCode = readCount
                    break
                }
            }
            if (readFailureCode < 0 && running) {
                handleCaptureStreamInterrupted(readFailureCode)
            }
        }, "DXR-AutoTune-MicCapture").apply { start() }

        // Consumer worker thread: drains native SPSC ring buffer and publishes UI telemetry at ~30 Hz
        analysisThread = Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE)
            } catch (_: Throwable) {
            }
            var lastUiPublishNs = 0L
            while (running) {
                val pending = pendingQuantizerConfig
                var forcePublish = false
                if (pending != null) {
                    pendingQuantizerConfig = null
                    session.configureQuantizer(pending)
                    forcePublish = true
                }

                val (drained, result) = session.drainRingAndAnalyze()
                val nowNs = System.nanoTime()
                if (result != null && (forcePublish || (nowNs - lastUiPublishNs >= UI_PUBLISH_INTERVAL_NS))) {
                    lastUiPublishNs = nowNs
                    _uiState.update { st ->
                        if (st.isRunning) st.copy(latestResult = result) else st
                    }
                }
                if (drained == 0 && pendingQuantizerConfig == null) {
                    try {
                        Thread.sleep(6L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        }, "DXR-AutoTune-PitchWorker").apply { start() }
    }

    /**
     * Updates Key, Scale, Custom Scale, Octave Range, Tuning Reference, and stability settings
     * lock-free so live microphone audio capture is never blocked.
     */
    fun updateQuantizerConfig(config: AutoTuneQuantizerConfig) {
        val clean = config.sanitized()
        currentQuantizerConfig = clean
        if (running) {
            pendingQuantizerConfig = clean
        }
        _uiState.update {
            it.copy(
                a4ReferenceHz = clean.a4ReferenceHz,
                quantizerConfig = clean
            )
        }
    }

    /**
     * Reconfigures the live microphone input sample rate cleanly if currently running.
     */
    @Synchronized
    fun updatePreferredSampleRate(newSampleRate: Int) {
        val clamped = newSampleRate.coerceIn(16_000, 96_000)
        if (!running) {
            _uiState.update { it.copy(sampleRate = clamped) }
            return
        }
        if (_uiState.value.sampleRate == clamped) return
        stopTuner()
        startTuner(preferredSampleRate = clamped)
    }

    @Synchronized
    private fun handleCaptureStreamInterrupted(errorCode: Int) {
        if (!running) return
        running = false
        val rec = audioRecord
        audioRecord = null
        if (rec != null) {
            runCatching { rec.stop() }
            runCatching { rec.release() }
        }
        analysisThread?.interrupt()
        analysisThread = null
        captureThread = null
        nativeSession?.close()
        nativeSession = null

        val message = describeAudioRecordReadError(errorCode)
        _uiState.update {
            it.copy(
                status = AutoTuneTunerStatus.ERROR,
                isRunning = false,
                latestResult = PitchDetectionResult(
                    algorithmicLatencySamples = it.latestResult.algorithmicLatencySamples,
                    algorithmicLatencyMs = it.latestResult.algorithmicLatencyMs,
                    engineMemoryBytes = it.latestResult.engineMemoryBytes
                ),
                statusMessage = message
            )
        }
    }

    @Synchronized
    fun stopTuner() {
        running = false

        val rec = audioRecord
        audioRecord = null
        if (rec != null) {
            runCatching { rec.stop() }
        }

        captureThread?.let { t ->
            if (t !== Thread.currentThread()) {
                runCatching { t.join(250) }
            }
        }
        captureThread = null

        analysisThread?.let { t ->
            t.interrupt()
            if (t !== Thread.currentThread()) {
                runCatching { t.join(250) }
            }
        }
        analysisThread = null

        if (rec != null) {
            runCatching { rec.release() }
        }

        nativeSession?.close()
        nativeSession = null

        _uiState.update {
            it.copy(
                status = AutoTuneTunerStatus.IDLE,
                isRunning = false,
                latestResult = PitchDetectionResult(
                    algorithmicLatencySamples = it.latestResult.algorithmicLatencySamples,
                    algorithmicLatencyMs = it.latestResult.algorithmicLatencyMs,
                    engineMemoryBytes = it.latestResult.engineMemoryBytes
                ),
                statusMessage = "Tuner stopped. Tap Start to resume live pitch analysis."
            )
        }
    }

    fun release() {
        stopTuner()
    }

    companion object {
        private const val UI_PUBLISH_INTERVAL_NS = 33_000_000L // ~30 fps

        internal fun describeAudioRecordReadError(errorCode: Int): String = when (errorCode) {
            AudioRecord.ERROR_DEAD_OBJECT ->
                "Microphone device disconnected or audio server reset. Reconnect input and tap Start."
            AudioRecord.ERROR_INVALID_OPERATION ->
                "Microphone input was interrupted by another app or system audio event. Tap Start to retry."
            AudioRecord.ERROR_BAD_VALUE ->
                "Microphone hardware rejected the current capture parameters. Tap Start to reinitialize."
            else ->
                "Live microphone capture stopped unexpectedly (code $errorCode). Tap Start to retry."
        }
    }
}
