package studio.dxr.pluginstudio.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioDecoderFactory
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioFormat
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioFormatDetector
import studio.dxr.pluginstudio.autotune.decoder.DxrFormatDetectionResult
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

enum class WavPlaybackStatus(val label: String) {
    IDLE("Idle"),
    LOADING("Loading"),
    PLAYING("Playing"),
    PAUSED("Paused"),
    STOPPED("Stopped"),
    COMPLETED("Completed"),
    ERROR("Error")
}

data class WavPlaybackState(
    val status: WavPlaybackStatus = WavPlaybackStatus.IDLE,
    val trackName: String? = null,
    val uriString: String? = null,
    val sampleRate: Int = 0,
    val channels: Int = 0,
    val bitDepth: Int = 0,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Float = 0.85f,
    val isDucked: Boolean = false,
    val audioTrackPlayState: Int = AudioTrack.PLAYSTATE_STOPPED,
    val statusNote: String? = null,
    val errorMessage: String? = null,
    val sourceFormat: DxrAudioFormat = DxrAudioFormat.WAV
) {
    val progress: Float
        get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    val channelLabel: String
        get() = when (channels) {
            1 -> "Mono"
            2 -> "Stereo"
            else -> if (channels > 0) "${channels}ch" else ""
        }
}

private data class ValidatedPcm16WavHeader(
    val audioFormat: Int,
    val sampleRate: Int,
    val channels: Int,
    val bitDepth: Int,
    val bytesPerSample: Int,
    val dataOffsetBytes: Long,
    val dataSizeBytes: Long,
    val bytesPerFrame: Int,
    val totalFrames: Long,
    val durationMs: Long,
    val sourceFormat: DxrAudioFormat = DxrAudioFormat.WAV,
    val isSeekable: Boolean = true
)

/**
 * Dedicated Android AudioTrack WAV playback controller.
 *
 * - Streams 16-bit PCM WAV files (Mono & Stereo) on Dispatchers.IO without blocking the UI thread.
 * - Supports play, pause, resume, stop, and real-time volume control.
 * - Progress and playback status are derived strictly from the real AudioTrack playState and
 *   playbackHeadPosition (no simulated animations or fake timers).
 * - Handles Android AudioFocus, AUDIO_BECOMING_NOISY (headphone disconnect), and lifecycle cleanup.
 */
class WavAudioPlayerController(context: Context) {

    private val appContext = context.applicationContext
    private val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val trackLock = Any()
    private val commandMutex = Mutex()

    private val _playbackState = MutableStateFlow(WavPlaybackState())
    val playbackState: StateFlow<WavPlaybackState> = _playbackState.asStateFlow()

    @Volatile private var audioTrack: AudioTrack? = null
    @Volatile private var playerVolume: Float = 0.85f
    @Volatile private var isDucked: Boolean = false
    @Volatile private var isPausedFlag: Boolean = false
    @Volatile private var pausedByFocusLoss: Boolean = false
    @Volatile private var noisyReceiverRegistered: Boolean = false

    // Seek state: tracks absolute PCM frame offset & AudioTrack head baseline across flushes
    private val seekSequence = AtomicLong(0L)
    @Volatile private var currentHeader: ValidatedPcm16WavHeader? = null
    @Volatile private var seekBaseFrames: Long = 0L
    @Volatile private var headBaselineFrames: Long = 0L
    @Volatile private var needsStreamRepositionOnResume: Boolean = false

    private var activePlaybackJob: Job? = null
    private var progressMonitorJob: Job? = null

