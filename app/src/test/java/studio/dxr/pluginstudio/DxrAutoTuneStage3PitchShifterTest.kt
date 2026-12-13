package studio.dxr.pluginstudio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * DXR Custom AutoTune Stage 3 — Comprehensive Native Pitch-Shifting Engine (DXR-PSOLA),
 * Offline WAV/MP3/FLAC Processing, Objective Pitch Accuracy, Timing Preservation, Stereo Policy,
 * Vibrato/Consonant/Silence Handling, Long-File Streaming, Cancellation & Safety Test Suite.
 */
class DxrAutoTuneStage3PitchShifterTest {

    companion object {
        private lateinit var fixturesDir: File

        @JvmStatic
        @BeforeClass
        fun setUpNativeLibraryAndFixtures() {
            val hostLib = resolveHostLibrary()
            assertTrue(
                "Host JNI library missing at ${hostLib.absolutePath}. Run :app:buildDxrAutoTuneHostJni.",
                hostLib.isFile
            )
            assertTrue(
                "Failed to load host JNI library: ${DxrAutoTuneNativeBridge.lastLoadError}",
                DxrAutoTuneNativeBridge.loadFromAbsolutePath(hostLib.absolutePath)
            )
            assertTrue("Pitch shifter JNI bridge failed ensureLoaded()", DxrPitchShifterNativeBridge.ensureLoaded())
            fixturesDir = resolveFixturesDir()
            assertTrue(
                "Real audio fixtures directory missing at ${fixturesDir.absolutePath}",
                fixturesDir.isDirectory
            )
        }

        private fun resolveHostLibrary(): File {
            val candidates = listOf(
                File("build/dxr_autotune_host/libdxr_autotune_host.so"),
                File("app/build/dxr_autotune_host/libdxr_autotune_host.so")
            )
            return candidates.firstOrNull { it.isFile } ?: candidates.first()
        }

        private fun resolveFixturesDir(): File {
            val candidates = listOf(
                File("src/test/resources/autotune_fixtures"),
                File("app/src/test/resources/autotune_fixtures")
            )
            return candidates.firstOrNull { it.isDirectory } ?: candidates.first()
        }

        private fun fixture(name: String): File {
            val f = File(fixturesDir, name)
            assertTrue("Missing real test fixture: ${f.absolutePath}", f.isFile)
            return f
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

        private fun centsBetween(measuredHz: Double, expectedHz: Double): Double =
            1200.0 * (ln(measuredHz / expectedHz) / ln(2.0))

        private fun writeFloatSamplesToPcm16Wav(
            file: File,
            sampleRate: Int,
            channels: Int,
            interleaved: FloatArray
        ) {
            val frames = interleaved.size / channels
            val dataBytes = frames * channels * 2
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(36 + dataBytes)
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)
                putShort(1)
                putShort(channels.toShort())
                putInt(sampleRate)
                putInt(sampleRate * channels * 2)
                putShort((channels * 2).toShort())
                putShort(16)
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(dataBytes)
            }.array()
            BufferedOutputStream(FileOutputStream(file), 32_768).use { bos ->
                bos.write(header)
                val out = ByteArray(8192)
                var pos = 0
                var off = 0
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

        private fun generateVocalTone(
            freqHz: Double,
            sampleRate: Int,
            frames: Int,
            amp: Double = 0.55
        ): FloatArray {
            val out = FloatArray(frames)
            for (i in 0 until frames) {
                val t = i.toDouble() / sampleRate.toDouble()
                val s = 0.45 * sin(2.0 * PI * freqHz * t) +
                    0.35 * sin(2.0 * PI * (2.0 * freqHz) * t + 0.35) +
                    0.18 * sin(2.0 * PI * (3.0 * freqHz) * t + 0.9) +
                    0.08 * sin(2.0 * PI * (4.0 * freqHz) * t + 0.15)
                // Gentle 15 ms fade-in / fade-out
                val fadeSamples = (sampleRate * 0.015).toInt()
                val env = when {
                    i < fadeSamples -> i.toDouble() / fadeSamples
                    i >= frames - fadeSamples -> (frames - 1 - i).toDouble() / fadeSamples
                    else -> 1.0
                }
                out[i] = (s * amp * env).toFloat()
            }
            return out
        }

        private fun readAllInterleavedFloats(file: File): Pair<IntArray, FloatArray> {
            val dec = DxrAudioDecoderFactory.openFromFile(file).getOrThrow()
            dec.use { d ->
                val total = d.info.totalFrames.toInt()
                val ch = d.info.channels
                val all = FloatArray(total * ch)
                val chunk = FloatArray(4096 * ch)
                var writeFrames = 0
                while (true) {
                    val n = d.readInterleavedFloats(chunk, 4096)
                    if (n <= 0) break
                    System.arraycopy(chunk, 0, all, writeFrames * ch, n * ch)
                    writeFrames += n
                }
                return intArrayOf(d.info.sampleRate, ch, writeFrames) to all
            }
        }

        private fun measureSegmentPitchStats(
            monoSamples: FloatArray,
            sampleRate: Int,
            startFrame: Int,
            endFrame: Int,
            expectedHz: Double
        ): Triple<Double, Double, Int> {
            val cfg = PitchEngineConfig(sampleRate = sampleRate, hopSize = 512)
            NativeAutoTuneSession(cfg).use { sess ->
                val centsErrors = mutableListOf<Double>()
                var pos = startFrame
                while (pos + 512 <= endFrame) {
                    val r = sess.processFloatBlock(monoSamples, pos, 512)
                    if (r != null && r.isVoiced && r.frequencyHz > 65f && r.confidence >= 0.70f) {
                        centsErrors += centsBetween(r.frequencyHz.toDouble(), expectedHz)
                    }
                    pos += 512
                }
                if (centsErrors.isEmpty()) return Triple(999.0, 999.0, 0)
                // Discard first 4 analysis hops to avoid window-fill edge
                val steady = if (centsErrors.size > 6) centsErrors.drop(4) else centsErrors
                val mean = steady.average()
                val variance = steady.map { (it - mean) * (it - mean) }.average()
                return Triple(mean, sqrt(variance), steady.size)
            }
        }
    }

    // 1. Objective Pitch Accuracy — Known Frequencies, Upward & Downward Correction, Pitch Stability
    @Test
    fun pitchShifterCorrectsUpwardAndDownwardVocalTonesAccuratelyAndStably() {
        val sampleRate = 48_000
        val frames = 48_000 // 1.0 s
        val tmpDir = Files.createTempDirectory("dxr_stage3_acc_").toFile()
        try {
            data class PitchCase(
                val label: String,
                val inputHz: Double,
                val targetHz: Double,
                val quantizer: AutoTuneQuantizerConfig
            )

            // All cases target exact 12-TET pitches in C Major (A4=440 Hz):
            // 1) A4 flat (-40 cents, 429.95 Hz) -> A4 (440.00 Hz) [upward micro-correction]
            // 2) A4 sharp (+40 cents, 450.28 Hz) -> A4 (440.00 Hz) [downward micro-correction]
            // 3) G#4 (415.30 Hz, off C Major) -> A4 (440.00 Hz) or G4 (392.00 Hz) — test explicit A Major (root=9) / C Major
            //    Use 407.0 Hz -> G4 (392.00 Hz, -65 cents) and 424.0 Hz -> A4 (440.00 Hz, +64 cents)
            // 4) E4 flat (-85 cents, 313.84 Hz) -> E4 (329.63 Hz) in C Major (nearest in C Major: E4 = 329.63 vs D4 = 293.66 -> +85c to E4!)
            // 5) Low baritone C3 sharp (+70 cents, 136.22 Hz) -> C3 (130.81 Hz) in C Major (D3 is 146.83 Hz, C3 is closer!)
            val cMajor = AutoTuneQuantizerConfig(rootNote = 0, scaleType = AutoTuneScaleType.MAJOR)
            val cases = listOf(
                PitchCase("Up +40c -> A4 (440Hz)", 440.0 * 2.0.pow(-40.0 / 1200.0), 440.0, cMajor),
                PitchCase("Down -40c -> A4 (440Hz)", 440.0 * 2.0.pow(40.0 / 1200.0), 440.0, cMajor),
                PitchCase("Up +85c -> E4 (329.63Hz)", 329.6276 * 2.0.pow(-85.0 / 1200.0), 329.6276, cMajor),
                PitchCase("Down -70c -> C3 (130.81Hz)", 130.8128 * 2.0.pow(70.0 / 1200.0), 130.8128, cMajor),
                PitchCase("Up +100c (G#4->A4, F#m Pent)", 415.3047, 440.0, AutoTuneQuantizerConfig(rootNote = 6, scaleType = AutoTuneScaleType.MINOR_PENTATONIC)),
                PitchCase("Down -100c (A#4->A4, Dm Pent)", 466.1638, 440.0, AutoTuneQuantizerConfig(rootNote = 2, scaleType = AutoTuneScaleType.MINOR_PENTATONIC))
            )

            for ((idx, tc) in cases.withIndex()) {
                val inFile = File(tmpDir, "in_$idx.wav")
                val outFile = File(tmpDir, "out_$idx.wav")
                writeFloatSamplesToPcm16Wav(inFile, sampleRate, 1, generateVocalTone(tc.inputHz, sampleRate, frames))

                val analysis = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                    inFile,
                    options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = tc.quantizer)
                ).getOrThrow()
                val result = DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                    inputFile = inFile,
                    outputWavFile = outFile,
                    quantizerConfig = tc.quantizer,
                    contourPoints = analysis.pitchPoints
                ).getOrThrow()

                assertEquals("Exact 1:1 frame count failed for ${tc.label}", frames.toLong(), result.outputFrames)
                assertEquals("Sample rate changed", sampleRate, result.sampleRate)
                assertEquals("Channel count changed", 1, result.channels)
                assertEquals("Clipped samples detected for ${tc.label}", 0L, result.clippedSamples)
                assertTrue("Output peak exceeded 1.0", result.peakLinear <= 1.0f)

                val (meta, outSamples) = readAllInterleavedFloats(outFile)
                assertEquals(frames, meta[2])
                val (meanErrCents, stdCents, count) = measureSegmentPitchStats(
                    monoSamples = outSamples,
                    sampleRate = sampleRate,
                    startFrame = (sampleRate * 0.25).toInt(),
                    endFrame = (sampleRate * 0.85).toInt(),
                    expectedHz = tc.targetHz
                )
                assertTrue("Too few steady frames analyzed ($count)", count >= 20)
                println(
                    String.format(
                        Locale.US,
                        "[STAGE3-BENCH] Accuracy %-28s | meanErr=%+.2f cents | stdDev=%.2f cents | peak=%.3f | %dms",
                        tc.label, meanErrCents, stdCents, result.peakLinear, result.elapsedMs
                    )
                )
                assertTrue(
                    "${tc.label}: mean pitch error too high (${meanErrCents} cents)",
                    abs(meanErrCents) < 8.0
                )
                assertTrue(
                    "${tc.label}: pitch stability stdDev too high (${stdCents} cents)",
                    stdCents < 6.0
                )
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // 2. Real WAV, MP3, and FLAC End-to-End Offline Correction, Duration Alignment & Non-Destructive Guarantee
    @Test
    fun offlineProcessorHandlesRealWavMp3AndFlacMelodyWithExactTimingAndNonDestructiveOriginal() {
        val cMajor = AutoTuneQuantizerConfig(rootNote = 0, scaleType = AutoTuneScaleType.MAJOR)
        val tmpDir = Files.createTempDirectory("dxr_stage3_formats_").toFile()
        try {
            // melody_c_dsharp_g_48000_mono.{wav,mp3,flac}:
            // 0.0–0.8s: C4 (261.63 Hz, in C Major -> 0c shift)
            // 0.8–1.6s: D#4 (311.13 Hz, outside C Major -> snaps to D4 293.66 Hz or E4 329.63 Hz; exact tie breaks to E4/D4)
            // 1.6–2.4s: G4 (392.00 Hz, in C Major -> 0c shift)
            val formatFixtures = listOf(
                Triple("melody_c_dsharp_g_48000_mono.wav", DxrAudioFormat.WAV, "out_melody_wav.wav"),
                Triple("melody_c_dsharp_g_48000_mono.mp3", DxrAudioFormat.MP3, "out_melody_mp3.wav"),
                Triple("melody_c_dsharp_g_48000_mono.flac", DxrAudioFormat.FLAC, "out_melody_flac.wav")
            )

            for ((fixtureName, expectedFmt, outName) in formatFixtures) {
                val srcFile = fixture(fixtureName)
                val shaBefore = sha256(srcFile)
                val outFile = File(tmpDir, outName)

                val analysis = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                    srcFile,
                    options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = cMajor)
                ).getOrThrow()
                val progressTicks = AtomicInteger(0)
                val res = DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                    inputFile = srcFile,
                    outputWavFile = outFile,
                    quantizerConfig = cMajor,
                    contourPoints = analysis.pitchPoints,
                    onProgress = { progressTicks.incrementAndGet() }
                ).getOrThrow()

                // Non-destructive verification
                assertArrayEquals("Original source file was modified ($fixtureName)!", shaBefore, sha256(srcFile))
                assertEquals(expectedFmt, res.sourceFormat)
                assertEquals("1:1 exact frame count mismatch for $fixtureName", res.inputFrames, res.outputFrames)
                assertEquals(48_000, res.sampleRate)
                assertEquals(1, res.channels)
                assertEquals(0L, res.clippedSamples)
                assertTrue("Progress callbacks should have fired", progressTicks.get() >= 2)
                assertTrue("Corrected WAV file missing", outFile.isFile)
                assertEquals("WAV file byte size mismatch", 44L + res.outputFrames * 2L, outFile.length())

                // Re-open corrected WAV with our WAV decoder and verify melody notes & exact timeline positions
                val (meta, samples) = readAllInterleavedFloats(outFile)
                assertEquals(res.outputFrames.toInt(), meta[2])

                // Segment 1 (0.25s..0.65s): C4 (261.63 Hz) remains C4
                val (errC4, _, nC4) = measureSegmentPitchStats(samples, 48_000, 12_000, 31_200, 261.6256)
                // Segment 2 (1.05s..1.45s): D#4 (311.13 Hz) corrected into C Major (D4 293.66 Hz or E4 329.63 Hz)
                val (errE4, _, nMid) = measureSegmentPitchStats(samples, 48_000, 50_400, 69_600, 329.6276)
                val (errD4, _, _) = measureSegmentPitchStats(samples, 48_000, 50_400, 69_600, 293.6648)
                val bestMidErr = min(abs(errE4), abs(errD4))
                // Segment 3 (1.85s..2.25s): G4 (392.00 Hz) remains G4
                val (errG4, _, nG4) = measureSegmentPitchStats(samples, 48_000, 88_800, 108_000, 391.9954)

                assertTrue(nC4 >= 10 && nMid >= 10 && nG4 >= 10)
                println(
                    String.format(
                        Locale.US,
                        "[STAGE3-BENCH] Melody %-5s | frames=%d/%d | C4=%+.2fc | D#4->ScaleErr=%.2fc | G4=%+.2fc | %dms",
                        expectedFmt.name, res.inputFrames, res.outputFrames, errC4, bestMidErr, errG4, res.elapsedMs
                    )
                )
                assertTrue("$fixtureName C4 drifted: $errC4 cents", abs(errC4) < 8.0)
                assertTrue("$fixtureName D#4 not snapped to C Major (best err=$bestMidErr cents)", bestMidErr < 10.0)
                assertTrue("$fixtureName G4 drifted: $errG4 cents", abs(errG4) < 8.0)
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // 3. Vibrato Preservation — Shifts Pitch Center Onto Scale Target Without Flattening Natural Vibrato
    @Test
    fun vibratoSignalShiftsCenterOntoTargetWhilePreservingNaturalVibrato() {
        val sampleRate = 48_000
        val frames = 96_000 // 2.0 s
        val tmpDir = Files.createTempDirectory("dxr_stage3_vib_").toFile()
        try {
            // Vocal with 5.5 Hz natural vibrato (+/- 32 cents) centered at 426 Hz (-56 cents flat of A4 440 Hz)
            val samples = FloatArray(frames)
            var phase = 0.0
            for (i in 0 until frames) {
                val t = i.toDouble() / sampleRate
                val vibCents = 32.0 * sin(2.0 * PI * 5.5 * t)
                val f0 = 426.0 * 2.0.pow(vibCents / 1200.0)
                phase += 2.0 * PI * f0 / sampleRate
                val s = 0.50 * sin(phase) + 0.30 * sin(2.0 * phase) + 0.14 * sin(3.0 * phase)
                samples[i] = (s * 0.55).toFloat()
            }
            val inFile = File(tmpDir, "vibrato_in.wav")
            val outFile = File(tmpDir, "vibrato_out.wav")
            writeFloatSamplesToPcm16Wav(inFile, sampleRate, 1, samples)

            // Use C Major (G4=392 Hz, A4=440 Hz, no G#4) so 426 Hz +/- 32c unambiguously targets A4
            val cMajor = AutoTuneQuantizerConfig(rootNote = 0, scaleType = AutoTuneScaleType.MAJOR)
            val analysis = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                inFile,
                options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = cMajor)
            ).getOrThrow()
            val res = DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                inputFile = inFile,
                outputWavFile = outFile,
                quantizerConfig = cMajor,
                contourPoints = analysis.pitchPoints
            ).getOrThrow()

