package studio.dxr.pluginstudio.audio

import studio.dxr.pluginstudio.model.AdsrParameters
import studio.dxr.pluginstudio.model.InstrumentEngineType
import studio.dxr.pluginstudio.model.MidiNoteEvent
import studio.dxr.pluginstudio.model.MidiNoteUtils
import java.util.Arrays
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Immutable atomic snapshot of the MIDI sequence & metronome settings consumed lock-free
 * by [MidiSynthPcmSource] inside the real-time audio render loop.
 */
data class MidiSequenceAudioSnapshot(
    val notes: List<MidiNoteEvent> = emptyList(),
    val bpm: Int = 120,
    val stepCount: Int = 16,
    val isLooping: Boolean = true,
    val metronomeEnabled: Boolean = false,
    val metronomeVolume: Float = 0.65f,
    val sequenceEnabled: Boolean = true
)

/**
 * Pure-Kotlin, JVM-testable Real-Time MIDI Synthesizer + Sample-Accurate Timeline Sequencer
 * implementing [PcmAudioSource].
 *
 * Architectural guarantees:
 * - Renders genuine polyphonic PCM waveforms directly from the active built-in synthesizer engine
 *   (Electric Piano, Analog Sub Bass, Nova Poly Pad, Pulse Pluck, Crystal FM Bell, WAV Sampler)
 *   plus sample-accurate Metronome clicks into pre-allocated stereo float buffers.
 * - Handles BOTH live MIDI input (Touch Keyboard, USB/BT MIDI hardware) AND timeline-synchronized
 *   sequenced MIDI notes driven directly by the shared global `transportFrame`.
 * - Runs on the single shared `AudioTrack` render thread with zero file I/O, zero heavy locks,
 *   and zero per-frame audio allocations.
 */
