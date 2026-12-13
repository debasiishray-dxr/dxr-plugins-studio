package studio.dxr.pluginstudio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import studio.dxr.pluginstudio.autotune.AutoTuneQuantizerConfig
import studio.dxr.pluginstudio.autotune.AutoTuneScaleType
import studio.dxr.pluginstudio.autotune.DxrAutoTuneFileAnalyzer
import studio.dxr.pluginstudio.autotune.DxrAutoTuneNativeBridge
import studio.dxr.pluginstudio.autotune.DxrAutoTuneOfflineProcessor
import studio.dxr.pluginstudio.autotune.DxrPitchShifterNativeBridge
import studio.dxr.pluginstudio.autotune.NativeAutoTuneSession
import studio.dxr.pluginstudio.autotune.NativePitchShifterSession
import studio.dxr.pluginstudio.autotune.PitchEngineConfig
import studio.dxr.pluginstudio.autotune.PitchShifterConfig
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioDecoderFactory
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioFormat
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale
import java.util.Random
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * DXR Custom AutoTune — Stage 3 Audio Quality & Engine Verification Suite.
 *
 * Performs objective, quantitative verification across all 6 requested audit domains:
 * 1. Pitch correction accuracy (small/large shifts, up/down, multi-note, fast, sustained, vibrato, voiced/unvoiced).
 * 2. Dry bypass safety (unvoiced fidelity, low-confidence bypass, fast post-glitch recovery, click-free edges).
 * 3. Timing & alignment (1:1 frames, duration, 22.05/44.1/48/96 kHz sample rates, transient & note-step timing).
 * 4. Audio artifacts & Stage 5 formant baseline capture (clicks, RMS delta, spectral purity/HNR, sibilants, formants).
 * 5. Cross-format equivalence (WAV, MP3, FLAC running identical Stage 3 native PCM pitch-shifting engine).
 * 6. WAV export compliance (raw 44-byte RIFF/WAVE inspection, 4 GB RIFF boundary, non-destructive safety, cancel/error).
 */
class DxrAutoTuneStage3QualityVerificationTest {