            assertEquals(frames.toLong(), res.outputFrames)
            assertEquals(0L, res.clippedSamples)

            val (_, outSamples) = readAllInterleavedFloats(outFile)
            val freqs = mutableListOf<Double>()
            NativeAutoTuneSession(PitchEngineConfig(sampleRate = sampleRate, hopSize = 512)).use { sess ->
                var pos = 19_200 // 0.4 s .. 1.7 s
                while (pos + 512 <= 81_600) {
                    val r = sess.processFloatBlock(outSamples, pos, 512)
                    if (r != null && r.isVoiced && r.frequencyHz in 380f..500f) {
                        freqs += r.frequencyHz.toDouble()
                    }
                    pos += 512
                }
            }
            assertTrue("Expected > 40 voiced frames in vibrato analysis", freqs.size > 40)
            val meanHz = freqs.average()
            val minHz = freqs.min()
            val maxHz = freqs.max()
            val centerErrCents = centsBetween(meanHz, 440.0)
            val excursionCents = centsBetween(maxHz, minHz)
            println(
                String.format(
                    Locale.US,
                    "[STAGE3-BENCH] Vibrato 426Hz->A4 | center=%.2fHz (%+.2fc) | naturalSpan=%.1fc (min=%.1f, max=%.1f)",
                    meanHz, centerErrCents, excursionCents, minHz, maxHz
                )
            )
            // Pitch center corrected onto A4 (440 Hz), while retaining clear natural modulation (not robotic flatline)
            assertTrue("Vibrato center not shifted to A4: err=$centerErrCents cents", abs(centerErrCents) < 15.0)
            assertTrue("Vibrato was flattened too aggressively: span=$excursionCents cents", excursionCents > 18.0)
            assertTrue("Vibrato excursion unstable: span=$excursionCents cents", excursionCents < 110.0)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // 4. Unvoiced Consonants, Silence, Low-Confidence & Sudden Pitch Jumps / Octave Glitches
    @Test
    fun unvoicedConsonantsSilenceLowConfidenceAndSuddenOctaveJumpsHandledCleanly() {
        val sampleRate = 48_000
        val tmpDir = Files.createTempDirectory("dxr_stage3_edges_").toFile()
        try {
            // Composite 2.5 s phrase:
            // [0.00..0.40s] Pure silence (0.0)
            // [0.40..0.75s] Unvoiced fricative /s/ burst (high-pass noise)
            // [0.75..1.45s] Voiced vowel 425 Hz (flat A4 -> shifts up to 440 Hz)
            // [1.45..1.85s] Silence + breath
            // [1.85..2.50s] Voiced vowel 338 Hz (sharp E4 -> shifts down to 329.63 Hz)
            val totalFrames = (sampleRate * 2.5).toInt()
            val input = FloatArray(totalFrames)
            val rng = Random(2026L)
            var prev = 0f
            for (i in 0 until totalFrames) {
                val t = i.toDouble() / sampleRate
                input[i] = when {
                    t < 0.40 -> 0f
                    t < 0.75 -> {
                        val cur = (rng.nextFloat() * 2f - 1f) * 0.25f
                        val hp = (cur - prev) * 0.65f
                        prev = cur
                        hp
                    }
                    t < 1.45 -> {
                        val local = t - 0.75
                        val env = min(1.0, min(local / 0.015, (0.70 - local) / 0.015)).coerceAtLeast(0.0)
                        ((0.5 * sin(2.0 * PI * 425.0 * t) + 0.3 * sin(2.0 * PI * 850.0 * t)) * 0.55 * env).toFloat()
                    }
                    t < 1.85 -> 0f
                    else -> {
                        val local = t - 1.85
                        val env = min(1.0, min(local / 0.015, (0.65 - local) / 0.015)).coerceAtLeast(0.0)
                        ((0.5 * sin(2.0 * PI * 335.0 * t) + 0.3 * sin(2.0 * PI * 670.0 * t)) * 0.55 * env).toFloat()
                    }
                }
            }

            val inFile = File(tmpDir, "phrase_in.wav")
            val outFile = File(tmpDir, "phrase_out.wav")
            writeFloatSamplesToPcm16Wav(inFile, sampleRate, 1, input)

            val cMajor = AutoTuneQuantizerConfig(rootNote = 0, scaleType = AutoTuneScaleType.MAJOR)
            val analysis = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                inFile,
                options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = cMajor)
            ).getOrThrow()
            val res = DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                inputFile = inFile,
                outputWavFile = outFile,
                quantizerConfig = cMajor,
                contourPoints = analysis.pitchPoints
            ).getOrThrow()

            assertEquals(totalFrames.toLong(), res.outputFrames)
            assertEquals(0L, res.clippedSamples)
            assertTrue("Expected bypassed frames for silence + unvoiced /s/", res.bypassedFrames > sampleRate / 2)
            assertTrue("Expected shifted voiced frames for vowels", res.voicedFramesShifted > sampleRate / 2)

            val (_, outSamples) = readAllInterleavedFloats(outFile)

            // Silence [0.05..0.35s] must stay silent (< -70 dBFS)
            var silPeak = 0f
            for (i in (sampleRate * 0.05).toInt() until (sampleRate * 0.35).toInt()) {
                silPeak = max(silPeak, abs(outSamples[i]))
            }
            assertTrue("Silence region leaked noise: peak=$silPeak", silPeak < 0.0005f)

            // Unvoiced fricative [0.45..0.70s] must retain energy (not muted or smeared)
            var fricInRms = 0.0
            var fricOutRms = 0.0
            val fStart = (sampleRate * 0.45).toInt()
            val fEnd = (sampleRate * 0.70).toInt()
            for (i in fStart until fEnd) {
                fricInRms += input[i] * input[i]
                fricOutRms += outSamples[i] * outSamples[i]
            }
            val rmsRatio = sqrt(fricOutRms / fricInRms)
            assertTrue("Unvoiced fricative RMS distorted (ratio=$rmsRatio)", rmsRatio in 0.85..1.15)

            // Vowel 1 [0.90..1.35s]: 425 Hz -> A4 (440 Hz)
            val (errA4, _, nA4) = measureSegmentPitchStats(outSamples, sampleRate, (sampleRate * 0.90).toInt(), (sampleRate * 1.35).toInt(), 440.0)
            // Vowel 2 [2.00..2.40s]: 338 Hz -> E4 (329.63 Hz)
            val (errE4, _, nE4) = measureSegmentPitchStats(outSamples, sampleRate, (sampleRate * 2.00).toInt(), (sampleRate * 2.40).toInt(), 329.6276)
            assertTrue(nA4 >= 10 && nE4 >= 10)
            assertTrue("Vowel 1 A4 err=$errA4 cents", abs(errA4) < 10.0)
            assertTrue("Vowel 2 E4 err=$errE4 cents", abs(errE4) < 10.0)

            // Direct JNI octave-jump & low-confidence resilience check
            NativePitchShifterSession(PitchShifterConfig(sampleRate = sampleRate, channels = 1)).use { sh ->
                assertTrue(sh.isReady)
                val tone = generateVocalTone(440.0, sampleRate, 4096)
                val out = FloatArray(4096)
                // Normal voiced block
                sh.processBlock(tone, out, 1024, 440f, 466.16f, 100f, 0.95f, voiced = true, targetValid = true)
                // Brief 10 ms octave-jump glitch (880 Hz detected!) -> must be guarded, no clipping or NaN
                sh.processBlock(tone, out, 480, 880f, 466.16f, -1100f, 0.90f, voiced = true, targetValid = true)
                // Low-confidence frame (0.20 < 0.65) -> must smoothly bypass
                sh.processBlock(tone, out, 1024, 440f, 466.16f, 100f, 0.20f, voiced = true, targetValid = true)
                for (s in out) {
                    assertFalse("NaN detected in octave/low-conf output", s.isNaN() || s.isInfinite())
                    assertTrue("Sample exceeded [-1, 1]", abs(s) <= 1.0f)
                }
                val st = sh.getStats()
                assertEquals(0L, st.clippedSamples)
                assertTrue("Low-confidence block should reduce wet mix", st.lastWetMix < 0.5f)
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // 5. Stereo Phase-Locked Processing on Real Stereo MP3 & 24-bit Stereo FLAC
    @Test
    fun stereoMp3And24BitFlacMaintainPhaseLockChannelBalanceAndExactDuration() {
        val tmpDir = Files.createTempDirectory("dxr_stage3_stereo_").toFile()
        try {
            // tone_c4_48000_stereo.mp3 and tone_c4_48000_stereo_24bit.flac are real stereo C4 (261.63 Hz) files.
            // Quantize in D Major (root=2, Major: D E F# G A B C#) so C4 shifts up +100c -> C#4 (277.18 Hz)!
            val dMajor = AutoTuneQuantizerConfig(rootNote = 2, scaleType = AutoTuneScaleType.MAJOR)

            for (fixtureName in listOf("tone_c4_48000_stereo.mp3", "tone_c4_48000_stereo_24bit.flac")) {
                val src = fixture(fixtureName)
                val out = File(tmpDir, "${fixtureName}_corrected.wav")
                val analysis = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                    src,
                    options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = dMajor)
                ).getOrThrow()
                val res = DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                    inputFile = src,
                    outputWavFile = out,
                    quantizerConfig = dMajor,
                    contourPoints = analysis.pitchPoints
                ).getOrThrow()

                assertEquals(2, res.channels)
                assertEquals(48_000, res.sampleRate)
                assertEquals(res.inputFrames, res.outputFrames)
                assertEquals(0L, res.clippedSamples)

                val (meta, interleaved) = readAllInterleavedFloats(out)
                val nFrames = meta[2]
                assertEquals(res.outputFrames.toInt(), nFrames)
                val left = FloatArray(nFrames) { interleaved[it * 2] }
                val right = FloatArray(nFrames) { interleaved[it * 2 + 1] }

                val (errL, _, cL) = measureSegmentPitchStats(left, 48_000, 14_400, min(nFrames - 4800, 57_600), 277.1826)
                val (errR, _, cR) = measureSegmentPitchStats(right, 48_000, 14_400, min(nFrames - 4800, 57_600), 277.1826)
                assertTrue(cL >= 10 && cR >= 10)
                val lrPitchDiff = abs(errL - errR)

                // Check L/R RMS balance stayed consistent with source
                val (_, srcInterleaved) = readAllInterleavedFloats(src)
                var srcL = 0.0; var srcR = 0.0; var dstL = 0.0; var dstR = 0.0
                val midStart = 14_400
                val midEnd = min(nFrames - 4800, 57_600)
                for (i in midStart until midEnd) {
                    srcL += srcInterleaved[i * 2] * srcInterleaved[i * 2]
                    srcR += srcInterleaved[i * 2 + 1] * srcInterleaved[i * 2 + 1]
                    dstL += left[i] * left[i]
                    dstR += right[i] * right[i]
                }
                val srcBal = sqrt(srcL / max(srcR, 1e-12))
                val dstBal = sqrt(dstL / max(dstR, 1e-12))
                val balDiff = abs(srcBal - dstBal)

                println(
                    String.format(
                        Locale.US,
                        "[STAGE3-BENCH] Stereo %-30s | L=%+.2fc R=%+.2fc (diff=%.2fc) | L/R bal=%.3f->%.3f",
                        fixtureName, errL, errR, lrPitchDiff, srcBal, dstBal
                    )
                )
                assertTrue("$fixtureName Left pitch err=$errL cents", abs(errL) < 10.0)
                assertTrue("$fixtureName Right pitch err=$errR cents", abs(errR) < 10.0)
                assertTrue("$fixtureName L/R pitch divergence=$lrPitchDiff cents", lrPitchDiff < 2.0)
                assertTrue("$fixtureName L/R balance drift=$balDiff", balDiff < 0.08)
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // 6. Long 65-Second Recording Streaming Benchmark (MP3 & FLAC), Bounded Memory & Exact Frame Count
    @Test
    fun long65SecondMp3AndFlacRecordingsProcessInBoundedMemoryWithExactFrameCount() {
        val tmpDir = Files.createTempDirectory("dxr_stage3_long_").toFile()
        val cMajor = AutoTuneQuantizerConfig(rootNote = 0, scaleType = AutoTuneScaleType.MAJOR)
        try {
            for (fixtureName in listOf("long_65s_44100_mono.mp3", "long_65s_44100_mono.flac")) {
                val src = fixture(fixtureName)
                val out = File(tmpDir, "${fixtureName}_corrected.wav")

                // Deliberately pass empty contour so streaming lookahead path runs on full 65 s recording
                val res = DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                    inputFile = src,
                    outputWavFile = out,
                    quantizerConfig = cMajor,
                    contourPoints = emptyList()
                ).getOrThrow()

                assertTrue("Expected streaming lookahead path for long recording", res.usedStreamingLookahead)
                assertEquals("Exact 1:1 frame preservation failed on 65s $fixtureName", res.inputFrames, res.outputFrames)
                assertEquals(44_100, res.sampleRate)
                assertEquals(1, res.channels)
                assertEquals(0L, res.clippedSamples)
                assertTrue("65s duration expected >= 64,000 ms", res.durationMs >= 64_000L)
                // Memory must stay tiny (< 1 MB streaming footprint, never loading 65s PCM = 11.4 MB)
                assertTrue("Streaming buffer footprint too large: ${res.streamingBufferBytes}", res.streamingBufferBytes < 1_048_576L)
                assertEquals(44L + res.outputFrames * 2L, out.length())

                val rtSpeed = res.durationMs.toDouble() / max(1L, res.elapsedMs).toDouble()
                println(
                    String.format(
                        Locale.US,
                        "[STAGE3-BENCH] Long 65s %-25s | frames=%d | dur=%dms | elapsed=%dms (%.1fx RT) | nativeMem=%.1fKB | streamBuf=%.1fKB",
                        fixtureName,
                        res.outputFrames,
                        res.durationMs,
                        res.elapsedMs,
                        rtSpeed,
                        res.nativeMemoryBytes / 1024.0,
                        res.streamingBufferBytes / 1024.0
                    )
                )
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // 7. Cooperative Cancellation, Overwrite Refusal & Corrupt/Unsupported Error Handling
    @Test
    fun cancellationOverwriteRefusalAndCorruptInputErrorHandlingWorkSafely() {
        val tmpDir = Files.createTempDirectory("dxr_stage3_safety_").toFile()
        try {
            // 7a. Refusal to overwrite original source file
            val srcCopy = File(tmpDir, "original_keep.wav")
            fixture("tone_a4_44100_mono.wav").copyTo(srcCopy, overwrite = true)
            val shaBefore = sha256(srcCopy)
            val overwriteRes = DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                inputFile = srcCopy,
                outputWavFile = srcCopy
            )
            assertTrue("Processor must refuse overwriting original file", overwriteRes.isFailure)
            assertArrayEquals("Original file altered despite overwrite refusal!", shaBefore, sha256(srcCopy))

            // 7b. Cooperative cancellation mid-processing cleans up temp files
            val cancelFlag = AtomicBoolean(false)
            val outCancel = File(tmpDir, "cancelled_out.wav")
            var threwCancel = false
            try {
                DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                    inputFile = fixture("long_65s_44100_mono.flac"),
                    outputWavFile = outCancel,
                    isCancelled = { cancelFlag.get() },
                    onProgress = { prog ->
                        if (prog.progress >= 0.08f) cancelFlag.set(true)
                    }
                )
            } catch (_: CancellationException) {
                threwCancel = true
            }
            assertTrue("Expected CancellationException when cancelled mid-stream", threwCancel)
            assertFalse("Cancelled output WAV should not exist", outCancel.exists())
            val leftoverTmps = tmpDir.listFiles()?.filter { it.name.contains(".tmp_") }.orEmpty()
            assertTrue("Temporary files leaked after cancellation: $leftoverTmps", leftoverTmps.isEmpty())

            // 7c. Unsupported & corrupt files fail cleanly without crashing
            val oggRes = DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                inputFile = fixture("unsupported_vorbis.ogg"),
                outputWavFile = File(tmpDir, "bad_ogg.wav")
            )
            assertTrue("Unsupported OGG must fail cleanly", oggRes.isFailure)

            val corruptMp3 = File(tmpDir, "corrupt.mp3")
            corruptMp3.writeBytes(ByteArray(256) { 0x5A })
            val corruptRes = DxrAutoTuneOfflineProcessor.processAudioFileToWav(
                inputFile = corruptMp3,
                outputWavFile = File(tmpDir, "bad_corrupt.wav")
            )
            assertTrue("Corrupt MP3 must fail cleanly", corruptRes.isFailure)
            assertFalse(File(tmpDir, "bad_corrupt.wav").exists())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // 8. Native Session Lifecycle, Precomputed Contour Density Policy & Stage 3 UI State Invariants
    @Test
    fun nativeSessionLifecycleContourPolicyAndStage3StateInvariantsHold() {
        // Double close & reset idempotency must never crash
        val session = NativePitchShifterSession(PitchShifterConfig(sampleRate = 48_000, channels = 2))
        assertTrue(session.isReady)
        assertTrue(session.latencyFrames in 512..3072)
        session.reset()
        assertTrue(session.setContour(emptyList()))
        session.close()
        session.close()
        assertFalse(session.isReady)
        assertEquals(0, session.latencyFrames)

        // Precomputed contour density threshold: dense (~10.7 ms) -> true; thinned (~55 ms) -> false
        val densePoints = List(200) { idx ->
            studio.dxr.pluginstudio.autotune.PitchTimelinePoint(
                timeMs = idx * 10L,
                frameIndex = idx * 512L,
                frequencyHz = 440f,
                midiNote = 69,
                noteClass = 9,
                octave = 4,
                centsDeviation = 0f,
                confidence = 0.95f,
                levelDb = -12f,
                isVoiced = true
            )
        }
        assertTrue(DxrAutoTuneOfflineProcessor.shouldUsePrecomputedContour(densePoints, 48_000, 102_400L))
        // Same 200 points spread over 65 s -> 325 ms spacing -> must trigger streaming lookahead
        assertFalse(DxrAutoTuneOfflineProcessor.shouldUsePrecomputedContour(densePoints, 48_000, 48_000L * 65L))
        assertFalse(DxrAutoTuneOfflineProcessor.shouldUsePrecomputedContour(emptyList(), 48_000, 48_000L))

        // Stage 3 UI state & export filename invariants
        val idleState = studio.dxr.pluginstudio.autotune.AutoTuneFileUiState()
        assertEquals(studio.dxr.pluginstudio.autotune.AutoTuneCorrectionStatus.IDLE, idleState.correctionStatus)
        assertEquals(studio.dxr.pluginstudio.autotune.AutoTunePreviewSource.ORIGINAL, idleState.previewSource)

        val dummyCorr = studio.dxr.pluginstudio.autotune.AutoTuneCorrectionResult(
            sourceUri = "content://test/lead vocal #1.flac",
            sourceDisplayName = "lead vocal #1.flac",
            sourceFormat = DxrAudioFormat.FLAC,
            correctedFileUri = "file:///tmp/out.wav",
            correctedFilePath = "/tmp/out.wav",
            sampleRate = 48_000,
            channels = 1,
            inputFrames = 48_000L,
            outputFrames = 48_000L,
            durationMs = 1000L,
            elapsedMs = 25L,
            voicedFramesShifted = 40_000L,
            bypassedFrames = 8_000L,
            peakLinear = 0.8f,
            peakDb = -1.9f,
            clippedSamples = 0L,
            nativeMemoryBytes = 16_384L,
            streamingBufferBytes = 65_536L,
            bytesWritten = 96_044L,
            quantizerConfig = AutoTuneQuantizerConfig(rootNote = 1, scaleType = AutoTuneScaleType.MAJOR)
        )
        assertEquals(83, dummyCorr.voicedShiftedPercent)
        assertEquals("Mono", dummyCorr.channelLabel)
        assertTrue(dummyCorr.suggestedExportFileName().endsWith(".wav"))
        assertTrue(dummyCorr.suggestedExportFileName().contains("autotuned"))
        assertFalse(dummyCorr.suggestedExportFileName().contains("#"))
    }
}
