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
import studio.dxr.pluginstudio.autotune.NativeAutoTuneSession
import studio.dxr.pluginstudio.autotune.PitchEngineConfig
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioDecoderFactory
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioFormat
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioFormatDetector
import studio.dxr.pluginstudio.autotune.decoder.DxrFormatDetectionResult
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * DXR Custom AutoTune Stage 2.5 — Comprehensive Real-File WAV, MP3 & FLAC Decoder,
 * Stage 1 Pitch Detection, Stage 2 Quantization, Seeking, Safety & Benchmark Test Suite.
 *
 * All MP3 and FLAC fixtures under `src/test/resources/autotune_fixtures/` are real audio files
 * encoded with `libmp3lame` (MP3) and `flac` (FLAC) and independently verified with `ffprobe`.
 */
class DxrAutoTuneStage25DecoderTest {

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
    }

    // 1. Format detection & strict rejection of corrupt, empty, encrypted, unsupported & misnamed files
    @Test
    fun formatDetectorIdentifiesWavMp3FlacAndRejectsUnsupportedCorruptEncryptedFiles() {
        // Real valid fixtures
        assertEquals(
            DxrAudioFormat.WAV,
            (DxrAudioFormatDetector.detectFile(fixture("tone_a4_44100_mono.wav")) as DxrFormatDetectionResult.Supported).format
        )
        assertEquals(
            DxrAudioFormat.MP3,
            (DxrAudioFormatDetector.detectFile(fixture("tone_a4_44100_mono.mp3")) as DxrFormatDetectionResult.Supported).format
        )
        assertEquals(
            DxrAudioFormat.FLAC,
            (DxrAudioFormatDetector.detectFile(fixture("tone_a4_44100_mono.flac")) as DxrFormatDetectionResult.Supported).format
        )

        // Real unsupported OGG Vorbis & M4A AAC fixtures
        val oggRes = DxrAudioFormatDetector.detectFile(fixture("unsupported_vorbis.ogg"))
        assertTrue("OGG must be rejected", oggRes is DxrFormatDetectionResult.Unsupported)
        assertTrue((oggRes as DxrFormatDetectionResult.Unsupported).reason.contains("OGG", ignoreCase = true))

        val m4aRes = DxrAudioFormatDetector.detectFile(fixture("unsupported_aac.m4a"))
        assertTrue("M4A must be rejected", m4aRes is DxrFormatDetectionResult.Unsupported)
        assertTrue((m4aRes as DxrFormatDetectionResult.Unsupported).reason.contains("MP4/M4A", ignoreCase = true))

        // Empty, truncated, encrypted/DRM, ADTS AAC, MIDI, PDF, ZIP, PNG, plain text
        assertTrue(DxrAudioFormatDetector.detectBytes(ByteArray(0)) is DxrFormatDetectionResult.Unsupported)
        assertTrue(DxrAudioFormatDetector.detectBytes(byteArrayOf(0x52, 0x49)) is DxrFormatDetectionResult.Unsupported)

        // Encrypted M4P / FairPlay (`ftypM4P ` + `sinf`)
        val encryptedM4p = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'M'.code.toByte(), '4'.code.toByte(), 'P'.code.toByte(), ' '.code.toByte(),
            's'.code.toByte(), 'i'.code.toByte(), 'n'.code.toByte(), 'f'.code.toByte()
        )
        val encM4pRes = DxrAudioFormatDetector.detectBytes(encryptedM4p)
        assertTrue(encM4pRes is DxrFormatDetectionResult.Unsupported)
        assertTrue((encM4pRes as DxrFormatDetectionResult.Unsupported).reason.contains("Encrypted", ignoreCase = true))

        // ID3v2 with ENCR encryption frame
        val encryptedMp3 = "ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0020ENCR\u0000\u0000\u0000\u0008DRMKEY".toByteArray(Charsets.ISO_8859_1)
        val encMp3Res = DxrAudioFormatDetector.detectBytes(encryptedMp3)
        assertTrue(encMp3Res is DxrFormatDetectionResult.Unsupported)
        assertTrue((encMp3Res as DxrFormatDetectionResult.Unsupported).reason.contains("Encrypted", ignoreCase = true))

        // ADTS AAC frame header (0xFFF1 — layer=00, must NOT be misidentified as MP3!)
        val adtsAac = byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50, 0x80.toByte(), 0x20, 0x1F, 0xFC.toByte())
        val adtsRes = DxrAudioFormatDetector.detectBytes(adtsAac)
        assertTrue(adtsRes is DxrFormatDetectionResult.Unsupported)
        assertTrue((adtsRes as DxrFormatDetectionResult.Unsupported).reason.contains("AAC", ignoreCase = true))

        // MIDI, PDF, ZIP, PNG, plain text
        assertTrue(DxrAudioFormatDetector.detectBytes("MThd\u0000\u0000\u0000\u0006".toByteArray()) is DxrFormatDetectionResult.Unsupported)
        assertTrue(DxrAudioFormatDetector.detectBytes("%PDF-1.7\n...".toByteArray()) is DxrFormatDetectionResult.Unsupported)
        assertTrue(DxrAudioFormatDetector.detectBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0, 0, 0, 0)) is DxrFormatDetectionResult.Unsupported)
        assertTrue(DxrAudioFormatDetector.detectBytes("Hello world, not audio!".toByteArray()) is DxrFormatDetectionResult.Unsupported)

        // Never silently interpret unsupported files as WAV when opening through factory
        assertTrue(DxrAudioDecoderFactory.openFromFile(fixture("unsupported_vorbis.ogg")).isFailure)
        assertTrue(DxrAudioDecoderFactory.openFromFile(fixture("unsupported_aac.m4a")).isFailure)
    }

    // 2. Corrupt & truncated MP3/FLAC/WAV files fail cleanly without crashing or leaking
    @Test
    fun corruptAndTruncatedFilesAreRejectedSafely() {
        val tempDir = java.nio.file.Files.createTempDirectory("dxr_corrupt_").toFile()
        try {
            // Empty file
            val emptyFile = File(tempDir, "empty.mp3").apply { writeBytes(ByteArray(0)) }
            assertTrue(DxrAudioDecoderFactory.openFromFile(emptyFile).isFailure)

            // Truncated FLAC (only 24 bytes after fLaC)
            val truncFlac = File(tempDir, "truncated.flac").apply {
                writeBytes(fixture("tone_a4_44100_mono.flac").readBytes().copyOf(24))
            }
            assertTrue(DxrAudioDecoderFactory.openFromFile(truncFlac).isFailure)

            // ID3 tag followed by garbage bytes (corrupt MP3)
            val corruptMp3 = File(tempDir, "corrupt.mp3").apply {
                val id3 = "ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0010".toByteArray(Charsets.ISO_8859_1)
                val body = ByteArray(16) { 0x41 }
                val garbage = ByteArray(256) { (it * 37 and 0x7F).toByte() }
                writeBytes(id3 + body + garbage)
            }
            assertTrue(DxrAudioDecoderFactory.openFromFile(corruptMp3).isFailure)

            // Corrupt WAV header
            val corruptWav = File(tempDir, "corrupt.wav").apply {
                writeBytes("RIFF\u0020\u0000\u0000\u0000WAVEjunk\u0004\u0000\u0000\u0000ABCD".toByteArray(Charsets.ISO_8859_1))
            }
            assertTrue(DxrAudioDecoderFactory.openFromFile(corruptWav).isFailure)

            // Non-existent file
            assertTrue(DxrAudioDecoderFactory.openFromFile(File(tempDir, "missing.flac")).isFailure)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // 3. Real WAV, MP3, and FLAC mono decoding + Stage 1 pitch accuracy (440 Hz A4 @ 44.1 kHz)
    @Test
    fun realWavMp3FlacMono44100DecodeFramesAndDetectA4440HzAccurately() {
        val cases = listOf(
            Triple("tone_a4_44100_mono.wav", DxrAudioFormat.WAV, 66_150L),
            Triple("tone_a4_44100_mono.mp3", DxrAudioFormat.MP3, 66_150L),
            Triple("tone_a4_44100_mono.flac", DxrAudioFormat.FLAC, 66_150L)
        )

        for ((fileName, expectedFormat, expectedFrames) in cases) {
            val file = fixture(fileName)
            val hashBefore = sha256(file)

            val t0 = System.nanoTime()
            val decoder = DxrAudioDecoderFactory.openFromFile(file).getOrThrow()
            var firstFrameLatencyUs = 0.0
            decoder.use { dec ->
                assertEquals(expectedFormat, dec.info.format)
                assertEquals(44_100, dec.info.sampleRate)
                assertEquals(1, dec.info.channels)
                assertTrue(dec.info.isSeekable)

                val probeBuf = FloatArray(1024)
                val firstRead = dec.readInterleavedFloats(probeBuf, 1024)
                firstFrameLatencyUs = (System.nanoTime() - t0) / 1_000.0
                assertTrue("$fileName must yield PCM frames immediately", firstRead > 0)
                assertTrue("Seek back to frame 0 must succeed for $fileName", dec.seekToFrame(0L))
            }

            val analysis = DxrAutoTuneFileAnalyzer.analyzeAudioFile(file).getOrThrow()
            assertEquals(expectedFormat, analysis.sourceFormat)
            assertEquals(44_100, analysis.sampleRate)
            assertEquals(1, analysis.channels)
            assertTrue(analysis.exportPreparation.sourceReadOnlyPreserved)
            assertTrue(analysis.exportPreparation.detail.contains("WAV"))

            // Exact frame count for lossless WAV/FLAC; allow tiny LAME encoder delay/padding tolerance for MP3
            val frameDiff = abs(analysis.totalFrames - expectedFrames)
            if (expectedFormat == DxrAudioFormat.MP3) {
                assertTrue(
                    "MP3 decoded frames ${analysis.totalFrames} differed too far from $expectedFrames",
                    frameDiff <= 2500L
                )
            } else {
                assertEquals("Lossless frame count mismatch for $fileName", expectedFrames, analysis.totalFrames)
            }

            // Stage 1 pitch accuracy: 440.0 Hz (A4 = MIDI 69)
            val voiced = analysis.pitchPoints.filter { it.isVoiced && it.timeMs in 150L..1350L }
            assertTrue("$fileName should have voiced A4 points", voiced.size >= 20)
            val avgFreq = voiced.map { it.frequencyHz.toDouble() }.average()
            assertEquals("$fileName detected frequency should be ~440 Hz", 440.0, avgFreq, 1.5)
            val a4Ratio = voiced.count { it.midiNote == 69 }.toDouble() / voiced.size.toDouble()
            assertTrue("$fileName should classify >=95% of steady tone as A4 (got $a4Ratio)", a4Ratio >= 0.95)

            // Read-only guarantee: file bytes unchanged
            assertArrayEquals("Source file $fileName must remain strictly read-only", hashBefore, sha256(file))

            println(
                String.format(
                    Locale.US,
                    "[STAGE2.5-BENCH] %s | fmt=%s | frames=%d | firstAudio=%.2fms | analyze=%dms | avgHz=%.2f | buf=%dB",
                    fileName,
                    expectedFormat.displayLabel,
                    analysis.totalFrames,
                    firstFrameLatencyUs / 1000.0,
                    analysis.summary.analysisElapsedMs,
                    avgFreq,
                    analysis.summary.streamingBufferBytes
                )
            )
        }
    }

    // 4. Stereo handling, 24-bit FLAC, VBR MP3, and multiple sample rates (22.05 kHz, 48 kHz, 96 kHz)
    @Test
    fun stereoChannelsAndMultipleSampleRatesDecodeCleanlyAcrossMp3AndFlac() {
        // Stereo 48 kHz VBR MP3 (L=0.80, R=0.35, C4 = 261.63 Hz)
        val mp3Stereo = DxrAutoTuneFileAnalyzer.analyzeAudioFile(fixture("tone_c4_48000_stereo.mp3")).getOrThrow()
        assertEquals(DxrAudioFormat.MP3, mp3Stereo.sourceFormat)
        assertEquals(48_000, mp3Stereo.sampleRate)
        assertEquals(2, mp3Stereo.channels)
        assertNotNull("Stereo MP3 must preserve right-channel waveform peaks", mp3Stereo.waveformPeaks.right)
        val mp3LeftPeak = mp3Stereo.waveformPeaks.left.maxs.maxOrNull() ?: 0f
        val mp3RightPeak = mp3Stereo.waveformPeaks.right!!.maxs.maxOrNull() ?: 0f
        assertTrue("Stereo MP3 L ($mp3LeftPeak) should exceed R ($mp3RightPeak)", mp3LeftPeak > mp3RightPeak + 0.25f)
        val mp3C4Freq = mp3Stereo.pitchPoints.filter { it.isVoiced && it.timeMs in 150L..1300L }
            .map { it.frequencyHz.toDouble() }.average()
        assertEquals("Stereo MP3 C4 pitch", 261.63, mp3C4Freq, 1.5)

        // Stereo 48 kHz 24-bit FLAC (L=0.80, R=0.35, C4 = 261.63 Hz)
        val flac24 = DxrAutoTuneFileAnalyzer.analyzeAudioFile(fixture("tone_c4_48000_stereo_24bit.flac")).getOrThrow()
        assertEquals(DxrAudioFormat.FLAC, flac24.sourceFormat)
        assertEquals(48_000, flac24.sampleRate)
        assertEquals(2, flac24.channels)
        assertEquals(24, flac24.bitDepth)
        assertEquals(72_000L, flac24.totalFrames)
        assertNotNull(flac24.waveformPeaks.right)
        val flacLeftPeak = flac24.waveformPeaks.left.maxs.maxOrNull() ?: 0f
        val flacRightPeak = flac24.waveformPeaks.right!!.maxs.maxOrNull() ?: 0f
        assertEquals(0.80f, flacLeftPeak, 0.03f)
        assertEquals(0.35f, flacRightPeak, 0.03f)
        val flacC4Freq = flac24.pitchPoints.filter { it.isVoiced && it.timeMs in 150L..1300L }
            .map { it.frequencyHz.toDouble() }.average()
        assertEquals("24-bit Stereo FLAC C4 pitch", 261.63, flacC4Freq, 1.0)

        // 22.05 kHz MPEG-2 Layer III MP3 (E4 = 329.63 Hz)
        val mp3_22k = DxrAutoTuneFileAnalyzer.analyzeAudioFile(fixture("tone_e4_22050_mono.mp3")).getOrThrow()
        assertEquals(DxrAudioFormat.MP3, mp3_22k.sourceFormat)
        assertEquals(22_050, mp3_22k.sampleRate)
        assertEquals(1, mp3_22k.channels)
        val e4Freq = mp3_22k.pitchPoints.filter { it.isVoiced && it.timeMs in 150L..850L }
            .map { it.frequencyHz.toDouble() }.average()
        assertEquals("22.05 kHz MP3 E4 pitch", 329.63, e4Freq, 2.0)

        // 96 kHz 24-bit Stereo FLAC (A4 = 440 Hz)
        val flac96k = DxrAutoTuneFileAnalyzer.analyzeAudioFile(fixture("tone_a4_96000_stereo_24bit.flac")).getOrThrow()
        assertEquals(DxrAudioFormat.FLAC, flac96k.sourceFormat)
        assertEquals(96_000, flac96k.sampleRate)
        assertEquals(2, flac96k.channels)
        assertEquals(24, flac96k.bitDepth)
        assertEquals(57_600L, flac96k.totalFrames)
        val a496Freq = flac96k.pitchPoints.filter { it.isVoiced && it.timeMs in 100L..500L }
            .map { it.frequencyHz.toDouble() }.average()
        assertEquals("96 kHz 24-bit FLAC A4 pitch", 440.0, a496Freq, 1.5)
    }

    // 5. Stage 1 + Stage 2 Key/Scale Quantization & Timestamp Alignment across WAV, MP3 & FLAC
    @Test
    fun stage2QuantizationAndInstantRequantizationWorkIdenticallyAcrossWavMp3Flac() {
        val cMajor = AutoTuneQuantizerConfig(
            rootNote = 0, // C
            scaleType = AutoTuneScaleType.MAJOR,
            a4ReferenceHz = 440.0f
        )
        val chromatic = AutoTuneQuantizerConfig(
            rootNote = 0,
            scaleType = AutoTuneScaleType.CHROMATIC,
            a4ReferenceHz = 440.0f
        )

        val files = listOf(
            "melody_c_dsharp_g_48000_mono.wav" to DxrAudioFormat.WAV,
            "melody_c_dsharp_g_48000_mono.mp3" to DxrAudioFormat.MP3,
            "melody_c_dsharp_g_48000_mono.flac" to DxrAudioFormat.FLAC
        )

        for ((name, fmt) in files) {
            val analysisCMaj = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                file = fixture(name),
                options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = cMajor)
            ).getOrThrow()
            assertEquals(fmt, analysisCMaj.sourceFormat)
            assertTrue("Timestamp range should span ~2.4s for $name", analysisCMaj.durationMs in 2350L..2500L)

            // Verify timestamps are monotonically non-decreasing
            for (i in 1 until analysisCMaj.pitchPoints.size) {
                assertTrue(analysisCMaj.pitchPoints[i].timeMs >= analysisCMaj.pitchPoints[i - 1].timeMs)
            }

            // Region 1 (200..650 ms): C4 (MIDI 60) -> target C4 (MIDI 60), ~0c correction
            val r1 = analysisCMaj.pitchPoints.filter { it.isVoiced && it.timeMs in 200L..650L }
            assertTrue("$name region 1 should have voiced points", r1.size >= 5)
            assertTrue(r1.all { it.midiNote == 60 && it.isTargetValid && it.targetMidiNote == 60 })
            assertTrue(r1.map { abs(it.correctionCents) }.average() < 8.0)

            // Region 2 (1000..1450 ms): D#4 (MIDI 63, NOT in C Major!) -> must snap to D4 (62) or E4 (64) (~±100c)
            val r2 = analysisCMaj.pitchPoints.filter { it.isVoiced && it.timeMs in 1000L..1450L }
            assertTrue("$name region 2 should have voiced points", r2.size >= 5)
            assertTrue(r2.all { it.midiNote == 63 })
            assertTrue(
                "$name D#4 in C Major must quantize to D4(62) or E4(64)",
                r2.all { it.isTargetValid && (it.targetMidiNote == 62 || it.targetMidiNote == 64) }
            )
            assertTrue(
                "$name D#4 correction magnitude should be ~100 cents",
                r2.map { abs(it.correctionCents) }.average() in 85.0..115.0
            )

            // Region 3 (1800..2250 ms): G4 (MIDI 67) -> target G4 (MIDI 67), ~0c correction
            val r3 = analysisCMaj.pitchPoints.filter { it.isVoiced && it.timeMs in 1800L..2250L }
            assertTrue("$name region 3 should have voiced points", r3.size >= 5)
            assertTrue(r3.all { it.midiNote == 67 && it.isTargetValid && it.targetMidiNote == 67 })

            // Instant native re-quantization to Chromatic (NO re-decoding!)
            val requantStartNs = System.nanoTime()
            val analysisChrom = DxrAutoTuneFileAnalyzer.requantizeAnalysis(analysisCMaj, chromatic).getOrThrow()
            val requantUs = (System.nanoTime() - requantStartNs) / 1_000.0
            assertEquals(fmt, analysisChrom.sourceFormat)
            assertEquals(analysisCMaj.pitchPoints.size, analysisChrom.pitchPoints.size)

            // Original detected frequencies preserved verbatim, D#4 now targets D#4 (MIDI 63) with ~0c shift
            val r2Chrom = analysisChrom.pitchPoints.filter { it.isVoiced && it.timeMs in 1000L..1450L }
            assertTrue(r2Chrom.all { it.midiNote == 63 && it.isTargetValid && it.targetMidiNote == 63 })
            assertTrue(r2Chrom.map { abs(it.correctionCents) }.average() < 8.0)
            assertTrue("Re-quantization should complete rapidly (<50ms), took ${requantUs / 1000.0}ms", requantUs < 50_000.0)
        }
    }

    // 6. Sample-accurate seeking across WAV, MP3, and FLAC + PCM16 preview path verification
    @Test
    fun seekingPositionsCorrectlyIntoMelodyRegionsForWavMp3AndFlac() {
        val melodyFiles = listOf(
            "melody_c_dsharp_g_48000_mono.wav",
            "melody_c_dsharp_g_48000_mono.mp3",
            "melody_c_dsharp_g_48000_mono.flac"
        )

        for (fileName in melodyFiles) {
            DxrAudioDecoderFactory.openFromFile(fixture(fileName)).getOrThrow().use { decoder ->
                assertTrue("$fileName must be seekable", decoder.info.isSeekable)
                val sr = decoder.info.sampleRate

                // Helper to seek to `sec` and detect pitch from 8192 decoded PCM16 samples (same path as preview!)
                fun detectMidiAtSecond(sec: Double): Int {
                    val targetFrame = (sec * sr).toLong()
                    assertTrue("Seek to ${sec}s failed for $fileName", decoder.seekToFrame(targetFrame))
                    val pcm16 = ShortArray(8192)
                    val got = decoder.readInterleavedPcm16(pcm16, 8192)
                    assertTrue("Expected PCM16 frames after seek for $fileName", got >= 4096)
                    NativeAutoTuneSession(PitchEngineConfig(sampleRate = sr, hopSize = 512)).use { session ->
                        val res = session.processPcm16Block(pcm16, 0, got)
                        assertNotNull(res)
                        assertTrue("Expected voiced pitch at ${sec}s for $fileName", res!!.isVoiced)
                        return res.midiNote
                    }
                }

                // Seek forward to G4 (1.9s), backward to C4 (0.2s), forward to D#4 (1.1s), then back to 0.0s
                assertEquals("$fileName @ 1.9s should be G4 (67)", 67, detectMidiAtSecond(1.9))
                assertEquals("$fileName @ 0.2s should be C4 (60)", 60, detectMidiAtSecond(0.2))
                assertEquals("$fileName @ 1.1s should be D#4 (63)", 63, detectMidiAtSecond(1.1))
                assertTrue("Seek back to 0 must succeed", decoder.seekToFrame(0L))
                assertEquals(0L, decoder.currentFrame())
            }
        }
    }

    // 7. Short (0.3s) & Long (65s = 2.86M frames) MP3 & FLAC streaming, bounded RAM, and speed benchmarks
    @Test
    fun shortAndLongRecordingsStreamWithBoundedMemoryAndZeroNativeLeaks() {
        val shortMp3 = DxrAutoTuneFileAnalyzer.analyzeAudioFile(fixture("short_a4_300ms.mp3")).getOrThrow()
        val shortFlac = DxrAutoTuneFileAnalyzer.analyzeAudioFile(fixture("short_a4_300ms.flac")).getOrThrow()
        assertEquals(DxrAudioFormat.MP3, shortMp3.sourceFormat)
        assertEquals(DxrAudioFormat.FLAC, shortFlac.sourceFormat)
        assertTrue(shortMp3.pitchPoints.any { it.isVoiced && it.midiNote == 69 })
        assertTrue(shortFlac.pitchPoints.any { it.isVoiced && it.midiNote == 69 })

        // Long 65-second recordings (2,866,500 frames = ~11.5 MB uncompressed float PCM)
        val longFiles = listOf(
            "long_65s_44100_mono.mp3" to DxrAudioFormat.MP3,
            "long_65s_44100_mono.flac" to DxrAudioFormat.FLAC
        )
        for ((name, fmt) in longFiles) {
            val file = fixture(name)
            var peakNativeHeap = 0L
            var currentHeapAfterClose = -1L

            // Verify decoder-level bounded native heap and zero leak on close
            DxrAudioDecoderFactory.openFromFile(file).getOrThrow().use { dec ->
                val buf = FloatArray(4096)
                var totalDecoded = 0L
                while (true) {
                    val n = dec.readInterleavedFloats(buf, 4096)
                    if (n <= 0) break
                    totalDecoded += n.toLong()
                }
                peakNativeHeap = dec.peakNativeHeapBytes()
                assertTrue("Long $name decoded $totalDecoded frames (expected >=2.86M)", totalDecoded >= 2_860_000L)
                // Peak native decoder RAM must stay tiny (<512 KB, nowhere near 11.5 MB uncompressed PCM!)
                assertTrue(
                    "Peak native decoder heap for 65s $name must stay <512 KB, was $peakNativeHeap B",
                    peakNativeHeap in 1L..524_288L
                )
                dec.close()
                currentHeapAfterClose = dec.currentNativeHeapBytes()
            }
            assertEquals("Native decoder heap must be 0 after close()", 0L, currentHeapAfterClose)

            // Full streaming analysis through Stage 1 + Stage 2
            val analysis = DxrAutoTuneFileAnalyzer.analyzeAudioFile(file).getOrThrow()
            assertEquals(fmt, analysis.sourceFormat)
            assertTrue(analysis.durationMs in 64_900L..65_200L)
            assertTrue(
                "Stored pitch points must be strictly capped <= ${DxrAutoTuneFileAnalyzer.MAX_STORED_TIMELINE_POINTS}",
                analysis.pitchPoints.size <= DxrAutoTuneFileAnalyzer.MAX_STORED_TIMELINE_POINTS
            )
            // Alternating A4 (69) & C5 (72) every 5 seconds -> both notes detected cleanly
            assertTrue(analysis.pitchPoints.any { it.isVoiced && it.midiNote == 69 })
            assertTrue(analysis.pitchPoints.any { it.isVoiced && it.midiNote == 72 })
            assertTrue(
                "Streaming buffer footprint must stay bounded (<512 KB), was ${analysis.summary.streamingBufferBytes} B",
                analysis.summary.streamingBufferBytes < 524_288L
            )

            val realtimeFactor = 65_000.0 / analysis.summary.analysisElapsedMs.coerceAtLeast(1L).toDouble()
            println(
                String.format(
                    Locale.US,
                    "[STAGE2.5-LONG65S] %s | frames=%d | elapsed=%dms (%.1fx RT) | peakNativeHeap=%dB | streamBuf=%dB | pts=%d",
                    name,
                    analysis.totalFrames,
                    analysis.summary.analysisElapsedMs,
                    realtimeFactor,
                    peakNativeHeap,
                    analysis.summary.streamingBufferBytes,
                    analysis.pitchPoints.size
                )
            )
        }
    }

    // 8. Non-seekable InputStream callback path works cleanly for WAV, MP3, and FLAC
    @Test
    fun nonSeekableInputStreamPathDecodesWavMp3AndFlac() {
        val streamCases = listOf(
            "tone_a4_44100_mono.wav" to DxrAudioFormat.WAV,
            "tone_a4_44100_mono.mp3" to DxrAudioFormat.MP3,
            "tone_a4_44100_mono.flac" to DxrAudioFormat.FLAC
        )
        for ((name, fmt) in streamCases) {
            val bytes = fixture(name).readBytes()
            val result = DxrAutoTuneFileAnalyzer.analyzeAudioStream(
                inputStream = ByteArrayInputStream(bytes),
                sourceUri = "content://dxr.test/$name",
                displayName = name
            ).getOrThrow()
            assertEquals(fmt, result.sourceFormat)
            assertEquals(44_100, result.sampleRate)
            val avgHz = result.pitchPoints.filter { it.isVoiced && it.timeMs in 150L..1300L }
                .map { it.frequencyHz.toDouble() }.average()
            assertEquals("Stream-mode $name A4 frequency", 440.0, avgHz, 1.5)
        }
    }

    // 9. Cooperative cancellation interrupts long MP3 and FLAC analysis cleanly
    @Test
    fun cancellationStopsLongMp3AndFlacAnalysisPromptly() {
        for (name in listOf("long_65s_44100_mono.mp3", "long_65s_44100_mono.flac")) {
            val cancelFlag = AtomicBoolean(false)
            var updates = 0
            try {
                DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                    file = fixture(name),
                    isCancelled = { cancelFlag.get() },
                    onProgress = {
                        updates++
                        if (updates >= 2) cancelFlag.set(true)
                    }
                )
                fail("Expected CancellationException when cancelling $name analysis")
            } catch (_: CancellationException) {
                assertTrue("Should cancel early after a few chunks (got $updates progress updates)", updates in 2..10)
            }
        }
    }

    // 10. Live Microphone (Path 1) native ring-buffer regression check
    @Test
    fun liveMicrophoneRingBufferPathRemainsIntact() {
        val sr = 48_000
        val pcm16 = ShortArray(sr / 4) { i ->
            (sin(2.0 * PI * 440.0 * i / sr) * 20_000.0).toInt().toShort()
        }
        NativeAutoTuneSession(
            initialConfig = PitchEngineConfig(sampleRate = sr),
            initialQuantizerConfig = AutoTuneQuantizerConfig(rootNote = 0, scaleType = AutoTuneScaleType.MAJOR)
        ).use { session ->
            assertTrue(session.isReady)
            var latestResult = session.getLatestResult()
            var offset = 0
            while (offset < pcm16.size) {
                val step = minOf(512, pcm16.size - offset)
                val pushed = session.pushPcm16ToRing(pcm16, offset, step)
                assertEquals(step, pushed)
                val (_, res) = session.drainRingAndAnalyze()
                if (res != null) latestResult = res
                offset += step
            }
            val finalResult = requireNotNull(latestResult)
            assertTrue(finalResult.isVoiced)
            assertEquals(69, finalResult.midiNote)
            assertEquals(69, finalResult.targetMidiNote)
            assertEquals(440.0f, finalResult.frequencyHz, 2.0f)
        }
    }
}
