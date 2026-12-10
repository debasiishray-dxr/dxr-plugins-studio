package studio.dxr.pluginstudio.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import studio.dxr.pluginstudio.arrangement.UnifiedTransportBridge
import studio.dxr.pluginstudio.model.AdsrParameters
import studio.dxr.pluginstudio.model.AudioEngineState
import studio.dxr.pluginstudio.model.AudioEngineStatus
import studio.dxr.pluginstudio.model.InstrumentEngineType
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min

enum class DspFocusEvent {
    GAINED,
    LOST,
    LOST_TRANSIENT
}

/**
 * Phase 4.1 Unified Real-Time Stereo Audio Engine using ONE shared Android [AudioTrack].
 *
 * Combines:
 * - Real-time polyphonic MIDI synthesizer + WAV sampler + sample-accurate MIDI sequencer
 *   ([MidiSynthPcmSource])
 * - Sample-accurate Metronome click bus
 * - Multi-track Arrangement WAV clips streamed off-thread via [UnifiedTransportBridge]
 *
 * All sources render pure float PCM blocks into [UnifiedAudioMixer] (per-channel smoothed gain,
 * stereo pan, unified mute/solo, 3-band RBJ Parametric EQ, clipping detector, headroom soft limiter)
 * and output through ONE synchronized stereo 16-bit PCM [AudioTrack].
 */
class DspAudioEngine(context: Context) {

    @Volatile var onFocusEvent: ((DspFocusEvent) -> Unit)? = null
    @Volatile var onSequencerStepUpdated: ((Int) -> Unit)? = null

    private val _engineState = MutableStateFlow(AudioEngineState())
    val engineState: StateFlow<AudioEngineState> = _engineState.asStateFlow()

    private val unifiedMixer = UnifiedAudioMixer(maxBlockSizeFrames = UnifiedAudioMixer.DEFAULT_MAX_BLOCK_FRAMES)
    val midiSynthSource = MidiSynthPcmSource(maxBlockSizeFrames = UnifiedAudioMixer.DEFAULT_MAX_BLOCK_FRAMES)

    private val _mixerConfig = MutableStateFlow(AudioMixerConfig())
    val mixerConfig: StateFlow<AudioMixerConfig> = _mixerConfig.asStateFlow()

    private val _mixerRoutingState = MutableStateFlow(MixerRoutingState())
    val mixerRoutingState: StateFlow<MixerRoutingState> = _mixerRoutingState.asStateFlow()

    private val audioTrackChannelsRef = AtomicReference<List<UnifiedMixerChannel>>(emptyList())

    private val _unifiedMixerSnapshot = MutableStateFlow(UnifiedMixerSnapshot())
    val unifiedMixerSnapshot: StateFlow<UnifiedMixerSnapshot> = _unifiedMixerSnapshot.asStateFlow()

    private val _mixerMeters = MutableStateFlow(MixerMeterSnapshot())
    val mixerMeters: StateFlow<MixerMeterSnapshot> = _mixerMeters.asStateFlow()

    private val _unifiedMixerMeters = MutableStateFlow(UnifiedMixerMeterSnapshot())
    val unifiedMixerMeters: StateFlow<UnifiedMixerMeterSnapshot> = _unifiedMixerMeters.asStateFlow()

    @Volatile private var transportBridge: UnifiedTransportBridge? = null
    @Volatile private var running = false
    @Volatile private var paused = false
    @Volatile private var pausedByTransientFocusLoss = false
    @Volatile private var ducked = false
    @Volatile private var sampleRate = 44100
    @Volatile private var bufferFrames = 512
    @Volatile private var masterVolume = 0.85f
    @Volatile private var loadedSample: DecodedWavSample? = null

    private var audioThread: Thread? = null
    @Volatile private var audioTrack: AudioTrack? = null

    private val focusController = AudioFocusController(
        context = context.applicationContext,
        onFocusGained = {
            ducked = false
            if (pausedByTransientFocusLoss) {
                pausedByTransientFocusLoss = false
                resumeEngine()
            }
            onFocusEvent?.invoke(DspFocusEvent.GAINED)
        },
        onFocusLost = {
            pausedByTransientFocusLoss = false
            pauseForFocusLoss(transient = false)
            onFocusEvent?.invoke(DspFocusEvent.LOST)
        },
        onFocusLostTransient = {
            if (running) {
                pausedByTransientFocusLoss = true
            }
            pauseForFocusLoss(transient = true)
            onFocusEvent?.invoke(DspFocusEvent.LOST_TRANSIENT)
        },
        onDuckChanged = { isDucked ->
            ducked = isDucked
        }
    )

