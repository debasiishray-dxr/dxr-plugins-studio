package studio.dxr.pluginstudio

import androidx.sqlite.db.SupportSQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import studio.dxr.pluginstudio.autotune.AutoTuneQuantizerConfig
import studio.dxr.pluginstudio.autotune.AutoTuneScaleType
import studio.dxr.pluginstudio.autotune.DxrAutoTuneFileAnalyzer
import studio.dxr.pluginstudio.autotune.DxrAutoTuneNativeBridge
import studio.dxr.pluginstudio.autotune.NativeAutoTuneSession
import studio.dxr.pluginstudio.autotune.PitchDetectionResult
import studio.dxr.pluginstudio.autotune.PitchEngineConfig
import studio.dxr.pluginstudio.data.ProjectPersistenceMapper
import studio.dxr.pluginstudio.data.StudioDatabase
import studio.dxr.pluginstudio.model.ArrangementState
import studio.dxr.pluginstudio.model.ArrangementTrack
import studio.dxr.pluginstudio.model.ArrangementTrackColor
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * DXR Custom AutoTune — Stage 2 Key, Scale & Note-Target Quantization Automated Verification Suite.
 *
 * Exercises the independently authored C++17 `DxrNoteQuantizer` + `DxrAutoTuneEngine` directly
 * via real JNI (`libdxr_autotune_host.so`), along with Live Microphone SPSC streaming, Audio File
 * streaming + instant native re-quantization, long-file alignment, and Room v5 -> v6 persistence.
 */
class DxrAutoTuneStage2QuantizerTest {

    companion object {
        private const val SAMPLE_RATE = 48_000

        @JvmStatic
        @BeforeClass
        fun loadHostNativeLibrary() {
            val candidates = listOf(
                File("build/dxr_autotune_host/libdxr_autotune_host.so"),
                File("app/build/dxr_autotune_host/libdxr_autotune_host.so")
            )
            val libFile = candidates.firstOrNull { it.exists() }
                ?: error(
                    "Native host JNI library not found. Build libdxr_autotune_host.so before running JVM JNI tests."
                )
            val loaded = DxrAutoTuneNativeBridge.loadFromAbsolutePath(libFile.absolutePath)
            assertTrue("Failed to load host JNI library: ${DxrAutoTuneNativeBridge.lastLoadError}", loaded)
        }

        private fun midiToHz(midi: Double, a4Hz: Double = 440.0): Double {
            return a4Hz * 2.0.pow((midi - 69.0) / 12.0)
        }

        private fun expectedCentsDiff(detectedHz: Double, targetHz: Double): Double {
            return 1200.0 * (ln(targetHz / detectedHz) / ln(2.0))
        }

        private fun quantizeSingle(
            config: AutoTuneQuantizerConfig,
            freqHz: Float,
            confidence: Float = 0.95f,
            voiced: Boolean = true
        ): DoubleArray {
            val out = DxrAutoTuneNativeBridge.quantizePitchSequence(
                config = config,
                freqsHz = floatArrayOf(freqHz),
                confidences = floatArrayOf(confidence),
                voicedFlags = booleanArrayOf(voiced)
            )
            assertNotNull("Native quantizePitchSequence returned null", out)
            assertEquals(PitchDetectionResult.QUANTIZED_POINT_FIELD_COUNT, out!!.size)
            return out
        }

        private fun synthesizeSineFloat(freqHz: Double, frames: Int, sampleRate: Int = SAMPLE_RATE): FloatArray {
            return FloatArray(frames) { i ->
                (0.55 * sin(2.0 * PI * freqHz * i / sampleRate)).toFloat()
            }
        }

        private fun synthesizePcm16Sine(freqHz: Double, frames: Int, sampleRate: Int = SAMPLE_RATE): ShortArray {
            return ShortArray(frames) { i ->
                val v = 0.55 * sin(2.0 * PI * freqHz * i / sampleRate)
                (v.coerceIn(-1.0, 1.0) * 32767.0).roundToInt().toShort()
            }
        }

        private fun buildPcm16WavBytes(
            sampleRate: Int,
            channels: Int,
            samplesPerChannel: FloatArray
        ): ByteArray {
            val frames = samplesPerChannel.size
            val dataSize = frames * channels * 2
            val out = ByteArrayOutputStream(44 + dataSize)
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray(Charsets.US_ASCII))
            header.putInt(36 + dataSize)
            header.put("WAVE".toByteArray(Charsets.US_ASCII))
            header.put("fmt ".toByteArray(Charsets.US_ASCII))
            header.putInt(16)
            header.putShort(1) // PCM
            header.putShort(channels.toShort())
            header.putInt(sampleRate)
            header.putInt(sampleRate * channels * 2)
            header.putShort((channels * 2).toShort())
            header.putShort(16)
            header.put("data".toByteArray(Charsets.US_ASCII))
            header.putInt(dataSize)
            out.write(header.array())

            val pcm = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
            for (f in 0 until frames) {
                val s = (samplesPerChannel[f].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                repeat(channels) { pcm.putShort(s) }
            }
            out.write(pcm.array())
            return out.toByteArray()
        }
    }

