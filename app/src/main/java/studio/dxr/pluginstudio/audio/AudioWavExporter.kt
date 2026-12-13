package studio.dxr.pluginstudio.audio

import android.content.Context
import studio.dxr.pluginstudio.audio.decoder.DxrSharedAudioDecoder
import studio.dxr.pluginstudio.autotune.decoder.DxrPcmAudioDecoder
import studio.dxr.pluginstudio.model.AdsrParameters
import studio.dxr.pluginstudio.model.InstrumentEngineType
import studio.dxr.pluginstudio.model.MidiNoteEvent
import studio.dxr.pluginstudio.model.MidiNoteUtils
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tanh

data class WavExportReport(
    val sourceLabel: String,
    val sampleRate: Int,
    val durationMs: Long,
    val bytesWritten: Long,
    val peakDb: Float,
    val clippedSamples: Int
)

/**
 * Pure-Kotlin offline stereo WAV renderer & exporter.
 * Runs supported audio sources (Active MIDI Sequence + Built-in Instrument OR Supported PCM WAV File)
 * through a snapshot of the live AudioMixerProcessor (Gain, 3-Band EQ, Stereo Balance, Master Volume, Mute/Solo)
 * and writes a standard 16-bit PCM Stereo RIFF/WAVE file to the destination OutputStream.
 */
object AudioWavExporter {

    private enum class OfflineEnvStage { ATTACK, DECAY, SUSTAIN, RELEASE, DONE }

    private class OfflineVoice(
        val midiNote: Int,
        val velocity: Float,
        val frequency: Double,
        val engineType: InstrumentEngineType,
        val adsr: AdsrParameters,
        val sample: DecodedWavSample?,
        val releaseAtSample: Int
    ) {
        var phase: Double = 0.0
        var phase2: Double = 0.0
        var sampleIndex: Double = 0.0
        var envStage: OfflineEnvStage = OfflineEnvStage.ATTACK
        var envLevel: Float = 0f
        var releaseStartLevel: Float = 0f
        var stageElapsedSamples: Int = 0
        var isHeld: Boolean = true
    }

