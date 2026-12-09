package studio.dxr.pluginstudio.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import studio.dxr.pluginstudio.model.AdsrParameters
import studio.dxr.pluginstudio.model.AudioEngineState
import studio.dxr.pluginstudio.model.AudioEngineStatus
import studio.dxr.pluginstudio.model.InstrumentEngineType
import studio.dxr.pluginstudio.model.MidiNoteUtils
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

enum class DspFocusEvent {
    GAINED,
    LOST,
    LOST_TRANSIENT
}

/**
 * Standalone real-time stereo polyphonic DSP & WAV sample playback engine using Android AudioTrack.
 */
class DspAudioEngine(context: Context) {

    @Volatile var onFocusEvent: ((DspFocusEvent) -> Unit)? = null

    private val _engineState = MutableStateFlow(AudioEngineState())
    val engineState: StateFlow<AudioEngineState> = _engineState.asStateFlow()

    private val mixerProcessor = AudioMixerProcessor()
    private val _mixerConfig = MutableStateFlow(AudioMixerConfig())
    val mixerConfig: StateFlow<AudioMixerConfig> = _mixerConfig.asStateFlow()

    private val _mixerMeters = MutableStateFlow(MixerMeterSnapshot())
    val mixerMeters: StateFlow<MixerMeterSnapshot> = _mixerMeters.asStateFlow()

    @Volatile private var running = false
    @Volatile private var paused = false
    @Volatile private var pausedByTransientFocusLoss = false
    @Volatile private var ducked = false
    @Volatile private var sampleRate = 44100
    @Volatile private var bufferFrames = 512

    @Volatile private var masterVolume = 0.85f
    @Volatile private var instrumentVolume = 0.82f
    @Volatile private var pan = 0f // -1.0 Left .. 0.0 Center .. +1.0 Right
    @Volatile private var activeEngineType = InstrumentEngineType.ELECTRIC_PIANO
    @Volatile private var adsr = AdsrParameters()
    @Volatile private var pitchBend = 0f // -1.0 .. +1.0 (±2 semitones)
    @Volatile private var modWheel = 0f  // 0.0 .. 1.0 (CC#1 vibrato / shimmer depth)
    private var lfoPhase = 0.0

    @Volatile private var loadedSample: DecodedWavSample? = null
    @Volatile private var previewSample: DecodedWavSample? = null
    @Volatile private var previewPosition: Double = -1.0

    private val voiceLock = Any()
    private val maxVoices = 12
    private val voices = ArrayList<SynthVoice>(maxVoices)
    private val clickVoices = ArrayList<ClickVoice>(4)

    private var audioThread: Thread? = null
    private var audioTrack: AudioTrack? = null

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

    private enum class EnvStage { ATTACK, DECAY, SUSTAIN, RELEASE, DONE }

    private class SynthVoice(
        val midiNote: Int,
        val velocity: Float,
        val frequency: Double,
        val engineType: InstrumentEngineType,
        val adsr: AdsrParameters,
        val sample: DecodedWavSample?
    ) {
        var phase: Double = 0.0
        var phase2: Double = 0.0
        var sampleIndex: Double = 0.0
        var envStage: EnvStage = EnvStage.ATTACK
        var envLevel: Float = 0f
        var releaseStartLevel: Float = 0f
        var stageElapsedSamples: Int = 0
        var isHeld: Boolean = true
    }

    private class ClickVoice(
        val isAccent: Boolean,
        val volume: Float
    ) {
        var elapsedSamples: Int = 0
        var phase: Double = 0.0
    }