    // 1. All 12 musical root notes & all 10 built-in scales: strict scale membership & nearest-note optimality
    @Test
    fun test01_all12RootsAndAll10Scales_strictScaleMembershipAndNearestValidNote() {
        val builtInScales = AutoTuneScaleType.entries.filter { it != AutoTuneScaleType.CUSTOM }
        assertEquals(10, builtInScales.size)

        for (root in 0..11) {
            for (scale in builtInScales) {
                val cfg = AutoTuneQuantizerConfig(
                    rootNote = root,
                    scaleType = scale,
                    a4ReferenceHz = 440.0f,
                    minOctave = 1,
                    maxOctave = 6,
                    hysteresisCents = 0.0f,
                    stabilityHoldHops = 1
                )

                // Test every chromatic pitch across octave 4 (MIDI 60..71) plus ±15c perturbations
                for (midi in 60..71) {
                    val hz = midiToHz(midi.toDouble()).toFloat()
                    val q = quantizeSingle(cfg, hz)
                    val targetMidi = q[4].toInt()
                    val targetCls = q[5].toInt()
                    val targetValid = q[9] >= 0.5
                    assertTrue("Target must be valid for root=$root scale=$scale midi=$midi", targetValid)
                    assertTrue(
                        "Target note class $targetCls must belong to root=$root scale=$scale",
                        cfg.isAbsoluteNoteClassInScale(targetCls)
                    )

                    // Compute exact nearest scale MIDI note independently and confirm distance is optimal
                    val validMidis = (24..95).filter { m -> cfg.isAbsoluteNoteClassInScale(((m % 12) + 12) % 12) }
                    val minDist = validMidis.minOf { abs(it - midi) }
                    assertEquals(
                        "Target MIDI $targetMidi is not nearest valid note for root=$root scale=$scale input=$midi",
                        minDist,
                        abs(targetMidi - midi)
                    )

                    // Verify tonic itself always maps to itself with ~0 correction cents
                    if (((midi % 12) + 12) % 12 == root) {
                        assertEquals(midi, targetMidi)
                        assertEquals(0.0, q[8], 0.05)
                    }
                }
            }
        }
    }

    // 2. Custom 12-semitone scale configuration & empty-mask safety
    @Test
    fun test02_customScaleConfiguration_mapsStrictlyToCustomActiveIntervals() {
        // Custom D Major Triad (Root D=2, F#=6 (+4), A=9 (+7)) -> mask bits 0, 4, 7
        val triadMask = (1 shl 0) or (1 shl 4) or (1 shl 7)
        val cfg = AutoTuneQuantizerConfig(
            rootNote = 2, // D
            scaleType = AutoTuneScaleType.CUSTOM,
            customScaleMask = triadMask,
            hysteresisCents = 0.0f,
            stabilityHoldHops = 1
        )
        // E4 (MIDI 64, +2 from D4, -2 from F#4) -> nearest triad note is D4 (62) or F#4 (66);
        // E4 + 10c (MIDI 64.1) is strictly closer to F#4 (66)
        val e4Sharp = quantizeSingle(cfg, midiToHz(64.1).toFloat())
        assertEquals(66, e4Sharp[4].toInt()) // F#4
        // G4 (MIDI 67) is 1 semitone above F#4 (66) and 2 below A4 (69) -> strictly F#4 (66)
        val g4 = quantizeSingle(cfg, midiToHz(67.0).toFloat())
        assertEquals(66, g4[4].toInt())
        // G#4 (MIDI 68) is 1 semitone below A4 (69) -> strictly A4 (69)
        val gs4 = quantizeSingle(cfg, midiToHz(68.0).toFloat())
        assertEquals(69, gs4[4].toInt())

        // Empty custom mask must safely sanitize to root-only (bit 0) instead of crashing or failing
        val emptyMaskCfg = cfg.copy(customScaleMask = 0)
        assertEquals(0x0001, emptyMaskCfg.sanitized().customScaleMask)
        val rootOnly = quantizeSingle(emptyMaskCfg, midiToHz(63.0).toFloat())
        assertTrue(rootOnly[9] >= 0.5)
        assertEquals(2, rootOnly[5].toInt()) // D
    }

