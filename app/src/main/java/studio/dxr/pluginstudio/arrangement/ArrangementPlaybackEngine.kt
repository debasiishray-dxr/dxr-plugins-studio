package studio.dxr.pluginstudio.arrangement

import android.content.Context
import android.net.Uri
import android.os.Process
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import studio.dxr.pluginstudio.audio.PcmAudioSource
import studio.dxr.pluginstudio.audio.UnifiedAudioMixer
import studio.dxr.pluginstudio.audio.decoder.DxrAudioDecoderOpener
import studio.dxr.pluginstudio.model.ArrangementState
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.roundToLong

/**
 * Phase 4.1 Unified Project Transport & Off-Thread Multi-Clip WAV Feeder Engine.
 *
 * Key architectural guarantees:
 * - **NO separate `AudioTrack`**: implements [UnifiedTransportBridge] and streams per-track
 *   decoded float PCM directly into [studio.dxr.pluginstudio.audio.UnifiedAudioMixer] running on
 *   [studio.dxr.pluginstudio.audio.DspAudioEngine]'s **single shared `AudioTrack`**.
 * - All WAV file I/O, decoding, and resampling execute strictly off the audio thread inside the
 *   dedicated `DXR-Arrangement-IO-Feeder` thread, communicating with the real-time audio render
 *   thread exclusively through bounded lock-free [StereoFloatRingBuffer]s and atomic snapshots.
 * - Maintains the single authoritative `transportFrame` clock shared simultaneously by MIDI
 *   sequenced instruments, Metronome clicks, and all overlapping Arrangement WAV tracks.
 */