    /**
     * Attaches the Arrangement transport & off-thread WAV feeder bridge to this single shared
     * `AudioTrack` render thread.
     */
    fun attachTransportBridge(bridge: UnifiedTransportBridge) {
        transportBridge = bridge
        bridge.onAudioOutputSampleRateChanged(sampleRate)
    }

    /**
     * Synchronizes dynamic Arrangement audio tracks (volume, gain dB, pan, mute, solo) into the
     * live [UnifiedAudioMixer] atomically without restarting playback.
     */
    fun updateArrangementTrackChannels(trackChannels: List<UnifiedMixerChannel>) {
        audioTrackChannelsRef.set(trackChannels)
        publishUnifiedMixerSnapshot()
    }

    /**
     * Publishes the latest MIDI sequence (notes, BPM, step count, loop, metronome) lock-free to
     * the sample-accurate audio-thread MIDI sequencer.
     */
    fun updateMidiSequenceSnapshot(snapshot: MidiSequenceAudioSnapshot) {
        midiSynthSource.updateSequenceSnapshot(snapshot)
    }

    fun notifyTransportSeekOrStop() {
        midiSynthSource.notifyTransportSeekOrStop()
    }

    fun flushOutputBuffer() {
        val track = audioTrack ?: return
        runCatching {
            if (track.state == AudioTrack.STATE_INITIALIZED && track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.pause()
                track.flush()
                track.play()
            }
        }
    }