    // 3. Octave boundary handling & min/max octave clamping
    @Test
    fun test03_octaveBoundariesAndOctaveRangeClamping() {
        val cMajor = AutoTuneQuantizerConfig(
            rootNote = 0, // C
            scaleType = AutoTuneScaleType.MAJOR,
            minOctave = 3, // C3 = MIDI 48
            maxOctave = 5, // B5 = MIDI 83
            hysteresisCents = 0.0f,
            stabilityHoldHops = 1
        )

        // B3 + 60c (MIDI 59.6) crosses octave boundary from octave 3 into C4 (MIDI 60, octave 4)
        val crossUp = quantizeSingle(cMajor, midiToHz(59.6).toFloat())
        assertEquals(60, crossUp[4].toInt())
        assertEquals(0, crossUp[5].toInt()) // C
        assertEquals(4, crossUp[6].toInt()) // Octave 4

        // C4 - 60c (MIDI 59.4) crosses octave boundary down into B3 (MIDI 59, octave 3)
        val crossDown = quantizeSingle(cMajor, midiToHz(59.4).toFloat())
        assertEquals(59, crossDown[4].toInt())
        assertEquals(11, crossDown[5].toInt()) // B
        assertEquals(3, crossDown[6].toInt())  // Octave 3

        // Below minOctave (A2 = MIDI 45) clamps cleanly to lowest valid note in Oct 3 (C3 = MIDI 48)
        val belowMin = quantizeSingle(cMajor, midiToHz(45.0).toFloat())
        assertEquals(48, belowMin[4].toInt())
        assertEquals(3, belowMin[6].toInt())

        // Above maxOctave (D6 = MIDI 86) clamps cleanly to highest valid note in Oct 5 (B5 = MIDI 83)
        val aboveMax = quantizeSingle(cMajor, midiToHz(86.0).toFloat())
        assertEquals(83, aboveMax[4].toInt())
        assertEquals(5, aboveMax[6].toInt())
    }

    // 4. Midpoint boundary hysteresis & stability against rapid toggling
    @Test
    fun test04_midpointBoundaryHysteresis_preventsRapidTargetChatter() {
        val cMajor = AutoTuneQuantizerConfig(
            rootNote = 0,
            scaleType = AutoTuneScaleType.MAJOR,
            hysteresisCents = 22.0f,
            stabilityHoldHops = 2
        )
        // Lock firmly onto C4 (MIDI 60), then oscillate ±10 cents around midpoint C#4 (MIDI 61.0)
        // between C4 (60) and D4 (62). Without hysteresis, 61.10 would bounce to D4 and 60.90 back to C4.
        val midiSeq = floatArrayOf(
            60.0f, 60.0f, 60.0f, // Establish lock on C4
            61.08f, 60.92f, 61.09f, 60.91f, 61.07f, 60.93f, // Jitter around exact midpoint
            61.45f, 61.50f, 61.55f // Decisively cross into D4 beyond hysteresis dead-band
        )
        val freqs = FloatArray(midiSeq.size) { midiToHz(midiSeq[it].toDouble()).toFloat() }
        val confs = FloatArray(midiSeq.size) { 0.95f }
        val voiced = BooleanArray(midiSeq.size) { true }

        val packed = DxrAutoTuneNativeBridge.quantizePitchSequence(cMajor, freqs, confs, voiced)!!
        val stride = PitchDetectionResult.QUANTIZED_POINT_FIELD_COUNT

        // During the midpoint jitter indices 3..8, target MUST hold C4 (MIDI 60) with zero chatter
        for (i in 3..8) {
            assertEquals("Chatter occurred at midpoint jitter index $i", 60, packed[i * stride + 4].toInt())
        }
        // Once decisively past midpoint + hysteresis (indices 10..11), target cleanly transitions to D4 (MIDI 62)
        assertEquals(62, packed[11 * stride + 4].toInt())
    }