class MidiSynthPcmSource(
    maxBlockSizeFrames: Int = UnifiedAudioMixer.DEFAULT_MAX_BLOCK_FRAMES
) : PcmAudioSource {

    override val channelId: String = UnifiedMixerSnapshot.CHANNEL_ID_MIDI
    override val sourceType: MixerSourceType = MixerSourceType.MIDI_INSTRUMENT

    private enum class EnvelopeStage { ATTACK, DECAY, SUSTAIN, RELEASE, DONE }

    private sealed interface SynthCommand {
        data class NoteOn(val midiNote: Int, val velocity: Int, val isSequenced: Boolean = false) : SynthCommand
        data class NoteOff(val midiNote: Int, val isSequenced: Boolean = false) : SynthCommand
        data object AllNotesOff : SynthCommand
        data object ReleaseSequencedNotes : SynthCommand
        data class MetronomeClick(val accent: Boolean, val volume: Float) : SynthCommand
        data class PreviewSample(val sample: DecodedWavSample, val volume: Float) : SynthCommand
        data object StopPreview : SynthCommand
    }

    private class SynthVoice(
        val midiNote: Int,
        val velocity: Float,
        val baseFrequency: Double,
        val engineType: InstrumentEngineType,
        val adsr: AdsrParameters,
        val sample: DecodedWavSample?,
        val isSequenced: Boolean
    ) {
        var phase: Double = 0.0
        var phase2: Double = 0.0
        var sampleIndex: Double = 0.0
        var envStage: EnvelopeStage = EnvelopeStage.ATTACK
        var envLevel: Float = 0f
        var releaseStartLevel: Float = 0f
        var stageElapsedSamples: Int = 0
        var isHeld: Boolean = true
    }

    private class ClickVoice(
        val frequency: Double,
        val volume: Float,
        val totalSamples: Int
    ) {
        var elapsed: Int = 0
        var phase: Double = 0.0
    }

    private class OneShotPreview(
        val sample: DecodedWavSample,
        val volume: Float
    ) {
        var index: Double = 0.0
    }

    private data class ActiveScheduledRelease(
        val midiNote: Int,
        val releaseAtAbsoluteStep: Long
    )

    private val commandQueue = ConcurrentLinkedQueue<SynthCommand>()
    private val sequenceSnapshotRef = AtomicReference(MidiSequenceAudioSnapshot())

    @Volatile private var currentEngineType: InstrumentEngineType = InstrumentEngineType.ELECTRIC_PIANO
    @Volatile private var instrumentVolume: Float = 0.82f
    @Volatile private var instrumentPan: Float = 0f
    @Volatile private var currentAdsr: AdsrParameters = AdsrParameters(6f, 260f, 0.55f, 340f)
    @Volatile private var pitchBendSemitones: Float = 0f
    @Volatile private var modWheelAmount: Float = 0f
    @Volatile private var samplerWav: DecodedWavSample? = null
    @Volatile private var seekOrResetCounter: Long = 0L

    // Audio-thread-only DSP state (never touched from UI thread)
    private val voices = ArrayList<SynthVoice>(MAX_POLYPHONY)
    private val clickVoices = ArrayList<ClickVoice>(4)
    private var activePreview: OneShotPreview? = null
    private var vibratoPhase: Double = 0.0

    // Audio-thread-only sample-accurate sequencer state
    private val scheduledReleases = ArrayList<ActiveScheduledRelease>(32)
    private var lastTransportPlaying: Boolean = false
    private var lastProcessedAbsoluteStep: Long = -1L
    private var lastObservedSeekCounter: Long = 0L

    // Pre-allocated metronome block buffer populated during MIDI block render and consumed
    // immediately after by [metronomeSource] in the same UnifiedAudioMixer.mixBlock pass.
    private val metroBlockLeft = FloatArray(maxBlockSizeFrames)
    private val metroBlockRight = FloatArray(maxBlockSizeFrames)
    private var metroRenderedFrames: Int = 0
    private var metroActiveClicksInBlock: Int = 0

    // Lock-free telemetry published for UI (Piano Roll playhead & voice count)
    private val _activeVoiceCount = AtomicInteger(0)
    private val _currentSequencerStep = AtomicInteger(-1)

    val activeVoiceCount: Int get() = _activeVoiceCount.get()
    val currentSequencerStep: Int get() = _currentSequencerStep.get()

    /**
     * Companion [PcmAudioSource] feeding the Metronome mixer channel from the exact same
     * sample-accurate transport clock. MUST be passed in the sources list AFTER `this`.
     */
    val metronomeSource: PcmAudioSource = object : PcmAudioSource {
        override val channelId: String = UnifiedMixerSnapshot.CHANNEL_ID_METRONOME
        override val sourceType: MixerSourceType = MixerSourceType.METRONOME

        override fun renderPcmBlock(
            outLeft: FloatArray,
            outRight: FloatArray,
            frameCount: Int,
            sampleRate: Int,
            transportFrame: Long,
            isTransportPlaying: Boolean
        ): Int {
            val count = min(frameCount, metroRenderedFrames)
            if (count > 0) {
                System.arraycopy(metroBlockLeft, 0, outLeft, 0, count)
                System.arraycopy(metroBlockRight, 0, outRight, 0, count)
            }
            return metroActiveClicksInBlock
        }
    }

    // --- Thread-safe Control API (called from UI / ViewModel / MIDI Device thread) ---

    fun updateSequenceSnapshot(snapshot: MidiSequenceAudioSnapshot) {
        sequenceSnapshotRef.set(snapshot)
    }

    fun setInstrument(
        engineType: InstrumentEngineType,
        volume: Float,
        pan: Float,
        adsr: AdsrParameters
    ) {
        currentEngineType = engineType
        instrumentVolume = volume.coerceIn(0f, 1f)
        instrumentPan = pan.coerceIn(-1f, 1f)
        currentAdsr = adsr
    }

    fun setPitchBend(normalizedBend: Float) {
        pitchBendSemitones = normalizedBend.coerceIn(-1f, 1f) * 2f
    }

    fun setModWheel(normalizedMod: Float) {
        modWheelAmount = normalizedMod.coerceIn(0f, 1f)
    }

    fun loadSamplerWav(sample: DecodedWavSample?) {
        samplerWav = sample
    }

    fun noteOn(midiNote: Int, velocity: Int = 104) {
        commandQueue.offer(SynthCommand.NoteOn(midiNote.coerceIn(0, 127), velocity.coerceIn(1, 127), isSequenced = false))
    }

    fun noteOff(midiNote: Int) {
        commandQueue.offer(SynthCommand.NoteOff(midiNote.coerceIn(0, 127), isSequenced = false))
    }

    fun allNotesOff() {
        commandQueue.offer(SynthCommand.AllNotesOff)
    }

    fun triggerMetronomeClick(accent: Boolean, volume: Float) {
        commandQueue.offer(SynthCommand.MetronomeClick(accent, volume.coerceIn(0f, 1f)))
    }

    fun playWavPreview(sample: DecodedWavSample, volume: Float = 0.85f) {
        commandQueue.offer(SynthCommand.PreviewSample(sample, volume.coerceIn(0f, 1f)))
    }

    fun stopWavPreview() {
        commandQueue.offer(SynthCommand.StopPreview)
    }

    /**
     * Signals a transport seek, stop, or pause so all currently sounding sequenced MIDI notes
     * release cleanly on the next audio block with zero stuck notes.
     */
    fun notifyTransportSeekOrStop() {
        seekOrResetCounter++
        commandQueue.offer(SynthCommand.ReleaseSequencedNotes)
    }

    // --- Real-Time Audio Thread Rendering ---

    override fun renderPcmBlock(
        outLeft: FloatArray,
        outRight: FloatArray,
        frameCount: Int,
        sampleRate: Int,
        transportFrame: Long,
        isTransportPlaying: Boolean
    ): Int {
        val frames = min(frameCount, min(outLeft.size, min(outRight.size, metroBlockLeft.size)))
        if (frames <= 0) {
            metroRenderedFrames = 0
            metroActiveClicksInBlock = 0
            return 0
        }

        Arrays.fill(metroBlockLeft, 0, frames, 0f)
        Arrays.fill(metroBlockRight, 0, frames, 0f)
        metroRenderedFrames = frames

        val sr = sampleRate.coerceIn(8_000, 192_000).toDouble()
        drainCommands(sr)

        val seqSnap = sequenceSnapshotRef.get()
        val observedSeek = seekOrResetCounter
        if (observedSeek != lastObservedSeekCounter) {
            lastObservedSeekCounter = observedSeek
            releaseSequencedVoicesNow()
            lastProcessedAbsoluteStep = -1L
        }

        if (!isTransportPlaying) {
            if (lastTransportPlaying) {
                releaseSequencedVoicesNow()
                lastProcessedAbsoluteStep = -1L
                _currentSequencerStep.set(-1)
            }
            lastTransportPlaying = false
        } else {
            lastTransportPlaying = true
        }

        val safeBpm = seqSnap.bpm.coerceIn(40, 240)
        val safeStepCount = seqSnap.stepCount.coerceAtLeast(16)
        val samplesPerStep = (60.0 / safeBpm.toDouble() / 4.0) * sr

        val instVol = instrumentVolume
        val panAngle = ((instrumentPan + 1f) * 0.25f * PI).toDouble()
        val panLeft = cos(panAngle).toFloat()
        val panRight = sin(panAngle).toFloat()
        val pitchRatio = 2.0.pow(pitchBendSemitones.toDouble() / 12.0)
        val modAmt = modWheelAmount

        var peakVoicesInBlock = voices.size
        var activeClicksInBlock = clickVoices.size

        for (i in 0 until frames) {
            // 1. Sample-accurate MIDI timeline sequencer advancement
            if (isTransportPlaying && seqSnap.sequenceEnabled && samplesPerStep > 0.0) {
                val framePos = (transportFrame + i.toLong()).coerceAtLeast(0L)
                val absStep = floor(framePos.toDouble() / samplesPerStep).toLong()
                if (absStep != lastProcessedAbsoluteStep) {
                    handleSequencerStepTransition(
                        absStep = absStep,
                        seqSnap = seqSnap,
                        safeStepCount = safeStepCount,
                        sampleRate = sr
                    )
                    lastProcessedAbsoluteStep = absStep
                }
            }

            // 2. Vibrato LFO (5.6 Hz)
            vibratoPhase += (2.0 * PI * 5.6) / sr
            if (vibratoPhase > 2.0 * PI) vibratoPhase -= 2.0 * PI
            val vibMod = if (modAmt > 0.001f) {
                1.0 + sin(vibratoPhase) * (0.018 * modAmt)
            } else {
                1.0
            }

            // 3. Render active polyphonic synth / sampler voices (stereo-aware for WAV/MP3/FLAC Sampler)
            var synthMixL = 0f
            var synthMixR = 0f
            var vIdx = voices.size - 1
            while (vIdx >= 0) {
                val v = voices[vIdx]
                val env = stepAdsr(v, sr)
                if (v.envStage == EnvelopeStage.DONE) {
                    voices.removeAt(vIdx)
                } else {
                    val voiceGain = env * v.velocity * 0.34f
                    val smp = v.sample
                    if (v.engineType == InstrumentEngineType.WAV_SAMPLER && smp != null && smp.isStereo) {
                        val lArr = smp.leftSamples!!
                        val rArr = smp.rightSamples!!
                        val semiOffset = (v.midiNote - 60) + pitchBendSemitones
                        val playbackStep = 2.0.pow(semiOffset / 12.0) * (smp.sampleRate.toDouble() / sr)
                        val idx = v.sampleIndex.toInt()
                        if (idx >= lArr.size - 1) {
                            v.envStage = EnvelopeStage.DONE
                        } else {
                            val frac = (v.sampleIndex - idx).toFloat()
                            val sL = lArr[idx] + (lArr[idx + 1] - lArr[idx]) * frac
                            val sR = rArr[idx] + (rArr[idx + 1] - rArr[idx]) * frac
                            v.sampleIndex += playbackStep
                            synthMixL += sL * voiceGain
                            synthMixR += sR * voiceGain
                        }
                    } else {
                        val osc = renderVoiceSample(v, sr, pitchRatio * vibMod, modAmt)
                        val weighted = osc * voiceGain
                        synthMixL += weighted
                        synthMixR += weighted
                    }
                }
                vIdx--
            }
            if (voices.size > peakVoicesInBlock) peakVoicesInBlock = voices.size

            // 4. Optional one-shot WAV/MP3/FLAC preview on instrument channel (stereo-preserving)
            var previewL = 0f
            var previewR = 0f
            val prev = activePreview
            if (prev != null) {
                val idx = prev.index.toInt()
                val smp = prev.sample
                if (idx >= smp.monoSamples.size - 1) {
                    activePreview = null
                } else {
                    val frac = (prev.index - idx).toFloat()
                    if (smp.isStereo) {
                        val lArr = smp.leftSamples!!
                        val rArr = smp.rightSamples!!
                        previewL = (lArr[idx] + (lArr[idx + 1] - lArr[idx]) * frac) * prev.volume
                        previewR = (rArr[idx] + (rArr[idx + 1] - rArr[idx]) * frac) * prev.volume
                    } else {
                        val s0 = smp.monoSamples[idx]
                        val s1 = smp.monoSamples[idx + 1]
                        val m = (s0 + (s1 - s0) * frac) * prev.volume
                        previewL = m
                        previewR = m
                    }
                    prev.index += smp.sampleRate.toDouble() / sr
                }
            }

            outLeft[i] = synthMixL * instVol * panLeft + previewL
            outRight[i] = synthMixR * instVol * panRight + previewR

            // 5. Render sample-accurate metronome clicks into separate metronome channel buffer
            var metroSig = 0f
            var cIdx = clickVoices.size - 1
            while (cIdx >= 0) {
                val c = clickVoices[cIdx]
                if (c.elapsed >= c.totalSamples) {
                    clickVoices.removeAt(cIdx)
                } else {
                    val decay = 1f - (c.elapsed.toFloat() / c.totalSamples.toFloat())
                    metroSig += sin(c.phase).toFloat() * decay * decay * c.volume * 0.45f
                    c.phase += (2.0 * PI * c.frequency) / sr
                    c.elapsed++
                }
                cIdx--
            }
            if (clickVoices.size > activeClicksInBlock) activeClicksInBlock = clickVoices.size
            metroBlockLeft[i] = metroSig
            metroBlockRight[i] = metroSig
        }

        _activeVoiceCount.set(voices.size)
        metroActiveClicksInBlock = activeClicksInBlock
        return peakVoicesInBlock + if (activePreview != null) 1 else 0
    }

    private fun handleSequencerStepTransition(
        absStep: Long,
        seqSnap: MidiSequenceAudioSnapshot,
        safeStepCount: Int,
        sampleRate: Double
    ) {
        // Release any sequenced notes due at or before this absolute step
        var rIdx = scheduledReleases.size - 1
        while (rIdx >= 0) {
            val rel = scheduledReleases[rIdx]
            if (absStep >= rel.releaseAtAbsoluteStep) {
                releaseVoice(rel.midiNote, sequencedOnly = true)
                scheduledReleases.removeAt(rIdx)
            }
            rIdx--
        }

        if (!seqSnap.isLooping && absStep >= safeStepCount.toLong()) {
            _currentSequencerStep.set(-1)
            return
        }

        val patternStep = (absStep % safeStepCount.toLong()).toInt()
        _currentSequencerStep.set(patternStep)

        if (seqSnap.metronomeEnabled && patternStep % 4 == 0) {
            spawnMetronomeClick(accent = patternStep % 16 == 0, volume = seqSnap.metronomeVolume, sampleRate = sampleRate)
        }

        val notes = seqSnap.notes
        for (nIdx in notes.indices) {
            val ev = notes[nIdx]
            if (ev.startStep == patternStep) {
                spawnVoice(ev.midiNote, ev.velocity, isSequenced = true)
                val durSteps = ev.durationSteps.coerceAtLeast(1).toLong()
                scheduledReleases.add(
                    ActiveScheduledRelease(
                        midiNote = ev.midiNote,
                        releaseAtAbsoluteStep = absStep + durSteps
                    )
                )
            }
        }
    }

    private fun drainCommands(sampleRate: Double) {
        while (true) {
            val cmd = commandQueue.poll() ?: break
            when (cmd) {
                is SynthCommand.NoteOn -> spawnVoice(cmd.midiNote, cmd.velocity, cmd.isSequenced)
                is SynthCommand.NoteOff -> releaseVoice(cmd.midiNote, sequencedOnly = cmd.isSequenced)
                is SynthCommand.AllNotesOff -> {
                    scheduledReleases.clear()
                    for (i in voices.indices) {
                        val v = voices[i]
                        v.isHeld = false
                        v.envStage = EnvelopeStage.RELEASE
                        v.releaseStartLevel = v.envLevel
                        v.stageElapsedSamples = 0
                    }
                }
                is SynthCommand.ReleaseSequencedNotes -> releaseSequencedVoicesNow()
                is SynthCommand.MetronomeClick -> spawnMetronomeClick(cmd.accent, cmd.volume, sampleRate)
                is SynthCommand.PreviewSample -> activePreview = OneShotPreview(cmd.sample, cmd.volume)
                is SynthCommand.StopPreview -> activePreview = null
            }
        }
    }

    private fun releaseSequencedVoicesNow() {
        scheduledReleases.clear()
        for (i in voices.indices) {
            val v = voices[i]
            if (v.isSequenced && v.isHeld) {
                v.isHeld = false
                v.envStage = EnvelopeStage.RELEASE
                v.releaseStartLevel = v.envLevel
                v.stageElapsedSamples = 0
            }
        }
    }

    private fun spawnVoice(midiNote: Int, velocity: Int, isSequenced: Boolean) {
        // Re-trigger same note cleanly
        for (i in voices.indices) {
            val existing = voices[i]
            if (existing.midiNote == midiNote && existing.isHeld && existing.isSequenced == isSequenced) {
                existing.isHeld = false
                existing.envStage = EnvelopeStage.RELEASE
                existing.releaseStartLevel = existing.envLevel
                existing.stageElapsedSamples = 0
            }
        }
        if (voices.size >= MAX_POLYPHONY) {
            voices.removeAt(0)
        }
        voices.add(
            SynthVoice(
                midiNote = midiNote,
                velocity = (velocity / 127f).coerceIn(0.08f, 1f),
                baseFrequency = MidiNoteUtils.midiToFrequency(midiNote),
                engineType = currentEngineType,
                adsr = currentAdsr,
                sample = if (currentEngineType == InstrumentEngineType.WAV_SAMPLER) samplerWav else null,
                isSequenced = isSequenced
            )
        )
    }

    private fun releaseVoice(midiNote: Int, sequencedOnly: Boolean) {
        for (i in voices.indices) {
            val v = voices[i]
            if (v.midiNote == midiNote && v.isHeld && (!sequencedOnly || v.isSequenced)) {
                v.isHeld = false
                v.envStage = EnvelopeStage.RELEASE
                v.releaseStartLevel = v.envLevel
                v.stageElapsedSamples = 0
            }
        }
    }

    private fun spawnMetronomeClick(accent: Boolean, volume: Float, sampleRate: Double) {
        val freq = if (accent) 1680.0 else 1120.0
        val durSamples = (sampleRate * 0.032).toInt().coerceAtLeast(64)
        if (clickVoices.size >= 4) clickVoices.removeAt(0)
        clickVoices.add(ClickVoice(freq, volume.coerceIn(0f, 1f), durSamples))
    }

    private fun stepAdsr(v: SynthVoice, sr: Double): Float {
        val attackSamples = max(1, ((v.adsr.attackMs / 1000.0) * sr).toInt())
        val decaySamples = max(1, ((v.adsr.decayMs / 1000.0) * sr).toInt())
        val releaseSamples = max(1, ((v.adsr.releaseMs / 1000.0) * sr).toInt())
        val sustain = v.adsr.sustainLevel.coerceIn(0f, 1f)

        when (v.envStage) {
            EnvelopeStage.ATTACK -> {
                v.stageElapsedSamples++
                v.envLevel = (v.stageElapsedSamples.toFloat() / attackSamples).coerceIn(0f, 1f)
                if (v.stageElapsedSamples >= attackSamples) {
                    v.envStage = EnvelopeStage.DECAY
                    v.stageElapsedSamples = 0
                }
            }
            EnvelopeStage.DECAY -> {
                v.stageElapsedSamples++
                val progress = (v.stageElapsedSamples.toFloat() / decaySamples).coerceIn(0f, 1f)
                v.envLevel = 1f - (1f - sustain) * progress
                if (v.stageElapsedSamples >= decaySamples) {
                    v.envStage = EnvelopeStage.SUSTAIN
                    v.stageElapsedSamples = 0
                }
            }
            EnvelopeStage.SUSTAIN -> {
                v.envLevel = sustain
            }
            EnvelopeStage.RELEASE -> {
                v.stageElapsedSamples++
                val progress = (v.stageElapsedSamples.toFloat() / releaseSamples).coerceIn(0f, 1f)
                v.envLevel = v.releaseStartLevel * (1f - progress)
                if (v.stageElapsedSamples >= releaseSamples || v.envLevel <= 0.0005f) {
                    v.envLevel = 0f
                    v.envStage = EnvelopeStage.DONE
                }
            }
            EnvelopeStage.DONE -> {
                v.envLevel = 0f
            }
        }
        return v.envLevel
    }

    private fun renderVoiceSample(v: SynthVoice, sr: Double, pitchFactor: Double, modAmt: Float): Float {
        val freq = v.baseFrequency * pitchFactor
        val phaseInc = (2.0 * PI * freq) / sr
        v.phase += phaseInc
        if (v.phase > 2.0 * PI * 1000.0) v.phase -= 2.0 * PI * 1000.0

        return when (v.engineType) {
            InstrumentEngineType.ELECTRIC_PIANO -> {
                val modIdx = (0.45 + modAmt * 1.4) * min(1.0, v.envLevel.toDouble() + 0.15)
                val tine = sin(v.phase * 7.0) * modIdx
                (sin(v.phase + tine) * 0.78 + 0.25 * sin(v.phase * 2.0)).toFloat()
            }
            InstrumentEngineType.ANALOG_SUB_BASS -> {
                val sub = sin(v.phase * 0.5) * 0.65
                val saw = (2.0 * ((v.phase / (2.0 * PI)) % 1.0) - 1.0) * (0.42 + 0.35 * modAmt)
                tanh((sub + saw) * 1.35).toFloat()
            }
            InstrumentEngineType.NOVA_POLY_PAD -> {
                val detuneInc = (2.0 * PI * freq * (1.0055 + 0.004 * modAmt)) / sr
                v.phase2 += detuneInc
                if (v.phase2 > 2.0 * PI * 1000.0) v.phase2 -= 2.0 * PI * 1000.0
                val tri = (2.0 / PI) * asin(sin(v.phase * 0.5))
                (sin(v.phase) * 0.42 + sin(v.phase2) * 0.38 + tri * 0.30).toFloat()
            }
            InstrumentEngineType.PULSE_PLUCK -> {
                val duty = 0.22 + 0.25 * modAmt
                val frac = (v.phase / (2.0 * PI)) % 1.0
                val pulse = if (frac < duty) 0.72 else -0.72
                val brightness = min(1.0, v.envLevel.toDouble() * 1.4 + 0.15)
                ((pulse * brightness + sin(v.phase) * 0.45) * 0.72).toFloat()
            }
            InstrumentEngineType.CRYSTAL_FM_BELL -> {
                val modulator = sin(v.phase * 3.5) * (2.2 + 2.5 * modAmt) * v.envLevel
                (sin(v.phase + modulator) * 0.85 + 0.20 * sin(v.phase * 2.0)).toFloat()
            }
            InstrumentEngineType.WAV_SAMPLER -> {
                val sample = v.sample
                if (sample == null || sample.monoSamples.size < 2) {
                    sin(v.phase).toFloat() * 0.6f
                } else {
                    val semiOffset = (v.midiNote - 60) + pitchBendSemitones
                    val playbackStep = 2.0.pow(semiOffset / 12.0) * (sample.sampleRate.toDouble() / sr)
                    val idx = v.sampleIndex.toInt()
                    if (idx >= sample.monoSamples.size - 1) {
                        v.envStage = EnvelopeStage.DONE
                        0f
                    } else {
                        val frac = (v.sampleIndex - idx).toFloat()
                        val s0 = sample.monoSamples[idx]
                        val s1 = sample.monoSamples[idx + 1]
                        v.sampleIndex += playbackStep
                        s0 + (s1 - s0) * frac
                    }
                }
            }
        }
    }

    companion object {
        const val MAX_POLYPHONY = 16
    }
}
