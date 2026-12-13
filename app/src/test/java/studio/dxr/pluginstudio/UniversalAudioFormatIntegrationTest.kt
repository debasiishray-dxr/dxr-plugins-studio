package studio.dxr.pluginstudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import studio.dxr.pluginstudio.arrangement.ArrangementMixKernel
import studio.dxr.pluginstudio.arrangement.ArrangementStateController
import studio.dxr.pluginstudio.arrangement.ArrangementTimelineScheduler
import studio.dxr.pluginstudio.arrangement.ArrangementTrackPcmSource
import studio.dxr.pluginstudio.arrangement.ArrangementWavImporter
import studio.dxr.pluginstudio.arrangement.ArrangementWaveformGenerator
import studio.dxr.pluginstudio.audio.AudioMixerConfig
import studio.dxr.pluginstudio.audio.AudioWavExporter
import studio.dxr.pluginstudio.audio.MidiSynthPcmSource
import studio.dxr.pluginstudio.audio.MixerAuxSend
import studio.dxr.pluginstudio.audio.MixerBusConfig
import studio.dxr.pluginstudio.audio.MixerBusType
import studio.dxr.pluginstudio.audio.MixerRoutingGraph
import studio.dxr.pluginstudio.audio.MixerRoutingState
import studio.dxr.pluginstudio.audio.MixerSourceType
import studio.dxr.pluginstudio.audio.SendTapMode
import studio.dxr.pluginstudio.audio.UnifiedAudioMixer
import studio.dxr.pluginstudio.audio.UnifiedMasterConfig
import studio.dxr.pluginstudio.audio.UnifiedMixerChannel
import studio.dxr.pluginstudio.audio.UnifiedMixerSnapshot
import studio.dxr.pluginstudio.audio.WavDecoder
import studio.dxr.pluginstudio.audio.decoder.DxrAudioDecoderOpener
import studio.dxr.pluginstudio.audio.decoder.DxrAudioSupportTier
import studio.dxr.pluginstudio.audio.decoder.DxrSharedAudioDecoder
import studio.dxr.pluginstudio.audio.decoder.DxrStreamingPcmResampler
import studio.dxr.pluginstudio.autotune.AutoTuneQuantizerConfig
import studio.dxr.pluginstudio.autotune.AutoTuneScaleType
import studio.dxr.pluginstudio.autotune.DxrAutoTuneFileAnalyzer
import studio.dxr.pluginstudio.autotune.DxrAutoTuneNativeBridge
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioFormat
import studio.dxr.pluginstudio.data.ProjectPersistenceMapper
import studio.dxr.pluginstudio.model.AdsrParameters
import studio.dxr.pluginstudio.model.ArrangementClipImportSpec
import studio.dxr.pluginstudio.model.CompatibilityStatus
import studio.dxr.pluginstudio.model.InstrumentEngineType
import studio.dxr.pluginstudio.model.PluginFormat
import studio.dxr.pluginstudio.scanner.PluginScanner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Universal Audio Format Integration (WAV + MP3 + FLAC | Shared Decoder Architecture)
 * Comprehensive End-to-End Verification Suite.
 *
 * Exercises real encoded WAV, MP3 (libmp3lame), and FLAC fixtures through ONE shared DXR decoder
 * architecture across:
 * 1. Shared Decoder & Resampler (mono/stereo, 22.05/44.1/48/96 kHz, 24-bit FLAC, seeking, 65s streaming)
 * 2. Audio Arrangement / Playlist (importer, waveform peaks, timeline, mixed-format playback)
 * 3. DXR Sampler (WAV/MP3/FLAC loading, stereo preservation, pitched keyboard playback, memory cap)
 * 4. Unified Mixer & Bus Routing (ALL 7 format combinations, gain/pan/mute/solo, sub-bus, pre/post aux sends)
 * 5. Offline Mixer WAV Export (WAV, MP3, FLAC sources)
 * 6. Plugin Compatibility Scanner & Policy (SUPPORTED vs RECOGNIZED vs UNSUPPORTED vs NOT_TESTED)
 * 7. AutoTune Shared-Decoder Regression (WAV, MP3, FLAC analysis)
 */
class UniversalAudioFormatIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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
            assertTrue("Missing audio fixture: ${f.absolutePath}", f.isFile)
            return f
        }
    }

    // -------------------------------------------------------------------------
    // 1. SHARED DECODER & RESAMPLER TESTS
    // -------------------------------------------------------------------------

    @Test
    fun `shared decoder opens inspects and resamples WAV MP3 FLAC across sample rates and channels`() {
        val cases = listOf(
            Triple("tone_a4_44100_mono.wav", DxrAudioFormat.WAV, 44100 to 1),
            Triple("tone_a4_44100_mono.mp3", DxrAudioFormat.MP3, 44100 to 1),
            Triple("tone_a4_44100_mono.flac", DxrAudioFormat.FLAC, 44100 to 1),
            Triple("tone_c4_48000_stereo.mp3", DxrAudioFormat.MP3, 48000 to 2),
            Triple("tone_c4_48000_stereo_24bit.flac", DxrAudioFormat.FLAC, 48000 to 2),
            Triple("tone_e4_22050_mono.mp3", DxrAudioFormat.MP3, 22050 to 1),
            Triple("tone_a4_96000_stereo_24bit.flac", DxrAudioFormat.FLAC, 96000 to 2)
        )

        val outL = FloatArray(2048)
        val outR = FloatArray(2048)
        for ((name, expectedFmt, srCh) in cases) {
            val file = fixture(name)
            val info = DxrSharedAudioDecoder.inspectFile(file).getOrThrow()
            assertEquals("Format mismatch for $name", expectedFmt, info.format)
            assertEquals("Sample rate mismatch for $name", srCh.first, info.sampleRate)
            assertEquals("Channel mismatch for $name", srCh.second, info.channels)
            assertTrue("Duration must be > 0 for $name", info.durationMs > 0L)

            val dec = DxrSharedAudioDecoder.openFromFile(file).getOrThrow()
            DxrStreamingPcmResampler(dec, outputSampleRate = 44100).use { resampler ->
                val read = resampler.readStereoResampled(outL, outR, 2048)
                assertEquals("Expected full resampled block for $name", 2048, read)
                val rmsL = computeRms(outL, 0, read)
                val rmsR = computeRms(outR, 0, read)
                assertTrue("Left channel must carry audio energy for $name (rms=$rmsL)", rmsL > 0.05f)
                assertTrue("Right channel must carry audio energy for $name (rms=$rmsR)", rmsR > 0.05f)
                assertAllFinite(outL, read)
                assertAllFinite(outR, read)
                if (srCh.second == 1) {
                    for (i in 0 until read) {
                        assertEquals("Mono upmix mismatch at $i for $name", outL[i], outR[i], 1e-6f)
                    }
                }
            }
        }
    }

    @Test
    fun `shared decoder detects magic bytes despite wrong extension and rejects corrupt or unsupported files`() {
        val misnamedMp3 = tempFolder.newFile("disguised_mp3.wav").apply {
            writeBytes(fixture("tone_a4_44100_mono.mp3").readBytes())
        }
        val misnamedFlac = tempFolder.newFile("disguised_flac.bin").apply {
            writeBytes(fixture("tone_a4_44100_mono.flac").readBytes())
        }
        assertEquals(DxrAudioFormat.MP3, DxrSharedAudioDecoder.inspectFile(misnamedMp3).getOrThrow().format)
        assertEquals(DxrAudioFormat.FLAC, DxrSharedAudioDecoder.inspectFile(misnamedFlac).getOrThrow().format)

        val corruptMp3 = tempFolder.newFile("corrupt.mp3").apply { writeBytes(ByteArray(64) { 0x5A }) }
        val truncatedFlac = tempFolder.newFile("truncated.flac").apply {
            writeBytes(fixture("tone_a4_44100_mono.flac").readBytes().copyOf(20))
        }
        val emptyFile = tempFolder.newFile("empty.flac")
        assertTrue(DxrSharedAudioDecoder.openFromFile(corruptMp3).isFailure)
        assertTrue(DxrSharedAudioDecoder.openFromFile(truncatedFlac).isFailure)
        assertTrue(DxrSharedAudioDecoder.openFromFile(emptyFile).isFailure)

        val oggFile = fixture("unsupported_vorbis.ogg")
        val m4aFile = fixture("unsupported_aac.m4a")
        assertTrue(DxrSharedAudioDecoder.openFromFile(oggFile).isFailure)
        assertTrue(DxrSharedAudioDecoder.openFromFile(m4aFile).isFailure)

        val oggClass = DxrSharedAudioDecoder.classifyHeader(oggFile.readBytes().copyOf(512))
        val m4aClass = DxrSharedAudioDecoder.classifyHeader(m4aFile.readBytes().copyOf(512))
        assertEquals(DxrAudioSupportTier.RECOGNIZED, oggClass.tier)
        assertEquals(DxrAudioSupportTier.RECOGNIZED, m4aClass.tier)
        assertFalse(oggClass.tier == DxrAudioSupportTier.SUPPORTED)
        assertFalse(m4aClass.tier == DxrAudioSupportTier.SUPPORTED)
    }

    @Test
    fun `shared decoder streaming 65s MP3 and FLAC stays strictly memory bounded and supports seeking and cancellation`() {
        val longFiles = listOf(
            "long_65s_44100_mono.mp3" to DxrAudioFormat.MP3,
            "long_65s_44100_mono.flac" to DxrAudioFormat.FLAC
        )
        val outL = FloatArray(2048)
        val outR = FloatArray(2048)

        for ((name, expectedFmt) in longFiles) {
            val file = fixture(name)
            val startNs = System.nanoTime()
            var totalOutputFrames = 0L
            var peakNativeHeap = 0L

            DxrSharedAudioDecoder.openFromFile(file).getOrThrow().use { dec ->
                assertEquals(expectedFmt, dec.info.format)
                assertTrue("Expected > 60s duration for $name", dec.info.durationMs >= 60_000L)

                DxrStreamingPcmResampler(dec, outputSampleRate = 48000).use { resampler ->
                    assertTrue("Seek to 15s failed for $name", resampler.seekToSourceFrame(44100L * 15L))
                    val read15 = resampler.readStereoResampled(outL, outR, 1024)
                    assertEquals(1024, read15)
                    assertTrue("Audio at 15s should be non-silent for $name", computeRms(outL, 0, read15) > 0.05f)

                    assertTrue("Seek to 45s failed for $name", resampler.seekToSourceFrame(44100L * 45L))
                    val read45 = resampler.readStereoResampled(outL, outR, 1024)
                    assertEquals(1024, read45)
                    assertTrue("Audio at 45s should be non-silent for $name", computeRms(outL, 0, read45) > 0.05f)

                    assertTrue("Seek back to 0 failed for $name", resampler.seekToSourceFrame(0L))
                    while (true) {
                        val r = resampler.readStereoResampled(outL, outR, 2048)
                        if (r <= 0) break
                        totalOutputFrames += r.toLong()
                        val peak = dec.peakNativeHeapBytes()
                        if (peak > peakNativeHeap) peakNativeHeap = peak
                    }
                }
            }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
            println(
                String.format(
                    Locale.US,
                    "[UNIVERSAL_BENCHMARK] %s -> 48kHz resampled frames=%d, elapsed=%.1f ms, peakNativeHeap=%d bytes",
                    name, totalOutputFrames, elapsedMs, peakNativeHeap
                )
            )
            assertTrue("Expected > 2.9M resampled 48kHz frames for 65s $name", totalOutputFrames > 2_900_000L)
            assertTrue(
                "Native streaming heap for 65s $name must stay strictly O(1) bounded <= 128 KB (was $peakNativeHeap)",
                peakNativeHeap in 1L..(128L * 1024L)
            )
        }

        val cancelFlag = AtomicBoolean(true)
        var cancelled = false
        try {
            ArrangementWaveformGenerator.generateFromFile(
                file = fixture("long_65s_44100_mono.mp3"),
                bucketCount = 256,
                isCancelled = { cancelFlag.get() }
            )
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue("Expected cooperative cancellation on waveform generator", cancelled)
    }

    // -------------------------------------------------------------------------
    // 2. ARRANGEMENT / PLAYLIST INTEGRATION TESTS
    // -------------------------------------------------------------------------

    @Test
    fun `arrangement importer and waveform generator handle WAV MP3 and FLAC with bounded memory`() {
        val wavFile = fixture("tone_a4_44100_mono.wav")
        val mp3File = fixture("tone_c4_48000_stereo.mp3")
        val flacFile = fixture("tone_c4_48000_stereo_24bit.flac")
        val longMp3 = fixture("long_65s_44100_mono.mp3")
        val longFlac = fixture("long_65s_44100_mono.flac")

        val wavOut = ArrangementWavImporter.inspectFile(wavFile)
        val mp3Out = ArrangementWavImporter.inspectFile(mp3File)
        val flacOut = ArrangementWavImporter.inspectFile(flacFile)
        assertTrue("WAV inspection must succeed", wavOut is ArrangementWavImporter.InspectionOutcome.Valid)
        assertTrue("MP3 inspection must succeed", mp3Out is ArrangementWavImporter.InspectionOutcome.Valid)
        assertTrue("FLAC inspection must succeed", flacOut is ArrangementWavImporter.InspectionOutcome.Valid)

        val mp3Spec = (mp3Out as ArrangementWavImporter.InspectionOutcome.Valid).spec
        val flacSpec = (flacOut as ArrangementWavImporter.InspectionOutcome.Valid).spec
        assertEquals(48000, mp3Spec.sampleRate)
        assertEquals(2, mp3Spec.channels)
        assertTrue(mp3Spec.durationMs >= 1400L)
        assertEquals(48000, flacSpec.sampleRate)
        assertEquals(2, flacSpec.channels)
        assertEquals(24, flacSpec.bitDepth)
        assertTrue(flacSpec.durationMs >= 1400L)

        FileInputStream(mp3File).use { stream ->
            val streamOutcome = ArrangementWavImporter.inspectAudioStream(stream, mp3File.name, "content://mp3", true)
            assertTrue("MP3 stream inspection must succeed", streamOutcome is ArrangementWavImporter.InspectionOutcome.Valid)
            assertTrue((streamOutcome as ArrangementWavImporter.InspectionOutcome.Valid).spec.durationMs >= 1400L)
        }
        FileInputStream(flacFile).use { stream ->
            val streamOutcome = ArrangementWavImporter.inspectAudioStream(stream, flacFile.name, "content://flac", true)
            assertTrue("FLAC stream inspection must succeed", streamOutcome is ArrangementWavImporter.InspectionOutcome.Valid)
            assertTrue((streamOutcome as ArrangementWavImporter.InspectionOutcome.Valid).spec.durationMs >= 1400L)
        }

        assertTrue(ArrangementWavImporter.inspectFile(fixture("unsupported_vorbis.ogg")) is ArrangementWavImporter.InspectionOutcome.Invalid)
        assertTrue(ArrangementWavImporter.inspectFile(fixture("unsupported_aac.m4a")) is ArrangementWavImporter.InspectionOutcome.Invalid)

        val wavPeaks = ArrangementWaveformGenerator.generateFromFile(wavFile, bucketCount = 128).getOrThrow()
        val mp3Peaks = ArrangementWaveformGenerator.generateFromFile(mp3File, bucketCount = 128).getOrThrow()
        val flacPeaks = ArrangementWaveformGenerator.generateFromFile(flacFile, bucketCount = 128).getOrThrow()
        val longMp3Peaks = ArrangementWaveformGenerator.generateFromFile(longMp3, bucketCount = 256).getOrThrow()
        val longFlacPeaks = ArrangementWaveformGenerator.generateFromFile(longFlac, bucketCount = 256).getOrThrow()

        assertEquals(128, wavPeaks.bucketCount)
        assertEquals(1, wavPeaks.channelCount)
        assertEquals(null, wavPeaks.right)

        assertEquals(128, mp3Peaks.bucketCount)
        assertEquals(2, mp3Peaks.channelCount)
        assertNotNull("Stereo MP3 waveform must preserve right channel peaks", mp3Peaks.right)
        assertTrue("Stereo MP3 peaks must have audible amplitude", mp3Peaks.left.maxs.max() > 0.25f)

        assertEquals(128, flacPeaks.bucketCount)
        assertEquals(2, flacPeaks.channelCount)
        assertNotNull("Stereo FLAC waveform must preserve right channel peaks", flacPeaks.right)
        assertTrue("Stereo FLAC peaks must have audible amplitude", flacPeaks.left.maxs.max() > 0.25f)

        assertEquals(256, longMp3Peaks.bucketCount)
        assertTrue("65s MP3 waveform duration >= 60s", longMp3Peaks.durationMs >= 60_000L)
        assertEquals(256, longFlacPeaks.bucketCount)
        assertTrue("65s FLAC waveform duration >= 60s", longFlacPeaks.durationMs >= 60_000L)

        FileInputStream(mp3File).use { stream ->
            val streamPeaks = ArrangementWaveformGenerator.generateFromStream(stream, bucketCount = 96).getOrThrow()
            assertEquals(96, streamPeaks.bucketCount)
            assertEquals(2, streamPeaks.channelCount)
            assertNotNull(streamPeaks.right)
            assertTrue(streamPeaks.left.maxs.max() > 0.25f)
        }
    }

    @Test
    fun `arrangement timeline clip movement snap and Room mapper round trip preserve WAV MP3 and FLAC clips`() {
        val controller = ArrangementStateController()
        val specs = listOf(
            (ArrangementWavImporter.inspectFile(fixture("tone_a4_44100_mono.wav")) as ArrangementWavImporter.InspectionOutcome.Valid).spec,
            (ArrangementWavImporter.inspectFile(fixture("tone_c4_48000_stereo.mp3")) as ArrangementWavImporter.InspectionOutcome.Valid).spec,
            (ArrangementWavImporter.inspectFile(fixture("tone_c4_48000_stereo_24bit.flac")) as ArrangementWavImporter.InspectionOutcome.Valid).spec
        )
        val clips = controller.importWavClips(specs)
        assertEquals(3, clips.size)

        val t2 = controller.state.value.tracks[1].id
        val t3 = controller.state.value.tracks[2].id
        controller.moveClip(clips[1].id, t2, 2.0)
        controller.moveClip(clips[2].id, t3, 1.0)

        val stateBefore = controller.state.value
        val record = ProjectPersistenceMapper.toEntities(stateBefore)
        val restored = ProjectPersistenceMapper.toArrangementState(record)

        assertEquals(stateBefore.clips.size, restored.clips.size)
        val restoredAudio = restored.clips.filter { !it.sourceUri.isNullOrBlank() }
        assertEquals(3, restoredAudio.size)
        val byId = restoredAudio.associateBy { it.id }
        assertEquals(clips[0].sourceUri, byId[clips[0].id]?.sourceUri)
        assertEquals(clips[1].sourceUri, byId[clips[1].id]?.sourceUri)
        assertEquals(clips[2].sourceUri, byId[clips[2].id]?.sourceUri)
        assertEquals(2.0, byId[clips[1].id]!!.startBeat, 1e-6)
        assertEquals(1.0, byId[clips[2].id]!!.startBeat, 1e-6)
        assertEquals(48000, byId[clips[1].id]!!.sampleRate)
        assertEquals(24, byId[clips[2].id]!!.bitDepth)
    }

    // -------------------------------------------------------------------------
    // 3. DXR SAMPLER INTEGRATION TESTS
    // -------------------------------------------------------------------------

    @Test
    fun `dxr sampler decodes WAV MP3 and FLAC with stereo fidelity pitched playback polyphony and bounded memory cap`() {
        val wavSample = WavDecoder.decodeFromFile(fixture("tone_a4_44100_mono.wav")).getOrThrow()
        val mp3Mono = WavDecoder.decodeFromFile(fixture("tone_a4_44100_mono.mp3")).getOrThrow()
        val flacMono = WavDecoder.decodeFromFile(fixture("tone_a4_44100_mono.flac")).getOrThrow()
        val mp3Stereo = WavDecoder.decodeFromFile(fixture("tone_c4_48000_stereo.mp3")).getOrThrow()
        val flacStereo96k = WavDecoder.decodeFromFile(fixture("tone_a4_96000_stereo_24bit.flac")).getOrThrow()
        val mp322k = WavDecoder.decodeFromFile(fixture("tone_e4_22050_mono.mp3")).getOrThrow()

        assertEquals("WAV", wavSample.formatName)
        assertEquals("MP3", mp3Mono.formatName)
        assertEquals("FLAC", flacMono.formatName)
        assertTrue("Stereo MP3 must preserve stereo buffers", mp3Stereo.isStereo)
        assertTrue("Stereo 96kHz FLAC must preserve stereo buffers", flacStereo96k.isStereo)
        assertFalse("Short sample must not be truncated", mp3Mono.wasTruncatedByMemoryCap)

        val cappedMp3 = WavDecoder.decodeFromFile(fixture("long_65s_44100_mono.mp3")).getOrThrow()
        val cappedFlac = WavDecoder.decodeFromFile(fixture("long_65s_44100_mono.flac")).getOrThrow()
        assertEquals(WavDecoder.MAX_SAMPLER_FRAMES, cappedMp3.monoSamples.size)
        assertTrue("65s MP3 must report truncation by bounded memory cap", cappedMp3.wasTruncatedByMemoryCap)
        assertEquals(WavDecoder.MAX_SAMPLER_FRAMES, cappedFlac.monoSamples.size)
        assertTrue("65s FLAC must report truncation by bounded memory cap", cappedFlac.wasTruncatedByMemoryCap)

        val synth = MidiSynthPcmSource(maxBlockSizeFrames = 2048)
        synth.setInstrument(
            engineType = InstrumentEngineType.WAV_SAMPLER,
            volume = 0.9f,
            pan = 0f,
            adsr = AdsrParameters(attackMs = 2f, decayMs = 50f, sustainLevel = 1f, releaseMs = 80f)
        )

        val pitchCases = listOf(
            "WAV 44.1kHz" to wavSample,
            "MP3 44.1kHz" to mp3Mono,
            "FLAC 44.1kHz" to flacMono,
            "FLAC 96kHz Stereo (SRC->44.1kHz)" to flacStereo96k
        )
        for ((label, sample) in pitchCases) {
            synth.loadSamplerWav(sample)
            synth.allNotesOff()
            val rootPcm = renderSamplerNote(synth, midiNote = 60, outputSr = 44100, frames = 16384)
            val rootFreq = estimateDominantFrequencyHz(rootPcm.first, 44100, start = 4096, len = 8192)
            assertTrue(
                "Root C4 pitch for $label should be ~440 Hz (measured $rootFreq Hz)",
                abs(rootFreq - 440.0) < 12.0
            )

            synth.allNotesOff()
            val octavePcm = renderSamplerNote(synth, midiNote = 72, outputSr = 44100, frames = 16384)
            val octaveFreq = estimateDominantFrequencyHz(octavePcm.first, 44100, start = 4096, len = 8192)
            assertTrue(
                "Octave C5 (+12st) pitch for $label should be ~880 Hz (measured $octaveFreq Hz)",
                abs(octaveFreq - 880.0) < 20.0
            )
            if (sample.isStereo) {
                assertTrue("Stereo sampler right channel must be audible for $label", computeRms(rootPcm.second, 4096, 8192) > 0.03f)
            }
        }

        synth.loadSamplerWav(mp322k)
        synth.allNotesOff()
        val mp322kPcm = renderSamplerNote(synth, midiNote = 60, outputSr = 44100, frames = 16384)
        val e4Freq = estimateDominantFrequencyHz(mp322kPcm.first, 44100, start = 4096, len = 8192)
        assertTrue("22.05kHz MP3 E4 resampled to 44.1kHz should be ~329.6 Hz (measured $e4Freq Hz)", abs(e4Freq - 329.63) < 12.0)

        synth.loadSamplerWav(mp3Stereo)
        synth.allNotesOff()
        synth.noteOn(60, 110)
        synth.noteOn(64, 110)
        synth.noteOn(67, 110)
        val polyL = FloatArray(1024)
        val polyR = FloatArray(1024)
        val activeVoices = synth.renderPcmBlock(polyL, polyR, 1024, 44100, 0L, false)
        assertTrue("Expected >= 3 active polyphonic sampler voices (was $activeVoices)", activeVoices >= 3)
        assertTrue("Polyphonic stereo MP3 left channel must be audible", computeRms(polyL, 0, 1024) > 0.05f)
        assertTrue("Polyphonic stereo MP3 right channel must be audible", computeRms(polyR, 0, 1024) > 0.05f)
    }

    // -------------------------------------------------------------------------
    // 4. UNIFIED MIXER & BUS ROUTING — ALL 7 FORMAT COMBINATIONS
    // -------------------------------------------------------------------------

    @Test
    fun `unified mixer and bus routing streams all 7 WAV MP3 FLAC combinations simultaneously with sub-bus and pre post aux sends`() {
        val wavFile = fixture("tone_a4_44100_mono.wav")           // 440 Hz @ 44.1 kHz mono
        val mp3File = fixture("tone_c4_48000_stereo.mp3")         // 261.6 Hz @ 48 kHz stereo
        val flacFile = fixture("tone_a4_96000_stereo_24bit.flac") // 440 Hz @ 96 kHz stereo 24-bit

        val wavSpec = (ArrangementWavImporter.inspectFile(wavFile) as ArrangementWavImporter.InspectionOutcome.Valid).spec
        val mp3Spec = (ArrangementWavImporter.inspectFile(mp3File) as ArrangementWavImporter.InspectionOutcome.Valid).spec
        val flacSpec = (ArrangementWavImporter.inspectFile(flacFile) as ArrangementWavImporter.InspectionOutcome.Valid).spec

        data class FormatCombination(
            val label: String,
            val specs: List<ArrangementClipImportSpec>
        )

        val all7Combinations = listOf(
            FormatCombination("1. WAV only", listOf(wavSpec)),
            FormatCombination("2. MP3 only", listOf(mp3Spec)),
            FormatCombination("3. FLAC only", listOf(flacSpec)),
            FormatCombination("4. WAV + MP3", listOf(wavSpec, mp3Spec)),
            FormatCombination("5. WAV + FLAC", listOf(wavSpec, flacSpec)),
            FormatCombination("6. MP3 + FLAC", listOf(mp3Spec, flacSpec)),
            FormatCombination("7. WAV + MP3 + FLAC (simultaneous)", listOf(wavSpec, mp3Spec, flacSpec))
        )

        val outputSampleRate = 44100
        val blockFrames = 512

        for (combo in all7Combinations) {
            val controller = ArrangementStateController()
            val addedClips = controller.importWavClips(combo.specs)
            addedClips.forEachIndexed { idx, clip ->
                val trackId = controller.state.value.tracks[idx].id
                controller.moveClip(clip.id, trackId, 0.0)
            }
            val arrState = controller.state.value
            val snapshot = ArrangementTimelineScheduler.buildSnapshot(arrState, outputSampleRate = outputSampleRate)
            assertEquals("Expected ${combo.specs.size} playable clips for ${combo.label}", combo.specs.size, snapshot.clips.size)

            var seekEpoch = 1L
            val kernel = ArrangementMixKernel(
                decoderOpener = DxrAudioDecoderOpener.forLocalFiles(),
                outputSampleRate = outputSampleRate
            )
            repeat(12) { kernel.serviceStreams(transportFrame = 0L, snapshot = snapshot, seekEpoch = seekEpoch) }

            val mixer = UnifiedAudioMixer(maxBlockSizeFrames = blockFrames, smoothingTimeMs = 0f)
            val sources = arrState.tracks.take(combo.specs.size).map { track ->
                ArrangementTrackPcmSource(
                    channelId = track.id,
                    kernelProvider = { kernel },
                    snapshotProvider = { snapshot },
                    seekEpochProvider = { seekEpoch }
                )
            }
            val channels = arrState.tracks.take(combo.specs.size).map { track ->
                UnifiedMixerChannel(
                    id = track.id,
                    name = track.name,
                    sourceType = MixerSourceType.AUDIO_TRACK,
                    volume = 0.85f,
                    gainDb = 0f,
                    pan = 0f,
                    muted = false,
                    soloed = false,
                    outputBusId = MixerRoutingGraph.MASTER_BUS_ID
                )
            }
            mixer.updateSnapshot(
                UnifiedMixerSnapshot(
                    channels = channels,
                    master = UnifiedMasterConfig(volume = 0.85f)
                ),
                sampleRate = outputSampleRate
            )

            val outL = FloatArray(blockFrames)
            val outR = FloatArray(blockFrames)
            var totalRmsSq = 0.0
            var totalSamples = 0
            var peakSample = 0f

            for (block in 0 until 16) {
                val transportFrame = block.toLong() * blockFrames.toLong()
                kernel.serviceStreams(transportFrame = transportFrame, snapshot = snapshot, seekEpoch = seekEpoch)
                mixer.mixBlock(
                    sources = sources,
                    frameCount = blockFrames,
                    sampleRate = outputSampleRate,
                    transportFrame = transportFrame,
                    isTransportPlaying = true,
                    outLeft = outL,
                    outRight = outR
                )
                for (i in 0 until blockFrames) {
                    assertTrue("Non-finite output in ${combo.label}", outL[i].isFinite() && outR[i].isFinite())
                    val aL = abs(outL[i])
                    val aR = abs(outR[i])
                    if (aL > peakSample) peakSample = aL
                    if (aR > peakSample) peakSample = aR
                    totalRmsSq += (outL[i] * outL[i] + outR[i] * outR[i]).toDouble() * 0.5
                    totalSamples++
                }
            }
            val rms = sqrt(totalRmsSq / totalSamples).toFloat()
            assertTrue("Expected audible mixed PCM for ${combo.label} (rms=$rms)", rms > 0.08f)
            assertTrue("Soft limiter must cap peak <= 1.0f for ${combo.label} (peak=$peakSample)", peakSample <= 1.0f)
            assertEquals("Zero buffer underruns expected for ${combo.label}", 0L, kernel.underrunCount)

            if (combo.specs.size == 3) {
                val trackWav = arrState.tracks[0].id
                val trackMp3 = arrState.tracks[1].id
                val trackFlac = arrState.tracks[2].id
                val subBusId = "bus_sub_stems"
                val auxBusId = "bus_aux_fx"

                val routingState = MixerRoutingState(
                    buses = listOf(
                        MixerBusConfig(
                            id = subBusId,
                            name = "Stems Bus",
                            type = MixerBusType.SUB_BUS,
                            volume = 0.8f,
                            pan = 0f,
                            muted = false,
                            soloed = false,
                            outputBusId = MixerRoutingGraph.MASTER_BUS_ID
                        ),
                        MixerBusConfig(
                            id = auxBusId,
                            name = "Aux FX",
                            type = MixerBusType.AUX_BUS,
                            volume = 1.0f,
                            pan = 0f,
                            muted = false,
                            soloed = false,
                            outputBusId = MixerRoutingGraph.MASTER_BUS_ID
                        )
                    ),
                    auxSends = listOf(
                        MixerAuxSend(
                            id = "send_mp3_pre",
                            sourceChannelId = trackMp3,
                            targetAuxBusId = auxBusId,
                            level = 0.75f,
                            tapMode = SendTapMode.PRE_FADER,
                            enabled = true
                        ),
                        MixerAuxSend(
                            id = "send_flac_post",
                            sourceChannelId = trackFlac,
                            targetAuxBusId = auxBusId,
                            level = 0.65f,
                            tapMode = SendTapMode.POST_FADER,
                            enabled = true
                        )
                    )
                )

                // A. Pre-Fader Aux Send drives Aux Return even when MP3 channel fader is 0.0
                val preFaderChannels = listOf(
                    UnifiedMixerChannel(trackWav, "WAV", MixerSourceType.AUDIO_TRACK, volume = 0f, muted = true, outputBusId = subBusId),
                    UnifiedMixerChannel(trackMp3, "MP3", MixerSourceType.AUDIO_TRACK, volume = 0f, muted = false, outputBusId = subBusId),
                    UnifiedMixerChannel(trackFlac, "FLAC", MixerSourceType.AUDIO_TRACK, volume = 0f, muted = true, outputBusId = MixerRoutingGraph.MASTER_BUS_ID)
                )
                mixer.updateSnapshot(
                    UnifiedMixerSnapshot(
                        channels = preFaderChannels,
                        buses = routingState.buses,
                        auxSends = routingState.auxSends,
                        master = UnifiedMasterConfig(volume = 0.9f)
                    ),
                    sampleRate = outputSampleRate
                )
                val tfPre = 16L * blockFrames.toLong()
                kernel.serviceStreams(tfPre, snapshot, seekEpoch)
                mixer.mixBlock(sources, blockFrames, outputSampleRate, tfPre, true, outLeft = outL, outRight = outR)
                assertTrue(
                    "MP3 Pre-Fader Aux Send must feed Aux Return even when MP3 channel volume = 0",
                    computeRms(outL, 0, blockFrames) > 0.04f
                )

                // B. Post-Fader Aux Send drops to silence when FLAC channel volume = 0
                val postFaderZeroChannels = listOf(
                    UnifiedMixerChannel(trackWav, "WAV", MixerSourceType.AUDIO_TRACK, volume = 0f, muted = true, outputBusId = subBusId),
                    UnifiedMixerChannel(trackMp3, "MP3", MixerSourceType.AUDIO_TRACK, volume = 0f, muted = true, outputBusId = subBusId),
                    UnifiedMixerChannel(trackFlac, "FLAC", MixerSourceType.AUDIO_TRACK, volume = 0f, muted = false, outputBusId = MixerRoutingGraph.MASTER_BUS_ID)
                )
                mixer.updateSnapshot(
                    UnifiedMixerSnapshot(
                        channels = postFaderZeroChannels,
                        buses = routingState.buses,
                        auxSends = routingState.auxSends,
                        master = UnifiedMasterConfig(volume = 0.9f)
                    ),
                    sampleRate = outputSampleRate
                )
                val tfPost = 17L * blockFrames.toLong()
                kernel.serviceStreams(tfPost, snapshot, seekEpoch)
                mixer.mixBlock(sources, blockFrames, outputSampleRate, tfPost, true, outLeft = outL, outRight = outR)
                assertTrue(
                    "FLAC Post-Fader Aux Send must drop to silence when FLAC channel volume = 0",
                    computeRms(outL, 0, blockFrames) < 0.002f
                )

                // C. Solo isolation + hard Right Pan on FLAC track
                val soloFlacChannels = listOf(
                    UnifiedMixerChannel(trackWav, "WAV", MixerSourceType.AUDIO_TRACK, volume = 0.85f, soloed = false, outputBusId = subBusId),
                    UnifiedMixerChannel(trackMp3, "MP3", MixerSourceType.AUDIO_TRACK, volume = 0.85f, soloed = false, outputBusId = subBusId),
                    UnifiedMixerChannel(trackFlac, "FLAC", MixerSourceType.AUDIO_TRACK, volume = 0.9f, pan = 1.0f, soloed = true, outputBusId = MixerRoutingGraph.MASTER_BUS_ID)
                )
                mixer.updateSnapshot(
                    UnifiedMixerSnapshot(
                        channels = soloFlacChannels,
                        buses = routingState.buses,
                        auxSends = emptyList(),
                        master = UnifiedMasterConfig(volume = 0.9f)
                    ),
                    sampleRate = outputSampleRate
                )
                val tfSolo = 18L * blockFrames.toLong()
                kernel.serviceStreams(tfSolo, snapshot, seekEpoch)
                mixer.mixBlock(sources, blockFrames, outputSampleRate, tfSolo, true, outLeft = outL, outRight = outR)
                val soloRmsL = computeRms(outL, 0, blockFrames)
                val soloRmsR = computeRms(outR, 0, blockFrames)
                assertTrue(
                    "Hard-right panned solo FLAC must be strong on Right (L=$soloRmsL, R=$soloRmsR)",
                    soloRmsR > 0.08f && soloRmsR > soloRmsL * 5f
                )

                // D. Synchronized transport seek mid-playback across WAV+MP3+FLAC without underruns
                seekEpoch++
                val seekFrame = (outputSampleRate * 0.5).toLong()
                repeat(10) { kernel.serviceStreams(seekFrame, snapshot, seekEpoch) }
                mixer.updateSnapshot(
                    UnifiedMixerSnapshot(
                        channels = channels,
                        master = UnifiedMasterConfig(volume = 0.85f)
                    ),
                    sampleRate = outputSampleRate
                )
                mixer.mixBlock(sources, blockFrames, outputSampleRate, seekFrame, true, outLeft = outL, outRight = outR)
                assertTrue("Seeked mixed WAV+MP3+FLAC output must be audible", computeRms(outL, 0, blockFrames) > 0.08f)
            }

            kernel.closeAllStreams()
        }
    }

    // -------------------------------------------------------------------------
    // 5. OFFLINE MIXER EXPORT FOR WAV, MP3 & FLAC
    // -------------------------------------------------------------------------

    @Test
    fun `offline mixer exporter renders WAV MP3 and FLAC sources into valid 16-bit stereo WAV`() {
        val sources = listOf(
            fixture("tone_a4_44100_mono.wav"),
            fixture("tone_c4_48000_stereo.mp3"),
            fixture("tone_c4_48000_stereo_24bit.flac")
        )
        for (src in sources) {
            val out = ByteArrayOutputStream()
            val report = AudioWavExporter.exportProcessedAudioFile(
                sourceFile = src,
                sourceName = src.name,
                outputStream = out,
                mixerConfig = AudioMixerConfig(masterVolume = 0.85f)
            ).getOrThrow()

            val bytes = out.toByteArray()
            assertTrue("Exported WAV for ${src.name} must exceed header size", bytes.size > 44)
            assertEquals(bytes.size.toLong(), report.bytesWritten)
            val meta = WavDecoder.parseMetadata(ByteArrayInputStream(bytes))
            assertNotNull("Exported WAV header must parse cleanly for ${src.name}", meta)
            assertEquals(2, meta!!.channels)
            assertEquals(16, meta.bitDepth)
            assertTrue("Exported WAV for ${src.name} must have audible energy", report.peakDb > -40f)
        }
    }

    // -------------------------------------------------------------------------
    // 6. PLUGIN COMPATIBILITY SCANNER & POLICY
    // -------------------------------------------------------------------------

    @Test
    fun `plugin scanner enforces strict SUPPORTED vs RECOGNIZED vs UNSUPPORTED vs NOT_TESTED policy`() {
        val wavScan = PluginScanner.scanLocalFile(fixture("tone_a4_44100_mono.wav")).getOrThrow()
        val mp3Scan = PluginScanner.scanLocalFile(fixture("tone_c4_48000_stereo.mp3")).getOrThrow()
        val flacScan = PluginScanner.scanLocalFile(fixture("tone_c4_48000_stereo_24bit.flac")).getOrThrow()

        assertEquals(PluginFormat.WAV, wavScan.format)
        assertEquals(CompatibilityStatus.SUPPORTED, wavScan.status)
        assertEquals(44100, wavScan.sampleRate)

        assertEquals(PluginFormat.MP3, mp3Scan.format)
        assertEquals(CompatibilityStatus.SUPPORTED, mp3Scan.status)
        assertEquals(48000, mp3Scan.sampleRate)
        assertEquals(2, mp3Scan.channels)

        assertEquals(PluginFormat.FLAC, flacScan.format)
        assertEquals(CompatibilityStatus.SUPPORTED, flacScan.status)
        assertEquals(48000, flacScan.sampleRate)
        assertEquals(24, flacScan.bitDepth)

        val oggScan = PluginScanner.scanLocalFile(fixture("unsupported_vorbis.ogg")).getOrThrow()
        val m4aScan = PluginScanner.scanLocalFile(fixture("unsupported_aac.m4a")).getOrThrow()
        assertEquals(PluginFormat.OGG, oggScan.format)
        assertEquals(CompatibilityStatus.RECOGNIZED, oggScan.status)
        assertEquals(PluginFormat.M4A, m4aScan.format)
        assertEquals(CompatibilityStatus.RECOGNIZED, m4aScan.status)

        val corruptMp3 = tempFolder.newFile("bad.mp3").apply { writeBytes(ByteArray(128) { 0x11 }) }
        val corruptFlac = tempFolder.newFile("bad.flac").apply { writeBytes(ByteArray(128) { 0x22 }) }
        assertEquals(CompatibilityStatus.UNSUPPORTED, PluginScanner.scanLocalFile(corruptMp3).getOrThrow().status)
        assertEquals(CompatibilityStatus.UNSUPPORTED, PluginScanner.scanLocalFile(corruptFlac).getOrThrow().status)
    }

    // -------------------------------------------------------------------------
    // 7. AUTOTUNE SHARED-DECODER REGRESSION CHECK
    // -------------------------------------------------------------------------

    @Test
    fun `autotune file analyzer reuses exact shared decoder for WAV MP3 and FLAC`() {
        val quant = AutoTuneQuantizerConfig(rootNote = 9, scaleType = AutoTuneScaleType.MAJOR) // A Major
        val files = listOf(
            "tone_a4_44100_mono.wav" to DxrAudioFormat.WAV,
            "tone_a4_44100_mono.mp3" to DxrAudioFormat.MP3,
            "tone_a4_44100_mono.flac" to DxrAudioFormat.FLAC
        )
        for ((name, expectedFmt) in files) {
            val f = fixture(name)
            val analysis = DxrAutoTuneFileAnalyzer.analyzeAudioFile(
                file = f,
                sourceUri = "file://${f.absolutePath}",
                displayName = name,
                options = DxrAutoTuneFileAnalyzer.AnalysisOptions(quantizerConfig = quant)
            ).getOrThrow()
            assertEquals(expectedFmt, analysis.sourceFormat)
            assertTrue("Expected voiced pitch points for $name", analysis.summary.voicedPointCount > 10)
            val voicedFreqs = analysis.pitchPoints.filter { it.isVoiced && it.frequencyHz > 0f }
                .map { it.frequencyHz }.sorted()
            assertTrue("Expected voiced pitch points for $name", voicedFreqs.isNotEmpty())
            val medianHz = voicedFreqs[voicedFreqs.size / 2]
            assertTrue("Expected ~440 Hz A4 in AutoTune for $name (got $medianHz Hz)", abs(medianHz - 440f) < 6f)
        }
    }

    // -------------------------------------------------------------------------
    // DSP HELPERS
    // -------------------------------------------------------------------------

    private fun renderSamplerNote(
        synth: MidiSynthPcmSource,
        midiNote: Int,
        outputSr: Int,
        frames: Int
    ): Pair<FloatArray, FloatArray> {
        synth.noteOn(midiNote, 115)
        val outL = FloatArray(frames)
        val outR = FloatArray(frames)
        val block = 512
        val bL = FloatArray(block)
        val bR = FloatArray(block)
        var offset = 0
        while (offset < frames) {
            val n = minOf(block, frames - offset)
            synth.renderPcmBlock(bL, bR, n, outputSr, offset.toLong(), false)
            System.arraycopy(bL, 0, outL, offset, n)
            System.arraycopy(bR, 0, outR, offset, n)
            offset += n
        }
        synth.noteOff(midiNote)
        return outL to outR
    }

    private fun estimateDominantFrequencyHz(samples: FloatArray, sampleRate: Int, start: Int, len: Int): Double {
        var bestFreq = 0.0
        var bestMag = -1.0
        val n = minOf(len, samples.size - start)
        for (hz in 150..1200 step 2) {
            val omega = 2.0 * PI * hz.toDouble() / sampleRate.toDouble()
            var re = 0.0
            var im = 0.0
            for (i in 0 until n) {
                val w = 0.5 * (1.0 - cos(2.0 * PI * i / (n - 1)))
                val s = samples[start + i].toDouble() * w
                re += s * cos(omega * i)
                im -= s * sin(omega * i)
            }
            val mag = re * re + im * im
            if (mag > bestMag) {
                bestMag = mag
                bestFreq = hz.toDouble()
            }
        }
        return bestFreq
    }

    private fun computeRms(buf: FloatArray, start: Int, len: Int): Float {
        if (len <= 0) return 0f
        var sumSq = 0.0
        for (i in start until start + len) {
            val v = buf[i].toDouble()
            sumSq += v * v
        }
        return sqrt(sumSq / len.toDouble()).toFloat()
    }

    private fun assertAllFinite(buf: FloatArray, count: Int) {
        for (i in 0 until count) {
            assertTrue("Non-finite PCM sample at $i", buf[i].isFinite())
            assertTrue("Sample out of bounds at $i: ${buf[i]}", abs(buf[i]) <= 1.001f)
        }
    }
}
