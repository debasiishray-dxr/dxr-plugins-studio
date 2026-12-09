package studio.dxr.pluginstudio.arrangement

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Process
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import studio.dxr.pluginstudio.audio.AudioFocusController
import studio.dxr.pluginstudio.model.ArrangementState
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Centralized Phase 3.4 Shared Multi-Clip Audio Playback Engine.
 *
 * Key architectural guarantees:
 * - Uses **ONE shared `AudioTrack`** (`USAGE_MEDIA`, stereo `ENCODING_PCM_16BIT`, `MODE_STREAM`)
 *   for the entire multi-track arrangement — never creates per-clip `AudioTrack` instances.
 * - Decouples file I/O & WAV decoding onto a dedicated async I/O feeder thread communicating with
 *   the real-time audio render thread strictly through bounded lock-free ring buffers and an
 *   `AtomicReference<ArrangementPlaybackSnapshot>`.
 * - Supports live track Mute/Solo updates, live clip moves/deletions, frame-accurate seeking into
 *   clips or empty timeline gaps, Pause/Resume/Stop/Restart, and Android AudioFocus/ducking.
 */
class ArrangementPlaybackEngine(
    context: Context,
    val outputSampleRate: Int = ArrangementTimelineScheduler.DEFAULT_OUTPUT_SAMPLE_RATE
) {
    private val appContext = context.applicationContext

    private val streamOpener = ClipStreamOpener { uriString ->
        openAudioInputStream(uriString)
    }

    private val mixKernel = ArrangementMixKernel(
        streamOpener = streamOpener,
        outputSampleRate = outputSampleRate,
        maxBlockSizeFrames = BLOCK_SIZE_FRAMES
    )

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
            clips = emptyList()
        )
    )
    private val snapshotVersion = AtomicLong(0L)

    // Authoritative single global transport clock (in shared output PCM frames)
    private val transportFrame = AtomicLong(0L)
    private val seekEpoch = AtomicLong(1L)

    private val isRunning = AtomicBoolean(false)
    private val isReleased = AtomicBoolean(false)
    private val feederWakeLock = Object()
    private val controlLock = Any()

    @Volatile
    private var audioTrack: AudioTrack? = null

    @Volatile
    private var renderThread: Thread? = null

    @Volatile
    private var feederThread: Thread? = null

    @Volatile
    private var masterVolume: Float = 0.85f

    @Volatile
    private var isDucked: Boolean = false

    @Volatile
    private var resumeAfterTransientFocusLoss: Boolean = false

    private val _playbackState = MutableStateFlow(
        ArrangementPlaybackState(
            status = ArrangementPlaybackStatus.IDLE,
            outputSampleRate = outputSampleRate,
            durationMs = snapshotRef.get().totalDurationMs
        )
    )
    val playbackState: StateFlow<ArrangementPlaybackState> = _playbackState.asStateFlow()

    private val audioFocusController = AudioFocusController(
        context = appContext,
        onFocusGained = {
            isDucked = false
            _playbackState.update { it.copy(isDucked = false) }
            if (resumeAfterTransientFocusLoss) {
                resumeAfterTransientFocusLoss = false
                resume()
            }
        },
        onFocusLost = {
            resumeAfterTransientFocusLoss = false
            isDucked = false
            pause("Paused (audio focus lost)")
        },
        onFocusLostTransient = {
            if (_playbackState.value.status == ArrangementPlaybackStatus.PLAYING) {
                resumeAfterTransientFocusLoss = true
                pause("Paused (interrupted by another app)")
            }
        },
        onDuckChanged = { ducked ->
            isDucked = ducked
            _playbackState.update { it.copy(isDucked = ducked) }
        }
    )

    /**
     * Atomically publishes the latest Arrangement timeline state (tracks, clips, mute/solo, BPM)
     * to the audio engine without blocking or regressing the real-time audio clock.
     */
    fun updateSnapshot(arrangementState: ArrangementState) {
        val nextVer = snapshotVersion.incrementAndGet()
        val snapshot = ArrangementTimelineScheduler.buildSnapshot(
            state = arrangementState,
            outputSampleRate = outputSampleRate,
            version = nextVer
        )
        snapshotRef.set(snapshot)

        // Lock-free CAS clamp ONLY if the authoritative transportFrame exceeds the new bounds.
        // Never blindly overwrite transportFrame while the audio render loop is advancing it.
        var frame = transportFrame.get()
        while (frame < 0L || frame > snapshot.totalDurationFrames) {
            val clamped = frame.coerceIn(0L, snapshot.totalDurationFrames)
            if (transportFrame.compareAndSet(frame, clamped)) {
                frame = clamped
                break
            }
            frame = transportFrame.get()
        }

        val posMs = ArrangementTimelineScheduler.outputFramesToMs(frame, outputSampleRate)
        val posBeat = ArrangementTimelineScheduler.outputFramesToBeats(frame, snapshot.bpm, outputSampleRate)
        val currentlyPlaying = isRunning.get() && _playbackState.value.status == ArrangementPlaybackStatus.PLAYING

        _playbackState.update { st ->
            if (currentlyPlaying) {
                // Keep authoritative audio-thread position clock uninterrupted; update duration & clip count
                st.copy(
                    durationMs = snapshot.totalDurationMs,
                    positionBeat = ArrangementTimelineScheduler.outputFramesToBeats(
                        transportFrame.get().coerceIn(0L, snapshot.totalDurationFrames),
                        snapshot.bpm,
                        outputSampleRate
                    ),
                    totalScheduledClips = snapshot.clips.size
                )
            } else {
                st.copy(
                    positionMs = posMs,
                    durationMs = snapshot.totalDurationMs,
                    positionBeat = posBeat,
                    totalScheduledClips = snapshot.clips.size
                )
            }
        }
        wakeFeeder()
    }

    fun setMasterVolume(volume: Float) {
        masterVolume = volume.coerceIn(0f, 1.25f)
    }

    fun play() {
        synchronized(controlLock) {
            if (isReleased.get()) return
            val snapshot = snapshotRef.get()
            if (snapshot.totalDurationFrames <= 0L) return

            val st = _playbackState.value.status
            if (st == ArrangementPlaybackStatus.PLAYING && isRunning.get()) return

            // If previously completed or at end of arrangement, rewind to 0 before starting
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
            stopThreadsAndTrack(releaseTrack = false)
            audioFocusController.abandonFocus()

            val snapshot = snapshotRef.get()
            val frame = transportFrame.get().coerceIn(0L, snapshot.totalDurationFrames)
            _playbackState.update {
                it.copy(
                    status = ArrangementPlaybackStatus.PAUSED,
                    positionMs = ArrangementTimelineScheduler.outputFramesToMs(frame, outputSampleRate),
                    durationMs = snapshot.totalDurationMs,
                    positionBeat = ArrangementTimelineScheduler.outputFramesToBeats(frame, snapshot.bpm, outputSampleRate),
                    activeClipCount = 0,
                    peakLevel = 0f,
                    isDucked = false,
                    statusNote = reason ?: "Paused"
                )
            }
        }
    }

    fun stop() {
        synchronized(controlLock) {
            resumeAfterTransientFocusLoss = false
            isDucked = false
            stopThreadsAndTrack(releaseTrack = true)
            audioFocusController.abandonFocus()

            transportFrame.set(0L)
            seekEpoch.incrementAndGet()
            val snapshot = snapshotRef.get()
            _playbackState.update {
                it.copy(
                    status = ArrangementPlaybackStatus.STOPPED,
                    positionMs = 0L,
                    durationMs = snapshot.totalDurationMs,
                    positionBeat = 0.0,
                    activeClipCount = 0,
                    peakLevel = 0f,
                    isDucked = false,
                    statusNote = "Stopped",
                    errorMessage = null
                )
            }
        }
    }

    fun restart() {
        synchronized(controlLock) {
            if (isReleased.get()) return
            stopThreadsAndTrack(releaseTrack = false)
            transportFrame.set(0L)
            seekEpoch.incrementAndGet()
            val snapshot = snapshotRef.get()
            startPlaybackInternal(snapshot)
        }
    }

    /**
     * Frame-accurately seeks the shared multi-clip arrangement to [positionMs].
     * Works seamlessly whether seeking into the middle of one or more overlapping clips,
     * into an empty timeline region, while playing, or while paused/stopped.
     */
    fun seekToMs(positionMs: Long) {
        synchronized(controlLock) {
            val snapshot = snapshotRef.get()
            val clampedMs = positionMs.coerceIn(0L, snapshot.totalDurationMs)
            val targetFrame = ArrangementTimelineScheduler.msToOutputFrames(clampedMs, outputSampleRate)
                .coerceIn(0L, snapshot.totalDurationFrames)
            applySeekFrameLocked(targetFrame, snapshot)
        }
    }

    /**
     * Frame-accurately seeks the shared multi-clip arrangement to [beat].
     */
    fun seekToBeat(beat: Double) {
        synchronized(controlLock) {
            val snapshot = snapshotRef.get()
            val targetFrame = ArrangementTimelineScheduler.beatsToOutputFrames(beat, snapshot.bpm, outputSampleRate)
                .coerceIn(0L, snapshot.totalDurationFrames)
            applySeekFrameLocked(targetFrame, snapshot)
        }
    }

    private fun applySeekFrameLocked(targetFrame: Long, snapshot: ArrangementPlaybackSnapshot) {
        val wasPlaying = _playbackState.value.status == ArrangementPlaybackStatus.PLAYING && isRunning.get()
        transportFrame.set(targetFrame)
        val nextEpoch = seekEpoch.incrementAndGet()

        val posMs = ArrangementTimelineScheduler.outputFramesToMs(targetFrame, outputSampleRate)
        val posBeat = ArrangementTimelineScheduler.outputFramesToBeats(targetFrame, snapshot.bpm, outputSampleRate)

        if (wasPlaying) {
            // Flush queued AudioTrack hardware buffer cleanly without creating a second AudioTrack
            runCatching {
                audioTrack?.let { track ->
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause()
                        track.flush()
                        track.play()
                    }
                }
            }
            // Prime streams briefly so playback resumes immediately from the exact target sample
            wakeFeeder()
            _playbackState.update {
                it.copy(
                    positionMs = posMs,
                    durationMs = snapshot.totalDurationMs,
                    positionBeat = posBeat,
                    statusNote = "Playing"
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
        // Keep seekEpoch referenced clearly for debugging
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
            resumeAfterTransientFocusLoss = false
            stopThreadsAndTrack(releaseTrack = true)
            audioFocusController.abandonFocus()
        }
    }

    private fun startPlaybackInternal(snapshot: ArrangementPlaybackSnapshot) {
        stopThreadsAndTrack(releaseTrack = false)
        if (!audioFocusController.requestFocus()) {
            _playbackState.update {
                it.copy(
                    status = ArrangementPlaybackStatus.ERROR,
                    errorMessage = "Could not obtain Android audio focus."
                )
            }
            return
        }

        val track = ensureSharedAudioTrack()
        if (track == null) {
            audioFocusController.abandonFocus()
            _playbackState.update {
                it.copy(
                    status = ArrangementPlaybackStatus.ERROR,
                    errorMessage = "Could not initialize shared stereo AudioTrack."
                )
            }
            return
        }

        val epoch = seekEpoch.incrementAndGet()
        val startFrame = transportFrame.get().coerceIn(0L, snapshot.totalDurationFrames)
        mixKernel.resetUnderrunCount()
        isRunning.set(true)

        _playbackState.update {
            it.copy(
                status = ArrangementPlaybackStatus.PLAYING,
                positionMs = ArrangementTimelineScheduler.outputFramesToMs(startFrame, outputSampleRate),
                durationMs = snapshot.totalDurationMs,
                positionBeat = ArrangementTimelineScheduler.outputFramesToBeats(startFrame, snapshot.bpm, outputSampleRate),
                totalScheduledClips = snapshot.clips.size,
                isDucked = isDucked,
                statusNote = if (snapshot.clips.isEmpty()) "Playing empty timeline" else "Playing shared mix",
                errorMessage = null
            )
        }

        // Dedicated async WAV streaming / decoding / resampling feeder thread
        val feeder = thread(
            start = true,
            isDaemon = true,
            name = "DXR-Arrangement-IO-Feeder"
        ) {
            runFeederLoop()
        }
        feederThread = feeder

        // Dedicated high-priority real-time audio render & shared AudioTrack output thread
        val renderer = thread(
            start = true,
            isDaemon = true,
            name = "DXR-Arrangement-Audio-Out"
        ) {
            runRenderLoop(track, epoch)
        }
        renderThread = renderer
    }

    private fun runFeederLoop() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE)
        } catch (_: Throwable) {
            // Safe fallback on environments disallowing thread priority adjustment
        }

        while (isRunning.get()) {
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

            if (!didWork && isRunning.get()) {
                synchronized(feederWakeLock) {
                    if (isRunning.get()) {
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

    private fun runRenderLoop(track: AudioTrack, initialEpoch: Long) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        } catch (_: Throwable) {
            // Safe fallback
        }

        // Pre-allocate single reusable 16-bit interleaved stereo PCM buffer (ZERO per-block allocations)
        val outPcm = ShortArray(BLOCK_SIZE_FRAMES * 2)
        var lastObservedEpoch = initialEpoch

        // Brief pre-roll wait (up to 45 ms) so initial clips at playhead are pre-buffered before AudioTrack starts
        val preRollDeadline = System.nanoTime() + 45_000_000L
        while (isRunning.get() && System.nanoTime() < preRollDeadline) {
            val snap = snapshotRef.get()
            val curFrame = transportFrame.get()
            val hasImmediateClip = snap.clips.any {
                it.isAudible && curFrame >= it.startOutputFrame && curFrame < it.endOutputFrame
            }
            if (!hasImmediateClip || mixKernel.openStreamCount > 0) {
                try {
                    Thread.sleep(5L)
                } catch (_: InterruptedException) {
                    break
                }
                break
            }
            try {
                Thread.sleep(4L)
            } catch (_: InterruptedException) {
                break
            }
        }

        try {
            track.flush()
            track.play()
        } catch (e: Exception) {
            isRunning.set(false)
            _playbackState.update {
                it.copy(
                    status = ArrangementPlaybackStatus.ERROR,
                    errorMessage = "AudioTrack start error: ${e.message}"
                )
            }
            return
        }

        var lastUiPublishNs = 0L

        while (isRunning.get()) {
            val snapshot = snapshotRef.get()
            val currentEpoch = seekEpoch.get()
            if (currentEpoch != lastObservedEpoch) {
                lastObservedEpoch = currentEpoch
                wakeFeeder()
                // Brief 12 ms yield after seek so feeder opens & primes streams at new position
                try {
                    Thread.sleep(12L)
                } catch (_: InterruptedException) {
                    break
                }
            }

            val currentFrame = transportFrame.get()
            if (currentFrame >= snapshot.totalDurationFrames) {
                handleReachedEndOfArrangement(snapshot)
                break
            }

            val remainingFrames = snapshot.totalDurationFrames - currentFrame
            val blockFrames = minOf(BLOCK_SIZE_FRAMES.toLong(), remainingFrames).toInt()
            if (blockFrames <= 0) {
                handleReachedEndOfArrangement(snapshot)
                break
            }

            val effectiveGain = if (isDucked) masterVolume * 0.25f else masterVolume
            val result = mixKernel.renderBlock(
                transportFrame = currentFrame,
                frameCount = blockFrames,
                snapshot = snapshot,
                seekEpoch = currentEpoch,
                masterGain = effectiveGain,
                outPcm16Interleaved = outPcm
            )

            // Write interleaved stereo shorts to the single shared AudioTrack
            val samplesToWrite = blockFrames * 2
            var written = 0
            while (written < samplesToWrite && isRunning.get()) {
                val res = track.write(outPcm, written, samplesToWrite - written, AudioTrack.WRITE_BLOCKING)
                if (res < 0) {
                    // Recoverable or stopped track error
                    break
                }
                written += res
            }

            if (!isRunning.get()) break

            // Only advance transport if a concurrent seek didn't change the epoch mid-write
            if (seekEpoch.get() == currentEpoch) {
                transportFrame.compareAndSet(currentFrame, currentFrame + blockFrames.toLong())
            }

            wakeFeeder()

            val nowNs = System.nanoTime()
            if (nowNs - lastUiPublishNs >= UI_PUBLISH_INTERVAL_NS) {
                lastUiPublishNs = nowNs
                val updatedFrame = transportFrame.get().coerceIn(0L, snapshot.totalDurationFrames)
                _playbackState.update { st ->
                    if (st.status != ArrangementPlaybackStatus.PLAYING) st else st.copy(
                        positionMs = ArrangementTimelineScheduler.outputFramesToMs(updatedFrame, outputSampleRate),
                        durationMs = snapshot.totalDurationMs,
                        positionBeat = ArrangementTimelineScheduler.outputFramesToBeats(
                            updatedFrame,
                            snapshot.bpm,
                            outputSampleRate
                        ),
                        activeClipCount = result.activeAudibleClipCount,
                        totalScheduledClips = snapshot.clips.size,
                        underrunCount = mixKernel.underrunCount,
                        peakLevel = result.peakLevel
                    )
                }
            }
        }
    }

    private fun handleReachedEndOfArrangement(snapshot: ArrangementPlaybackSnapshot) {
        isRunning.set(false)
        wakeFeeder()
        runCatching {
            audioTrack?.let { t ->
                if (t.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    t.pause()
                    t.flush()
                }
            }
        }
        audioFocusController.abandonFocus()
        transportFrame.set(snapshot.totalDurationFrames)
        _playbackState.update {
            it.copy(
                status = ArrangementPlaybackStatus.COMPLETED,
                positionMs = snapshot.totalDurationMs,
                durationMs = snapshot.totalDurationMs,
                positionBeat = ArrangementTimelineScheduler.outputFramesToBeats(
                    snapshot.totalDurationFrames,
                    snapshot.bpm,
                    outputSampleRate
                ),
                activeClipCount = 0,
                peakLevel = 0f,
                statusNote = "Reached end of arrangement"
            )
        }
    }

    private fun stopThreadsAndTrack(releaseTrack: Boolean) {
        isRunning.set(false)
        wakeFeeder()

        val track = audioTrack
        if (track != null) {
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                }
                track.flush()
            }
        }

        val currentThread = Thread.currentThread()
        val rThread = renderThread
        renderThread = null
        if (rThread != null && rThread !== currentThread) {
            rThread.interrupt()
            runCatching { rThread.join(600L) }
        }

        val fThread = feederThread
        feederThread = null
        if (fThread != null && fThread !== currentThread) {
            fThread.interrupt()
            runCatching { fThread.join(600L) }
        }

        mixKernel.closeAllStreams()

        if (releaseTrack && track != null) {
            audioTrack = null
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    private fun ensureSharedAudioTrack(): AudioTrack? {
        val existing = audioTrack
        if (existing != null && existing.state == AudioTrack.STATE_INITIALIZED) {
            return existing
        }
        if (existing != null) {
            runCatching { existing.release() }
            audioTrack = null
        }

        val minBufBytes = AudioTrack.getMinBufferSize(
            outputSampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(BLOCK_SIZE_FRAMES * 4 * 2)

        // ~4x block buffer (~46 ms) gives glitch-free playback while keeping live mute/solo & seek crisp
        val bufferSizeBytes = maxOf(minBufBytes, BLOCK_SIZE_FRAMES * 4 * 4)

        val created = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(outputSampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(bufferSizeBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Exception) {
            null
        }

        if (created == null || created.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { created?.release() }
            return null
        }

        audioTrack = created
        return created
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
        const val BLOCK_SIZE_FRAMES = 512 // ~11.6 ms at 44.1 kHz
        private const val FEEDER_IDLE_WAIT_MS = 12L
        private const val UI_PUBLISH_INTERVAL_NS = 33_000_000L // ~30 fps smooth playhead updates
    }
}