    @Synchronized
    fun startEngine(requestedSampleRate: Int = sampleRate, requestedBufferFrames: Int = bufferFrames) {
        sampleRate = requestedSampleRate.coerceIn(22050, 48000)
        bufferFrames = requestedBufferFrames.coerceIn(256, 2048)

        if (running && !paused) return

        val focusGranted = focusController.requestFocus()
        if (!focusGranted) {
            _engineState.update {
                it.copy(
                    status = AudioEngineStatus.FOCUS_LOST,
                    errorMessage = "Audio focus unavailable. Tap to retry."
                )
            }
            return
        }

        stopInternal(abandonFocus = false)

        var createdTrack: AudioTrack? = null
        try {
            val minBufBytes = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBufBytes == AudioTrack.ERROR || minBufBytes == AudioTrack.ERROR_BAD_VALUE) {
                focusController.abandonFocus()
                running = false
                _engineState.update {
                    it.copy(
                        status = AudioEngineStatus.ERROR,
                        errorMessage = "Unsupported AudioTrack sample rate ($sampleRate Hz)"
                    )
                }
                return
            }

            val targetBytes = max(minBufBytes, bufferFrames * 4 * 2)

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
            mixerProcessor.updateConfig(_mixerConfig.value, sampleRate)
            mixerProcessor.resetDspState()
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

            audioThread = Thread({ renderLoop(track) }, "DXR-AudioEngine").apply {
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
    }

    private fun stopInternal(abandonFocus: Boolean) {
        running = false
        val thread = audioThread
        audioThread = null
        if (thread != null && thread !== Thread.currentThread()) {
            try {
                thread.join(300)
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
        synchronized(voiceLock) {
            voices.clear()
            clickVoices.clear()
            previewPosition = -1.0
        }
        if (abandonFocus) {
            focusController.abandonFocus()
        }
    }

    fun setMasterVolume(volume: Float) {
        masterVolume = volume.coerceIn(0f, 1f)
        val updated = _mixerConfig.value.copy(masterVolume = masterVolume)
        _mixerConfig.value = updated
        mixerProcessor.updateConfig(updated, sampleRate)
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
        mixerProcessor.updateConfig(clamped, sampleRate)
        _engineState.update { it.copy(masterVolume = clamped.masterVolume) }
    }

    fun resetMixerClipIndicators() {
        mixerProcessor.resetClipIndicators()
        _mixerMeters.update {
            it.copy(
                clipLatchedLeft = false,
                clipLatchedRight = false,
                clipCount = 0,
                maxHeldDbLeft = -60f,
                maxHeldDbRight = -60f
            )
        }
    }

    fun getLoadedSamplerWav(): DecodedWavSample? = loadedSample

    fun setInstrumentParameters(
        engineType: InstrumentEngineType,
        volume: Float,
        pan: Float,
        adsrParams: AdsrParameters
    ) {
        activeEngineType = engineType
        instrumentVolume = volume.coerceIn(0f, 1f)
        this.pan = pan.coerceIn(-1f, 1f)
        adsr = adsrParams
    }

    fun setPitchBend(normalizedBend: Float) {
        pitchBend = normalizedBend.coerceIn(-1f, 1f)
    }

    fun setModWheel(normalizedMod: Float) {
        modWheel = normalizedMod.coerceIn(0f, 1f)
    }

    fun loadSamplerWav(sample: DecodedWavSample) {
        loadedSample = sample
        _engineState.update { it.copy(loadedSampleName = sample.name) }
    }

    fun previewWavSample(sample: DecodedWavSample) {
        ensureRunning()
        synchronized(voiceLock) {
            previewSample = sample
            previewPosition = 0.0
        }
    }

    fun stopWavPreview() {
        synchronized(voiceLock) {
            previewPosition = -1.0
        }
    }

    fun noteOn(midiNote: Int, velocity: Int = 100) {
        ensureRunning()
        val velNorm = (velocity.coerceIn(1, 127) / 127f)
        val freq = MidiNoteUtils.midiToFrequency(midiNote)
        val currentSample = if (activeEngineType == InstrumentEngineType.WAV_SAMPLER) loadedSample else null

        synchronized(voiceLock) {
            // Release any existing identical held note to prevent phase buildup
            voices.forEach {
                if (it.midiNote == midiNote && it.isHeld) {
                    it.isHeld = false
                    it.envStage = EnvStage.RELEASE
                    it.releaseStartLevel = it.envLevel
                    it.stageElapsedSamples = 0
                }
            }
            if (voices.size >= maxVoices) {
                voices.removeAt(0)
            }
            voices.add(
                SynthVoice(
                    midiNote = midiNote,
                    velocity = velNorm,
                    frequency = freq,
                    engineType = activeEngineType,
                    adsr = adsr,
                    sample = currentSample
                )
            )
        }
    }

    fun noteOff(midiNote: Int) {
        synchronized(voiceLock) {
            voices.forEach { voice ->
                if (voice.midiNote == midiNote && voice.isHeld) {
                    voice.isHeld = false
                    if (voice.envStage != EnvStage.DONE) {
                        voice.envStage = EnvStage.RELEASE
                        voice.releaseStartLevel = voice.envLevel
                        voice.stageElapsedSamples = 0
                    }
                }
            }
        }
    }

    fun allNotesOff() {
        synchronized(voiceLock) {
            voices.forEach { voice ->
                voice.isHeld = false
                voice.envStage = EnvStage.RELEASE
                voice.releaseStartLevel = voice.envLevel
                voice.stageElapsedSamples = 0
            }
        }
    }

    fun triggerMetronomeClick(accent: Boolean, volume: Float = 0.65f) {
        ensureRunning()
        synchronized(voiceLock) {
            if (clickVoices.size >= 4) clickVoices.removeAt(0)
            clickVoices.add(ClickVoice(isAccent = accent, volume = volume.coerceIn(0f, 1f)))
        }
    }

    private fun ensureRunning() {
        if (!running && !paused) {
            startEngine(sampleRate, bufferFrames)
        }
    }

    private fun renderLoop(track: AudioTrack) {
        val frames = bufferFrames
        val pcmOut = ShortArray(frames * 2)
        val outStereo = FloatArray(2)
        val sr = sampleRate.toDouble()
        var meterCounter = 0

        while (running) {
            val duckFactor = if (ducked) 0.25f else 1f
            val instVol = instrumentVolume

            // Constant-power instrument pan law
            val panAngle = ((pan + 1f) * 0.25f * PI).toDouble()
            val panLeft = cos(panAngle).toFloat()
            val panRight = sin(panAngle).toFloat()

            val currentBend = pitchBend
            val currentMod = modWheel
            val lfoInc = (2.0 * PI * 5.5) / sr

            var activeCount: Int

            synchronized(voiceLock) {
                activeCount = voices.size
                for (i in 0 until frames) {
                    lfoPhase += lfoInc
                    if (lfoPhase > 2.0 * PI) lfoPhase -= 2.0 * PI
                    val lfoVal = sin(lfoPhase)
                    // Pitch bend ±2 semitones + mod wheel vibrato up to ±0.45 semitones
                    val semitoneOffset = (currentBend * 2.0) + (lfoVal * currentMod * 0.45)
                    val pitchMultiplier = if (semitoneOffset == 0.0) 1.0 else Math.pow(2.0, semitoneOffset / 12.0)

                    var mix = 0f

                    // Render synth & sampler voices
                    var vIdx = voices.size - 1
                    while (vIdx >= 0) {
                        val v = voices[vIdx]
                        val env = stepAdsr(v, sr)
                        if (v.envStage == EnvStage.DONE) {
                            voices.removeAt(vIdx)
                        } else {
                            val osc = renderVoiceSample(v, sr, pitchMultiplier, currentMod)
                            mix += osc * env * v.velocity * 0.34f
                        }
                        vIdx--
                    }

                    var instL = mix * instVol * panLeft
                    var instR = mix * instVol * panRight

                    // Render one-shot WAV preview onto Instrument Bus
                    val pSample = previewSample
                    if (pSample != null && previewPosition >= 0.0) {
                        val idx = previewPosition.toInt()
                        if (idx >= pSample.monoSamples.size - 1) {
                            previewPosition = -1.0
                        } else {
                            val frac = (previewPosition - idx).toFloat()
                            val s0 = pSample.monoSamples[idx]
                            val s1 = pSample.monoSamples[idx + 1]
                            val interpolated = s0 + (s1 - s0) * frac
                            instL += interpolated * 0.8f
                            instR += interpolated * 0.8f
                            previewPosition += (pSample.sampleRate.toDouble() / sr)
                        }
                    }

                    // Render metronome clicks onto dedicated Metronome Bus
                    var metroSig = 0f
                    var cIdx = clickVoices.size - 1
                    while (cIdx >= 0) {
                        val c = clickVoices[cIdx]
                        val durationSamples = (0.032 * sr).toInt()
                        if (c.elapsedSamples >= durationSamples) {
                            clickVoices.removeAt(cIdx)
                        } else {
                            val clickFreq = if (c.isAccent) 1560.0 else 1040.0
                            c.phase += (2.0 * PI * clickFreq) / sr
                            val decay = kotlin.math.exp(-c.elapsedSamples / (0.006 * sr)).toFloat()
                            metroSig += sin(c.phase).toFloat() * decay * c.volume * 0.65f
                            c.elapsedSamples++
                        }
                        cIdx--
                    }

                    // Process stereo frame through real-time AudioMixerProcessor
                    // (Channel Gain/Fader/Balance/Mute/Solo -> Master Gain -> 3-Band EQ -> Balance -> Master Vol -> Clipping Detector)
                    mixerProcessor.processStereoFrame(
                        instLeft = instL,
                        instRight = instR,
                        metroLeft = metroSig,
                        metroRight = metroSig,
                        duckFactor = duckFactor,
                        outFrame = outStereo
                    )

                    pcmOut[i * 2] = (outStereo[0].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                    pcmOut[i * 2 + 1] = (outStereo[1].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                }
            }

            try {
                val written = track.write(pcmOut, 0, pcmOut.size, AudioTrack.WRITE_BLOCKING)
                if (written < 0) break
            } catch (_: Exception) {
                break
            }

            meterCounter++
            if (meterCounter >= 3) {
                meterCounter = 0
                val snapshot = mixerProcessor.drainMeterSnapshot()
                _mixerMeters.value = snapshot
                _engineState.update {
                    it.copy(
                        activeVoices = activeCount,
                        peakLeft = snapshot.outputPeakLeft,
                        peakRight = snapshot.outputPeakRight
                    )
                }
            }
        }
    }

    private fun stepAdsr(voice: SynthVoice, sampleRate: Double): Float {
        val attackSamples = max(1, ((voice.adsr.attackMs / 1000.0) * sampleRate).toInt())
        val decaySamples = max(1, ((voice.adsr.decayMs / 1000.0) * sampleRate).toInt())
        val releaseSamples = max(1, ((voice.adsr.releaseMs / 1000.0) * sampleRate).toInt())
        val sustain = voice.adsr.sustainLevel.coerceIn(0f, 1f)

        when (voice.envStage) {
            EnvStage.ATTACK -> {
                voice.stageElapsedSamples++
                voice.envLevel = (voice.stageElapsedSamples.toFloat() / attackSamples).coerceIn(0f, 1f)
                if (voice.stageElapsedSamples >= attackSamples) {
                    voice.envStage = EnvStage.DECAY
                    voice.stageElapsedSamples = 0
                }
            }
            EnvStage.DECAY -> {
                voice.stageElapsedSamples++
                val progress = (voice.stageElapsedSamples.toFloat() / decaySamples).coerceIn(0f, 1f)
                voice.envLevel = 1f - (1f - sustain) * progress
                if (voice.stageElapsedSamples >= decaySamples) {
                    voice.envStage = EnvStage.SUSTAIN
                    voice.stageElapsedSamples = 0
                }
            }
            EnvStage.SUSTAIN -> {
                voice.envLevel = sustain
            }
            EnvStage.RELEASE -> {
                voice.stageElapsedSamples++
                val progress = (voice.stageElapsedSamples.toFloat() / releaseSamples).coerceIn(0f, 1f)
                voice.envLevel = voice.releaseStartLevel * (1f - progress)
                if (voice.stageElapsedSamples >= releaseSamples || voice.envLevel <= 0.0005f) {
                    voice.envLevel = 0f
                    voice.envStage = EnvStage.DONE
                }
            }
            EnvStage.DONE -> {
                voice.envLevel = 0f
            }
        }
        return voice.envLevel
    }

    private fun renderVoiceSample(
        voice: SynthVoice,
        sampleRate: Double,
        pitchMultiplier: Double,
        modDepth: Float
    ): Float {
        val modulatedFreq = voice.frequency * pitchMultiplier
        val phaseInc = (2.0 * PI * modulatedFreq) / sampleRate
        voice.phase += phaseInc
        if (voice.phase > 2.0 * PI * 1000.0) voice.phase -= 2.0 * PI * 1000.0

        return when (voice.engineType) {
            InstrumentEngineType.ELECTRIC_PIANO -> {
                // Warm Rhodes-like FM tine with optional mod shimmer
                val mod = sin(voice.phase * 7.0) * (0.45 + modDepth * 0.35) * min(1.0, voice.envLevel.toDouble() + 0.15)
                val body = sin(voice.phase + mod)
                val second = 0.25 * sin(voice.phase * 2.0)
                (body * 0.78 + second).toFloat()
            }
            InstrumentEngineType.ANALOG_SUB_BASS -> {
                // Sub sine + warm soft-clipped sawtooth
                val sub = sin(voice.phase * 0.5) * 0.65
                val sawPos = ((voice.phase / (2.0 * PI)) % 1.0)
                val saw = (2.0 * sawPos - 1.0) * (0.45 + modDepth * 0.25)
                tanh((sub + saw) * 1.3).toFloat()
            }
            InstrumentEngineType.NOVA_POLY_PAD -> {
                // Detuned dual oscillator lush pad
                val detuneRatio = 1.0055 + modDepth * 0.008
                voice.phase2 += (2.0 * PI * modulatedFreq * detuneRatio) / sampleRate
                val s1 = sin(voice.phase)
                val s2 = sin(voice.phase2)
                val tri = (2.0 / PI) * kotlin.math.asin(sin(voice.phase * 0.5))
                (s1 * 0.42 + s2 * 0.38 + tri * 0.30).toFloat()
            }
            InstrumentEngineType.PULSE_PLUCK -> {
                val p = ((voice.phase / (2.0 * PI)) % 1.0)
                val duty = (0.32 + modDepth * 0.16).coerceIn(0.15, 0.48)
                val pulse = if (p < duty) 0.7 else -0.7
                val warm = sin(voice.phase) * 0.45
                val bright = (pulse * voice.envLevel + warm).toFloat()
                bright * 0.75f
            }
            InstrumentEngineType.CRYSTAL_FM_BELL -> {
                val modIndex = (2.4 + modDepth * 1.4) * voice.envLevel
                val modulator = sin(voice.phase * 3.5) * modIndex
                (sin(voice.phase + modulator) * 0.85 + 0.2 * sin(voice.phase * 2.0)).toFloat()
            }
            InstrumentEngineType.WAV_SAMPLER -> {
                val sample = voice.sample
                if (sample == null || sample.monoSamples.size < 2) {
                    // Fallback sine if no WAV is loaded yet
                    sin(voice.phase).toFloat() * 0.6f
                } else {
                    val pitchRatio = Math.pow(2.0, (voice.midiNote - 60) / 12.0) * pitchMultiplier
                    val step = pitchRatio * (sample.sampleRate.toDouble() / sampleRate)
                    val idx = voice.sampleIndex.toInt()
                    if (idx >= sample.monoSamples.size - 1) {
                        voice.envStage = EnvStage.DONE
                        0f
                    } else {
                        val frac = (voice.sampleIndex - idx).toFloat()
                        val s0 = sample.monoSamples[idx]
                        val s1 = sample.monoSamples[idx + 1]
                        voice.sampleIndex += step
                        s0 + (s1 - s0) * frac
                    }
                }
            }
        }
    }
}