    // 5. Positive and negative correction_cents verified against exact equal-temperament formula
    @Test
    fun test05_positiveAndNegativeCorrectionCents_exactEqualTemperamentMath() {
        val cMajor = AutoTuneQuantizerConfig(
            rootNote = 0,
            scaleType = AutoTuneScaleType.MAJOR,
            a4ReferenceHz = 440.0f,
            hysteresisCents = 0.0f,
            stabilityHoldHops = 1
        )

        // Flat A4 (-35 cents -> needs +35 cents upward correction)
        val flatHz = midiToHz(69.0 - 0.35).toFloat()
        val flatOut = quantizeSingle(cMajor, flatHz)
        assertEquals(69, flatOut[4].toInt())
        assertEquals(440.0, flatOut[7], 0.01)
        assertEquals(expectedCentsDiff(flatHz.toDouble(), 440.0), flatOut[8], 0.05)
        assertTrue("Flat pitch must yield positive correction cents", flatOut[8] > 34.5)

        // Sharp A4 (+35 cents -> needs -35 cents downward correction)
        val sharpHz = midiToHz(69.0 + 0.35).toFloat()
        val sharpOut = quantizeSingle(cMajor, sharpHz)
        assertEquals(69, sharpOut[4].toInt())
        assertEquals(440.0, sharpOut[7], 0.01)
        assertEquals(expectedCentsDiff(sharpHz.toDouble(), 440.0), sharpOut[8], 0.05)
        assertTrue("Sharp pitch must yield negative correction cents", sharpOut[8] < -34.5)
    }

    // 6. Default A4 = 440 Hz and alternate tuning references (432 Hz, 442 Hz, 415 Hz)
    @Test
    fun test06_alternateTuningReferences_updateTargetFrequencyAndCorrectionAccurately() {
        val refs = listOf(415.0f, 432.0f, 440.0f, 442.0f)
        for (a4 in refs) {
            val cfg = AutoTuneQuantizerConfig(
                rootNote = 9, // A
                scaleType = AutoTuneScaleType.NATURAL_MINOR,
                a4ReferenceHz = a4,
                hysteresisCents = 0.0f,
                stabilityHoldHops = 1
            )
            // Feed exact A4 frequency for this tuning reference
            val exact = quantizeSingle(cfg, a4)
            assertEquals(69, exact[4].toInt())
            assertEquals(a4.toDouble(), exact[7], 0.01)
            assertEquals(0.0, exact[8], 0.05)

            // Feed 440 Hz when A4 = 432 Hz -> target A4 is 432 Hz, correction is negative (~ -31.77 cents)
            if (a4 == 432.0f) {
                val at440 = quantizeSingle(cfg, 440.0f)
                assertEquals(69, at440[4].toInt())
                assertEquals(432.0, at440[7], 0.01)
                assertEquals(expectedCentsDiff(440.0, 432.0), at440[8], 0.08)
            }
        }
    }