    @Synchronized
    fun startEngine(requestedSampleRate: Int = 44100, requestedBufferFrames: Int = 512) {
        if (running) return

        val clampedRate = requestedSampleRate.coerceIn(22050, 48000)
        val clampedBuf = requestedBufferFrames.coerceIn(256, UnifiedAudioMixer.DEFAULT_MAX_BLOCK_FRAMES)
        sampleRate = clampedRate
        bufferFrames = clampedBuf

        // Ensure Arrangement WAV resampler matches the active shared AudioTrack sample rate
        transportBridge?.onAudioOutputSampleRateChanged(sampleRate)

        val focusGranted = focusController.requestFocus()
        if (!focusGranted) {
            _engineState.update {
                it.copy(
                    status = AudioEngineStatus.FOCUS_LOST,
                    errorMessage = "Audio focus denied by Android system"
                )
            }
            return
        }

        var createdTrack: AudioTrack? = null
        try {
            val minBytes = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBytes <= 0) {
                focusController.abandonFocus()
                _engineState.update {
                    it.copy(
                        status = AudioEngineStatus.ERROR,
                        errorMessage = "Unsupported audio format ($sampleRate Hz stereo PCM16)"
                    )
                }
                return
            }

            // 4 bytes per stereo 16-bit frame; keep hardware buffer >= 2x block size for glitch-free mix
            val targetBytes = max(minBytes, bufferFrames * 4 * 3)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(targetBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
            createdTrack = track

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                runCatching { track.release() }
                focusController.abandonFocus()
                running = false
                _engineState.update {
                    it.copy(
                        status = AudioEngineStatus.ERROR,
                        errorMessage = "Android AudioTrack failed to initialize"
                    )
                }
                return
            }

            track.play()
            audioTrack = track
            running = true
            paused = false

            val actualLatencyMs = (bufferFrames.toFloat() / sampleRate.toFloat()) * 1000f
            publishUnifiedMixerSnapshot()
            unifiedMixer.resetSmoothers()

            _engineState.update {
                it.copy(
                    status = AudioEngineStatus.RUNNING,
                    sampleRate = sampleRate,
                    bufferFrames = bufferFrames,
                    estimatedLatencyMs = actualLatencyMs,
                    masterVolume = masterVolume,
                    errorMessage = null
                )
            }

            audioThread = Thread({ renderLoop(track) }, "DXR-Unified-AudioEngine").apply {
                priority = Thread.MAX_PRIORITY
                start()
            }
        } catch (e: Exception) {
            runCatching { createdTrack?.release() }
            audioTrack = null
            focusController.abandonFocus()
            running = false
            _engineState.update {
                it.copy(
                    status = AudioEngineStatus.ERROR,
                    errorMessage = e.message ?: "Failed to initialize Android AudioTrack"
                )
            }
        }
    }

    @Synchronized
    fun pauseEngine() {
        paused = true
        pausedByTransientFocusLoss = false
        stopInternal(abandonFocus = true)
        _engineState.update {
            it.copy(
                status = AudioEngineStatus.PAUSED,
                activeVoices = 0,
                peakLeft = 0f,
                peakRight = 0f
            )
        }
        clearLiveMeters()
    }

    @Synchronized
    private fun pauseForFocusLoss(transient: Boolean) {
        paused = true
        if (!transient) {
            pausedByTransientFocusLoss = false
        }
        stopInternal(abandonFocus = false)
        _engineState.update {
            it.copy(
                status = AudioEngineStatus.FOCUS_LOST,
                activeVoices = 0,
                peakLeft = 0f,
                peakRight = 0f
            )
        }
        clearLiveMeters()
    }

    @Synchronized
    fun resumeEngine() {
        pausedByTransientFocusLoss = false
        if (!running) {
            startEngine(sampleRate, bufferFrames)
        }
    }

    @Synchronized
    fun restartEngine(newSampleRate: Int, newBufferFrames: Int) {
        stopInternal(abandonFocus = false)
        startEngine(newSampleRate, newBufferFrames)
    }

    @Synchronized
    fun release() {
        stopInternal(abandonFocus = true)
        _engineState.update {
            it.copy(status = AudioEngineStatus.STANDBY, activeVoices = 0, peakLeft = 0f, peakRight = 0f)
        }
        clearLiveMeters()
    }

    private fun clearLiveMeters() {
        _mixerMeters.update {
            it.copy(
                inputPeakLeft = 0f,
                inputPeakRight = 0f,
                outputPeakLeft = 0f,
                outputPeakRight = 0f,
                instrumentPeak = 0f,
                metronomePeak = 0f,
                inputDbLeft = -60f,
                inputDbRight = -60f,
                outputDbLeft = -60f,
                outputDbRight = -60f
            )
        }
        _unifiedMixerMeters.update { snap ->
            snap.copy(
                masterMeters = _mixerMeters.value,
                channelMeters = snap.channelMeters.mapValues { (_, m) ->
                    m.copy(peakLeft = 0f, peakRight = 0f, peakDb = -60f)
                },
                busMeters = snap.busMeters.mapValues { (_, m) ->
                    m.copy(peakLeft = 0f, peakRight = 0f, peakDb = -60f)
                }
            )
        }
    }

    private fun stopInternal(abandonFocus: Boolean) {
        running = false
        midiSynthSource.allNotesOff()
        val thread = audioThread
        audioThread = null
        if (thread != null && thread !== Thread.currentThread()) {
            try {
                thread.join(350)
            } catch (_: InterruptedException) {
            }
        }
        audioTrack?.let { track ->
            try {
                track.pause()
                track.flush()
                track.release()
            } catch (_: Exception) {
            }
        }
        audioTrack = null
        if (abandonFocus) {
            focusController.abandonFocus()
        }
    }

    fun setMasterVolume(volume: Float) {
        masterVolume = volume.coerceIn(0f, 1f)
        val updated = _mixerConfig.value.copy(masterVolume = masterVolume)
        _mixerConfig.value = updated
        publishUnifiedMixerSnapshot()
        _engineState.update { it.copy(masterVolume = masterVolume) }
    }

    fun updateMixerConfig(transform: (AudioMixerConfig) -> AudioMixerConfig) {
        val next = transform(_mixerConfig.value)
        val clamped = next.copy(
            masterVolume = next.masterVolume.coerceIn(0f, 1f),
            masterGainDb = next.masterGainDb.coerceIn(-18f, 18f),
            masterBalance = next.masterBalance.coerceIn(-1f, 1f),
            instrumentChannel = next.instrumentChannel.copy(
                volume = next.instrumentChannel.volume.coerceIn(0f, 1f),
                gainDb = next.instrumentChannel.gainDb.coerceIn(-24f, 12f),
                balance = next.instrumentChannel.balance.coerceIn(-1f, 1f)
            ),
            metronomeChannel = next.metronomeChannel.copy(
                volume = next.metronomeChannel.volume.coerceIn(0f, 1f),
                gainDb = next.metronomeChannel.gainDb.coerceIn(-24f, 12f),
                balance = next.metronomeChannel.balance.coerceIn(-1f, 1f)
            )
        )
        masterVolume = clamped.masterVolume
        _mixerConfig.value = clamped
        publishUnifiedMixerSnapshot()
        _engineState.update { it.copy(masterVolume = clamped.masterVolume) }
    }

    fun resetMixerClipIndicators() {
        unifiedMixer.resetClipIndicators()
        _mixerMeters.update {
            it.copy(
                clipLatchedLeft = false,
                clipLatchedRight = false,
                clipCount = 0,
                maxHeldDbLeft = -60f,
                maxHeldDbRight = -60f
            )
        }
        _unifiedMixerMeters.update { it.copy(masterMeters = _mixerMeters.value) }
    }

    /**
     * Atomically updates the Sub-Bus / Auxiliary Send routing graph and publishes the newly
     * compiled acyclic [CompiledRoutingPlan] into [UnifiedAudioMixer] without restarting playback.
     */
    fun updateRoutingState(transform: (MixerRoutingState) -> MixerRoutingState) {
        val next = transform(_mixerRoutingState.value)
        setRoutingState(next)
    }

    fun setRoutingState(newState: MixerRoutingState) {
        val safeBuses = MixerRoutingGraph.sanitizeBuses(newState.buses)
        val validAuxIds = safeBuses.filter { it.type == MixerBusType.AUX_BUS }.map { it.id }.toSet()
        val seenPairs = HashSet<String>(newState.auxSends.size)
        val safeSends = newState.auxSends.mapNotNull { send ->
            if (send.targetAuxBusId !in validAuxIds) return@mapNotNull null
            if (!seenPairs.add("${send.sourceChannelId}|${send.targetAuxBusId}")) return@mapNotNull null
            send.copy(level = send.level.coerceIn(0f, 1.5f))
        }
        _mixerRoutingState.value = MixerRoutingState(buses = safeBuses, auxSends = safeSends)
        publishUnifiedMixerSnapshot()
    }

    private fun publishUnifiedMixerSnapshot() {
        val snap = UnifiedMixerSnapshot.fromLegacyAndTracks(
            legacy = _mixerConfig.value,
            audioTracks = audioTrackChannelsRef.get(),
            routing = _mixerRoutingState.value
        )
        _unifiedMixerSnapshot.value = snap
        unifiedMixer.updateSnapshot(snap, sampleRate)
    }

    fun getLoadedSamplerWav(): DecodedWavSample? = loadedSample

    fun setInstrumentParameters(
        engineType: InstrumentEngineType,
        volume: Float,
        pan: Float,
        adsrParams: AdsrParameters
    ) {
        midiSynthSource.setInstrument(engineType, volume, pan, adsrParams)
    }

    fun setPitchBend(normalizedBend: Float) {
        midiSynthSource.setPitchBend(normalizedBend)
    }

    fun setModWheel(normalizedMod: Float) {
        midiSynthSource.setModWheel(normalizedMod)
    }

    fun loadSamplerWav(sample: DecodedWavSample) {
        loadedSample = sample
        midiSynthSource.loadSamplerWav(sample)
        _engineState.update { it.copy(loadedSampleName = sample.name) }
    }

    fun previewWavSample(sample: DecodedWavSample) {
        ensureRunning()
        midiSynthSource.playWavPreview(sample, volume = 0.85f)
    }

    fun stopWavPreview() {
        midiSynthSource.stopWavPreview()
    }

    fun noteOn(midiNote: Int, velocity: Int = 100) {
        ensureRunning()
        midiSynthSource.noteOn(midiNote, velocity)
    }

    fun noteOff(midiNote: Int) {
        midiSynthSource.noteOff(midiNote)
    }

    fun allNotesOff() {
        midiSynthSource.allNotesOff()
    }

    fun triggerMetronomeClick(accent: Boolean, volume: Float = 0.65f) {
        ensureRunning()
        midiSynthSource.triggerMetronomeClick(accent, volume)
    }

    private fun ensureRunning() {
        if (!running && !paused) {
            startEngine(sampleRate, bufferFrames)
        }
    }

    private fun renderLoop(track: AudioTrack) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        } catch (_: Throwable) {
            // Safe fallback
        }

        val blockFrames = bufferFrames.coerceIn(256, UnifiedAudioMixer.DEFAULT_MAX_BLOCK_FRAMES)
        val pcmOut = ShortArray(blockFrames * 2)
        val reusableSources = ArrayList<PcmAudioSource>(32)
        var lastUiPublishNs = 0L
        var lastPublishedStep = -2

        while (running) {
            val bridge = transportBridge
            val isPlaying = bridge?.isTransportPlaying == true
            val currentFrame = bridge?.currentTransportFrame ?: 0L
            val currentEpoch = bridge?.currentSeekEpoch ?: 0L
            val totalFrames = bridge?.totalDurationFrames ?: Long.MAX_VALUE

            val framesToRender = if (isPlaying && totalFrames > 0L) {
                val remaining = (totalFrames - currentFrame).coerceAtLeast(0L)
                if (remaining == 0L) blockFrames else min(blockFrames.toLong(), remaining).toInt()
            } else {
                blockFrames
            }

            // Assemble zero-allocation source list for this block:
            // [MIDI Synth/Sequencer, Metronome, ...Arrangement Audio Tracks]
            reusableSources.clear()
            reusableSources.add(midiSynthSource)
            reusableSources.add(midiSynthSource.metronomeSource)
            if (bridge != null) {
                val trackSources = bridge.getTrackPcmSources()
                for (tIdx in trackSources.indices) {
                    reusableSources.add(trackSources[tIdx])
                }
            }

            val duckFactor = if (ducked) 0.25f else 1f
            val summary = unifiedMixer.mixBlock(
                sources = reusableSources,
                frameCount = framesToRender,
                sampleRate = sampleRate,
                transportFrame = currentFrame,
                isTransportPlaying = isPlaying,
                duckFactor = duckFactor,
                outPcm16Interleaved = pcmOut
            )

            // Write interleaved stereo 16-bit PCM to the ONE shared AudioTrack
            val samplesToWrite = framesToRender * 2
            var written = 0
            while (written < samplesToWrite && running) {
                val res = try {
                    track.write(pcmOut, written, samplesToWrite - written, AudioTrack.WRITE_BLOCKING)
                } catch (_: Exception) {
                    -1
                }
                if (res < 0) {
                    break
                }
                written += res
            }

            if (!running) break

            // Advance unified transport clock sample-accurately
            if (isPlaying && bridge != null) {
                val activeWavClips = (summary.activeSourceCount - midiSynthSource.activeVoiceCount).coerceAtLeast(0)
                val masterPeak = max(summary.masterPeakLeft, summary.masterPeakRight)
                bridge.onAudioBlockRendered(
                    renderedStartFrame = currentFrame,
                    framesRendered = framesToRender,
                    renderedEpoch = currentEpoch,
                    activeAudioClips = activeWavClips,
                    masterPeakLevel = masterPeak
                )
            }

            // Publish meters & sequencer step to UI at throttled ~30 Hz cadence (never blocks audio math)
            val nowNs = System.nanoTime()
            if (nowNs - lastUiPublishNs >= UI_PUBLISH_INTERVAL_NS) {
                lastUiPublishNs = nowNs
                val drained = unifiedMixer.drainMeterSnapshot()
                _unifiedMixerMeters.value = drained
                _mixerMeters.value = drained.masterMeters
                _engineState.update {
                    it.copy(
                        activeVoices = midiSynthSource.activeVoiceCount,
                        peakLeft = drained.masterMeters.outputPeakLeft,
                        peakRight = drained.masterMeters.outputPeakRight
                    )
                }
                val step = if (isPlaying) midiSynthSource.currentSequencerStep else -1
                if (step != lastPublishedStep) {
                    lastPublishedStep = step
                    onSequencerStepUpdated?.invoke(step)
                }
            }
        }
    }

    companion object {
        private const val UI_PUBLISH_INTERVAL_NS = 33_000_000L // ~30 fps
    }
}
