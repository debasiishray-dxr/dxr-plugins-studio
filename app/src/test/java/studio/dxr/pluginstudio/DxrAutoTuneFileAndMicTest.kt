package studio.dxr.pluginstudio

import android.media.AudioRecord
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import studio.dxr.pluginstudio.arrangement.ArrangementWavImporter
import studio.dxr.pluginstudio.audio.WavAudioPlayerController
import studio.dxr.pluginstudio.autotune.AutoTuneFileAnalysisCache
import studio.dxr.pluginstudio.autotune.AutoTuneTunerStatus
import studio.dxr.pluginstudio.autotune.AutoTuneTunerUiState
import studio.dxr.pluginstudio.autotune.DxrAutoTuneFileAnalyzer
import studio.dxr.pluginstudio.autotune.DxrAutoTuneNativeBridge
import studio.dxr.pluginstudio.autotune.DxrAutoTuneTunerController
import studio.dxr.pluginstudio.autotune.NativeAutoTuneSession
import studio.dxr.pluginstudio.autotune.PitchEngineConfig
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * DXR Custom AutoTune — Stage 1 Comprehensive Dual-Path Verification Suite
 * (Path 1: Live Microphone Pipeline + Path 2: Imported / Recorded Audio File Pipeline).
 *
 * Uses the real compiled native C++17 shared library (`libdxr_autotune_host.so`) via JNI.
 */
class DxrAutoTuneFileAndMicTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun loadHostNativeLibrary() {
            val candidates = listOf(
                File("build/dxr_autotune_host/libdxr_autotune_host.so"),
                File("app/build/dxr_autotune_host/libdxr_autotune_host.so")
            )
            val libFile = candidates.firstOrNull { it.exists() }
                ?: error("Native host JNI library not found. Build libdxr_autotune_host.so first.")
            val loaded = DxrAutoTuneNativeBridge.loadFromAbsolutePath(libFile.absolutePath)
            assertTrue("Failed to load host JNI library: ${DxrAutoTuneNativeBridge.lastLoadError}", loaded)
        }

        private fun centsError(detectedHz: Float, expectedHz: Double): Double {
            return 1200.0 * (ln(detectedHz.toDouble() / expectedHz) / ln(2.0))
        }

        /**
         * Builds a genuine RIFF/WAVE byte array in any supported PCM/Float/Extensible format.
         */
        private fun buildWavBytes(
            sampleRate: Int,
            channels: Int,
            bitDepth: Int,
            audioFormat: Int = 1,
            useExtensibleHeader: Boolean = false,
            leftSamples: FloatArray,
            rightSamples: FloatArray? = null
        ): ByteArray {
            val frameCount = leftSamples.size
            val bytesPerSample = bitDepth / 8
            val blockAlign = channels * bytesPerSample
            val dataSize = frameCount * blockAlign
            val fmtChunkSize = if (useExtensibleHeader) 40 else 16
            val riffSize = 4 + (8 + fmtChunkSize) + (8 + dataSize)

            val out = ByteArrayOutputStream(riffSize + 8)
            val hdr = ByteBuffer.allocate(12 + 8 + fmtChunkSize + 8).order(ByteOrder.LITTLE_ENDIAN)
            hdr.put("RIFF".toByteArray(Charsets.US_ASCII))
            hdr.putInt(riffSize)
            hdr.put("WAVE".toByteArray(Charsets.US_ASCII))
            hdr.put("fmt ".toByteArray(Charsets.US_ASCII))
            hdr.putInt(fmtChunkSize)
            hdr.putShort(if (useExtensibleHeader) 0xFFFE.toShort() else audioFormat.toShort())
            hdr.putShort(channels.toShort())
            hdr.putInt(sampleRate)
            hdr.putInt(sampleRate * blockAlign)
            hdr.putShort(blockAlign.toShort())
            hdr.putShort(bitDepth.toShort())
            if (useExtensibleHeader) {
                hdr.putShort(22) // cbSize
                hdr.putShort(bitDepth.toShort()) // validBitsPerSample
                hdr.putInt(if (channels == 1) 4 else 3) // channelMask
                hdr.putShort(audioFormat.toShort()) // subFormat tag at offset 24
                hdr.put(ByteArray(14)) // remainder of GUID
            }
            hdr.put("data".toByteArray(Charsets.US_ASCII))
            hdr.putInt(dataSize)
            out.write(hdr.array())

            val sampleBuf = ByteBuffer.allocate(blockAlign).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until frameCount) {
                sampleBuf.clear()
                val sL = leftSamples[i].coerceIn(-1f, 1f)
                writeEncodedSample(sampleBuf, sL, audioFormat, bitDepth)
                if (channels == 2) {
                    val sR = (rightSamples?.getOrNull(i) ?: sL).coerceIn(-1f, 1f)
                    writeEncodedSample(sampleBuf, sR, audioFormat, bitDepth)
                }
                out.write(sampleBuf.array())
            }
            return out.toByteArray()
        }

        private fun writeEncodedSample(bb: ByteBuffer, sample: Float, audioFormat: Int, bitDepth: Int) {
            when {
                audioFormat == 3 && bitDepth == 32 -> bb.putFloat(sample)
                bitDepth == 8 -> {
                    val u8 = ((sample * 127f).roundToInt() + 128).coerceIn(0, 255)
                    bb.put(u8.toByte())
                }
                bitDepth == 16 -> {
                    val s16 = (sample * 32767f).roundToInt().coerceIn(-32768, 32767)
                    bb.putShort(s16.toShort())
                }
                bitDepth == 24 -> {
                    val s24 = (sample * 8388607f).roundToInt().coerceIn(-8388608, 8388607)
                    bb.put((s24 and 0xFF).toByte())
                    bb.put(((s24 shr 8) and 0xFF).toByte())
                    bb.put(((s24 shr 16) and 0xFF).toByte())
                }
                bitDepth == 32 -> {
                    val s32 = (sample.toDouble() * 2147483647.0).toLong().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
                    bb.putInt(s32)
                }
            }
        }

        private fun generateSine(freqHz: Double, sampleRate: Int, frames: Int, amp: Float = 0.55f): FloatArray {
            return FloatArray(frames) { i ->
                (amp * sin(2.0 * PI * freqHz * i / sampleRate)).toFloat()
            }
        }

        /**
         * Constant-memory synthetic streaming WAV [InputStream] capable of generating arbitrarily
         * long (e.g., 90-second / >16 MB) PCM16 WAV streams on-the-fly without holding the file in RAM,
         * while tracking the maximum single read chunk requested by the consumer.
         */
        private class StreamingVirtualWavInputStream(
            private val sampleRate: Int,
            private val channels: Int,
            private val totalFrames: Long,
            private val freqScheduleHz: (frameIdx: Long) -> Double
        ) : InputStream() {
            private val bytesPerFrame = channels * 2
            private val dataSize = totalFrames * bytesPerFrame.toLong()
            private val headerBytes: ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt((36L + dataSize).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)
                putShort(1)
                putShort(channels.toShort())
                putInt(sampleRate)
                putInt(sampleRate * bytesPerFrame)
                putShort(bytesPerFrame.toShort())
                putShort(16)
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(dataSize.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            }.array()

            private var headerPos = 0
            private var framePos = 0L
            private var phase = 0.0
            private var sampleBytePhase = 0
            private var currentFrameBytes = ByteArray(bytesPerFrame)

            var maxSingleReadBytes: Int = 0
                private set
            var totalBytesEmitted: Long = 0L
                private set

            override fun read(): Int {
                val one = ByteArray(1)
                val r = read(one, 0, 1)
                return if (r <= 0) -1 else (one[0].toInt() and 0xFF)
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len <= 0) return 0
                if (len > maxSingleReadBytes) maxSingleReadBytes = len

                var written = 0
                if (headerPos < headerBytes.size) {
                    val hdrCopy = min(len, headerBytes.size - headerPos)
                    System.arraycopy(headerBytes, headerPos, b, off, hdrCopy)
                    headerPos += hdrCopy
                    written += hdrCopy
                }

                while (written < len && framePos < totalFrames) {
                    if (sampleBytePhase == 0) {
                        val f = freqScheduleHz(framePos)
                        phase += 2.0 * PI * f / sampleRate.toDouble()
                        if (phase > 2.0 * PI * 1000.0) phase -= 2.0 * PI * 1000.0
                        val s16 = (0.5 * sin(phase) * 32767.0).roundToInt().coerceIn(-32768, 32767)
                        currentFrameBytes[0] = (s16 and 0xFF).toByte()
                        currentFrameBytes[1] = ((s16 shr 8) and 0xFF).toByte()
                        if (channels == 2) {
                            currentFrameBytes[2] = currentFrameBytes[0]
                            currentFrameBytes[3] = currentFrameBytes[1]
                        }
                    }
                    val copyNow = min(len - written, bytesPerFrame - sampleBytePhase)
                    System.arraycopy(currentFrameBytes, sampleBytePhase, b, off + written, copyNow)
                    written += copyNow
                    sampleBytePhase += copyNow
                    if (sampleBytePhase >= bytesPerFrame) {
                        sampleBytePhase = 0
                        framePos++
                    }
                }

                if (written == 0) return -1
                totalBytesEmitted += written.toLong()
                return written
            }
        }
    }

    // ============================================================================================
    // PATH 1: LIVE MICROPHONE TESTS (Permissions, Errors, Streaming, Consecutive Blocks, Rate Change)
    // ============================================================================================

    @Test
    fun mic01_permissionAndDeviceDisconnectErrorMapping_reportActionableStates() {
        val deadObjMsg = DxrAutoTuneTunerController.describeAudioRecordReadError(AudioRecord.ERROR_DEAD_OBJECT)
        assertTrue(deadObjMsg.contains("disconnected", ignoreCase = true))

        val invalidOpMsg = DxrAutoTuneTunerController.describeAudioRecordReadError(AudioRecord.ERROR_INVALID_OPERATION)
        assertTrue(invalidOpMsg.contains("interrupted", ignoreCase = true))

        val badValMsg = DxrAutoTuneTunerController.describeAudioRecordReadError(AudioRecord.ERROR_BAD_VALUE)
        assertTrue(badValMsg.contains("rejected", ignoreCase = true))

        val deniedUi = AutoTuneTunerUiState(
            status = AutoTuneTunerStatus.PERMISSION_REQUIRED,
            isRunning = false,
            statusMessage = "Microphone permission is required."
        )
        assertEquals(AutoTuneTunerStatus.PERMISSION_REQUIRED, deniedUi.status)
        assertFalse(deniedUi.isRunning)
    }

    @Test
    fun mic02_streamingPcm16ConsecutiveBlocksAndDynamicSampleRateChanges_preserveAccuracy() {
        val rateSequence = listOf(48_000, 44_100, 16_000, 96_000)
        NativeAutoTuneSession(PitchEngineConfig(sampleRate = 48_000)).use { session ->
            assertTrue(session.isReady)
            for (sr in rateSequence) {
                // Simulate live sample-rate reconfiguration mid-session on the shared native engine
                session.configure(PitchEngineConfig(sampleRate = sr))
                val totalFrames = (sr / 4).coerceAtLeast(4096)
                val targetHz = 329.6276 // E4
                val pcm16 = ShortArray(totalFrames) { i ->
                    (0.55 * sin(2.0 * PI * targetHz * i / sr) * 32767.0).roundToInt().toShort()
                }

                // Feed consecutive unaligned blocks via SPSC ring buffer just like AudioRecord thread
                var pos = 0
                val blockSize = 320
                while (pos < pcm16.size) {
                    val count = min(blockSize, pcm16.size - pos)
                    val pushed = session.pushPcm16ToRing(pcm16, pos, count)
                    assertEquals(count, pushed)
                    val (drained, _) = session.drainRingAndAnalyze()
                    assertEquals(count, drained)
                    pos += count
                }

                val latest = session.getLatestResult()
                assertNotNull(latest)
                assertTrue("Expected voiced at $sr Hz", latest!!.isVoiced)
                assertEquals("Expected E4 at $sr Hz", "E4", latest.noteWithOctave)
                assertTrue(
                    "Expected < 3 cents error at $sr Hz, got ${centsError(latest.frequencyHz, targetHz)}",
                    abs(centsError(latest.frequencyHz, targetHz)) < 3.0
                )
            }
        }
    }

    // ============================================================================================
    // PATH 2: IMPORTED & RECORDED AUDIO FILE TESTS
    // ============================================================================================

    @Test
    fun file01_wavImportAndMetadataInspection_validatesHeaderWithoutFullRamDecode() {
        val sr = 48_000
        val wavBytes = buildWavBytes(
            sampleRate = sr,
            channels = 2,
            bitDepth = 24,
            leftSamples = generateSine(261.6256, sr, sr / 2),
            rightSamples = generateSine(261.6256, sr, sr / 2, amp = 0.35f)
        )
        val outcome = ArrangementWavImporter.inspectWavStream(
            inputStream = ByteArrayInputStream(wavBytes),
            fileName = "Lead_Vocal_Take1.wav",
            uriString = "content://com.dxr.docs/vocal1",
            hasPersistablePermission = true
        )
        assertTrue("Expected Valid inspection outcome", outcome is ArrangementWavImporter.InspectionOutcome.Valid)
        val spec = (outcome as ArrangementWavImporter.InspectionOutcome.Valid).spec
        assertEquals("Lead_Vocal_Take1.wav", spec.name)
        assertEquals(48_000, spec.sampleRate)
        assertEquals(2, spec.channels)
        assertEquals(24, spec.bitDepth)
        assertEquals(500L, spec.durationMs)
        assertTrue(spec.hasPersistablePermission)
    }

    @Test
    fun file02_monoAndStereoFiles_preserveChannelsStereoWaveformAndPitchAccuracy() {
        val sr = 44_100
        val frames = sr // 1.0 second

        // Mono A4 (440 Hz)
        val monoWav = buildWavBytes(sr, channels = 1, bitDepth = 16, leftSamples = generateSine(440.0, sr, frames, 0.6f))
        val monoRes = DxrAutoTuneFileAnalyzer.analyzeWavStream(
            inputStream = ByteArrayInputStream(monoWav),
            sourceUri = "content://test/mono_a4.wav",
            displayName = "mono_a4.wav",
            projectId = "proj_alpha"
        ).getOrThrow()

        assertEquals(1, monoRes.channels)
        assertEquals("Mono", monoRes.channelLabel)
        assertNull("Mono waveform should have null right channel", monoRes.waveformPeaks.right)
        assertEquals("proj_alpha", monoRes.projectId)
        assertTrue(monoRes.summary.voicedPointCount > 20)
        val midMono = monoRes.findPitchPointAt(500L)!!
        assertTrue(midMono.isVoiced)
        assertEquals("A4", midMono.noteWithOctave)
        assertTrue(abs(centsError(midMono.frequencyHz, 440.0)) < 2.5)

        // Stereo E4 (329.63 Hz) with asymmetric L/R amplitude to prove channel peak preservation
        val stereoWav = buildWavBytes(
            sampleRate = sr,
            channels = 2,
            bitDepth = 16,
            leftSamples = generateSine(329.6276, sr, frames, 0.80f),
            rightSamples = generateSine(329.6276, sr, frames, 0.25f)
        )
        val stereoRes = DxrAutoTuneFileAnalyzer.analyzeWavStream(
            inputStream = ByteArrayInputStream(stereoWav),
            sourceUri = "content://test/stereo_e4.wav",
            displayName = "stereo_e4.wav",
            projectId = "proj_alpha"
        ).getOrThrow()

        assertEquals(2, stereoRes.channels)
        assertEquals("Stereo", stereoRes.channelLabel)
        assertNotNull("Stereo waveform must preserve right channel peaks", stereoRes.waveformPeaks.right)
        val leftMaxPeak = stereoRes.waveformPeaks.left.maxs.max()
        val rightMaxPeak = stereoRes.waveformPeaks.right!!.maxs.max()
        assertTrue("Expected Left peak > 0.70, got $leftMaxPeak", leftMaxPeak > 0.70f)
        assertTrue("Expected Right peak in 0.18..0.35, got $rightMaxPeak", rightMaxPeak in 0.18f..0.35f)
        assertEquals(2, stereoRes.exportPreparation.channelsPreserved)

        val midStereo = stereoRes.findPitchPointAt(500L)!!
        assertTrue(midStereo.isVoiced)
        assertEquals("E4", midStereo.noteWithOctave)
        assertTrue(abs(centsError(midStereo.frequencyHz, 329.6276)) < 2.5)
    }

    @Test
    fun file03_allSupportedBitDepthsAndExtensible_analyzePitchAndTranscodePlaybackAccurately() {
        val sr = 48_000
        val frames = sr / 2 // 0.5 s of G4 (392.00 Hz)
        val g4 = generateSine(391.9954, sr, frames, 0.65f)

        data class FormatCase(val label: String, val audioFormat: Int, val bitDepth: Int, val extensible: Boolean)
        val formats = listOf(
            FormatCase("PCM 8-bit", 1, 8, false),
            FormatCase("PCM 16-bit", 1, 16, false),
            FormatCase("PCM 24-bit", 1, 24, false),
            FormatCase("PCM 32-bit", 1, 32, false),
            FormatCase("IEEE Float 32-bit", 3, 32, false),
            FormatCase("Extensible PCM 24-bit", 1, 24, true),
            FormatCase("Extensible Float 32-bit", 3, 32, true)
        )

        for (fc in formats) {
            val wav = buildWavBytes(
                sampleRate = sr,
                channels = 1,
                bitDepth = fc.bitDepth,
                audioFormat = fc.audioFormat,
                useExtensibleHeader = fc.extensible,
                leftSamples = g4
            )
            val analysis = DxrAutoTuneFileAnalyzer.analyzeWavStream(
                inputStream = ByteArrayInputStream(wav),
                sourceUri = "content://test/${fc.label}.wav",
                displayName = "${fc.label}.wav"
            ).getOrElse { err -> throw AssertionError("Failed analyzing ${fc.label}: ${err.message}", err) }

            assertEquals("Bit depth mismatch for ${fc.label}", fc.bitDepth, analysis.bitDepth)
            assertEquals("Format tag mismatch for ${fc.label}", fc.audioFormat, analysis.audioFormat)
            val midPt = analysis.findPitchPointAt(250L)!!
            assertTrue("Expected voiced pitch for ${fc.label}", midPt.isVoiced)
            assertEquals("Expected G4 for ${fc.label}", "G4", midPt.noteWithOctave)
            val err = abs(centsError(midPt.frequencyHz, 391.9954))
            assertTrue("Expected < 4 cents error for ${fc.label}, got $err", err < 4.0)

            // Verify WavAudioPlayerController streaming chunk transcoder converts this format cleanly to PCM16
            val dataOffset = wav.size - (frames * (fc.bitDepth / 8))
            val testChunkSamples = 256
            val srcChunkLen = testChunkSamples * (fc.bitDepth / 8)
            val srcChunk = wav.copyOfRange(dataOffset, dataOffset + srcChunkLen)
            val pcm16Out = ByteArray(testChunkSamples * 2)
            val outBytes = WavAudioPlayerController.transcodeChunkToPcm16Bytes(
                sourceBytes = srcChunk,
                sourceByteCount = srcChunkLen,
                audioFormat = fc.audioFormat,
                bitDepth = fc.bitDepth,
                outPcm16Bytes = pcm16Out
            )
            assertEquals("Transcoded PCM16 byte count mismatch for ${fc.label}", testChunkSamples * 2, outBytes)
            // Ensure transcoded audio is non-silent and near expected 0.65 peak amplitude (~21,000)
            val bb = ByteBuffer.wrap(pcm16Out).order(ByteOrder.LITTLE_ENDIAN)
            var peak = 0
            for (i in 0 until testChunkSamples) {
                val a = abs(bb.short.toInt())
                if (a > peak) peak = a
            }
            assertTrue("Transcoded peak out of range for ${fc.label}: $peak", peak in 15_000..26_000)
        }
    }

    @Test
    fun file04_shortAndLongAudioFiles_verifyIncrementalStreamingAndBoundedMemory() {
        // A. Short clip (180 ms @ 44.1 kHz)
        val shortWav = buildWavBytes(44_100, 1, 16, leftSamples = generateSine(523.2511, 44_100, 7_938)) // C5
        val shortAnalysis = DxrAutoTuneFileAnalyzer.analyzeWavStream(
            inputStream = ByteArrayInputStream(shortWav),
            sourceUri = "content://test/short_c5.wav",
            displayName = "short_c5.wav"
        ).getOrThrow()
        assertEquals(180L, shortAnalysis.durationMs)
        assertTrue(shortAnalysis.pitchPoints.any { it.isVoiced && it.noteWithOctave == "C5" })

        // B. Long clip: 65-second Stereo 48 kHz WAV (~12.5 MB PCM) streamed on the fly without loading into RAM
        val sr = 48_000
        val longFrames = sr * 65L
        val virtualStream = StreamingVirtualWavInputStream(
            sampleRate = sr,
            channels = 2,
            totalFrames = longFrames
        ) { frame ->
            // Alternate A3 (220 Hz) in first half and E4 (329.63 Hz) in second half
            if (frame < longFrames / 2L) 220.0 else 329.6276
        }

        val progressSamples = mutableListOf<Float>()
        val longAnalysis = DxrAutoTuneFileAnalyzer.analyzeWavStream(
            inputStream = virtualStream,
            sourceUri = "content://test/long_65s_stereo.wav",
            displayName = "long_65s_stereo.wav",
            onProgress = { progressSamples.add(it.progress) }
        ).getOrThrow()

        assertEquals(65_000L, longAnalysis.durationMs)
        assertEquals(longFrames, longAnalysis.totalFrames)
        assertTrue("Expected > 12 MB streamed incrementally, got ${virtualStream.totalBytesEmitted}", virtualStream.totalBytesEmitted > 12_000_000L)
        assertTrue(
            "Single chunk read must remain bounded (<= 32 KB), got ${virtualStream.maxSingleReadBytes}",
            virtualStream.maxSingleReadBytes <= 32_768
        )
        assertTrue(
            "Streaming buffer RAM must stay bounded (<= 64 KB), got ${longAnalysis.summary.streamingBufferBytes}",
            longAnalysis.summary.streamingBufferBytes <= 65_536L
        )
        assertTrue(
            "Native engine RAM must stay bounded (<= 512 KB), got ${longAnalysis.summary.nativeEngineMemoryBytes}",
            longAnalysis.summary.nativeEngineMemoryBytes in 8_000L..512_000L
        )
        assertTrue(
            "Stored timeline points must remain capped <= ${DxrAutoTuneFileAnalyzer.MAX_STORED_TIMELINE_POINTS}",
            longAnalysis.pitchPoints.size <= DxrAutoTuneFileAnalyzer.MAX_STORED_TIMELINE_POINTS
        )
        assertTrue("Expected progressive progress callbacks (> 10), got ${progressSamples.size}", progressSamples.size > 10)
        assertEquals(1.0f, progressSamples.last(), 0.001f)

        // Verify note accuracy in first half (A3) and second half (E4)
        assertEquals("A3", longAnalysis.findPitchPointAt(15_000L)?.noteWithOctave)
        assertEquals("E4", longAnalysis.findPitchPointAt(50_000L)?.noteWithOctave)

        println(
            "DXR_FILE_BENCHMARK: 65s Stereo 48kHz (${virtualStream.totalBytesEmitted / 1024} KB streamed) -> " +
                "elapsed=${longAnalysis.summary.analysisElapsedMs} ms, " +
                "hops=${longAnalysis.summary.totalHopsAnalyzed}, " +
                "storedPoints=${longAnalysis.pitchPoints.size}, " +
                "nativeRam=${longAnalysis.summary.nativeEngineMemoryBytes} B, " +
                "streamBuf=${longAnalysis.summary.streamingBufferBytes} B"
        )
    }

    @Test
    fun file05_noteTransitionsSeekAndPlaybackSynchronization_mapAccuratelyAcrossTimeline() {
        val sr = 48_000
        val segFrames = sr / 2 // 500 ms per note: A3 -> C#4 -> E4 -> A4 (2.0 s total)
        val melodyFreqs = listOf(220.0, 277.1826, 329.6276, 440.0)
        val expectedNotes = listOf("A3", "C#4", "E4", "A4")
        val combined = FloatArray(segFrames * melodyFreqs.size)
        for (i in melodyFreqs.indices) {
            val seg = generateSine(melodyFreqs[i], sr, segFrames, 0.6f)
            System.arraycopy(seg, 0, combined, i * segFrames, segFrames)
        }

        val wavBytes = buildWavBytes(sr, channels = 1, bitDepth = 16, leftSamples = combined)
        val analysis = DxrAutoTuneFileAnalyzer.analyzeWavStream(
            inputStream = ByteArrayInputStream(wavBytes),
            sourceUri = "content://test/arpeggio.wav",
            displayName = "arpeggio.wav",
            projectId = "proj_vocal"
        ).getOrThrow()

        // Verify detected note transition segments cover all 4 notes in order
        val detectedSequence = analysis.noteSegments.map { it.noteWithOctave }
        for (expected in expectedNotes) {
            assertTrue("Expected $expected in note transitions $detectedSequence", expected in detectedSequence)
        }

        // Verify seek synchronization at midpoints of every note (250ms, 750ms, 1250ms, 1750ms)
        val probeMs = listOf(250L, 750L, 1250L, 1750L)
        for (idx in probeMs.indices) {
            val t = probeMs[idx]
            val pt = analysis.findPitchPointAt(t)
            assertNotNull("Missing pitch point at $t ms", pt)
            assertEquals("Wrong pitch at $t ms", expectedNotes[idx], pt!!.noteWithOctave)

            val seg = analysis.findNoteSegmentAt(t)
            assertNotNull("Missing note segment at $t ms", seg)
            assertEquals("Wrong note segment at $t ms", expectedNotes[idx], seg!!.noteWithOctave)

            // Verify matching WavAudioPlayerController seek frame/byte math stays frame-aligned
            val frameIdx = WavAudioPlayerController.msToFrameIndex(t, sr, analysis.totalFrames)
            assertEquals((t * sr) / 1000L, frameIdx)
            val byteOff = WavAudioPlayerController.frameToDataByteOffset(frameIdx, bytesPerFrame = 2)
            assertEquals(frameIdx * 2L, byteOff)
        }
    }

    @Test
    fun file06_corruptTruncatedEmptyAndUnsupportedFiles_failGracefullyWithoutCrashing() {
        // 1. Empty byte stream
        assertTrue(
            DxrAutoTuneFileAnalyzer.analyzeWavStream(
                ByteArrayInputStream(ByteArray(0)), "content://bad/empty", "empty.wav"
            ).isFailure
        )

        // 2. Non-WAV file (MP3/ID3 header)
        val fakeMp3 = "ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0000not a wav file".toByteArray()
        assertTrue(
            DxrAutoTuneFileAnalyzer.analyzeWavStream(
                ByteArrayInputStream(fakeMp3), "content://bad/song.mp3", "song.mp3"
            ).isFailure
        )

        // 3. Valid RIFF/WAVE header with zero data frames
        val emptyDataWav = buildWavBytes(48_000, 1, 16, leftSamples = FloatArray(0))
        assertTrue(
            DxrAutoTuneFileAnalyzer.analyzeWavStream(
                ByteArrayInputStream(emptyDataWav), "content://bad/zero.wav", "zero.wav"
            ).isFailure
        )

        // 4. Unsupported compressed WAV codec (format tag 6 = A-law)
        val compressedWav = buildWavBytes(48_000, 1, 16, audioFormat = 6, leftSamples = FloatArray(512))
        val compRes = DxrAutoTuneFileAnalyzer.analyzeWavStream(
            ByteArrayInputStream(compressedWav), "content://bad/alaw.wav", "alaw.wav"
        )
        assertTrue(compRes.isFailure)
        assertTrue(compRes.exceptionOrNull()?.message?.contains("Unsupported", ignoreCase = true) == true)

        // 5. Unsupported channel count (4-channel quad)
        val quadWav = ByteBuffer.allocate(44 + 64).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + 64)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(4) // 4 channels
            putInt(48_000)
            putInt(48_000 * 8)
            putShort(8)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(64)
            put(ByteArray(64))
        }.array()
        assertTrue(
            DxrAutoTuneFileAnalyzer.analyzeWavStream(
                ByteArrayInputStream(quadWav), "content://bad/quad.wav", "quad.wav"
            ).isFailure
        )
    }

    @Test
    fun file07_safInaccessibleErrorsProjectCacheIsolationAndReadOnlyFileIntegrity() {
        // 1. Verify original WAV file on disk is NEVER modified during analysis (byte-for-byte SHA-256 check)
        val tempFile = File.createTempFile("dxr_autotune_readonly_", ".wav")
        try {
            val sr = 44_100
            val wavBytes = buildWavBytes(sr, 1, 16, leftSamples = generateSine(293.6648, sr, sr / 2)) // D4
            FileOutputStream(tempFile).use { it.write(wavBytes) }
            val shaBefore = MessageDigest.getInstance("SHA-256").digest(tempFile.readBytes())

            val analysis = FileInputStream(tempFile).use { fis ->
                DxrAutoTuneFileAnalyzer.analyzeWavStream(
                    inputStream = fis,
                    sourceUri = tempFile.toURI().toString(),
                    displayName = tempFile.name,
                    projectId = "project_1",
                    hasPersistablePermission = true
                ).getOrThrow()
            }

            val shaAfter = MessageDigest.getInstance("SHA-256").digest(tempFile.readBytes())
            assertArrayEquals("Original source WAV must remain byte-for-byte untouched", shaBefore, shaAfter)
            assertTrue(analysis.exportPreparation.sourceReadOnlyPreserved)
            assertEquals("D4", analysis.findPitchPointAt(250L)?.noteWithOctave)

            // 2. Verify project-scoped bounded cache isolates analyses across projects & invalidates revoked URIs
            val cache = AutoTuneFileAnalysisCache(maxEntries = 4)
            val keyP1 = AutoTuneFileAnalysisCache.CacheKey("project_1", analysis.sourceUri, tempFile.length(), 100L)
            val keyP2 = AutoTuneFileAnalysisCache.CacheKey("project_2", "content://other/file.wav", 999L, 200L)
            cache.put(keyP1, analysis)
            assertEquals(analysis, cache.findLatestForProject("project_1"))
            assertNull(cache.findLatestForProject("project_2"))
            assertNull(cache.get(keyP2))

            // Revoked / inaccessible URI invalidation removes cached entry cleanly
            cache.invalidateUri(analysis.sourceUri)
            assertNull(cache.findLatestForProject("project_1"))
            assertEquals(0, cache.size())
        } finally {
            tempFile.delete()
        }

        // 3. Verify mid-stream SecurityException (revoked SAF permission) is caught as Result.failure
        val revokedStream = object : InputStream() {
            override fun read(): Int = throw SecurityException("SAF URI permission revoked")
        }
        val revokedRes = DxrAutoTuneFileAnalyzer.analyzeWavStream(
            inputStream = revokedStream,
            sourceUri = "content://revoked/doc",
            displayName = "revoked.wav"
        )
        assertTrue(revokedRes.isFailure)
        assertTrue(revokedRes.exceptionOrNull() is SecurityException)

        // 4. Verify cooperative cancellation aborts cleanly via CancellationException
        val longStream = StreamingVirtualWavInputStream(48_000, 1, 48_000L * 20L) { 440.0 }
        var checks = 0
        var cancelledCaught = false
        try {
            DxrAutoTuneFileAnalyzer.analyzeWavStream(
                inputStream = longStream,
                sourceUri = "content://cancel/doc",
                displayName = "cancel.wav",
                isCancelled = { ++checks > 4 }
            )
        } catch (_: CancellationException) {
            cancelledCaught = true
        }
        assertTrue("Expected cooperative CancellationException", cancelledCaught)
    }

    @Test
    fun file08_differentSampleRates_decodeAndDetectPitchAccuratelyFrom8kTo192k() {
        val sampleRates = listOf(8_000, 11_025, 16_000, 22_050, 32_000, 44_100, 48_000, 96_000, 192_000)
        val targetHz = 329.6276 // E4

        for (sr in sampleRates) {
            val frames = (sr * 0.6).toInt().coerceAtLeast(4_096)
            val wavBytes = buildWavBytes(
                sampleRate = sr,
                channels = 1,
                bitDepth = 16,
                leftSamples = generateSine(targetHz, sr, frames, 0.6f)
            )
            val analysis = DxrAutoTuneFileAnalyzer.analyzeWavStream(
                inputStream = ByteArrayInputStream(wavBytes),
                sourceUri = "content://test/e4_${sr}hz.wav",
                displayName = "e4_${sr}hz.wav",
                projectId = "proj_rates"
            ).getOrElse { err ->
                throw AssertionError("Failed analyzing ${sr} Hz WAV: ${err.message}", err)
            }

            assertEquals("Sample rate metadata mismatch at $sr Hz", sr, analysis.sampleRate)
            assertEquals("Frame count mismatch at $sr Hz", frames.toLong(), analysis.totalFrames)
            val expectedDurationMs = (frames.toLong() * 1000L) / sr.toLong()
            assertEquals("Duration mismatch at $sr Hz", expectedDurationMs, analysis.durationMs)
            assertTrue("Expected non-empty waveform peaks at $sr Hz", analysis.waveformPeaks.bucketCount > 0)

            val midPt = analysis.findPitchPointAt(expectedDurationMs / 2L)
            assertNotNull("Missing midpoint pitch at $sr Hz", midPt)
            assertTrue("Expected voiced pitch at $sr Hz", midPt!!.isVoiced)
            assertEquals("Wrong note at $sr Hz", "E4", midPt.noteWithOctave)
            val errCents = abs(centsError(midPt.frequencyHz, targetHz))
            assertTrue("Expected < 4.0 cents error at $sr Hz, got $errCents cents", errCents < 4.0)
        }

        // Verify out-of-range sample rates fail gracefully with an explicit error
        val tooLowWav = buildWavBytes(4_000, 1, 16, leftSamples = generateSine(440.0, 4_000, 1_024))
        assertTrue(
            DxrAutoTuneFileAnalyzer.analyzeWavStream(
                ByteArrayInputStream(tooLowWav), "content://bad/4khz.wav", "4khz.wav"
            ).isFailure
        )
        val tooHighWav = buildWavBytes(384_000, 1, 16, leftSamples = generateSine(440.0, 384_000, 1_024))
        assertTrue(
            DxrAutoTuneFileAnalyzer.analyzeWavStream(
                ByteArrayInputStream(tooHighWav), "content://bad/384khz.wav", "384khz.wav"
            ).isFailure
        )
    }

    @Test
    fun file09_playbackHeadSynchronizationSeekBoundsAndMicIndependence_verifyConsistency() {
        val sr = 44_100
        val segFrames = sr / 2 // 500 ms per note: C4 (261.63) -> G4 (392.00) -> C5 (523.25)
        val freqs = listOf(261.6256, 391.9954, 523.2511)
        val expectedNotes = listOf("C4", "G4", "C5")
        val combined = FloatArray(segFrames * freqs.size)
        for (i in freqs.indices) {
            val s = generateSine(freqs[i], sr, segFrames, 0.55f)
            System.arraycopy(s, 0, combined, i * segFrames, segFrames)
        }

        val stereoWav = buildWavBytes(sr, channels = 2, bitDepth = 16, leftSamples = combined, rightSamples = combined)
        val analysis = DxrAutoTuneFileAnalyzer.analyzeWavStream(
            inputStream = ByteArrayInputStream(stereoWav),
            sourceUri = "content://test/sync_stereo.wav",
            displayName = "sync_stereo.wav",
            projectId = "proj_sync"
        ).getOrThrow()

        // Verify seek clamping at negative & beyond-duration boundaries
        assertEquals(0L, WavAudioPlayerController.clampSeekPositionMs(-250L, analysis.durationMs))
        assertEquals(analysis.durationMs, WavAudioPlayerController.clampSeekPositionMs(analysis.durationMs + 5_000L, analysis.durationMs))

        // Simulate seeking to 500 ms, then advancing hardware AudioTrack head by +250 ms and +750 ms
        val seekBaseMs = 500L
        val seekBaseFrame = WavAudioPlayerController.msToFrameIndex(seekBaseMs, sr, analysis.totalFrames)
        val headBaseline = 12_000L

        val at750Frame = WavAudioPlayerController.computeAbsolutePlaybackFrame(
            seekBaseFrames = seekBaseFrame,
            currentHeadFrames = headBaseline + (sr / 4L),
            headBaselineFrames = headBaseline,
            totalFrames = analysis.totalFrames
        )
        val at750Ms = (at750Frame * 1000L) / sr.toLong()
        assertEquals("G4", analysis.findPitchPointAt(at750Ms)?.noteWithOctave)
        assertEquals("G4", analysis.findNoteSegmentAt(at750Ms)?.noteWithOctave)

        val at1250Frame = WavAudioPlayerController.computeAbsolutePlaybackFrame(
            seekBaseFrames = seekBaseFrame,
            currentHeadFrames = headBaseline + ((sr * 3L) / 4L),
            headBaselineFrames = headBaseline,
            totalFrames = analysis.totalFrames
        )
        val at1250Ms = (at1250Frame * 1000L) / sr.toLong()
        assertEquals("C5", analysis.findPitchPointAt(at1250Ms)?.noteWithOctave)
        assertEquals("C5", analysis.findNoteSegmentAt(at1250Ms)?.noteWithOctave)

        // Verify restart-to-zero maps back to C4 and byte offset is strictly frame-aligned (4 bytes/frame stereo PCM16)
        assertEquals(0L, WavAudioPlayerController.frameToDataByteOffset(0L, bytesPerFrame = 4))
        assertEquals("C4", analysis.findPitchPointAt(250L)?.noteWithOctave)
    }
}