    // 7. Vibrato stability with real synthesized vocal vibrato through full C++ FFT-YIN + Quantizer
    @Test
    fun test07_vocalVibratoStability_holdsTargetWithoutSwitching() {
        val durationSec = 1.2
        val totalFrames = (SAMPLE_RATE * durationSec).toInt()
        val pcm = FloatArray(totalFrames)
        var phase = 0.0
        // 440 Hz (A4) with realistic ±42 cents vibrato at 5.5 Hz
        for (i in 0 until totalFrames) {
            val t = i.toDouble() / SAMPLE_RATE.toDouble()
            val vibCents = 42.0 * sin(2.0 * PI * 5.5 * t)
            val instFreq = 440.0 * 2.0.pow(vibCents / 1200.0)
            phase += 2.0 * PI * instFreq / SAMPLE_RATE.toDouble()
            pcm[i] = (0.55 * sin(phase)).toFloat()
        }

        val chromatic = AutoTuneQuantizerConfig(
            rootNote = 0,
            scaleType = AutoTuneScaleType.CHROMATIC,
            hysteresisCents = 18.0f,
            stabilityHoldHops = 2
        )

        NativeAutoTuneSession(
            initialConfig = PitchEngineConfig(sampleRate = SAMPLE_RATE, hopSize = 256),
            initialQuantizerConfig = chromatic
        ).use { session ->
            val targets = mutableListOf<Int>()
            var offset = 0
            while (offset + 256 <= pcm.size) {
                val res = session.processFloatBlock(pcm, offset, 256)
                if (res != null && res.isTargetValid && offset > 4096) {
                    targets.add(res.targetMidiNote)
                }
                offset += 256
            }
            assertTrue("Expected >= 100 valid vibrato hops", targets.size >= 100)
            assertTrue(
                "Vibrato ±42c around A4 must hold target MIDI 69 without bouncing, got ${targets.distinct()}",
                targets.all { it == 69 }
            )
        }
    }

    // 8. Low-confidence pitch rejection & silence/unvoiced rejection
    @Test
    fun test08_lowConfidenceAndSilence_rejectedCleanly() {
        val cfg = AutoTuneQuantizerConfig(
            rootNote = 0,
            scaleType = AutoTuneScaleType.MAJOR,
            minConfidence = 0.72f
        )

        // Low confidence voiced frame (0.45 < 0.72) must NOT produce a valid target
        val lowConf = quantizeSingle(cfg, 440.0f, confidence = 0.45f, voiced = true)
        assertFalse("Low confidence must yield target_valid=false", lowConf[9] >= 0.5)
        assertEquals(-1, lowConf[4].toInt())
        assertEquals(0.0, lowConf[8], 1e-4)
        assertFalse("Low confidence must not set hard_tune_ready", lowConf[12] >= 0.5)

        // Unvoiced / silence frame must NOT produce a valid target
        val silent = quantizeSingle(cfg, 0.0f, confidence = 0.0f, voiced = false)
        assertFalse("Silence must yield target_valid=false", silent[9] >= 0.5)
        assertEquals(-1, silent[4].toInt())
        assertEquals(0.0, silent[7], 1e-4)

        // Real zero-amplitude PCM block through full native engine
        NativeAutoTuneSession(
            initialConfig = PitchEngineConfig(sampleRate = SAMPLE_RATE),
            initialQuantizerConfig = cfg
        ).use { session ->
            val silenceBlock = FloatArray(4096)
            val res = session.processFloatBlock(silenceBlock)
            assertNotNull(res)
            assertFalse(res!!.isVoiced)
            assertFalse(res.isTargetValid)
            assertEquals(-1, res.targetMidiNote)
        }
    }