    /**
     * Offline-renders the active MIDI sequence through the selected instrument and current Audio Mixer DSP,
     * writing a genuine 16-bit PCM Stereo WAV file.
     */
    fun exportMidiSequenceWav(
        outputStream: OutputStream,
        notes: List<MidiNoteEvent>,
        bpm: Int,
        stepCount: Int,
        engineType: InstrumentEngineType,
        instrumentVolume: Float,
        instrumentPan: Float,
        adsr: AdsrParameters,
        samplerWav: DecodedWavSample?,
        mixerConfig: AudioMixerConfig,
        sampleRate: Int = 44100,
        sourceLabel: String = "MIDI Sequence"
    ): Result<WavExportReport> = runCatching {
        if (notes.isEmpty()) {
            error("No MIDI notes in the current sequence to export.")
        }
        val sr = sampleRate.coerceIn(22050, 48000)
        val stepDurationSec = 60.0 / bpm.coerceIn(40, 240) / 4.0
        val samplesPerStep = max(1, (stepDurationSec * sr).toInt())
        val releaseTailSamples = ((adsr.releaseMs / 1000.0 + 0.35) * sr).toInt().coerceIn(sr / 4, sr * 3)
        val totalFrames = (stepCount.coerceAtLeast(16) * samplesPerStep) + releaseTailSamples

        val noteStarts = notes.groupBy { it.startStep.coerceIn(0, stepCount - 1) * samplesPerStep }

        val mixer = AudioMixerProcessor().apply { updateConfig(mixerConfig, sr) }
        val panAngle = ((instrumentPan.coerceIn(-1f, 1f) + 1f) * 0.25f * PI).toDouble()
        val panLeft = cos(panAngle).toFloat()
        val panRight = sin(panAngle).toFloat()
        val instVol = instrumentVolume.coerceIn(0f, 1f)

        val voices = ArrayList<OfflineVoice>(16)
        val outStereo = FloatArray(2)
        if (totalFrames <= 0 || totalFrames > 50_000_000) {
            error("Sequence length exceeds supported WAV export limit.")
        }
        val dataSizeBytes = totalFrames * 4 // Stereo 16-bit PCM = 4 bytes/frame

        var peakLin = 0f
        var clipped = 0

        BufferedOutputStream(outputStream, 16384).use { bos ->
            writeStereoPcm16Header(bos, sr, dataSizeBytes)
            val chunkBuf = ByteArray(4096) // 1024 stereo frames
            var chunkOffset = 0

            for (frame in 0 until totalFrames) {
                // Spawn newly starting MIDI notes
                noteStarts[frame]?.forEach { ev ->
                    val releaseFrame = frame + (ev.durationSteps.coerceAtLeast(1) * samplesPerStep)
                    if (voices.size >= 16) voices.removeAt(0)
                    voices.add(
                        OfflineVoice(
                            midiNote = ev.midiNote,
                            velocity = ev.velocity.coerceIn(1, 127) / 127f,
                            frequency = MidiNoteUtils.midiToFrequency(ev.midiNote),
                            engineType = engineType,
                            adsr = adsr,
                            sample = if (engineType == InstrumentEngineType.WAV_SAMPLER) samplerWav else null,
                            releaseAtSample = releaseFrame
                        )
                    )
                }

                var mix = 0f
                var vIdx = voices.size - 1
                while (vIdx >= 0) {
                    val v = voices[vIdx]
                    if (v.isHeld && frame >= v.releaseAtSample) {
                        v.isHeld = false
                        v.envStage = OfflineEnvStage.RELEASE
                        v.releaseStartLevel = v.envLevel
                        v.stageElapsedSamples = 0
                    }
                    val env = stepOfflineAdsr(v, sr.toDouble())
                    if (v.envStage == OfflineEnvStage.DONE) {
                        voices.removeAt(vIdx)
                    } else {
                        val osc = renderOfflineOsc(v, sr.toDouble())
                        mix += osc * env * v.velocity * 0.34f
                    }
                    vIdx--
                }

                val instL = mix * instVol * panLeft
                val instR = mix * instVol * panRight

                mixer.processStereoFrame(
                    instLeft = instL,
                    instRight = instR,
                    metroLeft = 0f,
                    metroRight = 0f,
                    duckFactor = 1f,
                    outFrame = outStereo
                )

                val absMax = max(abs(outStereo[0]), abs(outStereo[1]))
                if (absMax > peakLin) peakLin = absMax
                if (absMax >= 0.995f) clipped++

                val sL = (outStereo[0].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                val sR = (outStereo[1].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                chunkBuf[chunkOffset++] = (sL.toInt() and 0xFF).toByte()
                chunkBuf[chunkOffset++] = ((sL.toInt() shr 8) and 0xFF).toByte()
                chunkBuf[chunkOffset++] = (sR.toInt() and 0xFF).toByte()
                chunkBuf[chunkOffset++] = ((sR.toInt() shr 8) and 0xFF).toByte()

                if (chunkOffset >= chunkBuf.size) {
                    bos.write(chunkBuf, 0, chunkOffset)
                    chunkOffset = 0
                }
            }
            if (chunkOffset > 0) {
                bos.write(chunkBuf, 0, chunkOffset)
            }
            bos.flush()
        }

        WavExportReport(
            sourceLabel = sourceLabel,
            sampleRate = sr,
            durationMs = (totalFrames.toLong() * 1000L) / sr,
            bytesWritten = dataSizeBytes.toLong() + 44L,
            peakDb = AudioMixerProcessor.linearToDb(peakLin),
            clippedSamples = clipped
        )
    }

    /**
     * Reads any supported WAV, MP3, or FLAC audio source via [DxrSharedAudioDecoder],
     * processes every stereo frame through the live AudioMixerProcessor (Gain, 3-Band EQ,
     * Stereo Balance, Master Volume, Mute), and writes a processed 16-bit PCM Stereo WAV file.
     */
    fun exportProcessedWavSource(
        context: Context,
        sourceUriString: String,
        sourceName: String,
        outputStream: OutputStream,
        mixerConfig: AudioMixerConfig
    ): Result<WavExportReport> = runCatching {
        val decoder = DxrSharedAudioDecoder.openFromUri(context, sourceUriString).getOrThrow()
        decoder.use { dec ->
            exportProcessedFromDecoder(
                decoder = dec,
                sourceName = sourceName,
                outputStream = outputStream,
                mixerConfig = mixerConfig
            )
        }
    }

    /**
     * Pure JVM + Host-JNI testable overload exporting a local WAV, MP3, or FLAC [File]
     * through [AudioMixerProcessor] into a 16-bit PCM Stereo WAV stream.
     */
    fun exportProcessedAudioFile(
        sourceFile: File,
        sourceName: String = sourceFile.name,
        outputStream: OutputStream,
        mixerConfig: AudioMixerConfig
    ): Result<WavExportReport> = runCatching {
        val decoder = DxrSharedAudioDecoder.openFromFile(sourceFile).getOrThrow()
        decoder.use { dec ->
            exportProcessedFromDecoder(
                decoder = dec,
                sourceName = sourceName,
                outputStream = outputStream,
                mixerConfig = mixerConfig
            )
        }
    }

    private fun exportProcessedFromDecoder(
        decoder: DxrPcmAudioDecoder,
        sourceName: String,
        outputStream: OutputStream,
        mixerConfig: AudioMixerConfig
    ): WavExportReport {
        val info = decoder.info
        val sampleRate = info.sampleRate.coerceIn(8_000, 192_000)
        val channels = info.channels.coerceIn(1, 2)
        val knownTotalFrames = info.totalFrames
        if (knownTotalFrames > 50_000_000L) {
            error("Source audio exceeds maximum export limit (50M frames).")
        }

        val mixer = AudioMixerProcessor().apply { updateConfig(mixerConfig, sampleRate) }
        val outStereo = FloatArray(2)
        val chunkFrames = 1024
        val inFloatChunk = FloatArray(chunkFrames * channels)
        val outChunk = ByteArray(chunkFrames * 4)
        var peakLin = 0f
        var clipped = 0
        var framesWritten = 0L

        if (knownTotalFrames > 0L) {
            val outDataBytes = (knownTotalFrames * 4L).toInt()
            BufferedOutputStream(outputStream, 16384).use { bos ->
                writeStereoPcm16Header(bos, sampleRate, outDataBytes)
                var remaining = knownTotalFrames
                while (remaining > 0L) {
                    val toRead = min(remaining, chunkFrames.toLong()).toInt()
                    val actualFrames = decoder.readInterleavedFloats(inFloatChunk, toRead)
                    if (actualFrames <= 0) break

                    val outOff = processChunkThroughMixer(
                        inFloatChunk = inFloatChunk,
                        actualFrames = actualFrames,
                        channels = channels,
                        mixer = mixer,
                        outStereo = outStereo,
                        outChunk = outChunk,
                        onStats = { absMax ->
                            if (absMax > peakLin) peakLin = absMax
                            if (absMax >= 0.995f) clipped++
                        }
                    )
                    bos.write(outChunk, 0, outOff)
                    remaining -= actualFrames.toLong()
                    framesWritten += actualFrames.toLong()
                }
                // Pad any remaining declared header frames with digital silence to keep RIFF byte-exact
                while (remaining > 0L) {
                    val padFrames = min(remaining, chunkFrames.toLong()).toInt()
                    outChunk.fill(0, 0, padFrames * 4)
                    bos.write(outChunk, 0, padFrames * 4)
                    remaining -= padFrames.toLong()
                    framesWritten += padFrames.toLong()
                }
                bos.flush()
            }
            return WavExportReport(
                sourceLabel = sourceName,
                sampleRate = sampleRate,
                durationMs = (framesWritten * 1000L) / sampleRate.toLong(),
                bytesWritten = (framesWritten * 4L) + 44L,
                peakDb = AudioMixerProcessor.linearToDb(peakLin),
                clippedSamples = clipped
            )
        } else {
            // Unknown-length stream fallback: stream to temporary file or bounded pass
            val tempPcm = File.createTempFile("dxr_export_", ".pcm")
            try {
                BufferedOutputStream(tempPcm.outputStream(), 16384).use { tmpOut ->
                    while (framesWritten < 50_000_000L) {
                        val actualFrames = decoder.readInterleavedFloats(inFloatChunk, chunkFrames)
                        if (actualFrames <= 0) break
                        val outOff = processChunkThroughMixer(
                            inFloatChunk = inFloatChunk,
                            actualFrames = actualFrames,
                            channels = channels,
                            mixer = mixer,
                            outStereo = outStereo,
                            outChunk = outChunk,
                            onStats = { absMax ->
                                if (absMax > peakLin) peakLin = absMax
                                if (absMax >= 0.995f) clipped++
                            }
                        )
                        tmpOut.write(outChunk, 0, outOff)
                        framesWritten += actualFrames.toLong()
                    }
                    tmpOut.flush()
                }
                if (framesWritten <= 0L) error("Source audio has zero decodable frames.")
                val outDataBytes = (framesWritten * 4L).toInt()
                BufferedOutputStream(outputStream, 16384).use { bos ->
                    writeStereoPcm16Header(bos, sampleRate, outDataBytes)
                    tempPcm.inputStream().use { tmpIn ->
                        val copyBuf = ByteArray(16384)
                        while (true) {
                            val r = tmpIn.read(copyBuf)
                            if (r <= 0) break
                            bos.write(copyBuf, 0, r)
                        }
                    }
                    bos.flush()
                }
                return WavExportReport(
                    sourceLabel = sourceName,
                    sampleRate = sampleRate,
                    durationMs = (framesWritten * 1000L) / sampleRate.toLong(),
                    bytesWritten = (framesWritten * 4L) + 44L,
                    peakDb = AudioMixerProcessor.linearToDb(peakLin),
                    clippedSamples = clipped
                )
            } finally {
                runCatching { tempPcm.delete() }
            }
        }
    }

    private inline fun processChunkThroughMixer(
        inFloatChunk: FloatArray,
        actualFrames: Int,
        channels: Int,
        mixer: AudioMixerProcessor,
        outStereo: FloatArray,
        outChunk: ByteArray,
        onStats: (Float) -> Unit
    ): Int {
        var outOff = 0
        for (f in 0 until actualFrames) {
            val inL: Float
            val inR: Float
            if (channels == 1) {
                val m = inFloatChunk[f]
                inL = m
                inR = m
            } else {
                val base = f * 2
                inL = inFloatChunk[base]
                inR = inFloatChunk[base + 1]
            }
            mixer.processStereoFrame(
                instLeft = inL,
                instRight = inR,
                metroLeft = 0f,
                metroRight = 0f,
                duckFactor = 1f,
                outFrame = outStereo
            )
            onStats(max(abs(outStereo[0]), abs(outStereo[1])))
            val sL = (outStereo[0].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            val sR = (outStereo[1].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            outChunk[outOff++] = (sL.toInt() and 0xFF).toByte()
            outChunk[outOff++] = ((sL.toInt() shr 8) and 0xFF).toByte()
            outChunk[outOff++] = (sR.toInt() and 0xFF).toByte()
            outChunk[outOff++] = ((sR.toInt() shr 8) and 0xFF).toByte()
        }
        return outOff
    }

    private fun writeStereoPcm16Header(out: OutputStream, sampleRate: Int, dataSizeBytes: Int) {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSizeBytes)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(2) // Stereo
            putInt(sampleRate)
            putInt(sampleRate * 4)
            putShort(4)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSizeBytes)
        }.array()
        out.write(header)
    }

    private fun stepOfflineAdsr(v: OfflineVoice, sr: Double): Float {
        val aSmp = max(1, ((v.adsr.attackMs / 1000.0) * sr).toInt())
        val dSmp = max(1, ((v.adsr.decayMs / 1000.0) * sr).toInt())
        val rSmp = max(1, ((v.adsr.releaseMs / 1000.0) * sr).toInt())
        val sus = v.adsr.sustainLevel.coerceIn(0f, 1f)

        when (v.envStage) {
            OfflineEnvStage.ATTACK -> {
                v.stageElapsedSamples++
                v.envLevel = (v.stageElapsedSamples.toFloat() / aSmp).coerceIn(0f, 1f)
                if (v.stageElapsedSamples >= aSmp) {
                    v.envStage = OfflineEnvStage.DECAY
                    v.stageElapsedSamples = 0
                }
            }
            OfflineEnvStage.DECAY -> {
                v.stageElapsedSamples++
                val p = (v.stageElapsedSamples.toFloat() / dSmp).coerceIn(0f, 1f)
                v.envLevel = 1f - (1f - sus) * p
                if (v.stageElapsedSamples >= dSmp) {
                    v.envStage = OfflineEnvStage.SUSTAIN
                    v.stageElapsedSamples = 0
                }
            }
            OfflineEnvStage.SUSTAIN -> v.envLevel = sus
            OfflineEnvStage.RELEASE -> {
                v.stageElapsedSamples++
                val p = (v.stageElapsedSamples.toFloat() / rSmp).coerceIn(0f, 1f)
                v.envLevel = v.releaseStartLevel * (1f - p)
                if (v.stageElapsedSamples >= rSmp || v.envLevel <= 0.0005f) {
                    v.envLevel = 0f
                    v.envStage = OfflineEnvStage.DONE
                }
            }
            OfflineEnvStage.DONE -> v.envLevel = 0f
        }
        return v.envLevel
    }

    private fun renderOfflineOsc(v: OfflineVoice, sr: Double): Float {
        val phaseInc = (2.0 * PI * v.frequency) / sr
        v.phase += phaseInc
        if (v.phase > 2.0 * PI * 1000.0) v.phase -= 2.0 * PI * 1000.0
        return when (v.engineType) {
            InstrumentEngineType.ELECTRIC_PIANO -> {
                val mod = sin(v.phase * 7.0) * 0.45 * min(1.0, v.envLevel.toDouble() + 0.15)
                (sin(v.phase + mod) * 0.78 + 0.25 * sin(v.phase * 2.0)).toFloat()
            }
            InstrumentEngineType.ANALOG_SUB_BASS -> {
                val sub = sin(v.phase * 0.5) * 0.65
                val saw = (2.0 * ((v.phase / (2.0 * PI)) % 1.0) - 1.0) * 0.45
                tanh((sub + saw) * 1.3).toFloat()
            }
            InstrumentEngineType.NOVA_POLY_PAD -> {
                v.phase2 += (2.0 * PI * v.frequency * 1.0055) / sr
                val tri = (2.0 / PI) * kotlin.math.asin(sin(v.phase * 0.5))
                (sin(v.phase) * 0.42 + sin(v.phase2) * 0.38 + tri * 0.30).toFloat()
            }
            InstrumentEngineType.PULSE_PLUCK -> {
                val pulse = if (((v.phase / (2.0 * PI)) % 1.0) < 0.32) 0.7 else -0.7
                ((pulse * v.envLevel + sin(v.phase) * 0.45) * 0.75).toFloat()
            }
            InstrumentEngineType.CRYSTAL_FM_BELL -> {
                val modulator = sin(v.phase * 3.5) * (2.4 * v.envLevel)
                (sin(v.phase + modulator) * 0.85 + 0.2 * sin(v.phase * 2.0)).toFloat()
            }
            InstrumentEngineType.WAV_SAMPLER -> {
                val sample = v.sample
                if (sample == null || sample.monoSamples.size < 2) {
                    sin(v.phase).toFloat() * 0.6f
                } else {
                    val step = Math.pow(2.0, (v.midiNote - 60) / 12.0) * (sample.sampleRate.toDouble() / sr)
                    val idx = v.sampleIndex.toInt()
                    if (idx >= sample.monoSamples.size - 1) {
                        v.envStage = OfflineEnvStage.DONE
                        0f
                    } else {
                        val frac = (v.sampleIndex - idx).toFloat()
                        v.sampleIndex += step
                        sample.monoSamples[idx] + (sample.monoSamples[idx + 1] - sample.monoSamples[idx]) * frac
                    }
                }
            }
        }
    }
}