    private var currentUri: String? = null
    private var currentTrackName: String? = null

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                if (_playbackState.value.status == WavPlaybackStatus.PLAYING) {
                    pause(reason = "Paused: audio output disconnected")
                }
            }
        }
    }

    private val focusController = AudioFocusController(
        context = appContext,
        onFocusGained = {
            isDucked = false
            applyVolumeToTrack()
            _playbackState.update { it.copy(isDucked = false) }
            if (pausedByFocusLoss) {
                pausedByFocusLoss = false
                resume()
            }
        },
        onFocusLost = {
            pausedByFocusLoss = false
            if (_playbackState.value.status == WavPlaybackStatus.PLAYING) {
                pause(reason = "Paused: audio focus lost")
            }
        },
        onFocusLostTransient = {
            if (_playbackState.value.status == WavPlaybackStatus.PLAYING) {
                pausedByFocusLoss = true
                pause(reason = "Paused: temporary audio interruption")
            }
        },
        onDuckChanged = { duck ->
            isDucked = duck
            applyVolumeToTrack()
            _playbackState.update {
                it.copy(
                    isDucked = duck,
                    statusNote = if (duck) "Volume ducked for system audio" else null
                )
            }
        }
    )

    fun play(uriString: String, displayName: String, startPositionMs: Long = 0L) {
        seekSequence.incrementAndGet()
        controllerScope.launch {
            commandMutex.withLock {
                startPlaybackInternal(uriString, displayName, startPositionMs)
            }
        }
    }

    /**
     * Performs real, frame-accurate WAV seeking on the active PCM stream and AudioTrack.
     * Supports seeking while PLAYING, PAUSED, STOPPED, or COMPLETED.
     * Coalesces rapid repeated seeks via [seekSequence] to prevent glitches and race conditions.
     */
    fun seekTo(positionMs: Long) {
        val snapshot = _playbackState.value
        val header = currentHeader
        val durationMs = header?.durationMs ?: snapshot.durationMs
        if (snapshot.uriString == null || durationMs <= 0L) return

        val clampedMs = clampSeekPositionMs(positionMs, durationMs)
        val seq = seekSequence.incrementAndGet()

        // Immediately reflect clamped position so rapid UI/MediaSession scrubbing stays responsive
        _playbackState.update { current ->
            if (current.uriString != snapshot.uriString) return@update current
            current.copy(positionMs = clampedMs)
        }

        controllerScope.launch {
            commandMutex.withLock {
                // Skip stale intermediate seek requests when user scrubs rapidly
                if (seekSequence.get() != seq) return@withLock
                performSeekLocked(clampedMs)
            }
        }
    }

    fun pause(reason: String? = null) {
        controllerScope.launch {
            commandMutex.withLock {
                val track = synchronized(trackLock) { audioTrack } ?: return@withLock
                if (track.state != AudioTrack.STATE_INITIALIZED) return@withLock
                val header = currentHeader
                try {
                    isPausedFlag = true
                    track.pause()
                    unregisterNoisyReceiver()
                    val headFrames = readUnsignedPlaybackHeadFrames(track)
                    val current = _playbackState.value
                    val posMs = if (header != null && !needsStreamRepositionOnResume) {
                        val absFrame = computeAbsolutePlaybackFrame(
                            seekBaseFrames = seekBaseFrames,
                            currentHeadFrames = headFrames,
                            headBaselineFrames = headBaselineFrames,
                            totalFrames = header.totalFrames
                        )
                        framesToMs(absFrame, header.sampleRate).coerceIn(0L, header.durationMs)
                    } else {
                        current.positionMs.coerceIn(0L, current.durationMs)
                    }
                    val realState = track.playState
                    _playbackState.update {
                        it.copy(
                            status = if (realState == AudioTrack.PLAYSTATE_PAUSED) {
                                WavPlaybackStatus.PAUSED
                            } else {
                                mapPlayState(realState)
                            },
                            audioTrackPlayState = realState,
                            positionMs = posMs,
                            statusNote = reason,
                            errorMessage = null
                        )
                    }
                } catch (e: Exception) {
                    emitError("Failed to pause AudioTrack: ${e.message ?: "Unknown error"}")
                }
            }
        }
    }

    fun resume() {
        controllerScope.launch {
            commandMutex.withLock {
                val track = synchronized(trackLock) { audioTrack }
                val state = _playbackState.value
                val header = currentHeader
                val uri = currentUri
                val name = currentTrackName

                if (track != null &&
                    header != null &&
                    uri != null &&
                    track.state == AudioTrack.STATE_INITIALIZED &&
                    track.playState == AudioTrack.PLAYSTATE_PAUSED &&
                    (activePlaybackJob?.isActive == true || needsStreamRepositionOnResume)
                ) {
                    if (seekBaseFrames >= header.totalFrames && needsStreamRepositionOnResume) {
                        // User seeked all the way to the exact end while paused; complete cleanly
                        needsStreamRepositionOnResume = false
                        completePlaybackLocked(track, header)
                        return@withLock
                    }

                    val granted = focusController.requestFocus()
                    if (!granted) {
                        emitError("Unable to regain audio focus to resume playback.")
                        return@withLock
                    }
                    try {
                        registerNoisyReceiver()
                        applyVolumeToTrack()
                        isPausedFlag = false
                        pausedByFocusLoss = false

                        if (needsStreamRepositionOnResume) {
                            needsStreamRepositionOnResume = false
                            track.flush()
                            headBaselineFrames = readUnsignedPlaybackHeadFrames(track)
                            track.play()
                            launchStreamAndMonitorLocked(track, uri, header, seekBaseFrames)
                        } else {
                            track.play()
                        }

                        val realState = track.playState
                        _playbackState.update {
                            it.copy(
                                status = if (realState == AudioTrack.PLAYSTATE_PLAYING) {
                                    WavPlaybackStatus.PLAYING
                                } else {
                                    mapPlayState(realState)
                                },
                                audioTrackPlayState = realState,
                                statusNote = null,
                                errorMessage = null
                            )
                        }
                    } catch (e: Exception) {
                        emitError("Failed to resume AudioTrack: ${e.message ?: "Unknown error"}")
                    }
                } else {
                    if (uri != null && name != null &&
                        state.status in setOf(
                            WavPlaybackStatus.PAUSED,
                            WavPlaybackStatus.STOPPED,
                            WavPlaybackStatus.COMPLETED,
                            WavPlaybackStatus.ERROR
                        )
                    ) {
                        val resumePosMs = if (state.status == WavPlaybackStatus.COMPLETED && !needsStreamRepositionOnResume) {
                            0L
                        } else {
                            state.positionMs.coerceIn(0L, state.durationMs)
                        }
                        needsStreamRepositionOnResume = false
                        startPlaybackInternal(uri, name, startPositionMs = resumePosMs)
                    }
                }
            }
        }
    }

    fun togglePlayPause() {
        when (_playbackState.value.status) {
            WavPlaybackStatus.PLAYING -> pause()
            WavPlaybackStatus.PAUSED,
            WavPlaybackStatus.STOPPED,
            WavPlaybackStatus.COMPLETED,
            WavPlaybackStatus.ERROR -> resume()
            else -> Unit
        }
    }

    fun stop() {
        seekSequence.incrementAndGet()
        controllerScope.launch {
            commandMutex.withLock {
                stopAndReleaseTrackLocked()
                focusController.abandonFocus()
                pausedByFocusLoss = false
                isPausedFlag = false
                seekBaseFrames = 0L
                headBaselineFrames = 0L
                needsStreamRepositionOnResume = false
                _playbackState.update {
                    it.copy(
                        status = if (it.uriString != null) WavPlaybackStatus.STOPPED else WavPlaybackStatus.IDLE,
                        audioTrackPlayState = AudioTrack.PLAYSTATE_STOPPED,
                        positionMs = 0L,
                        statusNote = null,
                        errorMessage = null
                    )
                }
            }
        }
    }

    fun setVolume(volume: Float) {
        playerVolume = volume.coerceIn(0f, 1f)
        applyVolumeToTrack()
        _playbackState.update { it.copy(volume = playerVolume) }
    }

    fun onLifecyclePause(pauseInBackground: Boolean) {
        if (pauseInBackground && _playbackState.value.status == WavPlaybackStatus.PLAYING) {
            pause(reason = "Paused while app is in background")
        }
    }

    fun release() {
        activePlaybackJob?.cancel()
        progressMonitorJob?.cancel()
        unregisterNoisyReceiver()
        synchronized(trackLock) {
            releaseTrackUnsafe(audioTrack)
            audioTrack = null
        }
        focusController.abandonFocus()
        controllerScope.cancel()
    }

    private suspend fun performSeekLocked(targetPositionMs: Long) {
        val header = currentHeader ?: return
        val uri = currentUri ?: return
        val clampedMs = clampSeekPositionMs(targetPositionMs, header.durationMs)
        val targetFrame = msToFrameIndex(clampedMs, header.sampleRate, header.totalFrames)
        val exactPositionMs = framesToMs(targetFrame, header.sampleRate).coerceIn(0L, header.durationMs)

        val currentStatus = _playbackState.value.status
        val track = synchronized(trackLock) { audioTrack }

        // Stop and join existing streaming & monitor jobs cleanly before flushing AudioTrack
        cancelAndJoinPlaybackJobsLocked()

        // Case 1: Active initialized AudioTrack exists (PLAYING or PAUSED) -> reuse the same AudioTrack!
        if (track != null && track.state == AudioTrack.STATE_INITIALIZED) {
            val wasPlaying = currentStatus == WavPlaybackStatus.PLAYING && !isPausedFlag
            try {
                track.pause()
                track.flush()
            } catch (e: Exception) {
                emitError("AudioTrack seek flush failed: ${e.message ?: "Unknown error"}")
                return
            }

            seekBaseFrames = targetFrame
            headBaselineFrames = readUnsignedPlaybackHeadFrames(track)

            if (wasPlaying) {
                if (targetFrame >= header.totalFrames) {
                    needsStreamRepositionOnResume = false
                    completePlaybackLocked(track, header)
                    return
                }
                needsStreamRepositionOnResume = false
                isPausedFlag = false
                try {
                    applyVolumeToTrack()
                    track.play()
                } catch (e: Exception) {
                    emitError("AudioTrack resume after seek failed: ${e.message ?: "Unknown error"}")
                    return
                }
                val realState = track.playState
                _playbackState.update {
                    it.copy(
                        status = mapPlayState(realState),
                        audioTrackPlayState = realState,
                        positionMs = exactPositionMs,
                        errorMessage = null
                    )
                }
                launchStreamAndMonitorLocked(track, uri, header, targetFrame)
            } else {
                // Seeking while PAUSED: keep AudioTrack paused & remember target frame for resume()
                isPausedFlag = true
                needsStreamRepositionOnResume = true
                _playbackState.update {
                    it.copy(
                        status = WavPlaybackStatus.PAUSED,
                        audioTrackPlayState = track.playState,
                        positionMs = exactPositionMs,
                        errorMessage = null
                    )
                }
            }
        } else {
            // Case 2: Track is STOPPED or COMPLETED (no active AudioTrack yet)
            seekBaseFrames = targetFrame
            headBaselineFrames = 0L
            needsStreamRepositionOnResume = true
            _playbackState.update {
                it.copy(
                    status = if (currentStatus == WavPlaybackStatus.COMPLETED) {
                        WavPlaybackStatus.STOPPED
                    } else {
                        currentStatus
                    },
                    positionMs = exactPositionMs,
                    errorMessage = null
                )
            }
        }
    }

    private suspend fun startPlaybackInternal(
        uriString: String,
        displayName: String,
        startPositionMs: Long = 0L
    ) {
        stopAndReleaseTrackLocked()

        currentUri = uriString
        currentTrackName = displayName
        currentHeader = null
        isPausedFlag = false
        pausedByFocusLoss = false
        seekBaseFrames = 0L
        headBaselineFrames = 0L
        needsStreamRepositionOnResume = false

        _playbackState.update {
            it.copy(
                status = WavPlaybackStatus.LOADING,
                trackName = displayName,
                uriString = uriString,
                positionMs = startPositionMs.coerceAtLeast(0L),
                durationMs = 0L,
                sampleRate = 0,
                channels = 0,
                bitDepth = 0,
                statusNote = null,
                errorMessage = null
            )
        }

        // Step 1: Detect format (WAV, MP3, or FLAC) & validate stream metadata without loading full file
        val headerResult = runCatching {
            val detectedFormat = openStream(uriString).use { probe ->
                when (val det = DxrAudioFormatDetector.detectAndRewind(probe).first) {
                    is DxrFormatDetectionResult.Supported -> det.format
                    is DxrFormatDetectionResult.Unsupported -> error(det.reason)
                }
            }
            when (detectedFormat) {
                DxrAudioFormat.WAV -> {
                    openStream(uriString).use { stream ->
                        parseAndValidatePcm16Header(stream)
                    }
                }
                DxrAudioFormat.MP3,
                DxrAudioFormat.FLAC -> {
                    val info = DxrAudioDecoderFactory.inspectUri(appContext, uriString).getOrThrow()
                    val safeTotalFrames = info.totalFrames.coerceAtLeast(1L)
                    val safeDurationMs = if (info.durationMs > 0L) {
                        info.durationMs
                    } else {
                        framesToMs(safeTotalFrames, info.sampleRate).coerceAtLeast(1L)
                    }
                    ValidatedPcm16WavHeader(
                        audioFormat = info.audioFormatTag,
                        sampleRate = info.sampleRate,
                        channels = info.channels,
                        bitDepth = info.bitDepth,
                        bytesPerSample = 2,
                        dataOffsetBytes = 0L,
                        dataSizeBytes = safeTotalFrames * info.channels.toLong() * 2L,
                        bytesPerFrame = info.channels * 2,
                        totalFrames = info.totalFrames,
                        durationMs = safeDurationMs,
                        sourceFormat = info.format,
                        isSeekable = info.isSeekable
                    )
                }
                DxrAudioFormat.UNSUPPORTED -> error("Unsupported audio format. Supported formats: WAV, MP3, and FLAC.")
            }
        }

        val header = headerResult.getOrElse { err ->
            emitError(err.message ?: "Unsupported or unreadable audio file.")
            return
        }
        currentHeader = header

        val clampedStartMs = clampSeekPositionMs(startPositionMs, header.durationMs)
        val startFrame = msToFrameIndex(clampedStartMs, header.sampleRate, header.totalFrames)
        if (header.totalFrames > 0L && startFrame >= header.totalFrames) {
            _playbackState.update {
                it.copy(
                    status = WavPlaybackStatus.COMPLETED,
                    trackName = displayName,
                    uriString = uriString,
                    sampleRate = header.sampleRate,
                    channels = header.channels,
                    bitDepth = header.bitDepth,
                    positionMs = header.durationMs,
                    durationMs = header.durationMs,
                    audioTrackPlayState = AudioTrack.PLAYSTATE_STOPPED,
                    errorMessage = null
                )
            }
            return
        }

        // Step 2: Request Android Audio Focus
        if (!focusController.requestFocus()) {
            emitError("Audio focus request was denied by Android.")
            return
        }

        // Step 3: Build and validate Android AudioTrack
        val channelMask = if (header.channels == 1) {
            AudioFormat.CHANNEL_OUT_MONO
        } else {
            AudioFormat.CHANNEL_OUT_STEREO
        }

        val minBufferBytes = AudioTrack.getMinBufferSize(
            header.sampleRate,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufferBytes == AudioTrack.ERROR || minBufferBytes == AudioTrack.ERROR_BAD_VALUE) {
            focusController.abandonFocus()
            emitError("Device audio hardware rejected format (${header.sampleRate} Hz, ${header.channels}ch PCM16).")
            return
        }

        val outputBytesPerFrame = header.channels * 2 // AudioTrack always renders PCM16
        val bufferSizeBytes = max(minBufferBytes * 2, outputBytesPerFrame * 2048)

        val track = try {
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
                        .setSampleRate(header.sampleRate)
                        .setChannelMask(channelMask)
                        .build()
                )
                .setBufferSizeInBytes(bufferSizeBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            focusController.abandonFocus()
            emitError("AudioTrack creation failed: ${e.message ?: "Unsupported format"}")
            return
        }

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            releaseTrackUnsafe(track)
            focusController.abandonFocus()
            emitError("AudioTrack failed to initialize for ${header.sampleRate} Hz PCM16.")
            return
        }

        synchronized(trackLock) {
            audioTrack = track
        }

        seekBaseFrames = startFrame
        headBaselineFrames = readUnsignedPlaybackHeadFrames(track)

        applyVolumeToTrack()
        registerNoisyReceiver()

        try {
            track.play()
        } catch (e: Exception) {
            stopAndReleaseTrackLocked()
            focusController.abandonFocus()
            emitError("AudioTrack.play() failed: ${e.message ?: "Unknown error"}")
            return
        }

        val initialPlayState = track.playState
        val initialPosMs = framesToMs(startFrame, header.sampleRate).coerceIn(0L, header.durationMs)
        _playbackState.update {
            it.copy(
                status = mapPlayState(initialPlayState),
                trackName = displayName,
                uriString = uriString,
                sampleRate = header.sampleRate,
                channels = header.channels,
                bitDepth = header.bitDepth,
                positionMs = initialPosMs,
                durationMs = header.durationMs,
                volume = playerVolume,
                isDucked = isDucked,
                audioTrackPlayState = initialPlayState,
                statusNote = null,
                errorMessage = null,
                sourceFormat = header.sourceFormat
            )
        }

        launchStreamAndMonitorLocked(track, uriString, header, startFrame)
    }

    private fun launchStreamAndMonitorLocked(
        track: AudioTrack,
        uriString: String,
        header: ValidatedPcm16WavHeader,
        startFrame: Long
    ) {
        val generationSeq = seekSequence.get()
        val dataByteSkip = frameToDataByteOffset(startFrame, header.bytesPerFrame)
        val totalStartOffsetBytes = header.dataOffsetBytes + dataByteSkip
        val remainingBytesToStream = (header.dataSizeBytes - dataByteSkip).coerceAtLeast(0L)

        // Launch real AudioTrack hardware playback head monitor
        progressMonitorJob = controllerScope.launch {
            while (isActive) {
                if (seekSequence.get() != generationSeq) break
                val activeTrack = synchronized(trackLock) { audioTrack } ?: break
                if (activeTrack !== track || activeTrack.state != AudioTrack.STATE_INITIALIZED) break

                val playState = activeTrack.playState
                val headFrames = readUnsignedPlaybackHeadFrames(activeTrack)
                // Handle HALs that asynchronously reset playbackHeadPosition to 0 after flush()
                if (headFrames < headBaselineFrames) {
                    headBaselineFrames = 0L
                }
                val absoluteFrame = computeAbsolutePlaybackFrame(
                    seekBaseFrames = seekBaseFrames,
                    currentHeadFrames = headFrames,
                    headBaselineFrames = headBaselineFrames,
                    totalFrames = header.totalFrames
                )
                val posMs = framesToMs(absoluteFrame, header.sampleRate).coerceIn(0L, header.durationMs)

                if (seekSequence.get() != generationSeq) break
                _playbackState.update { current ->
                    if (current.uriString != uriString) return@update current
                    val mapped = if (current.status == WavPlaybackStatus.COMPLETED ||
                        current.status == WavPlaybackStatus.ERROR
                    ) {
                        current.status
                    } else {
                        mapPlayState(playState)
                    }
                    current.copy(
                        status = mapped,
                        audioTrackPlayState = playState,
                        positionMs = posMs
                    )
                }
                delay(40L)
            }
        }

        // Launch streaming PCM writer on Dispatchers.IO starting at exact seeked PCM frame offset
        activePlaybackJob = controllerScope.launch {
            try {
                if (header.sourceFormat == DxrAudioFormat.WAV) {
                    openStream(uriString).use { input ->
                        skipToByteOffset(input, totalStartOffsetBytes)
                        val framesPerChunk = 1024
                        val chunkBytes = ByteArray(max(4096, header.bytesPerFrame * framesPerChunk))
                        val isNativePcm16 = header.audioFormat == 1 && header.bitDepth == 16
                        val maxFramesInChunk = chunkBytes.size / header.bytesPerFrame
                        val pcm16OutBytes = if (isNativePcm16) {
                            chunkBytes
                        } else {
                            ByteArray(maxFramesInChunk * header.channels * 2)
                        }
                        var remainingData = remainingBytesToStream

                        while (isActive && remainingData > 0L) {
                            while (isActive && isPausedFlag) {
                                delay(25L)
                            }
                            if (!isActive) break

                            val maxRead = min(chunkBytes.size.toLong(), remainingData).toInt()
                            // Align reads strictly to source PCM frame boundary
                            val alignedMaxRead = (maxRead / header.bytesPerFrame) * header.bytesPerFrame
                            if (alignedMaxRead <= 0) break

                            val bytesRead = readAligned(input, chunkBytes, alignedMaxRead, header.bytesPerFrame)
                            if (bytesRead <= 0) break

                            val writeBytesLength = if (isNativePcm16) {
                                bytesRead
                            } else {
                                transcodeChunkToPcm16Bytes(
                                    sourceBytes = chunkBytes,
                                    sourceByteCount = bytesRead,
                                    audioFormat = header.audioFormat,
                                    bitDepth = header.bitDepth,
                                    outPcm16Bytes = pcm16OutBytes
                                )
                            }

                            var offset = 0
                            while (isActive && offset < writeBytesLength) {
                                while (isActive && isPausedFlag) {
                                    delay(25L)
                                }
                                if (!isActive) break

                                val activeTrack = synchronized(trackLock) { audioTrack }
                                if (activeTrack == null || activeTrack !== track) break

                                val written = activeTrack.write(
                                    pcm16OutBytes,
                                    offset,
                                    writeBytesLength - offset,
                                    AudioTrack.WRITE_NON_BLOCKING
                                )
                                if (written < 0) {
                                    throw IllegalStateException("AudioTrack.write failed with code $written")
                                }
                                if (written == 0) {
                                    delay(8L)
                                } else {
                                    offset += written
                                }
                            }
                            remainingData -= bytesRead
                        }
                    }
                } else {
                    // Unified native streaming decoder path for MP3 and FLAC (reuses the same single AudioTrack)
                    val decoder = DxrAudioDecoderFactory.openFromUri(appContext, uriString).getOrThrow()
                    decoder.use { dec ->
                        val framesPerChunk = 1024
                        val pcm16Shorts = ShortArray(framesPerChunk * header.channels)
                        val pcm16OutBytes = ByteArray(pcm16Shorts.size * 2)

                        if (startFrame > 0L) {
                            val seeked = dec.info.isSeekable && dec.seekToFrame(startFrame)
                            if (!seeked) {
                                // Non-seekable fallback: skip cleanly in bounded chunks
                                var toSkip = startFrame
                                while (isActive && toSkip > 0L) {
                                    val step = min(framesPerChunk.toLong(), toSkip).toInt()
                                    val skipped = dec.readInterleavedPcm16(pcm16Shorts, step)
                                    if (skipped <= 0) break
                                    toSkip -= skipped.toLong()
                                }
                            }
                        }

                        while (isActive) {
                            while (isActive && isPausedFlag) {
                                delay(25L)
                            }
                            if (!isActive) break

                            val framesRead = dec.readInterleavedPcm16(pcm16Shorts, framesPerChunk)
                            if (framesRead <= 0) break

                            val sampleCount = framesRead * header.channels
                            var outIdx = 0
                            for (i in 0 until sampleCount) {
                                val s = pcm16Shorts[i].toInt()
                                pcm16OutBytes[outIdx++] = (s and 0xFF).toByte()
                                pcm16OutBytes[outIdx++] = ((s ushr 8) and 0xFF).toByte()
                            }

                            val writeBytesLength = sampleCount * 2
                            var offset = 0
                            while (isActive && offset < writeBytesLength) {
                                while (isActive && isPausedFlag) {
                                    delay(25L)
                                }
                                if (!isActive) break

                                val activeTrack = synchronized(trackLock) { audioTrack }
                                if (activeTrack == null || activeTrack !== track) break

                                val written = activeTrack.write(
                                    pcm16OutBytes,
                                    offset,
                                    writeBytesLength - offset,
                                    AudioTrack.WRITE_NON_BLOCKING
                                )
                                if (written < 0) {
                                    throw IllegalStateException("AudioTrack.write failed with code $written")
                                }
                                if (written == 0) {
                                    delay(8L)
                                } else {
                                    offset += written
                                }
                            }
                        }
                    }
                }

                // Drain remaining frames currently buffered inside AudioTrack hardware queue
                if (isActive) {
                    val activeTrack = synchronized(trackLock) { audioTrack }
                    if (activeTrack != null && activeTrack === track && activeTrack.state == AudioTrack.STATE_INITIALIZED) {
                        var stallTicks = 0
                        var lastAbsoluteFrame = -1L
                        while (isActive) {
                            while (isActive && isPausedFlag) {
                                delay(25L)
                            }
                            if (!isActive) break

                            val head = readUnsignedPlaybackHeadFrames(activeTrack)
                            if (head < headBaselineFrames) {
                                headBaselineFrames = 0L
                            }
                            val absoluteFrame = computeAbsolutePlaybackFrame(
                                seekBaseFrames = seekBaseFrames,
                                currentHeadFrames = head,
                                headBaselineFrames = headBaselineFrames,
                                totalFrames = header.totalFrames
                            )
                            if (absoluteFrame >= header.totalFrames) break
                            if (absoluteFrame == lastAbsoluteFrame) {
                                stallTicks++
                                if (stallTicks >= 12) break
                            } else {
                                stallTicks = 0
                                lastAbsoluteFrame = absoluteFrame
                            }
                            delay(25L)
                        }

                        if (isActive) {
                            commandMutex.withLock {
                                if (synchronized(trackLock) { audioTrack } === track) {
                                    completePlaybackLocked(track, header)
                                }
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                // Normal cancellation from stop(), seekTo(), or switching tracks
            } catch (e: Exception) {
                commandMutex.withLock {
                    if (synchronized(trackLock) { audioTrack } === track) {
                        stopAndReleaseTrackLocked()
                        focusController.abandonFocus()
                        emitError("Playback error: ${e.message ?: "Stream interrupted"}")
                    }
                }
            }
        }
    }

    private fun completePlaybackLocked(track: AudioTrack, header: ValidatedPcm16WavHeader) {
        progressMonitorJob?.cancel()
        progressMonitorJob = null
        activePlaybackJob = null
        unregisterNoisyReceiver()
        synchronized(trackLock) {
            if (audioTrack === track) {
                releaseTrackUnsafe(audioTrack)
                audioTrack = null
            }
        }
        focusController.abandonFocus()
        isPausedFlag = false
        needsStreamRepositionOnResume = false
        seekBaseFrames = 0L
        headBaselineFrames = 0L
        _playbackState.update {
            it.copy(
                status = WavPlaybackStatus.COMPLETED,
                audioTrackPlayState = AudioTrack.PLAYSTATE_STOPPED,
                positionMs = header.durationMs,
                statusNote = null,
                errorMessage = null
            )
        }
    }

    private suspend fun cancelAndJoinPlaybackJobsLocked() {
        val playJob = activePlaybackJob
        val monJob = progressMonitorJob
        activePlaybackJob = null
        progressMonitorJob = null
        playJob?.cancel()
        monJob?.cancel()
        playJob?.join()
        monJob?.join()
    }

    private suspend fun stopAndReleaseTrackLocked() {
        cancelAndJoinPlaybackJobsLocked()
        unregisterNoisyReceiver()
        synchronized(trackLock) {
            releaseTrackUnsafe(audioTrack)
            audioTrack = null
        }
    }

    private fun releaseTrackUnsafe(track: AudioTrack?) {
        if (track == null) return
        try {
            if (track.state == AudioTrack.STATE_INITIALIZED) {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                }
                track.flush()
                track.stop()
            }
        } catch (_: Exception) {
        } finally {
            try {
                track.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun applyVolumeToTrack() {
        val effective = if (isDucked) playerVolume * 0.25f else playerVolume
        synchronized(trackLock) {
            val track = audioTrack
            if (track != null && track.state == AudioTrack.STATE_INITIALIZED) {
                try {
                    track.setVolume(effective.coerceIn(0f, 1f))
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun emitError(message: String) {
        _playbackState.update {
            it.copy(
                status = WavPlaybackStatus.ERROR,
                audioTrackPlayState = AudioTrack.PLAYSTATE_STOPPED,
                errorMessage = message,
                statusNote = null
            )
        }
    }

    private fun registerNoisyReceiver() {
        if (noisyReceiverRegistered) return
        try {
            val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(becomingNoisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appContext.registerReceiver(becomingNoisyReceiver, filter)
            }
            noisyReceiverRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        try {
            appContext.unregisterReceiver(becomingNoisyReceiver)
        } catch (_: Exception) {
        } finally {
            noisyReceiverRegistered = false
        }
    }

    private fun openStream(uriString: String): InputStream {
        return if (uriString.startsWith("file://")) {
            val path = Uri.parse(uriString).path ?: error("Invalid local file path")
            FileInputStream(File(path))
        } else {
            appContext.contentResolver.openInputStream(Uri.parse(uriString))
                ?: error("Unable to open WAV file from storage. Re-import via Storage Access Framework.")
        }
    }

    private fun parseAndValidatePcm16Header(input: InputStream): ValidatedPcm16WavHeader {
        val riffHeader = ByteArray(12)
        if (readExact(input, riffHeader, 12) < 12) {
            error("File is too small to contain a valid WAV header.")
        }
        val riff = String(riffHeader, 0, 4, Charsets.US_ASCII)
        val wave = String(riffHeader, 8, 4, Charsets.US_ASCII)
        if (riff != "RIFF" || wave != "WAVE") {
            error("Unsupported file format. Only standard RIFF/WAVE (.wav) files can be played.")
        }

        var byteOffset = 12L
        var audioFormat = -1
        var channels = -1
        var sampleRate = -1
        var bitDepth = -1
        var foundFmt = false
        var dataOffset = -1L
        var dataSize = -1L

        val chunkHeader = ByteArray(8)
        while (readExact(input, chunkHeader, 8) == 8) {
            byteOffset += 8L
            val chunkId = String(chunkHeader, 0, 4, Charsets.US_ASCII)
            val chunkSize = (ByteBuffer.wrap(chunkHeader, 4, 4)
                .order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL)

            when (chunkId) {
                "fmt " -> {
                    val toRead = min(chunkSize, 64L).toInt()
                    if (toRead < 16) error("Invalid WAV fmt chunk.")
                    val fmt = ByteArray(toRead)
                    if (readExact(input, fmt, toRead) < 16) error("Truncated WAV fmt chunk.")
                    val bb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                    var formatTag = bb.short.toInt() and 0xFFFF
                    channels = bb.short.toInt() and 0xFFFF
                    sampleRate = bb.int
                    bb.int // byteRate
                    bb.short // blockAlign
                    bitDepth = bb.short.toInt() and 0xFFFF
                    // Resolve WAVE_FORMAT_EXTENSIBLE (0xFFFE) subformat tag when present
                    if (formatTag == 0xFFFE && fmt.size >= 26) {
                        formatTag = ByteBuffer.wrap(fmt, 24, 2)
                            .order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                    }
                    audioFormat = formatTag

                    val remainingFmt = (chunkSize - toRead) + (chunkSize and 1L)
                    if (remainingFmt > 0) skipExact(input, remainingFmt)
                    byteOffset += chunkSize + (chunkSize and 1L)
                    foundFmt = true
                }
                "data" -> {
                    dataOffset = byteOffset
                    dataSize = chunkSize
                    break
                }
                else -> {
                    val skipBytes = chunkSize + (chunkSize and 1L)
                    skipExact(input, skipBytes)
                    byteOffset += skipBytes
                }
            }
        }

        if (!foundFmt || dataOffset < 0L || dataSize <= 0L) {
            error("Invalid WAV structure: missing fmt or audio data chunk.")
        }
        val supportedEncoding = when (audioFormat) {
            1 -> bitDepth in setOf(8, 16, 24, 32)
            3 -> bitDepth == 32
            else -> false
        }
        if (!supportedEncoding) {
            error("Unsupported WAV codec (format tag $audioFormat, ${bitDepth}-bit). Supported: PCM 8/16/24/32-bit and 32-bit Float WAV.")
        }
        if (channels != 1 && channels != 2) {
            error("Unsupported channel layout (${channels}ch). Only Mono (1ch) and Stereo (2ch) WAV files are supported.")
        }
        if (sampleRate < 8000 || sampleRate > 192000) {
            error("Unsupported WAV sample rate ($sampleRate Hz).")
        }

        val bytesPerSample = bitDepth / 8
        val bytesPerFrame = channels * bytesPerSample
        val totalFrames = dataSize / bytesPerFrame
        if (totalFrames <= 0L) {
            error("WAV file contains no audio frames.")
        }
        val durationMs = framesToMs(totalFrames, sampleRate)

        return ValidatedPcm16WavHeader(
            audioFormat = audioFormat,
            sampleRate = sampleRate,
            channels = channels,
            bitDepth = bitDepth,
            bytesPerSample = bytesPerSample,
            dataOffsetBytes = dataOffset,
            dataSizeBytes = totalFrames * bytesPerFrame,
            bytesPerFrame = bytesPerFrame,
            totalFrames = totalFrames,
            durationMs = durationMs
        )
    }

    private fun readUnsignedPlaybackHeadFrames(track: AudioTrack): Long {
        return try {
            track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
        } catch (_: Exception) {
            0L
        }
    }

    private fun mapPlayState(playState: Int): WavPlaybackStatus = when (playState) {
        AudioTrack.PLAYSTATE_PLAYING -> WavPlaybackStatus.PLAYING
        AudioTrack.PLAYSTATE_PAUSED -> WavPlaybackStatus.PAUSED
        else -> WavPlaybackStatus.STOPPED
    }

    private fun framesToMs(frames: Long, sampleRate: Int): Long {
        return if (sampleRate > 0) (frames * 1000L) / sampleRate else 0L
    }

    private fun readExact(input: InputStream, buffer: ByteArray, count: Int): Int {
        var total = 0
        while (total < count) {
            val r = input.read(buffer, total, count - total)
            if (r == -1) break
            total += r
        }
        return total
    }

    private fun readAligned(input: InputStream, buffer: ByteArray, maxCount: Int, frameAlign: Int): Int {
        val read = readExact(input, buffer, maxCount)
        return (read / frameAlign) * frameAlign
    }

    private fun skipToByteOffset(input: InputStream, offsetBytes: Long) {
        if (offsetBytes <= 0L) return
        if (input is FileInputStream) {
            try {
                input.channel.position(offsetBytes)
                return
            } catch (_: Exception) {
                // Fall back to sequential stream skipping for non-seekable descriptors
            }
        }
        skipExact(input, offsetBytes)
    }

    private fun skipExact(input: InputStream, bytes: Long) {
        var remaining = bytes
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped <= 0L) {
                if (input.read() == -1) break
                remaining -= 1L
            } else {
                remaining -= skipped
            }
        }
    }

    companion object {
        internal fun clampSeekPositionMs(positionMs: Long, durationMs: Long): Long {
            if (durationMs <= 0L) return 0L
            return positionMs.coerceIn(0L, durationMs)
        }

        internal fun msToFrameIndex(positionMs: Long, sampleRate: Int, totalFrames: Long): Long {
            if (sampleRate <= 0 || totalFrames <= 0L) return 0L
            val rawFrame = (positionMs.coerceAtLeast(0L) * sampleRate.toLong()) / 1000L
            return rawFrame.coerceIn(0L, totalFrames)
        }

        internal fun frameToDataByteOffset(frameIndex: Long, bytesPerFrame: Int): Long {
            if (frameIndex <= 0L || bytesPerFrame <= 0) return 0L
            return frameIndex * bytesPerFrame.toLong()
        }

        internal fun computeAbsolutePlaybackFrame(
            seekBaseFrames: Long,
            currentHeadFrames: Long,
            headBaselineFrames: Long,
            totalFrames: Long
        ): Long {
            val delta = (currentHeadFrames - headBaselineFrames).coerceAtLeast(0L)
            return (seekBaseFrames + delta).coerceIn(0L, totalFrames.coerceAtLeast(0L))
        }

        /**
         * Streaming, zero-allocation PCM chunk transcoder converting 8/16/24/32-bit PCM or
         * 32-bit IEEE Float little-endian WAV chunks into signed 16-bit LE PCM bytes for
         * [AudioTrack] playback. Returns total bytes written into [outPcm16Bytes].
         */
        internal fun transcodeChunkToPcm16Bytes(
            sourceBytes: ByteArray,
            sourceByteCount: Int,
            audioFormat: Int,
            bitDepth: Int,
            outPcm16Bytes: ByteArray
        ): Int {
            val bytesPerSample = (bitDepth / 8).coerceAtLeast(1)
            val sampleCount = (sourceByteCount / bytesPerSample).coerceAtMost(outPcm16Bytes.size / 2)
            if (sampleCount <= 0) return 0

            if (audioFormat == 1 && bitDepth == 16) {
                val copyLen = sampleCount * 2
                if (sourceBytes !== outPcm16Bytes) {
                    System.arraycopy(sourceBytes, 0, outPcm16Bytes, 0, copyLen)
                }
                return copyLen
            }

            var srcOff = 0
            var dstOff = 0
            for (i in 0 until sampleCount) {
                val pcm16: Int = when {
                    audioFormat == 3 && bitDepth == 32 -> {
                        val bits = (sourceBytes[srcOff].toInt() and 0xFF) or
                            ((sourceBytes[srcOff + 1].toInt() and 0xFF) shl 8) or
                            ((sourceBytes[srcOff + 2].toInt() and 0xFF) shl 16) or
                            ((sourceBytes[srcOff + 3].toInt() and 0xFF) shl 24)
                        val f = Float.fromBits(bits)
                        if (f.isFinite()) (f.coerceIn(-1f, 1f) * 32767f).toInt() else 0
                    }
                    bitDepth == 8 -> {
                        // Unsigned 8-bit PCM [0..255] -> signed 16-bit [-32768..32512]
                        ((sourceBytes[srcOff].toInt() and 0xFF) - 128) shl 8
                    }
                    bitDepth == 24 -> {
                        // Signed 24-bit LE: take upper 16 bits (bytes 1 and 2)
                        val mid = sourceBytes[srcOff + 1].toInt() and 0xFF
                        val hi = sourceBytes[srcOff + 2].toInt()
                        (hi shl 8) or mid
                    }
                    bitDepth == 32 -> {
                        // Signed 32-bit LE: take upper 16 bits (bytes 2 and 3)
                        val b2 = sourceBytes[srcOff + 2].toInt() and 0xFF
                        val b3 = sourceBytes[srcOff + 3].toInt()
                        (b3 shl 8) or b2
                    }
                    else -> 0
                }.coerceIn(-32768, 32767)

                outPcm16Bytes[dstOff++] = (pcm16 and 0xFF).toByte()
                outPcm16Bytes[dstOff++] = ((pcm16 shr 8) and 0xFF).toByte()
                srcOff += bytesPerSample
            }
            return dstOff
        }
    }
}