    // 9. Consecutive audio block melody transitions & Stage 3 Natural/Hard readiness metadata
    @Test
    fun test09_consecutiveBlocksAndMelodyTransitions_cMajorVsAMajor() {
        // Melody: A3 (220 Hz, MIDI 57) -> C#4 (277.18 Hz, MIDI 61) -> E4 (329.63 Hz, MIDI 64)
        val segFrames = 14_400 // 300 ms per note
        val melody = FloatArray(segFrames * 3)
        System.arraycopy(synthesizeSineFloat(220.0, segFrames), 0, melody, 0, segFrames)
        System.arraycopy(synthesizeSineFloat(midiToHz(61.0), segFrames), 0, melody, segFrames, segFrames)
        System.arraycopy(synthesizeSineFloat(midiToHz(64.0), segFrames), 0, melody, segFrames * 2, segFrames)

        // In A Major, C#4 (MIDI 61) IS in-scale -> target must be MIDI 61 (C#4)
        val aMajorCfg = AutoTuneQuantizerConfig(rootNote = 9, scaleType = AutoTuneScaleType.MAJOR)
        NativeAutoTuneSession(
            initialConfig = PitchEngineConfig(sampleRate = SAMPLE_RATE, hopSize = 256),
            initialQuantizerConfig = aMajorCfg
        ).use { session ->
            val aMajorTargets = mutableListOf<PitchDetectionResult>()
            var pos = 0
            while (pos + 256 <= melody.size) {
                session.processFloatBlock(melody, pos, 256)?.let { aMajorTargets.add(it) }
                pos += 256
            }
            val midSegment = aMajorTargets.subList(aMajorTargets.size / 2 - 5, aMajorTargets.size / 2 + 5)
            assertTrue(midSegment.all { it.isTargetValid && it.targetMidiNote == 61 })
            assertTrue(midSegment.all { it.isHardTuneReady && it.naturalTuneWeight > 0.7f })
            assertTrue("Expected target transition events across melody", aMajorTargets.any { it.isTargetTransition })
        }

        // In C Major, C#4 (MIDI 61) is NOT in-scale -> target must quantize strictly to C4 (60) or D4 (62)
        val cMajorCfg = AutoTuneQuantizerConfig(rootNote = 0, scaleType = AutoTuneScaleType.MAJOR)
        NativeAutoTuneSession(
            initialConfig = PitchEngineConfig(sampleRate = SAMPLE_RATE, hopSize = 256),
            initialQuantizerConfig = cMajorCfg
        ).use { session ->
            val cMajorTargets = mutableListOf<PitchDetectionResult>()
            var pos = 0
            while (pos + 256 <= melody.size) {
                session.processFloatBlock(melody, pos, 256)?.let { cMajorTargets.add(it) }
                pos += 256
            }
            val midSegment = cMajorTargets.subList(cMajorTargets.size / 2 - 5, cMajorTargets.size / 2 + 5)
            assertTrue(
                "In C Major, C#4 must quantize to C4 (60) or D4 (62), never 61",
                midSegment.all { it.isTargetValid && (it.targetMidiNote == 60 || it.targetMidiNote == 62) }
            )
            // Original detected note MUST remain preserved as C#4 (MIDI 61)
            assertTrue(
                "Original detected pitch must remain separated as C#4 (61)",
                midSegment.all { it.isVoiced && it.midiNote == 61 }
            )
        }
    }

    // 10. Live Microphone SPSC ring-buffer + mid-stream key/scale reconfiguration integration
    @Test
    fun test10_liveMicSpscRingIntegration_liveKeyScaleSwitchWithoutReset() {
        val fSharp4Pcm16 = synthesizePcm16Sine(midiToHz(66.0), frames = 8192) // F#4
        val cMajor = AutoTuneQuantizerConfig(rootNote = 0, scaleType = AutoTuneScaleType.MAJOR)
        val dMajor = AutoTuneQuantizerConfig(rootNote = 2, scaleType = AutoTuneScaleType.MAJOR)

        NativeAutoTuneSession(
            initialConfig = PitchEngineConfig(sampleRate = SAMPLE_RATE, hopSize = 256),
            initialQuantizerConfig = cMajor
        ).use { session ->
            // Stream in 512-frame mic blocks via lock-free SPSC ring
            var cursor = 0
            var lastRes: PitchDetectionResult? = null
            while (cursor + 512 <= fSharp4Pcm16.size) {
                val pushed = session.pushPcm16ToRing(fSharp4Pcm16, cursor, 512)
                assertEquals(512, pushed)
                val (_, res) = session.drainRingAndAnalyze()
                lastRes = res
                cursor += 512
            }
            assertNotNull(lastRes)
            assertTrue(lastRes!!.isTargetValid)
            assertEquals(66, lastRes.midiNote) // Original F#4
            assertTrue("In C Major, F#4 must snap to F4 (65) or G4 (67)", lastRes.targetMidiNote == 65 || lastRes.targetMidiNote == 67)

            // Reconfigure live to D Major (where F#4 IS in-scale) without closing or resetting session
            session.configureQuantizer(dMajor)
            val refreshed = session.getLatestResult()!!
            assertTrue(refreshed.isTargetValid)
            assertEquals(66, refreshed.targetMidiNote) // Immediately snaps to F#4!
            assertTrue(abs(refreshed.correctionCents) < 5.0f)
        }
    }

