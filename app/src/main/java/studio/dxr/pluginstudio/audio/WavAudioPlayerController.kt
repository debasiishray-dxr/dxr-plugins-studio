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
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
    val errorMessage: String? = null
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
    val sampleRate: Int,
    val channels: Int,
    val bitDepth: Int,
    val dataOffsetBytes: Long,
    val dataSizeBytes: Long,
    val bytesPerFrame: Int,
    val totalFrames: Long,
    val durationMs: Long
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

    fun play(uriString: String, displayName: String) {
        controllerScope.launch {
            commandMutex.withLock {
                startPlaybackInternal(uriString, displayName)
            }
        }
    }

    fun pause(reason: String? = null) {
        controllerScope.launch {
            commandMutex.withLock {
                val track = synchronized(trackLock) { audioTrack } ?: return@withLock
                if (track.state != AudioTrack.STATE_INITIALIZED) return@withLock
                try {
                    isPausedFlag = true
                    track.pause()
                    unregisterNoisyReceiver()
                    val headFrames = readUnsignedPlaybackHeadFrames(track)
                    val current = _playbackState.value
                    val posMs = framesToMs(headFrames, current.sampleRate).coerceAtMost(current.durationMs)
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

                if (track != null &&
                    track.state == AudioTrack.STATE_INITIALIZED &&
                    track.playState == AudioTrack.PLAYSTATE_PAUSED &&
                    activePlaybackJob?.isActive == true
                ) {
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
                        track.play()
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
                    val uri = currentUri
                    val name = currentTrackName
                    if (uri != null && name != null &&
                        state.status in setOf(WavPlaybackStatus.STOPPED, WavPlaybackStatus.COMPLETED, WavPlaybackStatus.ERROR)
                    ) {
                        startPlaybackInternal(uri, name)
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
        controllerScope.launch {
            commandMutex.withLock {
                stopAndReleaseTrackLocked()
                focusController.abandonFocus()
                pausedByFocusLoss = false
                isPausedFlag = false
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

    private suspend fun startPlaybackInternal(uriString: String, displayName: String) {
        stopAndReleaseTrackLocked()

        currentUri = uriString
        currentTrackName = displayName
        isPausedFlag = false
        pausedByFocusLoss = false

        _playbackState.update {
            it.copy(
                status = WavPlaybackStatus.LOADING,
                trackName = displayName,
                uriString = uriString,
                positionMs = 0L,
                durationMs = 0L,
                sampleRate = 0,
                channels = 0,
                bitDepth = 0,
                statusNote = null,
                errorMessage = null
            )
        }

        // Step 1: Parse and strictly validate 16-bit PCM Mono/Stereo WAV header
        val headerResult = runCatching {
            openStream(uriString).use { stream ->
                parseAndValidatePcm16Header(stream)
            }
        }

        val header = headerResult.getOrElse { err ->
            emitError(err.message ?: "Unsupported or unreadable WAV file.")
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

        val bufferSizeBytes = max(minBufferBytes * 2, header.bytesPerFrame * 2048)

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
        _playbackState.update {
            it.copy(
                status = mapPlayState(initialPlayState),
                trackName = displayName,
                uriString = uriString,
                sampleRate = header.sampleRate,
                channels = header.channels,
                bitDepth = header.bitDepth,
                positionMs = 0L,
                durationMs = header.durationMs,
                volume = playerVolume,
                isDucked = isDucked,
                audioTrackPlayState = initialPlayState,
                statusNote = null,
                errorMessage = null
            )
        }

        // Launch real AudioTrack hardware playback head monitor
        progressMonitorJob = controllerScope.launch {
            while (isActive) {
                val activeTrack = synchronized(trackLock) { audioTrack } ?: break
                if (activeTrack !== track || activeTrack.state != AudioTrack.STATE_INITIALIZED) break

                val playState = activeTrack.playState
                val playedFrames = readUnsignedPlaybackHeadFrames(activeTrack)
                val posMs = framesToMs(playedFrames, header.sampleRate).coerceAtMost(header.durationMs)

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

        // Launch streaming PCM writer on Dispatchers.IO
        activePlaybackJob = controllerScope.launch {
            try {
                openStream(uriString).use { input ->
                    skipExact(input, header.dataOffsetBytes)
                    val chunkBytes = ByteArray(max(4096, header.bytesPerFrame * 1024))
                    var remainingData = header.dataSizeBytes

                    while (isActive && remainingData > 0L) {
                        while (isActive && isPausedFlag) {
                            delay(25L)
                        }
                        if (!isActive) break

                        val maxRead = min(chunkBytes.size.toLong(), remainingData).toInt()
                        // Align reads to frame boundary
                        val alignedMaxRead = (maxRead / header.bytesPerFrame) * header.bytesPerFrame
                        if (alignedMaxRead <= 0) break

                        val bytesRead = readAligned(input, chunkBytes, alignedMaxRead, header.bytesPerFrame)
                        if (bytesRead <= 0) break

                        var offset = 0
                        while (isActive && offset < bytesRead) {
                            while (isActive && isPausedFlag) {
                                delay(25L)
                            }
                            if (!isActive) break

                            val activeTrack = synchronized(trackLock) { audioTrack }
                            if (activeTrack == null || activeTrack !== track) break

                            val written = activeTrack.write(
                                chunkBytes,
                                offset,
                                bytesRead - offset,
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

                // Drain remaining frames currently buffered inside AudioTrack hardware queue
                if (isActive) {
                    val activeTrack = synchronized(trackLock) { audioTrack }
                    if (activeTrack != null && activeTrack === track && activeTrack.state == AudioTrack.STATE_INITIALIZED) {
                        // Wait while hardware finishes playing remaining buffered frames
                        var stallTicks = 0
                        var lastHead = -1L
                        while (isActive) {
                            while (isActive && isPausedFlag) {
                                delay(25L)
                            }
                            if (!isActive) break

                            val head = readUnsignedPlaybackHeadFrames(activeTrack)
                            if (head >= header.totalFrames) break
                            if (head == lastHead) {
                                stallTicks++
                                if (stallTicks >= 12) break
                            } else {
                                stallTicks = 0
                                lastHead = head
                            }
                            delay(25L)
                        }

                        if (isActive) {
                            commandMutex.withLock {
                                if (synchronized(trackLock) { audioTrack } === track) {
                                    progressMonitorJob?.cancel()
                                    progressMonitorJob = null
                                    unregisterNoisyReceiver()
                                    synchronized(trackLock) {
                                        releaseTrackUnsafe(audioTrack)
                                        audioTrack = null
                                    }
                                    focusController.abandonFocus()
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
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                // Normal cancellation from stop() or switching tracks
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

    private fun stopAndReleaseTrackLocked() {
        activePlaybackJob?.cancel()
        activePlaybackJob = null
        progressMonitorJob?.cancel()
        progressMonitorJob = null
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
                    audioFormat = bb.short.toInt() and 0xFFFF
                    channels = bb.short.toInt() and 0xFFFF
                    sampleRate = bb.int
                    bb.int // byteRate
                    bb.short // blockAlign
                    bitDepth = bb.short.toInt() and 0xFFFF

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
        if (audioFormat != 1) {
            error("Unsupported WAV codec (format tag $audioFormat). Only uncompressed 16-bit PCM WAV is supported.")
        }
        if (bitDepth != 16) {
            error("Unsupported WAV bit depth (${bitDepth}-bit). Currently only 16-bit PCM WAV files are supported.")
        }
        if (channels != 1 && channels != 2) {
            error("Unsupported channel layout (${channels}ch). Only Mono (1ch) and Stereo (2ch) WAV files are supported.")
        }
        if (sampleRate < 8000 || sampleRate > 192000) {
            error("Unsupported WAV sample rate ($sampleRate Hz).")
        }

        val bytesPerFrame = channels * 2 // 16-bit = 2 bytes per sample
        val totalFrames = dataSize / bytesPerFrame
        if (totalFrames <= 0L) {
            error("WAV file contains no audio frames.")
        }
        val durationMs = framesToMs(totalFrames, sampleRate)

        return ValidatedPcm16WavHeader(
            sampleRate = sampleRate,
            channels = channels,
            bitDepth = bitDepth,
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
}