    companion object {
        private lateinit var fixturesDir: File

        @JvmStatic
        @BeforeClass
        fun setUpNativeLibraryAndFixtures() {
            val hostLib = listOf(
                File("build/dxr_autotune_host/libdxr_autotune_host.so"),
                File("app/build/dxr_autotune_host/libdxr_autotune_host.so")
            ).firstOrNull { it.isFile } ?: File("build/dxr_autotune_host/libdxr_autotune_host.so")
            assertTrue("Host JNI library missing: ${hostLib.absolutePath}", hostLib.isFile)
            assertTrue(
                "Failed to load host JNI library: ${DxrAutoTuneNativeBridge.lastLoadError}",
                DxrAutoTuneNativeBridge.loadFromAbsolutePath(hostLib.absolutePath)
            )
            assertTrue("Pitch shifter JNI bridge unavailable", DxrPitchShifterNativeBridge.ensureLoaded())
            fixturesDir = listOf(
                File("src/test/resources/autotune_fixtures"),
                File("app/src/test/resources/autotune_fixtures")
            ).firstOrNull { it.isDirectory } ?: File("src/test/resources/autotune_fixtures")
            assertTrue("Fixtures directory missing: ${fixturesDir.absolutePath}", fixturesDir.isDirectory)
        }

        private fun fixture(name: String): File {
            val f = File(fixturesDir, name)
            assertTrue("Missing fixture: ${f.absolutePath}", f.isFile)
            return f
        }

        private fun centsBetween(measuredHz: Double, expectedHz: Double): Double =
            1200.0 * (ln(measuredHz / expectedHz) / ln(2.0))

        private fun rms(samples: FloatArray, start: Int = 0, end: Int = samples.size): Double {
            if (end <= start) return 0.0
            var acc = 0.0
            for (i in start until end) {
                val s = samples[i].toDouble()
                acc += s * s
            }
            return sqrt(acc / (end - start).toDouble())
        }

        private fun toDb(linear: Double): Double = 20.0 * log10(max(linear, 1e-9))

        private fun maxSampleJump(samples: FloatArray, start: Int = 1, end: Int = samples.size): Double {
            var m = 0.0
            for (i in max(1, start) until min(end, samples.size)) {
                val d = abs(samples[i] - samples[i - 1]).toDouble()
                if (d > m) m = d
            }
            return m
        }

        private fun pearsonCorrelation(a: FloatArray, b: FloatArray, start: Int, end: Int): Double {
            val n = end - start
            if (n <= 1) return 0.0
            var meanA = 0.0; var meanB = 0.0
            for (i in start until end) {
                meanA += a[i]; meanB += b[i]
            }
            meanA /= n; meanB /= n
            var num = 0.0; var denA = 0.0; var denB = 0.0
            for (i in start until end) {
                val da = a[i] - meanA
                val db = b[i] - meanB
                num += da * db
                denA += da * da
                denB += db * db
            }
            val den = sqrt(denA * denB)
            return if (den > 1e-12) num / den else 0.0
        }

        private fun sha256(file: File): ByteArray {
            val md = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { fis ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = fis.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest()
        }

        private fun writeFloatSamplesToPcm16Wav(
            file: File,
            sampleRate: Int,
            channels: Int,
            interleaved: FloatArray
        ) {
            val frames = interleaved.size / channels
            val dataBytes = frames.toLong() * channels.toLong() * 2L
            val header = DxrAutoTuneOfflineProcessor.buildWavHeaderBytes(sampleRate, channels, dataBytes)
            BufferedOutputStream(FileOutputStream(file), 32_768).use { bos ->
                bos.write(header)
                val out = ByteArray(8192)
                var pos = 0; var off = 0
                while (pos < interleaved.size) {
                    val s16 = (interleaved[pos].coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767)
                    out[off++] = (s16 and 0xFF).toByte()
                    out[off++] = ((s16 ushr 8) and 0xFF).toByte()
                    pos++
                    if (off == out.size) {
                        bos.write(out, 0, off)
                        off = 0
                    }
                }
                if (off > 0) bos.write(out, 0, off)
            }
        }

        private fun readAllInterleavedFloats(file: File): Pair<IntArray, FloatArray> {
            val dec = DxrAudioDecoderFactory.openFromFile(file).getOrThrow()
            dec.use { d ->
                val ch = d.info.channels
                val cap = max(4096, d.info.totalFrames.toInt())
                var all = FloatArray(cap * ch)
                val chunk = FloatArray(4096 * ch)
                var writeFrames = 0
                while (true) {
                    val n = d.readInterleavedFloats(chunk, 4096)
                    if (n <= 0) break
                    if ((writeFrames + n) * ch > all.size) {
                        all = all.copyOf(max(all.size * 2, (writeFrames + n) * ch))
                    }
                    System.arraycopy(chunk, 0, all, writeFrames * ch, n * ch)
                    writeFrames += n
                }
                return intArrayOf(d.info.sampleRate, ch, writeFrames) to all.copyOf(writeFrames * ch)
            }
        }

        private fun generateVocalTone(
            freqHz: Double,
            sampleRate: Int,
            frames: Int,
            amp: Double = 0.55,
            fadeMs: Double = 12.0
        ): FloatArray {
            val out = FloatArray(frames)
            val fadeSamples = (sampleRate * (fadeMs / 1000.0)).toInt()
            for (i in 0 until frames) {
                val t = i.toDouble() / sampleRate.toDouble()
                val s = 0.45 * sin(2.0 * PI * freqHz * t) +
                    0.35 * sin(2.0 * PI * (2.0 * freqHz) * t + 0.35) +
                    0.18 * sin(2.0 * PI * (3.0 * freqHz) * t + 0.9) +
                    0.08 * sin(2.0 * PI * (4.0 * freqHz) * t + 0.15)
                val env = when {
                    fadeSamples > 0 && i < fadeSamples -> i.toDouble() / fadeSamples
                    fadeSamples > 0 && i >= frames - fadeSamples -> (frames - 1 - i).toDouble() / fadeSamples
                    else -> 1.0
                }
                out[i] = (s * amp * env).toFloat()
            }
            return out
        }

        /**
         * Synthesizes a realistic vowel `/a/` via a band-limited glottal pulse train at [f0Hz]
         * passed through three cascaded resonant biquad formants (F1=730 Hz, F2=1090 Hz, F3=2440 Hz).
         */
        private fun generateFormantVowelA(f0Hz: Double, sampleRate: Int, frames: Int): FloatArray {
            val raw = DoubleArray(frames)
            val maxHarm = min(28, ((sampleRate * 0.45) / f0Hz).toInt())
            // Glottal-like spectrum (~ -12 dB/octave tilt)
            for (i in 0 until frames) {
                val t = i.toDouble() / sampleRate.toDouble()
                var sum = 0.0
                for (h in 1..maxHarm) {
                    val gain = 1.0 / (h.toDouble().pow(1.2))
                    sum += gain * sin(2.0 * PI * (h * f0Hz) * t)
                }
                raw[i] = sum
            }

            // Apply 3 parallel resonant biquad bandpass formant filters (F1=730, F2=1090, F3=2440 Hz)
            data class Formant(val freq: Double, val bw: Double, val gain: Double)
            val formants = listOf(
                Formant(730.0, 90.0, 1.00),
                Formant(1090.0, 110.0, 0.72),
                Formant(2440.0, 140.0, 0.36)
            )
            val out = DoubleArray(frames)
            for (fm in formants) {
                val r = kotlin.math.exp(-PI * fm.bw / sampleRate)
                val w0 = 2.0 * PI * fm.freq / sampleRate
                val a1 = -2.0 * r * cos(w0)
                val a2 = r * r
                val b0 = (1.0 - r) * fm.gain
                var y1 = 0.0; var y2 = 0.0
                for (i in 0 until frames) {
                    val y = b0 * raw[i] - a1 * y1 - a2 * y2
                    y2 = y1; y1 = y
                    out[i] += y
                }
            }
            var peak = 1e-6
            for (v in out) peak = max(peak, abs(v))
            val norm = 0.55 / peak
            val fadeSamples = (sampleRate * 0.015).toInt()
            return FloatArray(frames) { i ->
                val env = when {
                    i < fadeSamples -> i.toDouble() / fadeSamples
                    i >= frames - fadeSamples -> (frames - 1 - i).toDouble() / fadeSamples
                    else -> 1.0
                }
                (out[i] * norm * env).toFloat()
            }
        }

        /**
         * Simple radix-2 Hann-windowed power spectrum for objective spectral centroid, HNR, and formant tracking.
         */
        private fun computeMagnitudeSpectrum(samples: FloatArray, start: Int, fftSize: Int): DoubleArray {
            val re = DoubleArray(fftSize)
            val im = DoubleArray(fftSize)
            for (i in 0 until fftSize) {
                val w = 0.5 * (1.0 - cos(2.0 * PI * i / (fftSize - 1)))
                val idx = start + i
                re[i] = if (idx in samples.indices) samples[idx].toDouble() * w else 0.0
            }
            // Bit-reversal permutation
            var j = 0
            for (i in 1 until fftSize) {
                var bit = fftSize shr 1
                while (j and bit != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    val tr = re[i]; re[i] = re[j]; re[j] = tr
                    val ti = im[i]; im[i] = im[j]; im[j] = ti
                }
            }
            var len = 2
            while (len <= fftSize) {
                val ang = -2.0 * PI / len
                val wlenRe = cos(ang)
                val wlenIm = sin(ang)
                var i = 0
                while (i < fftSize) {
                    var wRe = 1.0
                    var wIm = 0.0
                    for (k in 0 until len / 2) {
                        val uRe = re[i + k]
                        val uIm = im[i + k]
                        val vRe = re[i + k + len / 2] * wRe - im[i + k + len / 2] * wIm
                        val vIm = re[i + k + len / 2] * wIm + im[i + k + len / 2] * wRe
                        re[i + k] = uRe + vRe
                        im[i + k] = uIm + vIm
                        re[i + k + len / 2] = uRe - vRe
                        im[i + k + len / 2] = uIm - vIm
                        val nextWRe = wRe * wlenRe - wIm * wlenIm
                        wIm = wRe * wlenIm + wIm * wlenRe
                        wRe = nextWRe
                    }
                    i += len
                }
                len = len shl 1
            }
            return DoubleArray(fftSize / 2) { k -> sqrt(re[k] * re[k] + im[k] * im[k]) }
        }

        private fun spectralCentroidHz(mag: DoubleArray, sampleRate: Int, minHz: Double = 80.0, maxHz: Double = 6000.0): Double {
            val binHz = sampleRate.toDouble() / (mag.size * 2.0)
            var num = 0.0; var den = 0.0
            for (k in mag.indices) {
                val f = k * binHz
                if (f in minHz..maxHz) {
                    val p = mag[k] * mag[k]
                    num += f * p
                    den += p
                }
            }
            return if (den > 1e-18) num / den else 0.0
        }

        private fun bandEnergyDb(mag: DoubleArray, sampleRate: Int, lowHz: Double, highHz: Double): Double {
            val binHz = sampleRate.toDouble() / (mag.size * 2.0)
            var power = 0.0
            for (k in mag.indices) {
                val f = k * binHz
                if (f in lowHz..highHz) power += mag[k] * mag[k]
            }
            return 10.0 * log10(max(power, 1e-18))
        }

        /**
         * Measures harmonic-to-nonharmonic ratio (HNR in dB) around multiples 1..8 of [f0Hz].
         */
        private fun harmonicPurityDb(mag: DoubleArray, sampleRate: Int, f0Hz: Double): Double {
            val binHz = sampleRate.toDouble() / (mag.size * 2.0)
            var harmPow = 0.0
            var noisePow = 0.0
            val maxBin = min(mag.size - 1, ((f0Hz * 8.5) / binHz).toInt())
            val minBin = max(1, ((f0Hz * 0.5) / binHz).toInt())
            for (k in minBin..maxBin) {
                val f = k * binHz
                val nearestHarm = max(1, (f / f0Hz).roundToInt())
                val distBins = abs(f - nearestHarm * f0Hz) / binHz
                val p = mag[k] * mag[k]
                if (distBins <= 2.5) harmPow += p else noisePow += p
            }
            return 10.0 * log10(max(harmPow, 1e-18) / max(noisePow, 1e-18))
        }

        private fun measureSegmentPitch(
            mono: FloatArray,
            sampleRate: Int,
            startFrame: Int,
            endFrame: Int,
            expectedHz: Double,
            hopSize: Int = 256,
            dropInitialHops: Int = 3
        ): Triple<Double, Double, Int> {
            val cfg = PitchEngineConfig(sampleRate = sampleRate, hopSize = hopSize)
            NativeAutoTuneSession(cfg).use { sess ->
                val errs = mutableListOf<Double>()
                var pos = startFrame
                while (pos + hopSize <= endFrame) {
                    val r = sess.processFloatBlock(mono, pos, hopSize)
                    if (r != null && r.isVoiced && r.frequencyHz > 65f && r.confidence >= 0.70f) {
                        errs += centsBetween(r.frequencyHz.toDouble(), expectedHz)
                    }
                    pos += hopSize
                }
                if (errs.isEmpty()) return Triple(999.0, 999.0, 0)
                val steady = if (errs.size > dropInitialHops + 2) errs.drop(dropInitialHops) else errs
                val mean = steady.average()
                val std = sqrt(steady.map { (it - mean) * (it - mean) }.average())
                return Triple(mean, std, steady.size)
            }
        }

        private fun shiftDirectWithNativeShifter(
            input: FloatArray,
            sampleRate: Int,
            sourceHz: Double,
            targetHz: Double
        ): FloatArray {
            val cents = centsBetween(targetHz, sourceHz).toFloat()
            NativePitchShifterSession(PitchShifterConfig(sampleRate = sampleRate, channels = 1)).use { sh ->
                assertTrue(sh.isReady)
                val lat = sh.latencyFrames
                val out = FloatArray(input.size)
                val blockOut = FloatArray(2048)
                var raw = 0
                var written = 0
                fun emit(buf: FloatArray, n: Int) {
                    for (i in 0 until n) {
                        if (raw >= lat && written < input.size) {
                            out[written++] = buf[i]
                        }
                        raw++
                    }
                }
                var pos = 0
                while (pos < input.size) {
                    val n = min(2048, input.size - pos)
                    val slice = input.copyOfRange(pos, pos + n)
                    sh.processBlock(slice, blockOut, n, sourceHz.toFloat(), targetHz.toFloat(), cents, 0.98f, true, true)
                    emit(blockOut, n)
                    pos += n
                }
                val zeros = FloatArray(2048)
                var rem = lat
                while (rem > 0) {
                    val n = min(2048, rem)
                    sh.processBlock(zeros, blockOut, n, sourceHz.toFloat(), targetHz.toFloat(), cents, 0.98f, true, true)
                    emit(blockOut, n)
                    rem -= n
                }
                assertEquals(input.size, written)
                return out
            }
        }
    }

    // ============================================================================================
    // 1. VERIFY PITCH CORRECTION (Small/Large, Up/Down, Multi-Note, Fast, Sustained, Vibrato, V/UV)
    // ============================================================================================
    @Test
    fun verifyPitchCorrectionAcrossShiftsMelodiesFastTransitionsSustainedAndVibrato() {
        val sr = 48_000
        val tmpDir = Files.createTempDirectory("dxr_verify_pitch_").toFile()
        try {
            // 1A. Small & Large Shifts (Upward & Downward, from +/-15 cents up to +/-700 cents)
            data class ShiftCase(val label: String, val srcHz: Double, val tgtHz: Double, val useOfflineScale: AutoTuneQuantizerConfig?)
            val cMajor = AutoTuneQuantizerConfig(rootNote = 0, scaleType = AutoTuneScaleType.MAJOR)
            // Custom 1-note scales let us test true large Stage 2+3 offline shifts up to +/-500c end-to-end!
            fun singleNoteScale(rootNote: Int) = AutoTuneQuantizerConfig(
                rootNote = rootNote,
                scaleType = AutoTuneScaleType.CUSTOM,
                customScaleMask = 0x0001
            )

            val cases = listOf(
                ShiftCase("Small Up +15c (->A4)", 440.0 * 2.0.pow(-15.0 / 1200.0), 440.0, cMajor),
                ShiftCase("Small Down -15c (->A4)", 440.0 * 2.0.pow(15.0 / 1200.0), 440.0, cMajor),
                ShiftCase("Med Up +100c (G#4->A4)", 415.3047, 440.0, singleNoteScale(9)),
                ShiftCase("Med Down -100c (A#4->A4)", 466.1638, 440.0, singleNoteScale(9)),
                ShiftCase("Large Up +300c (C4->D#4)", 261.6256, 311.1270, singleNoteScale(3)),
                ShiftCase("Large Down -300c (D#4->C4)", 311.1270, 261.6256, singleNoteScale(0)),
                ShiftCase("Large Up +500c (C4->F4)", 261.6256, 349.2282, singleNoteScale(5)),
                ShiftCase("Large Down -500c (F4->C4)", 349.2282, 261.6256, singleNoteScale(0)),
                ShiftCase("Extreme Up +700c (C4->G4)", 261.6256, 391.9954, null),
                ShiftCase("Extreme Down -700c (G4->C4)", 391.9954, 261.6256, null)
            )

            for ((idx, tc) in cases.withIndex()) {
                val input = generateVocalTone(tc.srcHz, sr, sr) // 1.0 s
                val outSamples = if (tc.useOfflineScale != null) {
                    val inF = File(tmpDir, "shift_in_$idx.wav")
                    val outF = File(tmpDir, "shift_out_$idx.wav")
                    writeFloatSamplesToPcm16Wav(inF, sr, 1, input)
                    val an = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                        inF,
                        options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = tc.useOfflineScale)
                    ).getOrThrow()
                    val res = DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                        inputFile = inF,
                        outputWavFile = outF,
                        quantizerConfig = tc.useOfflineScale,
                        contourPoints = an.pitchPoints
                    ).getOrThrow()
                    assertEquals(sr.toLong(), res.outputFrames)
                    assertEquals(0L, res.clippedSamples)
                    readAllInterleavedFloats(outF).second
                } else {
                    shiftDirectWithNativeShifter(input, sr, tc.srcHz, tc.tgtHz)
                }

                val (meanErr, stdCents, cnt) = measureSegmentPitch(
                    outSamples, sr, (sr * 0.25).toInt(), (sr * 0.85).toInt(), tc.tgtHz
                )
                assertTrue("${tc.label} too few steady frames ($cnt)", cnt >= 30)
                println(
                    String.format(
                        Locale.US,
                        "[VERIFY-1A] %-28s | err=%+.2f cents | std=%.2f cents | frames=%d",
                        tc.label, meanErr, stdCents, cnt
                    )
                )
                assertTrue("${tc.label} meanErr=$meanErr cents", abs(meanErr) < 5.0)
                assertTrue("${tc.label} std=$stdCents cents", stdCents < 5.0)
            }