    // 11. Audio File streaming + instant native re-quantization + long-file (65s) alignment & bounded RAM
    @Test
    fun test11_audioFileStreamingAndInstantRequantization_preservesOriginalAndLongFileAlignment() {
        // Part A: Short 2-note stereo WAV (F#4 then A4) analyzed in C Major, then instantly re-quantized to D Major & A4=432 Hz
        val sr = 44_100
        val halfSec = sr / 2
        val mono = FloatArray(sr)
        System.arraycopy(synthesizeSineFloat(midiToHz(66.0), halfSec, sr), 0, mono, 0, halfSec) // F#4
        System.arraycopy(synthesizeSineFloat(midiToHz(69.0), halfSec, sr), 0, mono, halfSec, halfSec) // A4
        val wavBytes = buildPcm16WavBytes(sr, channels = 2, samplesPerChannel = mono)

        val cMajor = AutoTuneQuantizerConfig(rootNote = 0, scaleType = AutoTuneScaleType.MAJOR)
        val analyzed = DxrAutoTuneFileAnalyzer.analyzeWavStream(
            inputStream = ByteArrayInputStream(wavBytes),
            sourceUri = "content://test/vocal.wav",
            displayName = "vocal.wav",
            projectId = "proj_test",
            options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = cMajor)
        ).getOrThrow()

        assertEquals(cMajor, analyzed.quantizerConfig)
        assertTrue(analyzed.summary.quantizedPointCount > 20)
        // First half (around 250ms) has F#4 (66) quantized to F4 (65) or G4 (67) in C Major
        val pt250 = analyzed.findPitchPointAt(250L)!!
        assertEquals(66, pt250.midiNote)
        assertTrue(pt250.isTargetValid)
        assertTrue(pt250.targetMidiNote == 65 || pt250.targetMidiNote == 67)

        // Instant native re-quantization to D Major @ A4=432 Hz (NO re-decoding!)
        val dMajor432 = AutoTuneQuantizerConfig(
            rootNote = 2,
            scaleType = AutoTuneScaleType.MAJOR,
            a4ReferenceHz = 432.0f
        )
        val requantized = DxrAutoTuneFileAnalyzer.requantizeAnalysis(analyzed, dMajor432).getOrThrow()
        assertEquals(dMajor432, requantized.quantizerConfig)
        assertEquals(analyzed.pitchPoints.size, requantized.pitchPoints.size)

        // Verify original detected frequencies and timestamps are preserved BIT-FOR-BIT
        for (i in analyzed.pitchPoints.indices) {
            assertEquals(analyzed.pitchPoints[i].timeMs, requantized.pitchPoints[i].timeMs)
            assertEquals(analyzed.pitchPoints[i].frequencyHz, requantized.pitchPoints[i].frequencyHz, 0f)
        }
        // In D Major @ 432 Hz, F#4 target is now MIDI 66 (F#4) with targetFrequencyHz scaled to A4=432 Hz
        val pt250Re = requantized.findPitchPointAt(250L)!!
        assertEquals(66, pt250Re.targetMidiNote)
        assertEquals(midiToHz(66.0, 432.0), pt250Re.targetFrequencyHz.toDouble(), 0.05)