class ArrangementPlaybackEngine(
    context: Context,
    initialSampleRate: Int = ArrangementTimelineScheduler.DEFAULT_OUTPUT_SAMPLE_RATE
) : UnifiedTransportBridge {

    private val appContext = context.applicationContext

    private val decoderOpener = DxrAudioDecoderOpener.forAndroidContext(appContext)

    @Volatile
    var outputSampleRate: Int = initialSampleRate.coerceIn(8_000, 192_000)
        private set

    @Volatile
    private var mixKernel = ArrangementMixKernel(
        decoderOpener = decoderOpener,
        outputSampleRate = outputSampleRate,
        maxBlockSizeFrames = UnifiedAudioMixer.DEFAULT_MAX_BLOCK_FRAMES
    )

    @Volatile
    private var lastArrangementState: ArrangementState? = null

    private val snapshotRef = AtomicReference(
        ArrangementPlaybackSnapshot(
            version = 0L,
            bpm = 120,
            outputSampleRate = outputSampleRate,
            totalDurationFrames = ArrangementTimelineScheduler.beatsToOutputFrames(64.0, 120, outputSampleRate),
            totalDurationMs = ArrangementTimelineScheduler.outputFramesToMs(
                ArrangementTimelineScheduler.beatsToOutputFrames(64.0, 120, outputSampleRate),
                outputSampleRate
            ),
            clips = emptyList(),
            trackIds = emptyList()
        )
    )
    private val trackSourcesRef = AtomicReference<List<PcmAudioSource>>(emptyList())
    private val snapshotVersion = AtomicLong(0L)

    // Authoritative single global transport clock (in shared output PCM frames)
    private val transportFrame = AtomicLong(0L)
    private val seekEpoch = AtomicLong(1L)

    private val isRunning = AtomicBoolean(false)
    private val isReleased = AtomicBoolean(false)
    private val feederWakeLock = Object()
    private val controlLock = Any()

    @Volatile
    private var feederThread: Thread? = null

    @Volatile
    private var lastUiPublishNs: Long = 0L

    // Host hooks wired by StudioPlaybackHost to coordinate with the single shared AudioTrack
    @Volatile
    var onEnsureSharedAudioReady: (() -> Boolean)? = null

    @Volatile
    var onTransportSeekOrStop: (() -> Unit)? = null

    @Volatile
    var onFlushSharedAudioOutput: (() -> Unit)? = null

    private val _playbackState = MutableStateFlow(
        ArrangementPlaybackState(
            status = ArrangementPlaybackStatus.IDLE,
            outputSampleRate = outputSampleRate,
            durationMs = snapshotRef.get().totalDurationMs
        )
    )
    val playbackState: StateFlow<ArrangementPlaybackState> = _playbackState.asStateFlow()

    // --- UnifiedTransportBridge implementation (called on single shared AudioTrack thread) ---

    override val isTransportPlaying: Boolean
        get() = isRunning.get() && !isReleased.get()

    override val currentTransportFrame: Long
        get() = transportFrame.get()

    override val currentSeekEpoch: Long
        get() = seekEpoch.get()

    override val totalDurationFrames: Long
        get() = snapshotRef.get().totalDurationFrames

    override fun getTrackPcmSources(): List<PcmAudioSource> = trackSourcesRef.get()

    override fun onAudioBlockRendered(
        renderedStartFrame: Long,
        framesRendered: Int,
        renderedEpoch: Long,
        activeAudioClips: Int,
        masterPeakLevel: Float
    ) {
        if (!isRunning.get() || framesRendered <= 0) return

        val snapshot = snapshotRef.get()
        if (seekEpoch.get() == renderedEpoch) {
            val nextFrame = renderedStartFrame + framesRendered.toLong()
            transportFrame.compareAndSet(renderedStartFrame, nextFrame)
            if (nextFrame >= snapshot.totalDurationFrames) {
                handleReachedEndOfArrangement(snapshot)
                return
            }
        }

        wakeFeeder()

        val nowNs = System.nanoTime()
        if (nowNs - lastUiPublishNs >= UI_PUBLISH_INTERVAL_NS) {
            lastUiPublishNs = nowNs
            val updatedFrame = transportFrame.get().coerceIn(0L, snapshot.totalDurationFrames)
            val sr = outputSampleRate
            _playbackState.update { st ->
                if (st.status != ArrangementPlaybackStatus.PLAYING) st else st.copy(
                    positionMs = ArrangementTimelineScheduler.outputFramesToMs(updatedFrame, sr),
                    durationMs = snapshot.totalDurationMs,
                    positionBeat = ArrangementTimelineScheduler.outputFramesToBeats(
                        updatedFrame,
                        snapshot.bpm,
                        sr
                    ),
                    activeClipCount = activeAudioClips,
                    totalScheduledClips = snapshot.clips.size,
                    outputSampleRate = sr,
                    underrunCount = mixKernel.underrunCount,
                    peakLevel = masterPeakLevel
                )
            }
        }
    }

    override fun onAudioOutputSampleRateChanged(sampleRate: Int) {
        val safeRate = sampleRate.coerceIn(8_000, 192_000)
        if (safeRate == outputSampleRate) return
        synchronized(controlLock) {
            val oldRate = outputSampleRate
            if (safeRate == oldRate) return
            val oldFrame = transportFrame.get()
            val scaledFrame = if (oldRate > 0) {
                ((oldFrame.toDouble() / oldRate.toDouble()) * safeRate.toDouble()).roundToLong().coerceAtLeast(0L)
            } else {
                0L
            }
            outputSampleRate = safeRate
            mixKernel.closeAllStreams()
            mixKernel = ArrangementMixKernel(
                decoderOpener = decoderOpener,
                outputSampleRate = safeRate,
                maxBlockSizeFrames = UnifiedAudioMixer.DEFAULT_MAX_BLOCK_FRAMES
            )
            transportFrame.set(scaledFrame)
            seekEpoch.incrementAndGet()
            lastArrangementState?.let { updateSnapshot(it) }
            wakeFeeder()
        }
    }

    // --- Public Transport & Snapshot API ---

    /**
     * Atomically publishes the latest Arrangement timeline state (tracks, clips, mute/solo, BPM)
     * to the unified audio engine without blocking or regressing the real-time audio clock.
     */
    fun updateSnapshot(arrangementState: ArrangementState) {
        lastArrangementState = arrangementState
        val sr = outputSampleRate
        val nextVer = snapshotVersion.incrementAndGet()
        val snapshot = ArrangementTimelineScheduler.buildSnapshot(
            state = arrangementState,
            outputSampleRate = sr,
            version = nextVer
        )
        snapshotRef.set(snapshot)

        // Rebuild per-track PcmAudioSource list only when track IDs changed
        val currentSources = trackSourcesRef.get()
        if (currentSources.size != snapshot.trackIds.size ||
            currentSources.indices.any { currentSources[it].channelId != snapshot.trackIds[it] }
        ) {
            val rebuilt = snapshot.trackIds.map { trackId ->
                ArrangementTrackPcmSource(
                    channelId = trackId,
                    kernelProvider = { mixKernel },
                    snapshotProvider = { snapshotRef.get() },
                    seekEpochProvider = { seekEpoch.get() }
                )
            }
            trackSourcesRef.set(rebuilt)
        }

        // Lock-free CAS clamp ONLY if the authoritative transportFrame exceeds the new bounds.
        var frame = transportFrame.get()
        while (frame < 0L || frame > snapshot.totalDurationFrames) {
            val clamped = frame.coerceIn(0L, snapshot.totalDurationFrames)
            if (transportFrame.compareAndSet(frame, clamped)) {
                frame = clamped
                break
            }
            frame = transportFrame.get()
        }

        val posMs = ArrangementTimelineScheduler.outputFramesToMs(frame, sr)
        val posBeat = ArrangementTimelineScheduler.outputFramesToBeats(frame, snapshot.bpm, sr)
        val currentlyPlaying = isRunning.get() && _playbackState.value.status == ArrangementPlaybackStatus.PLAYING

        _playbackState.update { st ->
            if (currentlyPlaying) {
                st.copy(
                    durationMs = snapshot.totalDurationMs,
                    outputSampleRate = sr,
                    positionBeat = ArrangementTimelineScheduler.outputFramesToBeats(
                        transportFrame.get().coerceIn(0L, snapshot.totalDurationFrames),
                        snapshot.bpm,
                        sr
                    ),
                    totalScheduledClips = snapshot.clips.size
                )
            } else {
                st.copy(
                    positionMs = posMs,
                    durationMs = snapshot.totalDurationMs,
                    outputSampleRate = sr,
                    positionBeat = posBeat,
                    totalScheduledClips = snapshot.clips.size
                )
            }
        }
        wakeFeeder()
    }

    /**
     * Kept for backwards compatibility; master volume is now controlled centrally by [UnifiedAudioMixer].
     */
    fun setMasterVolume(@Suppress("UNUSED_PARAMETER") volume: Float) {
        // Master volume lives centrally in DspAudioEngine's UnifiedAudioMixer.
    }

    fun play() {
        synchronized(controlLock) {
            if (isReleased.get()) return
            val snapshot = snapshotRef.get()
            if (snapshot.totalDurationFrames <= 0L) return

            val st = _playbackState.value.status
            if (st == ArrangementPlaybackStatus.PLAYING && isRunning.get()) return

            if (st == ArrangementPlaybackStatus.COMPLETED ||
                transportFrame.get() >= snapshot.totalDurationFrames
            ) {
                transportFrame.set(0L)
            }

            startPlaybackInternal(snapshot)
        }
    }

    fun resume() {
        synchronized(controlLock) {
            if (isReleased.get()) return
            val status = _playbackState.value.status
            if (status == ArrangementPlaybackStatus.PLAYING && isRunning.get()) return
            val snapshot = snapshotRef.get()
            if (transportFrame.get() >= snapshot.totalDurationFrames) {
                transportFrame.set(0L)
            }
            startPlaybackInternal(snapshot)
        }
    }

    fun togglePlayPause() {
        val status = _playbackState.value.status
        if (status == ArrangementPlaybackStatus.PLAYING) {
            pause()
        } else {
            play()
        }
    }

    fun pause(reason: String? = null) {
        synchronized(controlLock) {
            if (!isRunning.get() && _playbackState.value.status != ArrangementPlaybackStatus.PLAYING) {
                return
            }
            stopFeederAndCloseStreams()
            onTransportSeekOrStop?.invoke()

            val snapshot = snapshotRef.get()
            val sr = outputSampleRate
            val frame = transportFrame.get().coerceIn(0L, snapshot.totalDurationFrames)
            _playbackState.update {
                it.copy(
                    status = ArrangementPlaybackStatus.PAUSED,
                    positionMs = ArrangementTimelineScheduler.outputFramesToMs(frame, sr),
                    durationMs = snapshot.totalDurationMs,
                    positionBeat = ArrangementTimelineScheduler.outputFramesToBeats(frame, snapshot.bpm, sr),
                    activeClipCount = 0,
                    peakLevel = 0f,
                    statusNote = reason ?: "Paused"
                )
            }
        }
    }

    fun stop() {
        synchronized(controlLock) {
            stopFeederAndCloseStreams()
            transportFrame.set(0L)
            seekEpoch.incrementAndGet()
            onTransportSeekOrStop?.invoke()

            val snapshot = snapshotRef.get()
            _playbackState.update {
                it.copy(
                    status = ArrangementPlaybackStatus.STOPPED,
                    positionMs = 0L,
                    durationMs = snapshot.totalDurationMs,
                    positionBeat = 0.0,
                    activeClipCount = 0,
                    peakLevel = 0f,
                    statusNote = "Stopped",
                    errorMessage = null
                )
            }
        }
    }

    fun restart() {
        synchronized(controlLock) {
            if (isReleased.get()) return
            stopFeederAndCloseStreams()
            transportFrame.set(0L)
            seekEpoch.incrementAndGet()
            onTransportSeekOrStop?.invoke()
            val snapshot = snapshotRef.get()
            startPlaybackInternal(snapshot)
        }
    }

    fun seekToMs(positionMs: Long) {
        synchronized(controlLock) {
            val snapshot = snapshotRef.get()
            val sr = outputSampleRate
            val clampedMs = positionMs.coerceIn(0L, snapshot.totalDurationMs)
            val targetFrame = ArrangementTimelineScheduler.msToOutputFrames(clampedMs, sr)
                .coerceIn(0L, snapshot.totalDurationFrames)
            applySeekFrameLocked(targetFrame, snapshot)
        }
    }

    fun seekToBeat(beat: Double) {
        synchronized(controlLock) {
            val snapshot = snapshotRef.get()
            val sr = outputSampleRate
            val targetFrame = ArrangementTimelineScheduler.beatsToOutputFrames(beat, snapshot.bpm, sr)
                .coerceIn(0L, snapshot.totalDurationFrames)
            applySeekFrameLocked(targetFrame, snapshot)
        }
    }

    private fun applySeekFrameLocked(targetFrame: Long, snapshot: ArrangementPlaybackSnapshot) {
        val wasPlaying = _playbackState.value.status == ArrangementPlaybackStatus.PLAYING && isRunning.get()
        transportFrame.set(targetFrame)
        val nextEpoch = seekEpoch.incrementAndGet()
        onTransportSeekOrStop?.invoke()

        val sr = outputSampleRate
        val posMs = ArrangementTimelineScheduler.outputFramesToMs(targetFrame, sr)
        val posBeat = ArrangementTimelineScheduler.outputFramesToBeats(targetFrame, snapshot.bpm, sr)

        if (wasPlaying) {
            wakeFeeder()
            onFlushSharedAudioOutput?.invoke()
            _playbackState.update {
                it.copy(
                    positionMs = posMs,
                    durationMs = snapshot.totalDurationMs,
                    positionBeat = posBeat,
                    statusNote = "Playing unified mix"
                )
            }
        } else {
            val nextStatus = when (_playbackState.value.status) {
                ArrangementPlaybackStatus.COMPLETED -> ArrangementPlaybackStatus.PAUSED
                else -> _playbackState.value.status
            }
            _playbackState.update {
                it.copy(
                    status = nextStatus,
                    positionMs = posMs,
                    durationMs = snapshot.totalDurationMs,
                    positionBeat = posBeat
                )
            }
        }
        if (nextEpoch <= 0L) seekEpoch.set(1L)
    }

    fun onLifecyclePause(pauseInBackground: Boolean) {
        if (pauseInBackground && _playbackState.value.status == ArrangementPlaybackStatus.PLAYING) {
            pause("Paused in background")
        }
    }

    fun release() {
        synchronized(controlLock) {
            isReleased.set(true)
            stopFeederAndCloseStreams()
        }
    }

    private fun startPlaybackInternal(snapshot: ArrangementPlaybackSnapshot) {
        stopFeederAndCloseStreams()

        val sharedReady = onEnsureSharedAudioReady?.invoke() ?: true
        if (!sharedReady) {
            _playbackState.update {
                it.copy(
                    status = ArrangementPlaybackStatus.ERROR,
                    errorMessage = "Could not start shared studio audio engine."
                )
            }
            return
        }

        val sr = outputSampleRate
        seekEpoch.incrementAndGet()
        val startFrame = transportFrame.get().coerceIn(0L, snapshot.totalDurationFrames)
        mixKernel.resetUnderrunCount()
        lastUiPublishNs = 0L

        // Start dedicated off-thread WAV streaming / decoding / resampling feeder FIRST
        val feederActive = AtomicBoolean(true)
        isRunning.set(true)

        val feeder = thread(
            start = true,
            isDaemon = true,
            name = "DXR-Arrangement-IO-Feeder"
        ) {
            runFeederLoop(feederActive)
        }
        feederThread = feeder

        // Brief non-audio-thread pre-roll wait (up to 35 ms) if clips are present right at playhead
        val hasImmediateClip = snapshot.clips.any {
            startFrame >= it.startOutputFrame && startFrame < it.endOutputFrame
        }
        if (hasImmediateClip) {
            val deadline = System.nanoTime() + 35_000_000L
            while (isRunning.get() && mixKernel.openStreamCount == 0 && System.nanoTime() < deadline) {
                try {
                    Thread.sleep(4L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }

        _playbackState.update {
            it.copy(
                status = ArrangementPlaybackStatus.PLAYING,
                positionMs = ArrangementTimelineScheduler.outputFramesToMs(startFrame, sr),
                durationMs = snapshot.totalDurationMs,
                positionBeat = ArrangementTimelineScheduler.outputFramesToBeats(startFrame, snapshot.bpm, sr),
                totalScheduledClips = snapshot.clips.size,
                outputSampleRate = sr,
                statusNote = "Playing unified mix",
                errorMessage = null
            )
        }
    }

    private fun runFeederLoop(feederActive: AtomicBoolean) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE)
        } catch (_: Throwable) {
            // Safe fallback
        }

        while (isRunning.get() && feederActive.get()) {
            val snapshot = snapshotRef.get()
            val frame = transportFrame.get()
            val epoch = seekEpoch.get()
            val didWork = try {
                mixKernel.serviceStreams(
                    transportFrame = frame,
                    snapshot = snapshot,
                    seekEpoch = epoch
                )
            } catch (_: Exception) {
                false
            }

            if (!didWork && isRunning.get() && feederActive.get()) {
                synchronized(feederWakeLock) {
                    if (isRunning.get() && feederActive.get()) {
                        try {
                            feederWakeLock.wait(FEEDER_IDLE_WAIT_MS)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }
            }
        }
        mixKernel.closeAllStreams()
    }

    private fun handleReachedEndOfArrangement(snapshot: ArrangementPlaybackSnapshot) {
        isRunning.set(false)
        wakeFeeder()
        onTransportSeekOrStop?.invoke()
        transportFrame.set(snapshot.totalDurationFrames)
        val sr = outputSampleRate
        _playbackState.update {
            it.copy(
                status = ArrangementPlaybackStatus.COMPLETED,
                positionMs = snapshot.totalDurationMs,
                durationMs = snapshot.totalDurationMs,
                positionBeat = ArrangementTimelineScheduler.outputFramesToBeats(
                    snapshot.totalDurationFrames,
                    snapshot.bpm,
                    sr
                ),
                activeClipCount = 0,
                peakLevel = 0f,
                statusNote = "Reached end of arrangement"
            )
        }
    }

    private fun stopFeederAndCloseStreams() {
        isRunning.set(false)
        wakeFeeder()

        val currentThread = Thread.currentThread()
        val fThread = feederThread
        feederThread = null
        if (fThread != null && fThread !== currentThread) {
            fThread.interrupt()
            runCatching { fThread.join(450L) }
        }

        mixKernel.closeAllStreams()
    }

    private fun openAudioInputStream(uriString: String): InputStream? {
        return try {
            val uri = Uri.parse(uriString)
            when (uri.scheme) {
                "file", null -> {
                    val path = uri.path ?: uriString
                    val file = File(path)
                    if (file.exists() && file.canRead()) FileInputStream(file) else null
                }
                else -> appContext.contentResolver.openInputStream(uri)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun wakeFeeder() {
        synchronized(feederWakeLock) {
            feederWakeLock.notifyAll()
        }
    }

    companion object {
        const val BLOCK_SIZE_FRAMES = 512
        private const val FEEDER_IDLE_WAIT_MS = 12L
        private const val UI_PUBLISH_INTERVAL_NS = 33_000_000L // ~30 fps smooth playhead updates
    }
}