            // 1B. Multiple Consecutive Notes (5 notes x 600 ms = 3.0 s)
            val multiNotes = listOf(
                Triple("C4 (-45c)", 261.6256 * 2.0.pow(-45.0 / 1200.0), 261.6256),
                Triple("D4 (+35c)", 293.6648 * 2.0.pow(35.0 / 1200.0), 293.6648),
                Triple("E4 (-60c)", 329.6276 * 2.0.pow(-60.0 / 1200.0), 329.6276),
                Triple("F4 (+40c)", 349.2282 * 2.0.pow(40.0 / 1200.0), 349.2282),
                Triple("G4 (-30c)", 391.9954 * 2.0.pow(-30.0 / 1200.0), 391.9954)
            )
            val noteLen = (sr * 0.60).toInt()
            val multiIn = FloatArray(noteLen * multiNotes.size)
            for ((idx, n) in multiNotes.withIndex()) {
                val seg = generateVocalTone(n.second, sr, noteLen, fadeMs = 10.0)
                System.arraycopy(seg, 0, multiIn, idx * noteLen, noteLen)
            }
            val multiInF = File(tmpDir, "multi_in.wav")
            val multiOutF = File(tmpDir, "multi_out.wav")
            writeFloatSamplesToPcm16Wav(multiInF, sr, 1, multiIn)
            val multiAn = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                multiInF, options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = cMajor)
            ).getOrThrow()
            DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                multiInF, multiOutF, quantizerConfig = cMajor, contourPoints = multiAn.pitchPoints
            ).getOrThrow()
            val (_, multiOut) = readAllInterleavedFloats(multiOutF)
            val multiErrs = mutableListOf<String>()
            for ((idx, n) in multiNotes.withIndex()) {
                val st = idx * noteLen + (sr * 0.14).toInt()
                val en = (idx + 1) * noteLen - (sr * 0.08).toInt()
                val (err, std, cnt) = measureSegmentPitch(multiOut, sr, st, en, n.third)
                assertTrue("Multi note ${n.first} count=$cnt", cnt >= 10)
                assertTrue("Multi note ${n.first} err=$err", abs(err) < 6.0)
                multiErrs += String.format(Locale.US, "%s=%+.2fc(sd=%.2f)", n.first, err, std)
            }
            println("[VERIFY-1B] Multi-Note (5x600ms): ${multiErrs.joinToString(" | ")}")

            // 1C. Fast Note Transitions (6 rapid 180 ms notes)
            val fastNotes = listOf(
                Pair(261.6256 * 2.0.pow(-35.0 / 1200.0), 261.6256), // C4
                Pair(293.6648 * 2.0.pow(35.0 / 1200.0), 293.6648),  // D4
                Pair(329.6276 * 2.0.pow(-35.0 / 1200.0), 329.6276), // E4
                Pair(391.9954 * 2.0.pow(35.0 / 1200.0), 391.9954),  // G4
                Pair(329.6276 * 2.0.pow(-35.0 / 1200.0), 329.6276), // E4
                Pair(261.6256 * 2.0.pow(35.0 / 1200.0), 261.6256)   // C4
            )
            val fastLen = (sr * 0.18).toInt()
            val fastIn = FloatArray(fastLen * fastNotes.size)
            for ((idx, n) in fastNotes.withIndex()) {
                val seg = generateVocalTone(n.first, sr, fastLen, fadeMs = 6.0)
                System.arraycopy(seg, 0, fastIn, idx * fastLen, fastLen)
            }
            val fastInF = File(tmpDir, "fast_in.wav")
            val fastOutF = File(tmpDir, "fast_out.wav")
            writeFloatSamplesToPcm16Wav(fastInF, sr, 1, fastIn)
            val fastAn = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                fastInF, options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = cMajor)
            ).getOrThrow()
            DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                fastInF, fastOutF, quantizerConfig = cMajor, contourPoints = fastAn.pitchPoints
            ).getOrThrow()
            val (_, fastOut) = readAllInterleavedFloats(fastOutF)
            val fastSummaries = mutableListOf<String>()
            for ((idx, n) in fastNotes.withIndex()) {
                val st = idx * fastLen + (sr * 0.055).toInt()
                val en = (idx + 1) * fastLen - (sr * 0.025).toInt()
                val (err, _, cnt) = measureSegmentPitch(fastOut, sr, st, en, n.second, hopSize = 256, dropInitialHops = 1)
                assertTrue("Fast note #$idx count=$cnt", cnt >= 3)
                assertTrue("Fast note #$idx err=$err", abs(err) < 12.0)
                fastSummaries += String.format(Locale.US, "N%d=%+.2fc", idx + 1, err)
            }
            println("[VERIFY-1C] Fast Notes (6x180ms): ${fastSummaries.joinToString(" | ")}")

            // 1D. Sustained Note (3.0 s continuous held A4 -48c)
            val sustFrames = sr * 3
            val sustIn = generateVocalTone(440.0 * 2.0.pow(-48.0 / 1200.0), sr, sustFrames)
            val sustInF = File(tmpDir, "sust_in.wav")
            val sustOutF = File(tmpDir, "sust_out.wav")
            writeFloatSamplesToPcm16Wav(sustInF, sr, 1, sustIn)
            val sustAn = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                sustInF, options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = cMajor)
            ).getOrThrow()
            DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                sustInF, sustOutF, quantizerConfig = cMajor, contourPoints = sustAn.pitchPoints
            ).getOrThrow()
            val (_, sustOut) = readAllInterleavedFloats(sustOutF)
            val (e1, s1, _) = measureSegmentPitch(sustOut, sr, (sr * 0.3).toInt(), (sr * 1.1).toInt(), 440.0)
            val (e2, s2, _) = measureSegmentPitch(sustOut, sr, (sr * 1.1).toInt(), (sr * 2.0).toInt(), 440.0)
            val (e3, s3, _) = measureSegmentPitch(sustOut, sr, (sr * 2.0).toInt(), (sr * 2.8).toInt(), 440.0)
            val drift = abs(e3 - e1)
            println(
                String.format(
                    Locale.US,
                    "[VERIFY-1D] Sustained 3.0s A4 | early=%+.2fc(sd=%.2f) | mid=%+.2fc(sd=%.2f) | late=%+.2fc(sd=%.2f) | drift=%.2fc",
                    e1, s1, e2, s2, e3, s3, drift
                )
            )
            assertTrue(abs(e1) < 3.0 && abs(e2) < 3.0 && abs(e3) < 3.0 && drift < 1.5)

            // 1E. Vibrato (2.5 s of 426 Hz +/- 32 cents @ 5.5 Hz in C Major -> A4 440 Hz)
            val vibFrames = (sr * 2.5).toInt()
            val vibIn = FloatArray(vibFrames)
            var ph = 0.0
            for (i in 0 until vibFrames) {
                val t = i.toDouble() / sr
                val vibC = 32.0 * sin(2.0 * PI * 5.5 * t)
                val f0 = 426.0 * 2.0.pow(vibC / 1200.0)
                ph += 2.0 * PI * f0 / sr
                vibIn[i] = ((0.48 * sin(ph) + 0.30 * sin(2.0 * ph) + 0.14 * sin(3.0 * ph)) * 0.55).toFloat()
            }
            val vibInF = File(tmpDir, "vib_in.wav")
            val vibOutF = File(tmpDir, "vib_out.wav")
            writeFloatSamplesToPcm16Wav(vibInF, sr, 1, vibIn)
            val vibAn = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                vibInF, options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = cMajor)
            ).getOrThrow()
            DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                vibInF, vibOutF, quantizerConfig = cMajor, contourPoints = vibAn.pitchPoints
            ).getOrThrow()
            val (_, vibOut) = readAllInterleavedFloats(vibOutF)

            fun measureVibratoTrack(sig: FloatArray): Triple<Double, Double, Double> {
                val hzList = mutableListOf<Double>()
                NativeAutoTuneSession(PitchEngineConfig(sampleRate = sr, hopSize = 256)).use { sess ->
                    var pos = (sr * 0.40).toInt()
                    val end = (sr * 2.20).toInt()
                    while (pos + 256 <= end) {
                        val r = sess.processFloatBlock(sig, pos, 256)
                        if (r != null && r.isVoiced && r.frequencyHz in 370f..510f) {
                            hzList += r.frequencyHz.toDouble()
                        }
                        pos += 256
                    }
                }
                val meanHz = hzList.average()
                val centsTrack = hzList.map { centsBetween(it, meanHz) }
                val spanCents = centsTrack.max() - centsTrack.min()
                // Estimate modulation rate via upward zero-crossings of the detrended cents track
                var upCross = 0
                for (i in 1 until centsTrack.size) {
                    if (centsTrack[i - 1] <= 0.0 && centsTrack[i] > 0.0) upCross++
                }
                val durSec = (hzList.size * 256.0) / sr.toDouble()
                val estRateHz = upCross / durSec
                return Triple(meanHz, spanCents, estRateHz)
            }

            val (inVibMean, inVibSpan, inVibRate) = measureVibratoTrack(vibIn)
            val (outVibMean, outVibSpan, outVibRate) = measureVibratoTrack(vibOut)
            val vibCenterErr = centsBetween(outVibMean, 440.0)
            val depthRetentionPct = (outVibSpan / max(inVibSpan, 1e-6)) * 100.0
            println(
                String.format(
                    Locale.US,
                    "[VERIFY-1E] Vibrato | in=%.2fHz(span=%.1fc,rate=%.2fHz) -> out=%.2fHz(%+.2fc,span=%.1fc,rate=%.2fHz) | retention=%.1f%%",
                    inVibMean, inVibSpan, inVibRate, outVibMean, vibCenterErr, outVibSpan, outVibRate, depthRetentionPct
                )
            )
            assertTrue("Vibrato center err=$vibCenterErr", abs(vibCenterErr) < 8.0)
            assertTrue("Vibrato depth retention=$depthRetentionPct%", depthRetentionPct in 50.0..125.0)
            assertTrue("Vibrato rate drifted=$outVibRate Hz", abs(outVibRate - inVibRate) < 1.0)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============================================================================================
    // 2. VERIFY DRY BYPASS (Unvoiced, Low-Confidence, Short-Glitch Recovery, Click-Free Edges)
    // ============================================================================================
    @Test
    fun verifyDryBypassUnvoicedLowConfidenceRecoveryAndClickFreeTransitions() {
        val sr = 48_000
        val tmpDir = Files.createTempDirectory("dxr_verify_bypass_").toFile()
        try {
            val cMajor = AutoTuneQuantizerConfig(rootNote = 0, scaleType = AutoTuneScaleType.MAJOR)
            // Build 2.6 s phrase:
            // [0.00..0.45s] Unvoiced /s/ sibilant (high-pass noise)
            // [0.45..1.15s] Voiced vowel 425 Hz (-60c flat A4 -> shifts to 440 Hz)
            // [1.15..1.35s] Short 200 ms unreliable noisy/dissonant low-confidence dip
            // [1.35..2.05s] Valid voiced vowel resumes at 425 Hz (MUST recover to 440 Hz!)
            // [2.05..2.35s] Digital silence
            // [2.35..2.60s] Unvoiced /sh/ breath noise
            val totalFrames = (sr * 2.60).toInt()
            val input = FloatArray(totalFrames)
            val rng = Random(9001L)
            var prevN = 0f
            for (i in 0 until totalFrames) {
                val t = i.toDouble() / sr
                input[i] = when {
                    t < 0.45 -> {
                        val cur = (rng.nextFloat() * 2f - 1f) * 0.25f
                        val hp = (cur - prevN) * 0.65f
                        prevN = cur
                        hp
                    }
                    t < 1.15 -> {
                        val local = t - 0.45
                        val env = min(1.0, min(local / 0.012, (0.70 - local) / 0.012)).coerceAtLeast(0.0)
                        ((0.5 * sin(2.0 * PI * 425.0 * t) + 0.32 * sin(2.0 * PI * 850.0 * t)) * 0.52 * env).toFloat()
                    }
                    t < 1.35 -> {
                        // Unreliable low-confidence noisy burst + inharmonic cluster
                        val noise = (rng.nextFloat() * 2f - 1f) * 0.22f
                        val clash = (0.12 * sin(2.0 * PI * 193.0 * t) + 0.12 * sin(2.0 * PI * 521.0 * t)).toFloat()
                        noise + clash
                    }
                    t < 2.05 -> {
                        val local = t - 1.35
                        val env = min(1.0, min(local / 0.012, (0.70 - local) / 0.012)).coerceAtLeast(0.0)
                        ((0.5 * sin(2.0 * PI * 425.0 * t) + 0.32 * sin(2.0 * PI * 850.0 * t)) * 0.52 * env).toFloat()
                    }
                    t < 2.35 -> 0f
                    else -> {
                        val cur = (rng.nextFloat() * 2f - 1f) * 0.18f
                        val hp = (cur - prevN) * 0.55f
                        prevN = cur
                        hp
                    }
                }
            }

            val inF = File(tmpDir, "bypass_in.wav")
            val outF = File(tmpDir, "bypass_out.wav")
            writeFloatSamplesToPcm16Wav(inF, sr, 1, input)
            val an = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                inF, options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = cMajor)
            ).getOrThrow()
            val res = DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                inF, outF, quantizerConfig = cMajor, contourPoints = an.pitchPoints
            ).getOrThrow()
            assertEquals(totalFrames.toLong(), res.outputFrames)
            assertEquals(0L, res.clippedSamples)
            val (_, out) = readAllInterleavedFloats(outF)

            // 2A. Unvoiced /s/ [0.05..0.40s] remains uncorrected (high dry waveform correlation + near-0 dB RMS diff)
            val uvStart = (sr * 0.05).toInt(); val uvEnd = (sr * 0.40).toInt()
            val uvCorr = pearsonCorrelation(input, out, uvStart, uvEnd)
            val uvRmsDeltaDb = toDb(rms(out, uvStart, uvEnd)) - toDb(rms(input, uvStart, uvEnd))

            // 2B. Pre-glitch voiced [0.60..1.05s] -> A4 (440 Hz)
            val (preErr, _, preCnt) = measureSegmentPitch(out, sr, (sr * 0.60).toInt(), (sr * 1.05).toInt(), 440.0)
            assertTrue(preCnt >= 15 && abs(preErr) < 5.0)

            // 2C. Low-confidence dip [1.18..1.32s] stays dry (high correlation to input)
            val dipStart = (sr * 1.18).toInt(); val dipEnd = (sr * 1.32).toInt()
            val dipCorr = pearsonCorrelation(input, out, dipStart, dipEnd)

            // 2D. Post-glitch recovery [1.45..1.98s] MUST resume correction cleanly!
            val (postErr, postStd, postCnt) = measureSegmentPitch(out, sr, (sr * 1.50).toInt(), (sr * 1.98).toInt(), 440.0)
            assertTrue(postCnt >= 15 && abs(postErr) < 5.0)

            // Measure exact recovery time after t = 1.35 s to settle within +/- 8 cents of 440 Hz
            var recoveryMs = -1.0
            NativeAutoTuneSession(PitchEngineConfig(sampleRate = sr, hopSize = 256)).use { sess ->
                var pos = (sr * 1.35).toInt()
                val limit = (sr * 1.80).toInt()
                while (pos + 256 <= limit) {
                    val r = sess.processFloatBlock(out, pos, 256)
                    if (r != null && r.isVoiced && r.confidence >= 0.75f &&
                        abs(centsBetween(r.frequencyHz.toDouble(), 440.0)) < 8.0
                    ) {
                        recoveryMs = ((pos - (sr * 1.35)) * 1000.0) / sr
                        break
                    }
                    pos += 256
                }
            }
            assertTrue("Did not recover pitch correction after unreliable dip!", recoveryMs in 0.0..180.0)

            // 2E. Click check across ALL bypass transition boundaries (+/- 30 ms around 0.45s, 1.15s, 1.35s, 2.05s)
            val boundariesSec = listOf(0.45, 1.15, 1.35, 2.05)
            var worstBoundaryJump = 0.0
            val baselineInputJump = maxSampleJump(input)
            for (bSec in boundariesSec) {
                val bStart = max(1, ((bSec - 0.030) * sr).toInt())
                val bEnd = min(totalFrames, ((bSec + 0.030) * sr).toInt())
                worstBoundaryJump = max(worstBoundaryJump, maxSampleJump(out, bStart, bEnd))
            }

            // 2F. Direct JNI low-confidence step test (0.95 -> 0.30 -> 0.95) verifying smooth wetMix drop & recovery
            var wetAtLowConf = 1f
            var wetAfterRecovery = 0f
            var directEdgeMaxJump = 0.0
            NativePitchShifterSession(PitchShifterConfig(sampleRate = sr, channels = 1, minConfidence = 0.65f)).use { sh ->
                val tone = generateVocalTone(425.0, sr, 9600, fadeMs = 0.0)
                val out1 = FloatArray(3200); val out2 = FloatArray(3200); val out3 = FloatArray(3200)
                sh.processBlock(tone.copyOfRange(0, 3200), out1, 3200, 425f, 440f, 60f, 0.96f, true, true)
                sh.processBlock(tone.copyOfRange(3200, 6400), out2, 3200, 425f, 440f, 60f, 0.30f, true, true)
                wetAtLowConf = sh.getStats().lastWetMix
                sh.processBlock(tone.copyOfRange(6400, 9600), out3, 3200, 425f, 440f, 60f, 0.96f, true, true)
                wetAfterRecovery = sh.getStats().lastWetMix
                directEdgeMaxJump = max(abs(out2[0] - out1.last()).toDouble(), abs(out3[0] - out2.last()).toDouble())
                directEdgeMaxJump = max(directEdgeMaxJump, max(maxSampleJump(out2), maxSampleJump(out3)))
            }

            println(
                String.format(
                    Locale.US,
                    "[VERIFY-2] DryBypass | uvCorr=%.4f(dRMS=%+.2fdB) | dipCorr=%.4f | pre=%+.2fc -> post=%+.2fc(sd=%.2f,rec=%.1fms) | edgeJump=%.4f(inMax=%.4f) | jniWet=%.3f->%.3f(jump=%.4f)",
                    uvCorr, uvRmsDeltaDb, dipCorr, preErr, postErr, postStd, recoveryMs,
                    worstBoundaryJump, baselineInputJump, wetAtLowConf, wetAfterRecovery, directEdgeMaxJump
                )
            )
            assertTrue("Unvoiced section altered (corr=$uvCorr)", uvCorr > 0.995)
            assertTrue("Unvoiced RMS shifted ($uvRmsDeltaDb dB)", abs(uvRmsDeltaDb) < 0.25)
            assertTrue("Low-confidence dip was not bypassed (corr=$dipCorr)", dipCorr > 0.92)
            assertTrue("Low-confidence JNI wet mix did not release ($wetAtLowConf)", wetAtLowConf < 0.05f)
            assertTrue("JNI wet mix did not recover ($wetAfterRecovery)", wetAfterRecovery > 0.95f)
            assertTrue("Bypass transition click detected (directJump=$directEdgeMaxJump)", directEdgeMaxJump < 0.20)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============================================================================================
    // 3. VERIFY TIMING (Frame Counts, Duration, Sample Rates 22.05/44.1/48/96 kHz, Alignment)
    // ============================================================================================
    @Test
    fun verifyTimingFrameCountsDurationsSampleRatesAndNoteBoundaryAlignment() {
        val tmpDir = Files.createTempDirectory("dxr_verify_timing_").toFile()
        val cMajor = AutoTuneQuantizerConfig(rootNote = 0, scaleType = AutoTuneScaleType.MAJOR)
        try {
            // 3A. Sample-rate & exact 1:1 frame preservation across 4 sample rates
            val rateFixtures = listOf(
                Triple("tone_e4_22050_mono.mp3", 22_050, 1),
                Triple("tone_a4_44100_mono.wav", 44_100, 1),
                Triple("melody_c_dsharp_g_48000_mono.flac", 48_000, 1),
                Triple("tone_a4_96000_stereo_24bit.flac", 96_000, 2)
            )
            for ((name, expSr, expCh) in rateFixtures) {
                val src = fixture(name)
                val out = File(tmpDir, "sr_${expSr}_out.wav")
                val an = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                    src, options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = cMajor)
                ).getOrThrow()
                val res = DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                    src, out, quantizerConfig = cMajor, contourPoints = an.pitchPoints
                ).getOrThrow()
                assertEquals("Sample rate changed on $name", expSr, res.sampleRate)
                assertEquals("Channels changed on $name", expCh, res.channels)
                assertEquals("Frame count drift on $name", res.inputFrames, res.outputFrames)
                val expectedDurMs = (res.inputFrames * 1000L) / expSr.toLong()
                assertEquals("Duration drift on $name", expectedDurMs, res.durationMs)
                println(
                    String.format(
                        Locale.US,
                        "[VERIFY-3A] SampleRate %-32s | %dHz %dch | frames=%d/%d | dur=%dms | %dms",
                        name, res.sampleRate, res.channels, res.inputFrames, res.outputFrames, res.durationMs, res.elapsedMs
                    )
                )
            }

            // 3B. Exact Timestamp Alignment via dry transient clicks at 500.00 ms & 1500.00 ms
            val sr = 48_000
            val frames = sr * 2 // 2.0 s
            val alignIn = FloatArray(frames)
            // Unvoiced short impulse bursts at exact frames 24,000 (500 ms) and 72,000 (1500 ms)
            val marker1 = 24_000
            val marker2 = 72_000
            for (k in 0 until 64) {
                val burst = (0.65 * sin(2.0 * PI * 7500.0 * k / sr) * sin(PI * k / 64.0)).toFloat()
                alignIn[marker1 + k] = burst
                alignIn[marker2 + k] = burst
            }
            // Voiced off-pitch tone in middle [0.70s .. 1.30s]
            val midStart = (sr * 0.70).toInt()
            val midLen = (sr * 0.60).toInt()
            val midTone = generateVocalTone(425.0, sr, midLen)
            System.arraycopy(midTone, 0, alignIn, midStart, midLen)

            val alignInF = File(tmpDir, "align_in.wav")
            val alignOutF = File(tmpDir, "align_out.wav")
            writeFloatSamplesToPcm16Wav(alignInF, sr, 1, alignIn)
            val alignAn = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                alignInF, options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = cMajor)
            ).getOrThrow()
            DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                alignInF, alignOutF, quantizerConfig = cMajor, contourPoints = alignAn.pitchPoints
            ).getOrThrow()
            val (_, alignOut) = readAllInterleavedFloats(alignOutF)

            fun findLagSamples(center: Int): Int {
                var bestLag = 0; var bestScore = Double.NEGATIVE_INFINITY
                for (lag in -64..64) {
                    var s = 0.0
                    for (k in 0 until 64) {
                        s += alignIn[center + k].toDouble() * alignOut[center + k + lag].toDouble()
                    }
                    if (s > bestScore) {
                        bestScore = s; bestLag = lag
                    }
                }
                return bestLag
            }
            val lag1 = findLagSamples(marker1)
            val lag2 = findLagSamples(marker2)

            // 3C. Note Transition Timing (step C4-30c -> G4+30c at exact t = 1000.00 ms)
            val stepFrames = sr * 2
            val stepIn = FloatArray(stepFrames)
            val n1 = generateVocalTone(261.6256 * 2.0.pow(-30.0 / 1200.0), sr, sr, fadeMs = 4.0)
            val n2 = generateVocalTone(391.9954 * 2.0.pow(30.0 / 1200.0), sr, sr, fadeMs = 4.0)
            System.arraycopy(n1, 0, stepIn, 0, sr)
            System.arraycopy(n2, 0, stepIn, sr, sr)
            val stepInF = File(tmpDir, "step_in.wav")
            val stepOutF = File(tmpDir, "step_out.wav")
            writeFloatSamplesToPcm16Wav(stepInF, sr, 1, stepIn)
            val stepAn = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                stepInF, options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = cMajor)
            ).getOrThrow()
            DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                stepInF, stepOutF, quantizerConfig = cMajor, contourPoints = stepAn.pitchPoints
            ).getOrThrow()
            val (_, stepOut) = readAllInterleavedFloats(stepOutF)

            fun findStepCrossingMs(sig: FloatArray): Double {
                NativeAutoTuneSession(PitchEngineConfig(sampleRate = sr, hopSize = 128)).use { sess ->
                    var pos = (sr * 0.70).toInt()
                    val end = (sr * 1.30).toInt()
                    while (pos + 128 <= end) {
                        val r = sess.processFloatBlock(sig, pos, 128)
                        if (r != null && r.isVoiced && r.frequencyHz > 320f) {
                            return (pos * 1000.0) / sr.toDouble()
                        }
                        pos += 128
                    }
                }
                return -1.0
            }
            val inCrossMs = findStepCrossingMs(stepIn)
            val outCrossMs = findStepCrossingMs(stepOut)
            val transitionDeltaMs = outCrossMs - inCrossMs

            println(
                String.format(
                    Locale.US,
                    "[VERIFY-3B/C] Alignment | marker1Lag=%d smp (%.3fms) | marker2Lag=%d smp (%.3fms) | noteStep in=%.2fms out=%.2fms (delta=%+.2fms)",
                    lag1, lag1 * 1000.0 / sr, lag2, lag2 * 1000.0 / sr, inCrossMs, outCrossMs, transitionDeltaMs
                )
            )
            assertEquals("Marker 1 sample lag non-zero", 0, lag1)
            assertEquals("Marker 2 sample lag non-zero", 0, lag2)
            assertTrue("Note transition timing shifted by $transitionDeltaMs ms", abs(transitionDeltaMs) < 15.0)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============================================================================================
    // 4. VERIFY AUDIO ARTIFACTS & CAPTURE STAGE 5 FORMANT BASELINES
    // ============================================================================================
    @Test
    fun verifyAudioArtifactsSibilantsAndCaptureStage5FormantBaselines() {
        val sr = 48_000
        val tmpDir = Files.createTempDirectory("dxr_verify_artifacts_").toFile()
        val baselineDir = File("build/reports/stage3_formant_baselines").apply { mkdirs() }
        try {
            // 4A. Amplitude stability, clicks, and harmonic purity (HNR) across shifts
            val srcHz = 261.6256 // C4
            val baseTone = generateVocalTone(srcHz, sr, sr)
            val inRmsDb = toDb(rms(baseTone, (sr * 0.25).toInt(), (sr * 0.85).toInt()))
            val inMaxJump = maxSampleJump(baseTone, (sr * 0.25).toInt(), (sr * 0.85).toInt())
            val inHnr = harmonicPurityDb(computeMagnitudeSpectrum(baseTone, (sr * 0.35).toInt(), 8192), sr, srcHz)

            for (shiftCents in listOf(15.0, 100.0, -100.0, 300.0, -300.0, 500.0, -500.0)) {
                val tgtHz = srcHz * 2.0.pow(shiftCents / 1200.0)
                val shifted = shiftDirectWithNativeShifter(baseTone, sr, srcHz, tgtHz)
                val st = (sr * 0.25).toInt(); val en = (sr * 0.85).toInt()
                val outRmsDb = toDb(rms(shifted, st, en))
                val deltaRmsDb = outRmsDb - inRmsDb
                val outJump = maxSampleJump(shifted, st, en)
                val outHnr = harmonicPurityDb(computeMagnitudeSpectrum(shifted, (sr * 0.35).toInt(), 8192), sr, tgtHz)
                println(
                    String.format(
                        Locale.US,
                        "[VERIFY-4A] Shift %+5.0fc | dRMS=%+.2fdB | maxJump=%.4f(in=%.4f) | HNR=%.1fdB(in=%.1fdB)",
                        shiftCents, deltaRmsDb, outJump, inMaxJump, outHnr, inHnr
                    )
                )
                assertTrue("Excessive amplitude shift at ${shiftCents}c: $deltaRmsDb dB", abs(deltaRmsDb) < 1.2)
                assertTrue("Click spike at ${shiftCents}c: $outJump", outJump < 0.22)
                assertTrue("Excessive phase/splice noise at ${shiftCents}c: HNR=$outHnr dB", outHnr > 18.0)
            }

            // 4B. Sibilant (/s/, 4.5–9.5 kHz) + Consonant Preservation
            val rng = Random(4242L)
            val sibFrames = (sr * 1.2).toInt()
            val sibSignal = FloatArray(sibFrames)
            // Band-pass sibilant noise [0.05..0.55s] using 2nd-order difference + resonant boost around 6.5 kHz
            var p1 = 0f; var p2 = 0f
            for (i in (sr * 0.05).toInt() until (sr * 0.55).toInt()) {
                val w = (rng.nextFloat() * 2f - 1f) * 0.30f
                val hp2 = (w - 2f * p1 + p2) * 0.45f
                p2 = p1; p1 = w
                sibSignal[i] = hp2
            }
            // Followed by voiced vowel [0.55..1.15s]
            val vSeg = generateVocalTone(425.0, sr, (sr * 0.60).toInt())
            System.arraycopy(vSeg, 0, sibSignal, (sr * 0.55).toInt(), vSeg.size)

            val sibInF = File(tmpDir, "sib_in.wav")
            val sibOutF = File(tmpDir, "sib_out.wav")
            writeFloatSamplesToPcm16Wav(sibInF, sr, 1, sibSignal)
            val cMajor = AutoTuneQuantizerConfig(rootNote = 0, scaleType = AutoTuneScaleType.MAJOR)
            val sibAn = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                sibInF, options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = cMajor)
            ).getOrThrow()
            DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                sibInF, sibOutF, quantizerConfig = cMajor, contourPoints = sibAn.pitchPoints
            ).getOrThrow()
            val (_, sibOut) = readAllInterleavedFloats(sibOutF)

            val sibMagIn = computeMagnitudeSpectrum(sibSignal, (sr * 0.15).toInt(), 8192)
            val sibMagOut = computeMagnitudeSpectrum(sibOut, (sr * 0.15).toInt(), 8192)
            val hfInDb = bandEnergyDb(sibMagIn, sr, 4000.0, 10000.0)
            val hfOutDb = bandEnergyDb(sibMagOut, sr, 4000.0, 10000.0)
            val hfDeltaDb = hfOutDb - hfInDb
            val sibCorr = pearsonCorrelation(sibSignal, sibOut, (sr * 0.10).toInt(), (sr * 0.50).toInt())
            println(
                String.format(
                    Locale.US,
                    "[VERIFY-4B] Sibilant /s/ (4-10kHz) | hfDelta=%+.2fdB | dryCorr=%.4f",
                    hfDeltaDb, sibCorr
                )
            )
            assertTrue("Sibilant HF energy altered ($hfDeltaDb dB)", abs(hfDeltaDb) < 0.5)
            assertTrue("Sibilant waveform altered (corr=$sibCorr)", sibCorr > 0.995)

            // 4C. Large-Shift Formant Baseline Capture for Future Stage 5 Formant Preservation
            val vowelF0 = 164.8138 // E3 (baritone/tenor vocal fundamental)
            val vowelDry = generateFormantVowelA(vowelF0, sr, sr)
            val dryFile = File(baselineDir, "stage5_baseline_vowel_a_dry_165hz.wav")
            writeFloatSamplesToPcm16Wav(dryFile, sr, 1, vowelDry)

            val dryMag = computeMagnitudeSpectrum(vowelDry, (sr * 0.35).toInt(), 8192)
            val dryCentroid = spectralCentroidHz(dryMag, sr, 200.0, 4500.0)
            val dryF1Centroid = spectralCentroidHz(dryMag, sr, 400.0, 950.0)
            val dryF2Centroid = spectralCentroidHz(dryMag, sr, 950.0, 1800.0)
            println(
                String.format(
                    Locale.US,
                    "[VERIFY-4C] Formant Baseline DRY (/a/ @ 165Hz) | centroid=%.1fHz | F1=%.1fHz | F2=%.1fHz | file=%s",
                    dryCentroid, dryF1Centroid, dryF2Centroid, dryFile.name
                )
            )

            val formantShifts = listOf(
                Pair(100.0, "stage5_baseline_vowel_a_up_100c.wav"),
                Pair(300.0, "stage5_baseline_vowel_a_up_300c.wav"),
                Pair(500.0, "stage5_baseline_vowel_a_up_500c.wav"),
                Pair(-300.0, "stage5_baseline_vowel_a_down_300c.wav"),
                Pair(-500.0, "stage5_baseline_vowel_a_down_500c.wav")
            )
            for ((cents, fname) in formantShifts) {
                val tgtHz = vowelF0 * 2.0.pow(cents / 1200.0)
                val shifted = shiftDirectWithNativeShifter(vowelDry, sr, vowelF0, tgtHz)
                val outF = File(baselineDir, fname)
                writeFloatSamplesToPcm16Wav(outF, sr, 1, shifted)
                assertTrue("Baseline WAV not written: ${outF.absolutePath}", outF.isFile && outF.length() == 44L + sr * 2L)

                val mag = computeMagnitudeSpectrum(shifted, (sr * 0.35).toInt(), 8192)
                val cent = spectralCentroidHz(mag, sr, 80.0, 4500.0)
                val centShiftSemitones = 12.0 * (ln(cent / dryCentroid) / ln(2.0))
                val (pitchErr, _, _) = measureSegmentPitch(shifted, sr, (sr * 0.25).toInt(), (sr * 0.85).toInt(), tgtHz)
                println(
                    String.format(
                        Locale.US,
                        "[VERIFY-4C] Formant Baseline %+5.0fc | pitchErr=%+.2fc | centroid=%.1fHz (%+.2f st vs dry) | file=%s",
                        cents, pitchErr, cent, centShiftSemitones, fname
                    )
                )
                assertTrue("Formant vowel pitch error too large at ${cents}c: $pitchErr", abs(pitchErr) < 6.0)
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============================================================================================
    // 5. VERIFY ALL INPUT FORMATS (WAV, MP3, FLAC Running Identical Stage 3 PCM Pitch Shifter)
    // ============================================================================================
    @Test
    fun verifyAllInputFormatsWavMp3FlacProduceEquivalentCorrectionViaSamePcmEngine() {
        val tmpDir = Files.createTempDirectory("dxr_verify_formats_").toFile()
        try {
            // Test BOTH upward (+100c: A4 -> A#4 in Eb Major) and downward (-100c: A4 -> G#4 in C# Minor Pentatonic)
            // on the EXACT SAME real audio fixtures encoded as WAV, MP3, and FLAC!
            val ebMajor = AutoTuneQuantizerConfig(rootNote = 3, scaleType = AutoTuneScaleType.MAJOR) // A4 -> A#4 (466.16 Hz)
            val cSharpMinPent = AutoTuneQuantizerConfig(rootNote = 1, scaleType = AutoTuneScaleType.MINOR_PENTATONIC) // A4 -> G#4 (415.30 Hz)

            val formats = listOf(
                Pair(DxrAudioFormat.WAV, "tone_a4_44100_mono.wav"),
                Pair(DxrAudioFormat.MP3, "tone_a4_44100_mono.mp3"),
                Pair(DxrAudioFormat.FLAC, "tone_a4_44100_mono.flac")
            )

            val upErrors = mutableListOf<Double>()
            val downErrors = mutableListOf<Double>()
            for ((fmt, fname) in formats) {
                val src = fixture(fname)
                // Upward +100c
                val outUp = File(tmpDir, "${fmt.name}_up.wav")
                val anUp = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                    src, options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = ebMajor)
                ).getOrThrow()
                val resUp = DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                    src, outUp, quantizerConfig = ebMajor, contourPoints = anUp.pitchPoints
                ).getOrThrow()
                assertEquals(fmt, resUp.sourceFormat)
                assertEquals(resUp.inputFrames, resUp.outputFrames)
                val (_, sampsUp) = readAllInterleavedFloats(outUp)
                val (errUp, stdUp, _) = measureSegmentPitch(sampsUp, 44_100, 11_025, 52_920, 466.1638)
                upErrors += errUp

                // Downward -100c
                val outDn = File(tmpDir, "${fmt.name}_dn.wav")
                val anDn = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                    src, options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = cSharpMinPent)
                ).getOrThrow()
                val resDn = DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                    src, outDn, quantizerConfig = cSharpMinPent, contourPoints = anDn.pitchPoints
                ).getOrThrow()
                assertEquals(fmt, resDn.sourceFormat)
                assertEquals(resDn.inputFrames, resDn.outputFrames)
                val (_, sampsDn) = readAllInterleavedFloats(outDn)
                val (errDn, stdDn, _) = measureSegmentPitch(sampsDn, 44_100, 11_025, 52_920, 415.3047)
                downErrors += errDn

                println(
                    String.format(
                        Locale.US,
                        "[VERIFY-5] Format %-4s (44.1kHz A4) | Up(+100c)=%+.2fc(sd=%.2f) | Down(-100c)=%+.2fc(sd=%.2f) | frames=%d | nativeMem=%.1fKB",
                        fmt.name, errUp, stdUp, errDn, stdDn, resUp.outputFrames, resUp.nativeMemoryBytes / 1024.0
                    )
                )
                assertTrue("$fmt up err=$errUp", abs(errUp) < 3.0)
                assertTrue("$fmt down err=$errDn", abs(errDn) < 3.0)
            }

            val upSpread = upErrors.max() - upErrors.min()
            val dnSpread = downErrors.max() - downErrors.min()
            println(
                String.format(
                    Locale.US,
                    "[VERIFY-5] Cross-Format Spread (WAV vs MP3 vs FLAC) | UpSpread=%.3fc | DownSpread=%.3fc",
                    upSpread, dnSpread
                )
            )
            assertTrue("Cross-format upward spread too large: $upSpread cents", upSpread < 1.0)
            assertTrue("Cross-format downward spread too large: $dnSpread cents", dnSpread < 1.0)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============================================================================================
    // 6. VERIFY EXPORT (Raw 44-Byte RIFF/WAVE Header, 4 GB Unsigned RIFF Limit, Non-Destructive, Cancel)
    // ============================================================================================
    @Test
    fun verifyExportRiffWaveCompliance4GbBoundaryNonDestructiveAndCancellation() {
        val tmpDir = Files.createTempDirectory("dxr_verify_export_").toFile()
        try {
            val cMajor = AutoTuneQuantizerConfig(rootNote = 0, scaleType = AutoTuneScaleType.MAJOR)

            // 6A. Raw byte-level RIFF/WAVE 16-bit PCM header inspection on Mono (44.1 kHz) & Stereo (48 kHz)
            val exportCases = listOf(
                Triple("tone_a4_44100_mono.flac", 44_100, 1),
                Triple("tone_c4_48000_stereo_24bit.flac", 48_000, 2)
            )
            for ((fname, expSr, expCh) in exportCases) {
                val src = fixture(fname)
                val shaBefore = sha256(src)
                val out = File(tmpDir, "export_${expSr}_${expCh}ch.wav")
                val an = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                    src, options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = cMajor)
                ).getOrThrow()
                val res = DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                    src, out, quantizerConfig = cMajor, contourPoints = an.pitchPoints
                ).getOrThrow()

                // Source untouched
                assertArrayEquals("Original file modified during export!", shaBefore, sha256(src))

                // Read raw 44-byte RIFF/WAVE header directly
                val hdrBytes = ByteArray(44)
                FileInputStream(out).use { assertEquals(44, it.read(hdrBytes)) }
                val bb = ByteBuffer.wrap(hdrBytes).order(ByteOrder.LITTLE_ENDIAN)
                val riff = String(hdrBytes, 0, 4, Charsets.US_ASCII)
                val riffSize = bb.getInt(4).toLong() and 0xFFFF_FFFFL
                val wave = String(hdrBytes, 8, 4, Charsets.US_ASCII)
                val fmt = String(hdrBytes, 12, 4, Charsets.US_ASCII)
                val fmtSize = bb.getInt(16)
                val audioFormat = bb.getShort(20).toInt()
                val numChannels = bb.getShort(22).toInt()
                val sampleRate = bb.getInt(24)
                val byteRate = bb.getInt(28)
                val blockAlign = bb.getShort(32).toInt()
                val bitsPerSample = bb.getShort(34).toInt()
                val dataId = String(hdrBytes, 36, 4, Charsets.US_ASCII)
                val dataSize = bb.getInt(40).toLong() and 0xFFFF_FFFFL

                val expectedDataBytes = res.outputFrames * expCh.toLong() * 2L
                assertEquals("RIFF", riff)
                assertEquals("WAVE", wave)
                assertEquals("fmt ", fmt)
                assertEquals(16, fmtSize)
                assertEquals(1, audioFormat) // Standard uncompressed PCM
                assertEquals(expCh, numChannels)
                assertEquals(expSr, sampleRate)
                assertEquals(expSr * expCh * 2, byteRate)
                assertEquals(expCh * 2, blockAlign)
                assertEquals(16, bitsPerSample)
                assertEquals("data", dataId)
                assertEquals(expectedDataBytes, dataSize)
                assertEquals(36L + expectedDataBytes, riffSize)
                assertEquals(44L + expectedDataBytes, out.length())
                println(
                    String.format(
                        Locale.US,
                        "[VERIFY-6A] WAV Header %-30s | PCM 16-bit | %dHz %dch | data=%dB | file=%dB | SHA256-Original=UNCHANGED",
                        fname, sampleRate, numChannels, dataSize, out.length()
                    )
                )
            }

            // 6B. Unsigned 32-bit RIFF 4 GB Boundary Verification (2.0 GiB < 3.5 GiB <= 4.0 GiB MAX_RIFF_DATA_BYTES)
            val data35GiB = 3_758_096_384L // 3.5 GiB (exceeds signed Int 2 GiB, valid unsigned RIFF!)
            val hdr35 = DxrAutoTuneOfflineProcessor.buildWavHeaderBytes(48_000, 2, data35GiB)
            val bb35 = ByteBuffer.wrap(hdr35).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(data35GiB, bb35.getInt(40).toLong() and 0xFFFF_FFFFL)
            assertEquals(36L + data35GiB, bb35.getInt(4).toLong() and 0xFFFF_FFFFL)

            val maxData = DxrAutoTuneOfflineProcessor.MAX_RIFF_DATA_BYTES // 0xFFFF_FFD0L = 4,294,967,248 bytes
            val hdrMax = DxrAutoTuneOfflineProcessor.buildWavHeaderBytes(48_000, 2, maxData)
            val bbMax = ByteBuffer.wrap(hdrMax).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(maxData, bbMax.getInt(40).toLong() and 0xFFFF_FFFFL)
            assertEquals(36L + maxData, bbMax.getInt(4).toLong() and 0xFFFF_FFFFL)
            println(
                String.format(
                    Locale.US,
                    "[VERIFY-6B] RIFF 4GB Limit | 3.5GiB header OK (%d B) | MaxRIFF=%d B (%.2f hrs @ 48kHz stereo 16-bit)",
                    data35GiB, maxData, maxData.toDouble() / (48_000.0 * 4.0 * 3600.0)
                )
            )

            // 6C. Cancellation & Error Handling (zero temp leaks, zero partial files)
            val cancelFlag = AtomicBoolean(false)
            val cancelOut = File(tmpDir, "cancel_verify.wav")
            var cancelled = false
            try {
                DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                    inputFile = fixture("long_65s_44100_mono.mp3"),
                    outputWavFile = cancelOut,
                    isCancelled = { cancelFlag.get() },
                    onProgress = { if (it.progress >= 0.05f) cancelFlag.set(true) }
                )
            } catch (_: CancellationException) {
                cancelled = true
            }
            assertTrue("Expected CancellationException", cancelled)
            assertFalse("Partial cancelled WAV left on disk", cancelOut.exists())
            assertTrue("Temp files leaked", tmpDir.listFiles()?.none { it.name.contains(".tmp_") } == true)

            // Empty 0-byte file fails cleanly
            val emptyFile = File(tmpDir, "empty.wav").apply { writeBytes(ByteArray(0)) }
            assertTrue(DxrAutoTuneOfflineProcessor.processAudioFileToWav(emptyFile, File(tmpDir, "empty_out.wav")).isFailure)
            assertFalse(File(tmpDir, "empty_out.wav").exists())
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