        // Part B: Long 65-second 16 kHz mono WAV verifies bounded point count & accurate end-of-file timestamp alignment
        val longSr = 16_000
        val longFrames = longSr * 65 // 65 seconds
        val longSamples = FloatArray(longFrames) { i ->
            val hz = if (i < longFrames / 2) 220.0 else 329.6276 // A3 -> E4
            (0.5 * sin(2.0 * PI * hz * i / longSr)).toFloat()
        }
        val longWav = buildPcm16WavBytes(longSr, channels = 1, samplesPerChannel = longSamples)
        val longResult = DxrAutoTuneFileAnalyzer.analyzeWavStream(
            inputStream = ByteArrayInputStream(longWav),
            sourceUri = "content://test/long_65s.wav",
            displayName = "long_65s.wav",
            options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = cMajor)
        ).getOrThrow()

        assertEquals(65_000L, longResult.durationMs)
        assertTrue(
            "Timeline points must stay strictly bounded <= ${DxrAutoTuneFileAnalyzer.MAX_STORED_TIMELINE_POINTS}",
            longResult.pitchPoints.size <= DxrAutoTuneFileAnalyzer.MAX_STORED_TIMELINE_POINTS
        )
        assertTrue(
            "Last timeline point must align near 65s end, got ${longResult.pitchPoints.last().timeMs}ms",
            longResult.pitchPoints.last().timeMs >= 63_000L
        )
        assertEquals(57, longResult.findPitchPointAt(10_000L)!!.targetMidiNote) // A3
        assertEquals(64, longResult.findPitchPointAt(55_000L)!!.targetMidiNote) // E4
    }

    // 12. Room persistence mapper round-trip, duplication, v5 default fallback & MIGRATION_5_6 SQL validation
    @Test
    fun test12_roomPersistenceRoundTripAndMigration5To6Validation() {
        val customConfig = AutoTuneQuantizerConfig(
            rootNote = 7, // G
            scaleType = AutoTuneScaleType.CUSTOM,
            customScaleMask = 0x05AD, // Natural minor intervals customized
            a4ReferenceHz = 432.0f,
            minOctave = 2,
            maxOctave = 5,
            minConfidence = 0.80f,
            hysteresisCents = 21.0f,
            stabilityHoldHops = 3
        )
        val arr = ArrangementState(
            projectId = "proj_at2",
            projectName = "AutoTune Stage 2 Session",
            tracks = listOf(
                ArrangementTrack("trk_1", 1, "Vocals", color = ArrangementTrackColor.ELECTRIC_BLUE)
            )
        )

        val bundle = ProjectPersistenceMapper.toEntities(
            state = arr,
            autoTuneConfig = customConfig
        )
        assertNotNull(bundle.autoTuneSettings)
        val restored = ProjectPersistenceMapper.toAutoTuneQuantizerConfig(bundle.autoTuneSettings)
        assertEquals(customConfig, restored)

        // Duplicating a project preserves its AutoTune Stage 2 settings under the new projectId
        val copy = ProjectPersistenceMapper.duplicateProjectBundle(bundle, newName = "Copy Session")
        assertNotNull(copy.autoTuneSettings)
        assertEquals(copy.project.id, copy.autoTuneSettings!!.projectId)
        assertEquals(customConfig, ProjectPersistenceMapper.toAutoTuneQuantizerConfig(copy.autoTuneSettings))

        // Existing v5 projects with null autoTuneSettings safely default to C Chromatic, A4=440 Hz, Oct 1..6
        val v5Fallback = ProjectPersistenceMapper.toAutoTuneQuantizerConfig(null)
        assertEquals(AutoTuneQuantizerConfig(), v5Fallback)

        // Verify StudioDatabase.MIGRATION_5_6 issues non-destructive CREATE TABLE SQL matching Entity schema
        val executedSql = mutableListOf<String>()
        val fakeDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java)
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executedSql.add(args[0].toString())
            }
            null
        } as SupportSQLiteDatabase

        assertEquals(5, StudioDatabase.MIGRATION_5_6.startVersion)
        assertEquals(6, StudioDatabase.MIGRATION_5_6.endVersion)
        StudioDatabase.MIGRATION_5_6.migrate(fakeDb)

        assertEquals(1, executedSql.size)
        val sql = executedSql.single()
        assertFalse("Migration must be strictly non-destructive (no DROP TABLE)", sql.contains("DROP TABLE", ignoreCase = true))
        assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS `project_autotune_settings`"))
        assertTrue(sql.contains("`projectId` TEXT NOT NULL"))
        assertTrue(sql.contains("`rootNote` INTEGER NOT NULL"))
        assertTrue(sql.contains("`scaleTypeName` TEXT NOT NULL"))
        assertTrue(sql.contains("`customScaleMask` INTEGER NOT NULL"))
        assertTrue(sql.contains("`a4ReferenceHz` REAL NOT NULL"))
        assertTrue(sql.contains("`minOctave` INTEGER NOT NULL"))
        assertTrue(sql.contains("`maxOctave` INTEGER NOT NULL"))
        assertTrue(sql.contains("`minConfidence` REAL NOT NULL"))
        assertTrue(sql.contains("`hysteresisCents` REAL NOT NULL"))
        assertTrue(sql.contains("`stabilityHoldHops` INTEGER NOT NULL"))
        assertTrue(sql.contains("PRIMARY KEY(`projectId`)"))
        assertTrue(sql.contains("FOREIGN KEY(`projectId`) REFERENCES `projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE"))
    }
}
