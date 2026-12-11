package studio.dxr.pluginstudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import studio.dxr.pluginstudio.autotune.DxrAutoTuneNativeBridge
import studio.dxr.pluginstudio.autotune.NativeAutoTuneSession
import studio.dxr.pluginstudio.autotune.PitchDetectionResult
import studio.dxr.pluginstudio.autotune.PitchEngineConfig
import java.io.File
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * DXR Custom AutoTune — Stage 1 Native C++ & Real JNI Verification Suite.
 *
 * Loads the compiled native shared library (`libdxr_autotune_host.so`, built from the exact
 * Android NDK C++17 sources `dxr_fft.cpp`, `dxr_pitch_detector.cpp`, `dxr_autotune_engine.cpp`,
 * and `dxr_autotune_jni.cpp`) directly into the JVM via JNI and exercises all synthetic PCM
 * categories, streaming block boundaries, SPSC ring buffer transfer, and JNI safety guards.
 */
class DxrAutoTuneJniTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun loadHostNativeLibrary() {
            val candidates = listOf(
                File("build/dxr_autotune_host/libdxr_autotune_host.so"),
                File("app/build/dxr_autotune_host/libdxr_autotune_host.so")
            )
            val libFile = candidates.firstOrNull { it.exists() }
                ?: error(
                    "Native host JNI library not found. Build libdxr_autotune_host.so before running JVM JNI tests. " +
                        "Searched: ${candidates.joinToString { it.absolutePath }}"
                )
            val loaded = DxrAutoTuneNativeBridge.loadFromAbsolutePath(libFile.absolutePath)
            assertTrue("Failed to load host JNI library: ${DxrAutoTuneNativeBridge.lastLoadError}", loaded)
        }

        private fun centsError(detectedHz: Float, expectedHz: Double): Double {
            return 1200.0 * (ln(detectedHz.toDouble() / expectedHz) / ln(2.0))
        }

        private fun generateSine(freqHz: Double, sampleRate: Int, frames: Int, amplitude: Float = 0.5f): FloatArray {
            return FloatArray(frames) { i ->
                (amplitude * sin(2.0 * PI * freqHz * i / sampleRate)).toFloat()
            }
        }

        private fun generatePcm16Sine(freqHz: Double, sampleRate: Int, frames: Int, amplitude: Float = 0.5f): ShortArray {
            return ShortArray(frames) { i ->
                val s = amplitude * sin(2.0 * PI * freqHz * i / sampleRate)
                (s.coerceIn(-1.0, 1.0) * 32767.0).roundToInt().toShort()
            }
        }
    }

    // 1. Known sine-wave frequencies across multiple octaves
    @Test
    fun test01_knownSineWaveFrequencies_detectExactNoteOctaveAndSubTwoCentAccuracy() {
        data class ToneCase(val hz: Double, val expectedNote: String, val expectedOctave: Int, val expectedMidi: Int)
        val cases = listOf(
            ToneCase(110.00, "A", 2, 45),
            ToneCase(130.8128, "C", 3, 48),
            ToneCase(195.9977, "G", 3, 55),
            ToneCase(261.6256, "C", 4, 60),
            ToneCase(329.6276, "E", 4, 64),
            ToneCase(440.00, "A", 4, 69),
            ToneCase(587.3295, "D", 5, 74),
            ToneCase(880.00, "A", 5, 81)
        )

        NativeAutoTuneSession(PitchEngineConfig(sampleRate = 48_000)).use { session ->
            assertTrue(session.isReady)
            for (tc in cases) {
                session.reset()
                val res = session.processFloatBlock(generateSine(tc.hz, 48_000, 6_144))
                assertNotNull(res)
                assertTrue("Expected voiced for ${tc.hz} Hz", res!!.isVoiced)
                assertEquals("Wrong note for ${tc.hz} Hz", tc.expectedNote, res.noteName)
                assertEquals("Wrong octave for ${tc.hz} Hz", tc.expectedOctave, res.octave)
                assertEquals("Wrong MIDI note for ${tc.hz} Hz", tc.expectedMidi, res.midiNote)
                val err = abs(centsError(res.frequencyHz, tc.hz))
                assertTrue("Expected < 2.0 cents error for ${tc.hz} Hz, got $err cents", err < 2.0)
                assertTrue("Expected high confidence > 0.95, got ${res.confidence}", res.confidence > 0.95f)
            }
        }
    }

    // 2. Low and high vocal range extremes (E2 bass ~82.41 Hz through C6 soprano ~1046.50 Hz)
    @Test
    fun test02_lowAndHighVocalRanges_trackBassToSopranoAccurately() {
        NativeAutoTuneSession(PitchEngineConfig(sampleRate = 48_000)).use { session ->
            val lowBass = session.processFloatBlock(generateSine(82.4069, 48_000, 8_192))!!
            assertTrue(lowBass.isVoiced)
            assertEquals("E2", lowBass.noteWithOctave)
            assertTrue(abs(centsError(lowBass.frequencyHz, 82.4069)) < 3.0)

            session.reset()
            val lowC2 = session.processFloatBlock(generateSine(73.4162, 48_000, 8_192))!! // D2
            assertTrue(lowC2.isVoiced)
            assertEquals("D2", lowC2.noteWithOctave)
            assertTrue(abs(centsError(lowC2.frequencyHz, 73.4162)) < 3.0)

            session.reset()
            val highSoprano = session.processFloatBlock(generateSine(1046.5023, 48_000, 6_144))!! // C6
            assertTrue(highSoprano.isVoiced)
            assertEquals("C6", highSoprano.noteWithOctave)
            assertTrue(abs(centsError(highSoprano.frequencyHz, 1046.5023)) < 3.0)
        }
    }

    // 3. Continuous frequency sweep (C3 -> C5)
    @Test
    fun test03_frequencySweep_tracksMonotonicallyAcrossOctaves() {
        val sr = 48_000
        val totalFrames = sr // 1.0 second linear-log sweep 130.81 Hz -> 523.25 Hz
        val fStart = 130.8128
        val fEnd = 523.2511
        val sweep = FloatArray(totalFrames)
        var phase = 0.0
        for (i in 0 until totalFrames) {
            val frac = i.toDouble() / totalFrames
            val instFreq = fStart * Math.pow(fEnd / fStart, frac)
            phase += 2.0 * PI * instFreq / sr
            sweep[i] = (0.5 * sin(phase)).toFloat()
        }

        val detectedTrack = mutableListOf<Float>()
        NativeAutoTuneSession(PitchEngineConfig(sampleRate = sr)).use { session ->
            val block = 512
            var pos = 0
            while (pos + block <= sweep.size) {
                val res = session.processFloatBlock(sweep, pos, block)!!
                if (res.isVoiced && pos >= 4096) {
                    detectedTrack.add(res.frequencyHz)
                }
                pos += block
            }
        }

        assertTrue("Expected > 60 voiced sweep hops, got ${detectedTrack.size}", detectedTrack.size > 60)
        assertTrue("Expected sweep start near 140-185 Hz, got ${detectedTrack.first()}", detectedTrack.first() in 130f..190f)
        assertTrue("Expected sweep end near 460-530 Hz, got ${detectedTrack.last()}", detectedTrack.last() in 450f..535f)
        assertTrue("Expected final frequency strictly > 2.5x initial", detectedTrack.last() > detectedTrack.first() * 2.5f)
    }

    // 4. Vibrato tracking (440 Hz carrier, +/-45 cents at 5.5 Hz modulation)
    @Test
    fun test04_vibrato_tracksFrequencyModulationExcursionsAccurately() {
        val sr = 48_000
        val totalFrames = sr // 1.0 s (~5.5 vibrato cycles)
        val carrierHz = 440.0
        val vibratoRateHz = 5.5
        val vibratoDepthSemitones = 0.45 // +/- 45 cents
        val signal = FloatArray(totalFrames)
        var phase = 0.0
        for (i in 0 until totalFrames) {
            val t = i.toDouble() / sr
            val semiOffset = vibratoDepthSemitones * sin(2.0 * PI * vibratoRateHz * t)
            val instHz = carrierHz * Math.pow(2.0, semiOffset / 12.0)
            phase += 2.0 * PI * instHz / sr
            signal[i] = (0.5 * sin(phase)).toFloat()
        }

        var minFreq = Float.MAX_VALUE
        var maxFreq = 0f
        var voicedHops = 0

        NativeAutoTuneSession(PitchEngineConfig(sampleRate = sr)).use { session ->
            val block = 256
            var pos = 0
            while (pos + block <= signal.size) {
                val res = session.processFloatBlock(signal, pos, block)!!
                if (res.isVoiced && pos >= 4096) {
                    minFreq = min(minFreq, res.frequencyHz)
                    maxFreq = max(maxFreq, res.frequencyHz)
                    voicedHops++
                }
                pos += block
            }
        }

        assertTrue("Expected continuous voiced vibrato tracking, got $voicedHops hops", voicedHops > 140)
        // +/-45 cents around 440 Hz spans roughly 428.7 Hz .. 451.6 Hz
        assertTrue("Expected vibrato lower excursion <= 434 Hz, got $minFreq", minFreq <= 434f)
        assertTrue("Expected vibrato upper excursion >= 446 Hz, got $maxFreq", maxFreq >= 446f)
        val meanFreq = (minFreq + maxFreq) * 0.5f
        assertTrue("Expected vibrato center near 440 Hz, got $meanFreq", abs(meanFreq - 440f) < 5f)
    }

    // 5. Harmonic-rich signals (strong 2nd/3rd harmonics must NOT be mistaken for fundamental!)
    @Test
    fun test05_harmonicRichSignals_neverMistakeStrongUpperHarmonicsForFundamental() {
        val sr = 48_000
        val testFundamentals = listOf(110.0, 146.832, 196.0, 261.6256, 329.6276)

        NativeAutoTuneSession(PitchEngineConfig(sampleRate = sr)).use { session ->
            for (f0 in testFundamentals) {
                session.reset()
                // Fundamental weaker than 2nd and 3rd harmonics (mimicking bright vocal formants)
                val sig = FloatArray(6_144) { i ->
                    val t = i.toDouble() / sr
                    val raw =
                        0.20 * sin(2.0 * PI * f0 * t) +
                            0.50 * sin(2.0 * PI * (2.0 * f0) * t + 0.5) +
                            0.38 * sin(2.0 * PI * (3.0 * f0) * t + 1.2) +
                            0.18 * sin(2.0 * PI * (4.0 * f0) * t + 2.0) +
                            0.10 * sin(2.0 * PI * (5.0 * f0) * t + 0.3)
                    (raw * 0.55).toFloat()
                }
                val res = session.processFloatBlock(sig)!!
                assertTrue("Expected voiced harmonic signal at $f0 Hz", res.isVoiced)
                val err = abs(centsError(res.frequencyHz, f0))
                assertTrue(
                    "Harmonic error at f0=$f0 Hz: detected=${res.frequencyHz} Hz (err=$err cents)",
                    err < 5.0
                )
            }
        }
    }

    // 6. Silence rejection
    @Test
    fun test06_silenceAndNearSilence_reportUnvoicedWithZeroConfidence() {
        NativeAutoTuneSession(PitchEngineConfig(sampleRate = 48_000)).use { session ->
            val zeros = FloatArray(4_096)
            val resZero = session.processFloatBlock(zeros)!!
            assertFalse(resZero.isVoiced)
            assertEquals(0f, resZero.confidence, 0.001f)
            assertEquals("--", resZero.noteWithOctave)

            session.reset()
            val tiny = generateSine(440.0, 48_000, 4_096, amplitude = 0.0001f) // ~ -80 dBFS
            val resTiny = session.processFloatBlock(tiny)!!
            assertFalse(resTiny.isVoiced)
            assertEquals(0f, resTiny.confidence, 0.001f)
        }
    }

    // 7. Broadband noise & Unvoiced vocal fricatives (/s/, /f/)
    @Test
    fun test07_whiteNoiseAndUnvoicedFricatives_rejectedAsUnvoiced() {
        val rng = Random(2026L)
        val noise = FloatArray(8_192) { ((rng.nextDouble() * 2.0 - 1.0) * 0.35).toFloat() }

        // High-pass filtered noise simulating unvoiced consonant /s/ or /sh/
        val fricative = FloatArray(8_192)
        var prev = 0.0
        for (i in fricative.indices) {
            val cur = (rng.nextDouble() * 2.0 - 1.0) * 0.4
            fricative[i] = ((cur - prev) * 0.7).toFloat()
            prev = cur
        }

        NativeAutoTuneSession(PitchEngineConfig(sampleRate = 48_000)).use { session ->
            val resNoise = session.processFloatBlock(noise)!!
            assertFalse("White noise should be unvoiced", resNoise.isVoiced)
            assertTrue("Expected low noise confidence < 0.5, got ${resNoise.confidence}", resNoise.confidence < 0.5f)
            assertTrue("Input level should still register non-silent noise", resNoise.levelDb > -30f)

            session.reset()
            val resFric = session.processFloatBlock(fricative)!!
            assertFalse("Unvoiced fricative should be unvoiced", resFric.isVoiced)
            assertTrue("Expected low fricative confidence < 0.4, got ${resFric.confidence}", resFric.confidence < 0.4f)
        }
    }

    // 8. Pitch transitions (A3 -> E4 -> C5)
    @Test
    fun test08_pitchTransitions_settleQuicklyOntoEachNewNote() {
        val sr = 48_000
        val segFrames = 7_680 // 160 ms per note
        val seq = FloatArray(segFrames * 3)
        val notes = listOf(220.0, 329.6276, 523.2511) // A3, E4, C5
        for (idx in notes.indices) {
            val tone = generateSine(notes[idx], sr, segFrames, 0.5f)
            System.arraycopy(tone, 0, seq, idx * segFrames, segFrames)
        }

        val endResults = mutableListOf<PitchDetectionResult>()
        NativeAutoTuneSession(PitchEngineConfig(sampleRate = sr)).use { session ->
            for (idx in notes.indices) {
                val res = session.processFloatBlock(seq, idx * segFrames, segFrames)!!
                endResults.add(res)
            }
        }

        assertEquals("A3", endResults[0].noteWithOctave)
        assertEquals("E4", endResults[1].noteWithOctave)
        assertEquals("C5", endResults[2].noteWithOctave)
    }

    // 9. Different sample rates (16k, 22.05k, 44.1k, 48k, 96k)
    @Test
    fun test09_multipleSampleRates_scaleWindowAndDetectAccurately() {
        val sampleRates = listOf(16_000, 22_050, 44_100, 48_000, 96_000)
        for (sr in sampleRates) {
            NativeAutoTuneSession(PitchEngineConfig(sampleRate = sr)).use { session ->
                val frames = max(4_096, sr / 5)
                val res = session.processFloatBlock(generateSine(293.6648, sr, frames))!! // D4
                assertTrue("Expected voiced at $sr Hz", res.isVoiced)
                assertEquals("Expected D4 at $sr Hz", "D4", res.noteWithOctave)
                val err = abs(centsError(res.frequencyHz, 293.6648))
                assertTrue("Expected < 2.5 cents error at $sr Hz, got $err", err < 2.5)
                assertTrue("Algorithmic latency must be positive", res.algorithmicLatencyMs > 0f)
            }
        }
    }

    // 10. Different block sizes & consecutive streaming blocks split across unaligned boundaries
    @Test
    fun test10_differentBlockSizesAndUnalignedStreaming_matchSingleShotAccuracy() {
        val sr = 48_000
        val fullSignal = generateSine(391.9954, sr, 8_192) // G4
        val blockSizes = listOf(64, 128, 256, 333, 512, 1024, 2048)

        for (bs in blockSizes) {
            NativeAutoTuneSession(PitchEngineConfig(sampleRate = sr)).use { session ->
                var pos = 0
                var last: PitchDetectionResult? = null
                while (pos < fullSignal.size) {
                    val count = min(bs, fullSignal.size - pos)
                    last = session.processFloatBlock(fullSignal, pos, count)
                    pos += count
                }
                assertNotNull(last)
                assertTrue("Expected voiced for blockSize=$bs", last!!.isVoiced)
                assertEquals("G4", last.noteWithOctave)
                assertEquals(fullSignal.size.toLong(), last.totalFramesProcessed)
                val err = abs(centsError(last.frequencyHz, 391.9954))
                assertTrue("Block size $bs had error $err cents", err < 2.0)
            }
        }
    }

    // 11. PCM16 JNI path + Lock-free SPSC ring buffer push/drain path
    @Test
    fun test11_pcm16DirectAndLockFreeSpscRingBuffer_matchExpectedPitchAndTelemetry() {
        val sr = 48_000
        val pcm16 = generatePcm16Sine(440.0, sr, 6_144)

        NativeAutoTuneSession(PitchEngineConfig(sampleRate = sr)).use { session ->
            // Direct PCM16 streaming
            val direct = session.processPcm16Block(pcm16)!!
            assertTrue(direct.isVoiced)
            assertEquals("A4", direct.noteWithOctave)
            assertTrue(abs(centsError(direct.frequencyHz, 440.0)) < 2.0)

            // Reset & test SPSC lock-free ring buffer push + worker drain in 256-sample chunks
            session.reset()
            var pushedTotal = 0
            var pos = 0
            while (pos < pcm16.size) {
                val n = min(256, pcm16.size - pos)
                pushedTotal += session.pushPcm16ToRing(pcm16, pos, n)
                pos += n
            }
            assertEquals(pcm16.size, pushedTotal)

            val (drained, ringResult) = session.drainRingAndAnalyze()
            assertEquals(pcm16.size, drained)
            assertNotNull(ringResult)
            assertTrue(ringResult!!.isVoiced)
            assertEquals("A4", ringResult.noteWithOctave)
            assertTrue(abs(centsError(ringResult.frequencyHz, 440.0)) < 2.0)
            assertTrue("Expected bounded memory footprint < 512 KB, got ${ringResult.engineMemoryBytes}", ringResult.engineMemoryBytes in 8_000L..512_000L)
            assertTrue("Expected fast native hop cost < 5000 us, got ${ringResult.lastAnalysisTimeUs}", ringResult.lastAnalysisTimeUs < 5000.0)
        }
    }

    // 12. JNI boundary safety & invalid-input validation (never crashes native layer)
    @Test
    fun test12_jniBoundaryAndInvalidInputValidation_failsSafelyWithoutCrashing() {
        val outValid = DoubleArray(PitchDetectionResult.PACKED_FIELD_COUNT)
        val outTooSmall = DoubleArray(4)
        val samples = FloatArray(256)
        val pcm16 = ShortArray(256)

        // Null/zero native handle
        assertFalse(DxrAutoTuneNativeBridge.nativeProcessFloatBlock(0L, samples, 0, 256, outValid))
        assertFalse(DxrAutoTuneNativeBridge.nativeProcessPcm16Block(0L, pcm16, 0, 256, outValid))
        assertEquals(0, DxrAutoTuneNativeBridge.nativePushPcm16ToRing(0L, pcm16, 0, 256))
        assertEquals(0, DxrAutoTuneNativeBridge.nativeDrainRingAndAnalyze(0L, outValid))
        assertFalse(DxrAutoTuneNativeBridge.nativeGetLatestResult(0L, outValid))

        NativeAutoTuneSession(PitchEngineConfig(sampleRate = 48_000)).use { session ->
            val h = session.rawHandle
            // Negative offset, zero count, out-of-bounds range, undersized output buffer
            assertFalse(DxrAutoTuneNativeBridge.nativeProcessFloatBlock(h, samples, -1, 64, outValid))
            assertFalse(DxrAutoTuneNativeBridge.nativeProcessFloatBlock(h, samples, 0, 0, outValid))
            assertFalse(DxrAutoTuneNativeBridge.nativeProcessFloatBlock(h, samples, 200, 100, outValid))
            assertFalse(DxrAutoTuneNativeBridge.nativeProcessFloatBlock(h, samples, 0, 128, outTooSmall))
            assertFalse(DxrAutoTuneNativeBridge.nativeProcessPcm16Block(h, pcm16, 200, 100, outValid))
            assertEquals(0, DxrAutoTuneNativeBridge.nativePushPcm16ToRing(h, pcm16, -5, 10))
            assertEquals(0, DxrAutoTuneNativeBridge.nativeDrainRingAndAnalyze(h, outTooSmall))

            // Non-finite floats (NaN / Inf) must be sanitized cleanly inside C++
            val badFloats = FloatArray(4_096) { idx ->
                when (idx % 3) {
                    0 -> Float.NaN
                    1 -> Float.POSITIVE_INFINITY
                    else -> Float.NEGATIVE_INFINITY
                }
            }
            val resBad = session.processFloatBlock(badFloats)!!
            assertFalse(resBad.isVoiced)
            assertTrue(resBad.frequencyHz.isFinite())
            assertTrue(resBad.confidence.isFinite())
            assertTrue(resBad.levelDb.isFinite())
        }
    }
}
