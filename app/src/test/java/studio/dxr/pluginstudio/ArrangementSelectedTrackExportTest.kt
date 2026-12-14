package studio.dxr.pluginstudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import studio.dxr.pluginstudio.arrangement.ArrangementExportPlanner
import studio.dxr.pluginstudio.arrangement.ArrangementExportRangeMode
import studio.dxr.pluginstudio.arrangement.ArrangementExportSettings
import studio.dxr.pluginstudio.arrangement.ArrangementMixKernel
import studio.dxr.pluginstudio.arrangement.ArrangementPlaybackSnapshot
import studio.dxr.pluginstudio.arrangement.ArrangementTimelineScheduler
import studio.dxr.pluginstudio.arrangement.ArrangementTrackExporter
import studio.dxr.pluginstudio.audio.AudioMixerConfig
import studio.dxr.pluginstudio.audio.BiquadFilterType
import studio.dxr.pluginstudio.audio.EqBandConfig
import studio.dxr.pluginstudio.audio.MixerAuxSend
import studio.dxr.pluginstudio.audio.MixerBusConfig
import studio.dxr.pluginstudio.audio.MixerBusType
import studio.dxr.pluginstudio.audio.MixerRoutingGraph
import studio.dxr.pluginstudio.audio.MixerRoutingState
import studio.dxr.pluginstudio.audio.MixerSourceType
import studio.dxr.pluginstudio.audio.ParametricEqConfig
import studio.dxr.pluginstudio.audio.SendTapMode
import studio.dxr.pluginstudio.audio.decoder.DxrAudioDecoderOpener
import studio.dxr.pluginstudio.audio.decoder.DxrSharedAudioDecoder
import studio.dxr.pluginstudio.audio.encoder.DxrAudioStreamEncoderFactory
import studio.dxr.pluginstudio.audio.encoder.DxrExportAudioFormat
import studio.dxr.pluginstudio.audio.encoder.DxrExportChannelLayout
import studio.dxr.pluginstudio.audio.encoder.DxrExportEncoderSpec
import studio.dxr.pluginstudio.autotune.DxrAutoTuneNativeBridge
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioFormat
import studio.dxr.pluginstudio.model.ArrangementClip
import studio.dxr.pluginstudio.model.ArrangementState
import studio.dxr.pluginstudio.model.ArrangementTrack
import studio.dxr.pluginstudio.model.ArrangementTrackColor
import java.io.File
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * DXR Plugin Studio — Selected Arrangement Tracks Export
 * Comprehensive Automated Verification Suite (All 27 Scenarios).
 *
 * Exercises genuine WAV (16/24-bit), native C++17 RFC 9639 FLAC (16/24-bit), and native C++17
 * ISO/IEC 11172-3 MP3 (128/192/256/320 kbps) encoding & decoding round-trips through the shared
 * [DxrSharedAudioDecoder], [UnifiedAudioMixer], [MixerRoutingGraph], and [ArrangementTrackExporter].
 */
class ArrangementSelectedTrackExportTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fileDecoderOpener = DxrAudioDecoderOpener { uri ->
        val path = uri.removePrefix("file://")
        DxrSharedAudioDecoder.openFromFile(File(path))
    }

    private val exporter by lazy { ArrangementTrackExporter(decoderOpener = fileDecoderOpener) }

    companion object {
        @JvmStatic
        @BeforeClass
        fun loadHostNativeLibrary() {
            val hostLib = listOf(
                File("build/dxr_autotune_host/libdxr_autotune_host.so"),
                File("app/build/dxr_autotune_host/libdxr_autotune_host.so")
            ).firstOrNull { it.isFile } ?: File("app/build/dxr_autotune_host/libdxr_autotune_host.so")

            assertTrue(
                "Host JNI library missing at ${hostLib.absolutePath}. Run :app:buildDxrAutoTuneHostJni.",
                hostLib.isFile
            )
            assertTrue(
                "Failed to load host JNI library: ${DxrAutoTuneNativeBridge.lastLoadError}",
                DxrAutoTuneNativeBridge.loadFromAbsolutePath(hostLib.absolutePath)
            )
        }
    }

    // =========================================================================
    // Helper utilities: synthesize real WAV / FLAC / MP3 fixtures & decode back
    // =========================================================================

    private data class DecodedAudio(
        val format: DxrAudioFormat,
        val sampleRate: Int,
        val channels: Int,
        val bitDepth: Int,
        val totalFrames: Int,
        val left: FloatArray,
        val right: FloatArray
    )

    private fun createSineFixture(
        fileName: String,
        format: DxrExportAudioFormat,
        sampleRate: Int,
        channelLayout: DxrExportChannelLayout,
        durationSeconds: Double,
        freqLeftHz: Double,
        freqRightHz: Double = freqLeftHz,
        ampLeft: Float = 0.5f,
        ampRight: Float = ampLeft,
        bitDepth: Int = format.defaultBitDepth,
        bitrateKbps: Int = format.defaultBitrateKbps
    ): File {
        val file = tempFolder.newFile(fileName)
        val totalFrames = (sampleRate * durationSeconds).toInt().coerceAtLeast(1)
        val spec = DxrExportEncoderSpec(
            format = format,
            sampleRate = sampleRate,
            channelLayout = channelLayout,
            bitDepth = bitDepth,
            bitrateKbps = bitrateKbps,
            expectedTotalFrames = totalFrames.toLong()
        )
        DxrAudioStreamEncoderFactory.open(file, spec).getOrThrow().use { enc ->
            val block = 2048
            val ch = spec.channels
            val buf = FloatArray(block * ch)
            var frameCursor = 0
            while (frameCursor < totalFrames) {
                val n = min(block, totalFrames - frameCursor)
                for (i in 0 until n) {
                    val t = (frameCursor + i).toDouble() / sampleRate.toDouble()
                    val sL = (sin(2.0 * PI * freqLeftHz * t) * ampLeft).toFloat()
                    if (ch == 1) {
                        buf[i] = sL
                    } else {
                        val sR = (sin(2.0 * PI * freqRightHz * t) * ampRight).toFloat()
                        buf[i * 2] = sL
                        buf[i * 2 + 1] = sR
                    }
                }
                enc.writeInterleavedFloat(buf, n)
                frameCursor += n
            }
            enc.finish()
        }
        return file
    }

    private fun decodeEntireFile(file: File): DecodedAudio {
        DxrSharedAudioDecoder.openFromFile(file).getOrThrow().use { dec ->
            val ch = dec.info.channels
            val sr = dec.info.sampleRate
            val chunkFrames = 2048
            val interleaved = FloatArray(chunkFrames * ch)
            val leftChunks = mutableListOf<FloatArray>()
            val rightChunks = mutableListOf<FloatArray>()
            var total = 0
            while (true) {
                val got = dec.readInterleavedFloats(interleaved, chunkFrames)
                if (got <= 0) break
                val l = FloatArray(got)
                val r = FloatArray(got)
                if (ch == 1) {
                    for (i in 0 until got) {
                        l[i] = interleaved[i]
                        r[i] = interleaved[i]
                    }
                } else {
                    for (i in 0 until got) {
                        l[i] = interleaved[i * ch]
                        r[i] = interleaved[i * ch + 1]
                    }
                }
                leftChunks.add(l)
                rightChunks.add(r)
                total += got
            }
            val left = FloatArray(total)
            val right = FloatArray(total)
            var pos = 0
            for (idx in leftChunks.indices) {
                val len = leftChunks[idx].size
                System.arraycopy(leftChunks[idx], 0, left, pos, len)
                System.arraycopy(rightChunks[idx], 0, right, pos, len)
                pos += len
            }
            return DecodedAudio(
                format = dec.info.format,
                sampleRate = sr,
                channels = ch,
                bitDepth = dec.info.bitDepth,
                totalFrames = total,
                left = left,
                right = right
            )
        }
    }

    /** Normalized Goertzel magnitude (≈ sine amplitude in [0..1]) at [targetHz] over [start, end). */
    private fun goertzelAmplitude(
        samples: FloatArray,
        sampleRate: Int,
        targetHz: Double,
        start: Int = 0,
        end: Int = samples.size
    ): Double {
        val s = start.coerceIn(0, samples.size)
        val e = end.coerceIn(s, samples.size)
        val n = e - s
        if (n <= 16) return 0.0
        val omega = 2.0 * PI * targetHz / sampleRate.toDouble()
        val coeff = 2.0 * cos(omega)
        var sPrev = 0.0
        var sPrev2 = 0.0
        for (i in s until e) {
            val w = 0.5 * (1.0 - cos(2.0 * PI * (i - s) / (n - 1).toDouble())) // Hann window
            val cur = samples[i].toDouble() * w + coeff * sPrev - sPrev2
            sPrev2 = sPrev
            sPrev = cur
        }
        val power = sPrev2 * sPrev2 + sPrev * sPrev - coeff * sPrev * sPrev2
        // Hann coherent gain = 0.5 -> divide by (N * 0.25) = N / 4
        return sqrt(max(0.0, power)) * 4.0 / n.toDouble()
    }

    private fun computeRms(samples: FloatArray, start: Int = 0, end: Int = samples.size): Double {
        val s = start.coerceIn(0, samples.size)
        val e = end.coerceIn(s, samples.size)
        if (e <= s) return 0.0
        var sumSq = 0.0
        for (i in s until e) {
            val v = samples[i].toDouble()
            sumSq += v * v
        }
        return sqrt(sumSq / (e - s).toDouble())
    }

    private fun computePeak(samples: FloatArray): Float {
        var peak = 0f
        for (v in samples) {
            assertTrue("Non-finite sample detected: $v", v.isFinite())
            val a = abs(v)
            if (a > peak) peak = a
        }
        return peak
    }

    private fun unityMixerConfig(
        masterVolume: Float = 1.0f,
        masterGainDb: Float = 0f,
        masterMuted: Boolean = false,
        eq: ParametricEqConfig = ParametricEqConfig(enabled = false)
    ): AudioMixerConfig = AudioMixerConfig(
        masterVolume = masterVolume,
        masterGainDb = masterGainDb,
        masterBalance = 0f,
        masterMuted = masterMuted,
        eq = eq
    )

    private fun track(
        id: String,
        number: Int,
        name: String = "Track %02d".format(Locale.US, number),
        volume: Float = 1.0f,
        gainDb: Float = 0f,
        pan: Float = 0f,
        isMuted: Boolean = false,
        isSoloed: Boolean = false,
        outputBusId: String = MixerRoutingGraph.MASTER_BUS_ID
    ) = ArrangementTrack(
        id = id,
        number = number,
        name = name,
        isMuted = isMuted,
        isSoloed = isSoloed,
        volume = volume,
        gainDb = gainDb,
        pan = pan,
        color = ArrangementTrackColor.entries[(number - 1) % ArrangementTrackColor.entries.size],
        outputBusId = outputBusId
    )

    private fun clip(
        id: String,
        trackId: String,
        file: File,
        startBeat: Double,
        durationMs: Long,
        bpm: Int = 120,
        sampleRate: Int = 44_100,
        channels: Int = 2,
        bitDepth: Int = 16,
        isAccessible: Boolean = true
    ) = ArrangementClip(
        id = id,
        trackId = trackId,
        name = file.name,
        sourceUri = file.absolutePath,
        startBeat = startBeat,
        durationBeats = (durationMs / 1000.0) * (bpm / 60.0),
        durationMs = durationMs,
        sampleRate = sampleRate,
        channels = channels,
        bitDepth = bitDepth,
        hasPersistablePermission = true,
        isSourceAccessible = isAccessible
    )

    // =========================================================================
    // SCENARIOS 1–5: SELECTION, ELIGIBILITY, ISOLATION & OVERWRITE GUARD
    // =========================================================================

    @Test
    fun `scenario 01 - single selected track exports exact track audio and pitch`() {
        val f1 = createSineFixture("s01_t1.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 1.0, 440.0, ampLeft = 0.45f)
        val arr = ArrangementState(
            bpm = 120,
            tracks = listOf(track("t1", 1)),
            clips = listOf(clip("c1", "t1", f1, startBeat = 0.0, durationMs = 1000L))
        )
        val outFile = tempFolder.newFile("s01_out.wav")
        val result = exporter.exportToFile(
            arrangement = arr,
            mixerConfig = unityMixerConfig(),
            routingState = MixerRoutingState(),
            selectedTrackIds = setOf("t1"),
            settings = ArrangementExportSettings(format = DxrExportAudioFormat.WAV, sampleRate = 44_100),
            outputFile = outFile
        ).getOrThrow()

        assertEquals(44_100L, result.framesRendered)
        assertEquals(1, result.selectedTrackCount)
        assertEquals(1, result.includedClipCount)

        val dec = decodeEntireFile(outFile)
        assertEquals(DxrAudioFormat.WAV, dec.format)
        assertEquals(44_100, dec.sampleRate)
        assertEquals(2, dec.channels)
        assertEquals(44_100, dec.totalFrames)
        assertTrue("440 Hz tone must be preserved", goertzelAmplitude(dec.left, 44_100, 440.0) > 0.35)
    }

    @Test
    fun `scenario 02 - multi track subset 01 02 04 includes selected tracks and guarantees exact 0_0f for excluded track 03`() {
        val f1 = createSineFixture("s02_t1.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 1.0, 220.0, ampLeft = 0.22f)
        val f2 = createSineFixture("s02_t2.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 1.0, 440.0, ampLeft = 0.22f)
        val f3 = createSineFixture("s02_t3.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 1.0, 660.0, ampLeft = 0.40f)
        val f4 = createSineFixture("s02_t4.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 1.0, 880.0, ampLeft = 0.22f)

        val arr = ArrangementState(
            bpm = 120,
            tracks = listOf(track("t1", 1), track("t2", 2), track("t3", 3), track("t4", 4)),
            clips = listOf(
                clip("c1", "t1", f1, 0.0, 1000L),
                clip("c2", "t2", f2, 0.0, 1000L),
                clip("c3", "t3", f3, 0.0, 1000L),
                clip("c4", "t4", f4, 0.0, 1000L)
            )
        )
        val outFile = tempFolder.newFile("s02_subset_01_02_04.wav")
        val result = exporter.exportToFile(
            arrangement = arr,
            mixerConfig = unityMixerConfig(),
            routingState = MixerRoutingState(),
            selectedTrackIds = setOf("t1", "t2", "t4"), // Track 03 excluded!
            settings = ArrangementExportSettings(format = DxrExportAudioFormat.WAV, sampleRate = 44_100),
            outputFile = outFile
        ).getOrThrow()

        assertEquals(3, result.selectedTrackCount)
        assertEquals(3, result.includedClipCount)

        val dec = decodeEntireFile(outFile)
        val a220 = goertzelAmplitude(dec.left, 44_100, 220.0, 4096, 40_000)
        val a440 = goertzelAmplitude(dec.left, 44_100, 440.0, 4096, 40_000)
        val a660 = goertzelAmplitude(dec.left, 44_100, 660.0, 4096, 40_000)
        val a880 = goertzelAmplitude(dec.left, 44_100, 880.0, 4096, 40_000)

        assertTrue("Selected Track 01 (220 Hz) must be present ($a220)", a220 > 0.15)
        assertTrue("Selected Track 02 (440 Hz) must be present ($a440)", a440 > 0.15)
        assertTrue("Selected Track 04 (880 Hz) must be present ($a880)", a880 > 0.15)
        assertTrue("Excluded Track 03 (660 Hz) MUST be silent / 0.0 ($a660)", a660 < 0.0005)
    }

    @Test
    fun `scenario 03 - select all deselect all toggle independent of arrangement focus and zero selection blocks export`() {
        val f1 = createSineFixture("s03_t1.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 440.0)
        val f2 = createSineFixture("s03_t2.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 880.0)
        val arr = ArrangementState(
            bpm = 120,
            tracks = listOf(track("t1", 1), track("t2", 2)),
            clips = listOf(clip("c1", "t1", f1, 0.0, 500L), clip("c2", "t2", f2, 0.0, 500L)),
            selectedTrackId = "t1" // UI focused track is t1
        )
        val cfg = unityMixerConfig()
        val routing = MixerRoutingState()
        val settings = ArrangementExportSettings()

        // Deselect all -> blocked
        val emptyPlan = ArrangementExportPlanner.buildPlan(arr, cfg, routing, emptySet(), settings)
        assertFalse(emptyPlan.canExport)
        assertNotNull(emptyPlan.validationError)
        assertEquals(0, emptyPlan.selectedTrackCount)

        // Export call with empty selection must fail cleanly
        val failRes = exporter.exportToFile(arr, cfg, routing, emptySet(), settings, tempFolder.newFile("s03_empty.wav"))
        assertTrue(failRes.isFailure)

        // Select t2 ONLY -> independent of arrangement.selectedTrackId ("t1")
        val t2Only = ArrangementExportPlanner.buildPlan(arr, cfg, routing, setOf("t2"), settings)
        assertTrue(t2Only.canExport)
        assertEquals(setOf("t2"), t2Only.selectedTrackIds)
        assertEquals("t1", arr.selectedTrackId)

        // Select All -> both tracks
        val allIds = emptyPlan.eligibleTracks.map { it.trackId }.toSet()
        val allPlan = ArrangementExportPlanner.buildPlan(arr, cfg, routing, allIds, settings)
        assertTrue(allPlan.canExport)
        assertEquals(2, allPlan.selectedTrackCount)
    }

    @Test
    fun `scenario 04 - empty and inaccessible tracks excluded and MIDI Sampler Metronome never appear in export snapshot`() {
        val f1 = createSineFixture("s04_t1.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 440.0)
        val arr = ArrangementState(
            bpm = 120,
            tracks = listOf(
                track("t1", 1, "Playable Audio"),
                track("t2", 2, "Empty Track"),
                track("t3", 3, "Missing File Track")
            ),
            clips = listOf(
                clip("c1", "t1", f1, 0.0, 500L, isAccessible = true),
                clip("c3", "t3", f1, 0.0, 500L, isAccessible = false)
            )
        )
        val plan = ArrangementExportPlanner.buildPlan(arr, unityMixerConfig(), MixerRoutingState(), setOf("t1", "t2", "t3"), ArrangementExportSettings())
        assertEquals(1, plan.eligibleTracks.size)
        assertEquals("t1", plan.eligibleTracks.single().trackId)
        assertEquals(2, plan.excludedEmptyTrackCount)
        assertEquals(1, plan.excludedInaccessibleClipCount)
        assertEquals(setOf("t1"), plan.selectedTrackIds)

        // Snapshot MUST contain ONLY selected AUDIO_TRACK channels — never MIDI, Sampler, or Metronome
        val snap = ArrangementExportPlanner.buildExportMixerSnapshot(arr, unityMixerConfig(), MixerRoutingState(), setOf("t1"))
        assertEquals(1, snap.channels.size)
        assertEquals("t1", snap.channels.single().id)
        assertEquals(MixerSourceType.AUDIO_TRACK, snap.channels.single().sourceType)
        assertTrue(snap.channels.none { it.sourceType == MixerSourceType.MIDI_INSTRUMENT || it.sourceType == MixerSourceType.METRONOME })
    }

    @Test
    fun `scenario 05 - overwrite protection refuses exporting onto an active source clip file`() {
        val f1 = createSineFixture("s05_source.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 440.0)
        val origBytes = f1.readBytes()
        val arr = ArrangementState(
            bpm = 120,
            tracks = listOf(track("t1", 1)),
            clips = listOf(clip("c1", "t1", f1, 0.0, 500L))
        )
        val res = exporter.exportToFile(
            arrangement = arr,
            mixerConfig = unityMixerConfig(),
            routingState = MixerRoutingState(),
            selectedTrackIds = setOf("t1"),
            settings = ArrangementExportSettings(),
            outputFile = f1 // attempting to overwrite source!
        )
        assertTrue("Overwriting source file must fail", res.isFailure)
        assertTrue("Source file bytes must remain completely intact", origBytes.contentEquals(f1.readBytes()))
    }

    // =========================================================================
    // SCENARIOS 6–11: TIMELINE RANGES, BPM/METER, SEQUENTIAL/OVERLAP, MIXED FORMATS
    // =========================================================================

    @Test
    fun `scenario 06 - SELECTED_CLIPS range trims to earliest start through latest end and preserves internal silence gap`() {
        // At 120 BPM, 1 beat = 0.5s.
        // Clip 1: beat 2.0..3.0 (1.0s..1.5s), Clip 2: beat 5.0..6.0 (2.5s..3.0s)
        // Selected range: beat 2.0..6.0 = 2.0s total (88,200 frames at 44.1 kHz).
        // Silence gap is relative 0.5s..1.5s (frames 22,050..66,150).
        val f1 = createSineFixture("s06_c1.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 440.0, ampLeft = 0.5f)
        val f2 = createSineFixture("s06_c2.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 880.0, ampLeft = 0.5f)
        val arr = ArrangementState(
            bpm = 120,
            totalBars = 8,
            tracks = listOf(track("t1", 1), track("t2", 2)),
            clips = listOf(
                clip("c1", "t1", f1, startBeat = 2.0, durationMs = 500L),
                clip("c2", "t2", f2, startBeat = 5.0, durationMs = 500L)
            )
        )
        val outFile = tempFolder.newFile("s06_selected_range.wav")
        val res = exporter.exportToFile(
            arrangement = arr,
            mixerConfig = unityMixerConfig(),
            routingState = MixerRoutingState(),
            selectedTrackIds = setOf("t1", "t2"),
            settings = ArrangementExportSettings(rangeMode = ArrangementExportRangeMode.SELECTED_CLIPS),
            outputFile = outFile
        ).getOrThrow()

        assertEquals(88_200L, res.framesRendered)
        assertEquals(ArrangementExportRangeMode.SELECTED_CLIPS, res.rangeMode)
        val dec = decodeEntireFile(outFile)
        assertTrue("First segment (0.05s..0.45s) has 440 Hz", goertzelAmplitude(dec.left, 44_100, 440.0, 2205, 19845) > 0.35)
        assertTrue("Middle gap (0.6s..1.4s) must be exact silence", computeRms(dec.left, 26460, 61740) < 1e-5)
        assertTrue("Last segment (1.55s..1.95s) has 880 Hz", goertzelAmplitude(dec.left, 44_100, 880.0, 68355, 85995) > 0.35)
    }

    @Test
    fun `scenario 07 - ENTIRE_ARRANGEMENT range starts at bar 1 frame 0 preserving leading and trailing silence`() {
        // 120 BPM, 4/4, 4 bars = 16 beats = 8.0s (352,800 frames at 44.1 kHz).
        // Clip sits at beat 4.0..6.0 (2.0s..3.0s). Leading 0..2s and trailing 3..8s must be silent.
        val f1 = createSineFixture("s07_c1.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 1.0, 440.0, ampLeft = 0.5f)
        val arr = ArrangementState(
            bpm = 120,
            beatsPerBar = 4,
            totalBars = 4,
            tracks = listOf(track("t1", 1)),
            clips = listOf(clip("c1", "t1", f1, startBeat = 4.0, durationMs = 1000L))
        )
        val outFile = tempFolder.newFile("s07_entire.wav")
        val res = exporter.exportToFile(
            arrangement = arr,
            mixerConfig = unityMixerConfig(),
            routingState = MixerRoutingState(),
            selectedTrackIds = setOf("t1"),
            settings = ArrangementExportSettings(rangeMode = ArrangementExportRangeMode.ENTIRE_ARRANGEMENT),
            outputFile = outFile
        ).getOrThrow()

        assertEquals(352_800L, res.framesRendered)
        val dec = decodeEntireFile(outFile)
        assertTrue("Leading silence (0.0s..1.9s) must be silent", computeRms(dec.left, 0, 83_790) < 1e-5)
        assertTrue("Clip region (2.1s..2.9s) must carry 440 Hz", goertzelAmplitude(dec.left, 44_100, 440.0, 92_610, 127_890) > 0.35)
        assertTrue("Trailing silence (3.1s..7.9s) must be silent", computeRms(dec.left, 136_710, 348_390) < 1e-5)
    }

    @Test
    fun `scenario 08 - BPM and time signature 3_4 and 6_8 accurately drive timeline frame spans`() {
        val f1 = createSineFixture("s08_c1.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 440.0)

        // 90 BPM, 3/4, 4 bars = 12 beats = 8.0s
        val arr90 = ArrangementState(
            bpm = 90, beatsPerBar = 3, beatUnit = 4, totalBars = 4,
            tracks = listOf(track("t1", 1)),
            clips = listOf(clip("c1", "t1", f1, startBeat = 3.0, durationMs = 500L, bpm = 90))
        )
        val plan90 = ArrangementExportPlanner.buildPlan(
            arr90, unityMixerConfig(), MixerRoutingState(), setOf("t1"),
            ArrangementExportSettings(rangeMode = ArrangementExportRangeMode.ENTIRE_ARRANGEMENT, sampleRate = 48_000)
        )
        val range90 = plan90.range!!
        assertEquals(384_000L, range90.totalFrames) // 8.0s * 48,000
        assertEquals(3, range90.beatsPerBar)
        assertEquals(96_000L, plan90.selectedClips.single().startOutputFrame) // beat 3 at 90 BPM = 2.0s * 48k

        // 140 BPM, 6/8, 4 bars = 24 beats = 10.2857s
        val arr140 = ArrangementState(
            bpm = 140, beatsPerBar = 6, beatUnit = 8, totalBars = 4,
            tracks = listOf(track("t1", 1)),
            clips = listOf(clip("c1", "t1", f1, startBeat = 6.0, durationMs = 500L, bpm = 140))
        )
        val plan140 = ArrangementExportPlanner.buildPlan(
            arr140, unityMixerConfig(), MixerRoutingState(), setOf("t1"),
            ArrangementExportSettings(rangeMode = ArrangementExportRangeMode.ENTIRE_ARRANGEMENT, sampleRate = 44_100)
        )
        val expected140 = ArrangementTimelineScheduler.beatsToOutputFrames(24.0, 140, 44_100)
        val range140 = plan140.range!!
        assertEquals(expected140, range140.totalFrames)
        assertEquals(6, range140.beatsPerBar)
    }

    @Test
    fun `scenario 09 - multiple sequential clips on the same track render cleanly in order`() {
        val f1 = createSineFixture("s09_c1.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 330.0, ampLeft = 0.45f)
        val f2 = createSineFixture("s09_c2.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 660.0, ampLeft = 0.45f)
        val arr = ArrangementState(
            bpm = 120,
            tracks = listOf(track("t1", 1)),
            clips = listOf(
                clip("c1", "t1", f1, startBeat = 0.0, durationMs = 500L),
                clip("c2", "t1", f2, startBeat = 1.0, durationMs = 500L)
            )
        )
        val outFile = tempFolder.newFile("s09_seq.wav")
        val res = exporter.exportToFile(arr, unityMixerConfig(), MixerRoutingState(), setOf("t1"), ArrangementExportSettings(), outFile).getOrThrow()
        assertEquals(44_100L, res.framesRendered)

        val dec = decodeEntireFile(outFile)
        assertTrue("First half has 330 Hz", goertzelAmplitude(dec.left, 44_100, 330.0, 2000, 20_000) > 0.35)
        assertTrue("First half has no 660 Hz", goertzelAmplitude(dec.left, 44_100, 660.0, 2000, 20_000) < 0.01)
        assertTrue("Second half has 660 Hz", goertzelAmplitude(dec.left, 44_100, 660.0, 24_000, 42_000) > 0.35)
        assertTrue("Second half has no 330 Hz", goertzelAmplitude(dec.left, 44_100, 330.0, 24_000, 42_000) < 0.01)
    }

    @Test
    fun `scenario 10 - overlapping clips on same track and across tracks sum cleanly without wraparound distortion`() {
        val f1 = createSineFixture("s10_a.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 1.0, 300.0, ampLeft = 0.25f)
        val f2 = createSineFixture("s10_b.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 1.0, 500.0, ampLeft = 0.25f)
        val f3 = createSineFixture("s10_c.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 1.0, 700.0, ampLeft = 0.25f)
        val arr = ArrangementState(
            bpm = 120,
            tracks = listOf(track("t1", 1), track("t2", 2)),
            clips = listOf(
                clip("c1", "t1", f1, startBeat = 0.0, durationMs = 1000L), // 0.0s..1.0s
                clip("c2", "t1", f2, startBeat = 1.0, durationMs = 1000L), // 0.5s..1.5s (overlaps c1 on same track)
                clip("c3", "t2", f3, startBeat = 1.0, durationMs = 1000L)  // 0.5s..1.5s (overlaps across tracks)
            )
        )
        val outFile = tempFolder.newFile("s10_overlap.wav")
        exporter.exportToFile(arr, unityMixerConfig(), MixerRoutingState(), setOf("t1", "t2"), ArrangementExportSettings(), outFile).getOrThrow()

        val dec = decodeEntireFile(outFile)
        assertEquals(66_150, dec.totalFrames)
        assertTrue("Peak must remain <= 1.0f", computePeak(dec.left) <= 1.0f)
        // Overlap region is 0.5s..1.0s (frames 22,050..44,100) -> all three tones present
        assertTrue(goertzelAmplitude(dec.left, 44_100, 300.0, 24_000, 42_000) > 0.18)
        assertTrue(goertzelAmplitude(dec.left, 44_100, 500.0, 24_000, 42_000) > 0.18)
        assertTrue(goertzelAmplitude(dec.left, 44_100, 700.0, 24_000, 42_000) > 0.18)
    }

    @Test
    fun `scenario 11 - mixed WAV 22_05kHz Mono + MP3 44_1kHz Stereo + FLAC 48kHz Stereo export together cleanly`() {
        val wav22 = createSineFixture("s11_t1.wav", DxrExportAudioFormat.WAV, 22_050, DxrExportChannelLayout.MONO, 1.0, 220.0, ampLeft = 0.25f)
        val mp344 = createSineFixture("s11_t2.mp3", DxrExportAudioFormat.MP3, 44_100, DxrExportChannelLayout.STEREO, 1.0, 440.0, ampLeft = 0.25f, bitrateKbps = 192)
        val flac48 = createSineFixture("s11_t3.flac", DxrExportAudioFormat.FLAC, 48_000, DxrExportChannelLayout.STEREO, 1.0, 880.0, ampLeft = 0.25f, bitDepth = 24)

        val arr = ArrangementState(
            bpm = 120,
            tracks = listOf(track("t1", 1), track("t2", 2), track("t3", 3)),
            clips = listOf(
                clip("c1", "t1", wav22, 0.0, 1000L, sampleRate = 22_050, channels = 1),
                clip("c2", "t2", mp344, 0.0, 1000L, sampleRate = 44_100, channels = 2),
                clip("c3", "t3", flac48, 0.0, 1000L, sampleRate = 48_000, channels = 2, bitDepth = 24)
            )
        )

        // Stereo 48 kHz export
        val outStereo = tempFolder.newFile("s11_mixed_48k_stereo.flac")
        exporter.exportToFile(
            arr, unityMixerConfig(), MixerRoutingState(), setOf("t1", "t2", "t3"),
            ArrangementExportSettings(format = DxrExportAudioFormat.FLAC, sampleRate = 48_000, channelLayout = DxrExportChannelLayout.STEREO),
            outStereo
        ).getOrThrow()

        val decStereo = decodeEntireFile(outStereo)
        assertEquals(DxrAudioFormat.FLAC, decStereo.format)
        assertEquals(48_000, decStereo.sampleRate)
        assertEquals(2, decStereo.channels)
        assertTrue("WAV 22.05kHz (220 Hz) preserved", goertzelAmplitude(decStereo.left, 48_000, 220.0, 4096, 44_000) > 0.16)
        assertTrue("MP3 44.1kHz (440 Hz) preserved", goertzelAmplitude(decStereo.left, 48_000, 440.0, 4096, 44_000) > 0.16)
        assertTrue("FLAC 48kHz (880 Hz) preserved", goertzelAmplitude(decStereo.left, 48_000, 880.0, 4096, 44_000) > 0.16)

        // Mono 48 kHz export
        val outMono = tempFolder.newFile("s11_mixed_48k_mono.wav")
        exporter.exportToFile(
            arr, unityMixerConfig(), MixerRoutingState(), setOf("t1", "t2", "t3"),
            ArrangementExportSettings(format = DxrExportAudioFormat.WAV, sampleRate = 48_000, channelLayout = DxrExportChannelLayout.MONO),
            outMono
        ).getOrThrow()
        val decMono = decodeEntireFile(outMono)
        assertEquals(1, decMono.channels)
        assertTrue(goertzelAmplitude(decMono.left, 48_000, 220.0, 4096, 44_000) > 0.16)
        assertTrue(goertzelAmplitude(decMono.left, 48_000, 440.0, 4096, 44_000) > 0.16)
        assertTrue(goertzelAmplitude(decMono.left, 48_000, 880.0, 4096, 44_000) > 0.16)
    }

    // =========================================================================
    // SCENARIOS 12–17: MIXER CONTROLS, MUTE/SOLO, SUB-BUS, PRE/POST AUX, MASTER
    // =========================================================================

    @Test
    fun `scenario 12 - track volume and gainDb accurately scale exported amplitude`() {
        val f1 = createSineFixture("s12_tone.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 440.0, ampLeft = 0.5f)

        val arrUnity = ArrangementState(bpm = 120, tracks = listOf(track("t1", 1, volume = 1.0f, gainDb = 0f)), clips = listOf(clip("c1", "t1", f1, 0.0, 500L)))
        val arrHalfVol = ArrangementState(bpm = 120, tracks = listOf(track("t1", 1, volume = 0.5f, gainDb = 0f)), clips = listOf(clip("c1", "t1", f1, 0.0, 500L)))
        val arrMinus6Db = ArrangementState(bpm = 120, tracks = listOf(track("t1", 1, volume = 1.0f, gainDb = -6.02f)), clips = listOf(clip("c1", "t1", f1, 0.0, 500L)))

        val fUnity = tempFolder.newFile("s12_unity.wav")
        val fHalf = tempFolder.newFile("s12_half.wav")
        val fMinus6 = tempFolder.newFile("s12_m6.wav")

        exporter.exportToFile(arrUnity, unityMixerConfig(), MixerRoutingState(), setOf("t1"), ArrangementExportSettings(), fUnity).getOrThrow()
        exporter.exportToFile(arrHalfVol, unityMixerConfig(), MixerRoutingState(), setOf("t1"), ArrangementExportSettings(), fHalf).getOrThrow()
        exporter.exportToFile(arrMinus6Db, unityMixerConfig(), MixerRoutingState(), setOf("t1"), ArrangementExportSettings(), fMinus6).getOrThrow()

        val rmsUnity = computeRms(decodeEntireFile(fUnity).left, 2000, 20_000)
        val rmsHalf = computeRms(decodeEntireFile(fHalf).left, 2000, 20_000)
        val rmsMinus6 = computeRms(decodeEntireFile(fMinus6).left, 2000, 20_000)

        assertEquals(0.5, rmsHalf / rmsUnity, 0.03)
        assertEquals(0.5, rmsMinus6 / rmsUnity, 0.03)
    }

    @Test
    fun `scenario 13 - stereo pan hard Left vs hard Right and Mono downmix`() {
        val fL = createSineFixture("s13_l.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 440.0, ampLeft = 0.4f)
        val fR = createSineFixture("s13_r.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 880.0, ampLeft = 0.4f)
        val arr = ArrangementState(
            bpm = 120,
            tracks = listOf(
                track("t1", 1, pan = -1.0f),
                track("t2", 2, pan = 1.0f)
            ),
            clips = listOf(
                clip("c1", "t1", fL, 0.0, 500L),
                clip("c2", "t2", fR, 0.0, 500L)
            )
        )

        val outStereo = tempFolder.newFile("s13_stereo.wav")
        exporter.exportToFile(arr, unityMixerConfig(), MixerRoutingState(), setOf("t1", "t2"), ArrangementExportSettings(channelLayout = DxrExportChannelLayout.STEREO), outStereo).getOrThrow()
        val dec = decodeEntireFile(outStereo)
        assertTrue("Left carries 440 Hz", goertzelAmplitude(dec.left, 44_100, 440.0, 2000, 20_000) > 0.25)
        assertTrue("Left suppresses right-panned 880 Hz", goertzelAmplitude(dec.left, 44_100, 880.0, 2000, 20_000) < 0.005)
        assertTrue("Right carries 880 Hz", goertzelAmplitude(dec.right, 44_100, 880.0, 2000, 20_000) > 0.25)
        assertTrue("Right suppresses left-panned 440 Hz", goertzelAmplitude(dec.right, 44_100, 440.0, 2000, 20_000) < 0.005)

        val outMono = tempFolder.newFile("s13_mono.wav")
        exporter.exportToFile(arr, unityMixerConfig(), MixerRoutingState(), setOf("t1", "t2"), ArrangementExportSettings(channelLayout = DxrExportChannelLayout.MONO), outMono).getOrThrow()
        val decMono = decodeEntireFile(outMono)
        assertEquals(1, decMono.channels)
        assertTrue("Mono contains 440 Hz", goertzelAmplitude(decMono.left, 44_100, 440.0, 2000, 20_000) > 0.12)
        assertTrue("Mono contains 880 Hz", goertzelAmplitude(decMono.left, 44_100, 880.0, 2000, 20_000) > 0.12)
    }

    @Test
    fun `scenario 14 - muted and solo-silenced selected tracks respect mixer mute solo state and surface warnings`() {
        val f1 = createSineFixture("s14_t1.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 440.0, ampLeft = 0.4f)
        val f2 = createSineFixture("s14_t2.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 880.0, ampLeft = 0.4f)

        // Mute test: t1 muted, t2 active
        val arrMuted = ArrangementState(
            bpm = 120,
            tracks = listOf(track("t1", 1, isMuted = true), track("t2", 2, isMuted = false)),
            clips = listOf(clip("c1", "t1", f1, 0.0, 500L), clip("c2", "t2", f2, 0.0, 500L))
        )
        val mutePlan = ArrangementExportPlanner.buildPlan(arrMuted, unityMixerConfig(), MixerRoutingState(), setOf("t1", "t2"), ArrangementExportSettings())
        assertTrue("Plan should warn about muted track", mutePlan.warnings.isNotEmpty())
        assertFalse(mutePlan.eligibleTracks.first { it.trackId == "t1" }.isAudibleInExport)

        val outMuted = tempFolder.newFile("s14_muted.wav")
        exporter.exportToFile(arrMuted, unityMixerConfig(), MixerRoutingState(), setOf("t1", "t2"), ArrangementExportSettings(), outMuted).getOrThrow()
        val decMuted = decodeEntireFile(outMuted)
        assertTrue("Muted t1 (440 Hz) must be 0.0", goertzelAmplitude(decMuted.left, 44_100, 440.0, 2000, 20_000) < 0.001)
        assertTrue("Active t2 (880 Hz) must be audible", goertzelAmplitude(decMuted.left, 44_100, 880.0, 2000, 20_000) > 0.30)

        // Solo test: t1 soloed, t2 not soloed
        val arrSolo = ArrangementState(
            bpm = 120,
            tracks = listOf(track("t1", 1, isSoloed = true), track("t2", 2, isSoloed = false)),
            clips = listOf(clip("c1", "t1", f1, 0.0, 500L), clip("c2", "t2", f2, 0.0, 500L))
        )
        val soloPlan = ArrangementExportPlanner.buildPlan(arrSolo, unityMixerConfig(), MixerRoutingState(), setOf("t1", "t2"), ArrangementExportSettings())
        assertTrue("Plan should warn about solo-silenced track", soloPlan.warnings.isNotEmpty())
        assertFalse(soloPlan.eligibleTracks.first { it.trackId == "t2" }.isAudibleInExport)

        val outSolo = tempFolder.newFile("s14_solo.wav")
        exporter.exportToFile(arrSolo, unityMixerConfig(), MixerRoutingState(), setOf("t1", "t2"), ArrangementExportSettings(), outSolo).getOrThrow()
        val decSolo = decodeEntireFile(outSolo)
        assertTrue("Soloed t1 (440 Hz) must be audible", goertzelAmplitude(decSolo.left, 44_100, 440.0, 2000, 20_000) > 0.30)
        assertTrue("Non-soloed t2 (880 Hz) must be silenced", goertzelAmplitude(decSolo.left, 44_100, 880.0, 2000, 20_000) < 0.001)
    }

    @Test
    fun `scenario 15 - Sub-Bus routing applies bus volume pan and mute to selected track`() {
        val f1 = createSineFixture("s15_t1.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 440.0, ampLeft = 0.5f)
        val subBus = MixerBusConfig(
            id = "sub_vox",
            name = "Vox Bus",
            type = MixerBusType.SUB_BUS,
            volume = 0.5f,
            pan = 1.0f, // hard Right on Sub-Bus
            muted = false
        )
        val arr = ArrangementState(
            bpm = 120,
            tracks = listOf(track("t1", 1, outputBusId = "sub_vox")),
            clips = listOf(clip("c1", "t1", f1, 0.0, 500L))
        )
        val outSub = tempFolder.newFile("s15_sub.wav")
        exporter.exportToFile(arr, unityMixerConfig(), MixerRoutingState(buses = listOf(subBus)), setOf("t1"), ArrangementExportSettings(), outSub).getOrThrow()
        val dec = decodeEntireFile(outSub)
        assertTrue("Sub-Bus hard-right pan silences Left", computeRms(dec.left, 2000, 20_000) < 0.005)
        assertTrue("Sub-Bus hard-right pan routes scaled audio to Right", goertzelAmplitude(dec.right, 44_100, 440.0, 2000, 20_000) in 0.15..0.35)

        // Muted Sub-Bus -> silence
        val outSubMuted = tempFolder.newFile("s15_sub_muted.wav")
        exporter.exportToFile(
            arr, unityMixerConfig(),
            MixerRoutingState(buses = listOf(subBus.copy(muted = true))),
            setOf("t1"), ArrangementExportSettings(), outSubMuted
        ).getOrThrow()
        val decMuted = decodeEntireFile(outSubMuted)
        assertTrue("Muted Sub-Bus produces exact silence", computeRms(decMuted.right, 2000, 20_000) < 1e-5)
    }

    @Test
    fun `scenario 16 - Pre-Fader vs Post-Fader Aux Send and exclusion of unselected track Aux Send`() {
        val f1 = createSineFixture("s16_sel.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 440.0, ampLeft = 0.5f)
        val f2 = createSineFixture("s16_unsel.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 880.0, ampLeft = 0.5f)

        val auxBus = MixerBusConfig(id = "aux_rev", name = "Aux Return", type = MixerBusType.AUX_BUS, volume = 1.0f)
        val arr = ArrangementState(
            bpm = 120,
            tracks = listOf(
                track("t1", 1, volume = 0.0f), // Selected track with fader pulled to 0.0!
                track("t2", 2, volume = 1.0f)  // Unselected track with full fader & active send!
            ),
            clips = listOf(
                clip("c1", "t1", f1, 0.0, 500L),
                clip("c2", "t2", f2, 0.0, 500L)
            )
        )

        // Pre-fader send on t1 + Pre-fader send on unselected t2
        val preRouting = MixerRoutingState(
            buses = listOf(auxBus),
            auxSends = listOf(
                MixerAuxSend("s1", sourceChannelId = "t1", targetAuxBusId = "aux_rev", level = 0.8f, tapMode = SendTapMode.PRE_FADER),
                MixerAuxSend("s2", sourceChannelId = "t2", targetAuxBusId = "aux_rev", level = 0.8f, tapMode = SendTapMode.PRE_FADER)
            )
        )
        val outPre = tempFolder.newFile("s16_prefader.wav")
        exporter.exportToFile(arr, unityMixerConfig(), preRouting, setOf("t1"), ArrangementExportSettings(), outPre).getOrThrow()
        val decPre = decodeEntireFile(outPre)
        assertTrue("Pre-fader Aux Send on selected t1 must remain audible when fader=0", goertzelAmplitude(decPre.left, 44_100, 440.0, 2000, 20_000) > 0.25)
        assertTrue("Unselected t2 Aux Send MUST contribute 0.0", goertzelAmplitude(decPre.left, 44_100, 880.0, 2000, 20_000) < 0.0005)

        // Post-fader send on t1 (fader=0) -> silent!
        val postRouting = MixerRoutingState(
            buses = listOf(auxBus),
            auxSends = listOf(
                MixerAuxSend("s1", sourceChannelId = "t1", targetAuxBusId = "aux_rev", level = 0.8f, tapMode = SendTapMode.POST_FADER)
            )
        )
        val outPost = tempFolder.newFile("s16_postfader.wav")
        exporter.exportToFile(arr, unityMixerConfig(), postRouting, setOf("t1"), ArrangementExportSettings(), outPost).getOrThrow()
        val decPost = decodeEntireFile(outPost)
        assertTrue("Post-fader Aux Send must be silent when track fader=0", computeRms(decPost.left, 2000, 20_000) < 1e-5)
    }

    @Test
    fun `scenario 17 - Master bus volume 3-band EQ mute and headroom soft limiter`() {
        val f1 = createSineFixture("s17_hot1.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 1000.0, ampLeft = 0.9f)
        val f2 = createSineFixture("s17_hot2.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 1000.0, ampLeft = 0.9f)
        val arrSingle = ArrangementState(bpm = 120, tracks = listOf(track("t1", 1)), clips = listOf(clip("c1", "t1", f1, 0.0, 500L)))

        // Master Mute -> exact 0.0
        val outMute = tempFolder.newFile("s17_master_mute.wav")
        exporter.exportToFile(arrSingle, unityMixerConfig(masterMuted = true), MixerRoutingState(), setOf("t1"), ArrangementExportSettings(), outMute).getOrThrow()
        assertTrue(computeRms(decodeEntireFile(outMute).left) < 1e-5)

        // Master 3-band EQ cut at 1000 Hz (-12 dB) reduces 1000 Hz energy vs flat
        val outFlat = tempFolder.newFile("s17_flat.wav")
        val outCut = tempFolder.newFile("s17_eqcut.wav")
        val eqCut = ParametricEqConfig(
            enabled = true,
            midBand = EqBandConfig(BiquadFilterType.PEAKING, frequencyHz = 1000f, gainDb = -12f, q = 1.2f)
        )
        exporter.exportToFile(arrSingle, unityMixerConfig(masterVolume = 0.5f), MixerRoutingState(), setOf("t1"), ArrangementExportSettings(), outFlat).getOrThrow()
        exporter.exportToFile(arrSingle, unityMixerConfig(masterVolume = 0.5f, eq = eqCut), MixerRoutingState(), setOf("t1"), ArrangementExportSettings(), outCut).getOrThrow()
        val rmsFlat = computeRms(decodeEntireFile(outFlat).left, 2000, 20_000)
        val rmsCut = computeRms(decodeEntireFile(outCut).left, 2000, 20_000)
        assertTrue("Master EQ -12 dB mid cut must substantially attenuate 1000 Hz ($rmsCut vs $rmsFlat)", rmsCut < rmsFlat * 0.4)

        // Headroom soft limiter: two overlapping 0.9-amplitude in-phase tracks (sum = 1.8) stay <= 1.0f with zero NaN/Inf
        val arrHot = ArrangementState(
            bpm = 120,
            tracks = listOf(track("t1", 1), track("t2", 2)),
            clips = listOf(clip("c1", "t1", f1, 0.0, 500L), clip("c2", "t2", f2, 0.0, 500L))
        )
        val outHot = tempFolder.newFile("s17_hot.wav")
        val hotRes = exporter.exportToFile(arrHot, unityMixerConfig(masterVolume = 1.0f), MixerRoutingState(), setOf("t1", "t2"), ArrangementExportSettings(), outHot).getOrThrow()
        val decHot = decodeEntireFile(outHot)
        assertTrue("Limiter keeps output <= 1.0f", computePeak(decHot.left) <= 1.0f)
        assertTrue("Peak linear bounded <= 1.0f", hotRes.peakLinear <= 1.0f)
    }

    // =========================================================================
    // SCENARIOS 18–22: GENUINE WAV, FLAC & MP3 ENCODING + NAMING & COERCION
    // =========================================================================

    @Test
    fun `scenario 18 - genuine WAV 16-bit and 24-bit across 22_05 44_1 48 96 kHz stereo and mono`() {
        val src = createSineFixture("s18_src.wav", DxrExportAudioFormat.WAV, 48_000, DxrExportChannelLayout.STEREO, 0.5, 440.0, ampLeft = 0.5f)
        val arr = ArrangementState(bpm = 120, tracks = listOf(track("t1", 1)), clips = listOf(clip("c1", "t1", src, 0.0, 500L, sampleRate = 48_000)))

        val configs = listOf(
            Triple(22_050, 16, DxrExportChannelLayout.MONO),
            Triple(44_100, 16, DxrExportChannelLayout.STEREO),
            Triple(48_000, 24, DxrExportChannelLayout.STEREO),
            Triple(96_000, 24, DxrExportChannelLayout.STEREO)
        )
        for ((sr, bits, layout) in configs) {
            val out = tempFolder.newFile("s18_${sr}_${bits}_${layout.name}.wav")
            exporter.exportToFile(
                arr, unityMixerConfig(), MixerRoutingState(), setOf("t1"),
                ArrangementExportSettings(format = DxrExportAudioFormat.WAV, sampleRate = sr, bitDepth = bits, channelLayout = layout),
                out
            ).getOrThrow()

            val header = out.readBytes().copyOf(12)
            assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(header, 8, 4, Charsets.US_ASCII))

            val dec = decodeEntireFile(out)
            assertEquals(DxrAudioFormat.WAV, dec.format)
            assertEquals(sr, dec.sampleRate)
            assertEquals(layout.channelCount, dec.channels)
            assertEquals(bits, dec.bitDepth)
            assertEquals(sr / 2, dec.totalFrames)
            assertTrue("440 Hz present in WAV $sr/$bits", goertzelAmplitude(dec.left, sr, 440.0, sr / 20, sr / 2 - sr / 20) > 0.35)
        }
    }

    @Test
    fun `scenario 19 - genuine FLAC 16-bit and 24-bit round-trip lossless parity vs WAV via native dr_flac`() {
        val src = createSineFixture("s19_src.wav", DxrExportAudioFormat.WAV, 48_000, DxrExportChannelLayout.STEREO, 0.5, 440.0, 660.0, ampLeft = 0.5f, ampRight = 0.4f)
        val arr = ArrangementState(bpm = 120, tracks = listOf(track("t1", 1)), clips = listOf(clip("c1", "t1", src, 0.0, 500L, sampleRate = 48_000)))

        val configs = listOf(
            Triple(22_050, 16, DxrExportChannelLayout.MONO),
            Triple(44_100, 16, DxrExportChannelLayout.STEREO),
            Triple(48_000, 24, DxrExportChannelLayout.STEREO),
            Triple(96_000, 24, DxrExportChannelLayout.STEREO)
        )
        for ((sr, bits, layout) in configs) {
            val wavRef = tempFolder.newFile("s19_ref_${sr}_${bits}_${layout.name}.wav")
            val flacOut = tempFolder.newFile("s19_out_${sr}_${bits}_${layout.name}.flac")

            val wavSettings = ArrangementExportSettings(format = DxrExportAudioFormat.WAV, sampleRate = sr, bitDepth = bits, channelLayout = layout)
            val flacSettings = ArrangementExportSettings(format = DxrExportAudioFormat.FLAC, sampleRate = sr, bitDepth = bits, channelLayout = layout)

            exporter.exportToFile(arr, unityMixerConfig(), MixerRoutingState(), setOf("t1"), wavSettings, wavRef).getOrThrow()
            exporter.exportToFile(arr, unityMixerConfig(), MixerRoutingState(), setOf("t1"), flacSettings, flacOut).getOrThrow()

            // Genuine fLaC magic bytes (never renamed WAV)
            val magic = String(flacOut.readBytes().copyOf(4), Charsets.US_ASCII)
            assertEquals("fLaC", magic)
            assertTrue("FLAC should compress smaller than uncompressed WAV", flacOut.length() < wavRef.length())

            val decWav = decodeEntireFile(wavRef)
            val decFlac = decodeEntireFile(flacOut)
            assertEquals(DxrAudioFormat.FLAC, decFlac.format)
            assertEquals(sr, decFlac.sampleRate)
            assertEquals(layout.channelCount, decFlac.channels)
            assertEquals(bits, decFlac.bitDepth)
            assertEquals(decWav.totalFrames, decFlac.totalFrames)

            var maxDiff = 0f
            for (i in 0 until decFlac.totalFrames) {
                maxDiff = max(maxDiff, abs(decWav.left[i] - decFlac.left[i]))
                if (layout == DxrExportChannelLayout.STEREO) {
                    maxDiff = max(maxDiff, abs(decWav.right[i] - decFlac.right[i]))
                }
            }
            val tol = if (bits == 24) 1e-5f else 1e-4f
            assertTrue("FLAC $sr/$bits must be lossless vs WAV (maxDiff=$maxDiff)", maxDiff <= tol)
        }
    }

    @Test
    fun `scenario 20 - genuine MP3 128 192 256 320 kbps across 32 44_1 48 kHz stereo and mono decodes via dr_mp3`() {
        val src = createSineFixture("s20_src.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 1.0, 440.0, ampLeft = 0.5f)
        val arr = ArrangementState(bpm = 120, tracks = listOf(track("t1", 1)), clips = listOf(clip("c1", "t1", src, 0.0, 1000L)))

        val bitrateSizes = mutableMapOf<Int, Long>()
        val configs = listOf(
            Triple(44_100, 128, DxrExportChannelLayout.STEREO),
            Triple(44_100, 192, DxrExportChannelLayout.STEREO),
            Triple(44_100, 320, DxrExportChannelLayout.STEREO),
            Triple(48_000, 256, DxrExportChannelLayout.STEREO),
            Triple(32_000, 128, DxrExportChannelLayout.MONO)
        )
        for ((sr, kbps, layout) in configs) {
            val mp3Out = tempFolder.newFile("s20_${sr}_${kbps}_${layout.name}.mp3")
            exporter.exportToFile(
                arr, unityMixerConfig(), MixerRoutingState(), setOf("t1"),
                ArrangementExportSettings(format = DxrExportAudioFormat.MP3, sampleRate = sr, bitrateKbps = kbps, channelLayout = layout),
                mp3Out
            ).getOrThrow()

            val head = mp3Out.readBytes().copyOf(256)
            // MPEG-1 Layer III frame sync 0xFF 0xFB
            assertEquals(0xFF.toByte(), head[0])
            assertEquals(0xFB.toByte(), head[1])
            assertTrue("MP3 must embed Info gapless tag", String(head, Charsets.ISO_8859_1).contains("Info"))

            if (sr == 44_100 && layout == DxrExportChannelLayout.STEREO) {
                bitrateSizes[kbps] = mp3Out.length()
            }

            val dec = decodeEntireFile(mp3Out)
            assertEquals(DxrAudioFormat.MP3, dec.format)
            assertEquals(sr, dec.sampleRate)
            assertEquals(layout.channelCount, dec.channels)
            assertTrue(
                "MP3 decoded frame count should match within 64 frames (got=${dec.totalFrames}, exp=$sr)",
                abs(dec.totalFrames - sr) <= 64
            )
            val amp440 = goertzelAmplitude(dec.left, sr, 440.0, sr / 10, sr - sr / 10)
            assertTrue("MP3 $sr/$kbps must preserve 440 Hz tone (amp=$amp440)", amp440 > 0.35)
        }

        assertTrue(
            "Bitrate file size scaling 320 > 192 > 128 (${bitrateSizes[320]} > ${bitrateSizes[192]} > ${bitrateSizes[128]})",
            bitrateSizes[320]!! > bitrateSizes[192]!! && bitrateSizes[192]!! > bitrateSizes[128]!!
        )
    }

    @Test
    fun `scenario 21 - filename sanitization and extension normalization`() {
        assertEquals("Summer_Session_SelectedTracks_Export", ArrangementExportPlanner.defaultFileName("Summer Session!"))
        assertEquals("DXR_Project_SelectedTracks_Export", ArrangementExportPlanner.defaultFileName("   "))

        val s1 = ArrangementExportSettings(fileName = "My Mix: Final?.wav", format = DxrExportAudioFormat.FLAC)
        assertEquals("My_Mix_Final.flac", s1.fullFileName())

        val s2 = ArrangementExportSettings(fileName = "Vocals_Stems.MP3", format = DxrExportAudioFormat.WAV)
        assertEquals("Vocals_Stems.wav", s2.fullFileName())

        val s3 = ArrangementExportSettings(fileName = "   ", format = DxrExportAudioFormat.MP3)
        assertEquals("DXR_SelectedTracks_Export.mp3", s3.fullFileName())
    }

    @Test
    fun `scenario 22 - format sample rate coercion and invalid encoder spec rejection`() {
        val wav96 = ArrangementExportSettings(format = DxrExportAudioFormat.WAV, sampleRate = 96_000, bitDepth = 24)
        val mp3Coerced = wav96.normalizedForFormat(DxrExportAudioFormat.MP3)
        assertEquals(DxrExportAudioFormat.MP3, mp3Coerced.format)
        assertEquals(48_000, mp3Coerced.sampleRate)
        assertEquals(192, mp3Coerced.bitrateKbps)

        val badMp3Rate = DxrExportEncoderSpec(format = DxrExportAudioFormat.MP3, sampleRate = 96_000, bitrateKbps = 192)
        assertTrue(badMp3Rate.validate().isFailure)

        val badMp3Bitrate = DxrExportEncoderSpec(format = DxrExportAudioFormat.MP3, sampleRate = 44_100, bitrateKbps = 96)
        assertTrue(badMp3Bitrate.validate().isFailure)

        val badWavBitDepth = DxrExportEncoderSpec(format = DxrExportAudioFormat.WAV, sampleRate = 44_100, bitDepth = 8)
        assertTrue(badWavBitDepth.validate().isFailure)
    }

    // =========================================================================
    // SCENARIOS 23–27: CANCELLATION, 65s BENCHMARK, IMMUTABILITY, ISOLATION, CORRUPT URI
    // =========================================================================

    @Test
    fun `scenario 23 - mid-export cancellation aborts cleanly deletes partial file and preserves sources`() {
        val src = createSineFixture("s23_long.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 6.0, 440.0)
        val srcSize = src.length()
        val arr = ArrangementState(bpm = 120, tracks = listOf(track("t1", 1)), clips = listOf(clip("c1", "t1", src, 0.0, 6000L)))

        val cancelFlag = AtomicBoolean(false)
        val progressCalls = AtomicInteger(0)
        val outFile = tempFolder.newFile("s23_cancelled.flac")

        val res = exporter.exportToFile(
            arrangement = arr,
            mixerConfig = unityMixerConfig(),
            routingState = MixerRoutingState(),
            selectedTrackIds = setOf("t1"),
            settings = ArrangementExportSettings(format = DxrExportAudioFormat.FLAC, sampleRate = 44_100),
            outputFile = outFile,
            cancelFlag = cancelFlag,
            onProgress = { progress ->
                if (progressCalls.incrementAndGet() >= 2 || progress.framesRendered > 0L) {
                    cancelFlag.set(true)
                }
            }
        )

        assertTrue("Cancelled export must fail", res.isFailure)
        assertTrue("Exception must be CancellationException", res.exceptionOrNull() is CancellationException)
        assertFalse("Partial output file MUST be deleted on cancellation", outFile.exists())
        assertEquals("Source clip file must be untouched", srcSize, src.length())
    }

    @Test
    fun `scenario 24 - 65-second multi-track streaming export benchmark across WAV FLAC and MP3 stays memory bounded`() {
        val srcA = createSineFixture("s24_65s_a.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 65.0, 220.0, ampLeft = 0.30f)
        val srcB = createSineFixture("s24_65s_b.flac", DxrExportAudioFormat.FLAC, 44_100, DxrExportChannelLayout.STEREO, 65.0, 440.0, ampLeft = 0.30f)

        val arr = ArrangementState(
            bpm = 120,
            totalBars = 40,
            tracks = listOf(track("t1", 1), track("t2", 2)),
            clips = listOf(
                clip("c1", "t1", srcA, 0.0, 65_000L),
                clip("c2", "t2", srcB, 0.0, 65_000L)
            )
        )

        val formats = listOf(
            DxrExportAudioFormat.WAV,
            DxrExportAudioFormat.FLAC,
            DxrExportAudioFormat.MP3
        )
        for (fmt in formats) {
            val out = tempFolder.newFile("s24_65s.${fmt.extension}")
            val res = exporter.exportToFile(
                arrangement = arr,
                mixerConfig = unityMixerConfig(),
                routingState = MixerRoutingState(),
                selectedTrackIds = setOf("t1", "t2"),
                settings = ArrangementExportSettings(format = fmt, sampleRate = 44_100, bitDepth = 16, bitrateKbps = 192),
                outputFile = out
            ).getOrThrow()

            val realtimeFactor = 65_000.0 / max(1L, res.elapsedMs).toDouble()
            println(
                String.format(
                    Locale.US,
                    "[EXPORT_BENCHMARK] 65s 2-track -> %s: elapsed=%d ms (%.1fx realtime), size=%d bytes, frames=%d, peakNativeHeap=%d bytes",
                    fmt.displayName, res.elapsedMs, realtimeFactor, res.bytesWritten, res.framesRendered, res.peakNativeHeapBytes
                )
            )

            assertEquals(44_100L * 65L, res.framesRendered)
            assertTrue("Native heap must stay strictly bounded (< 2 MB), got ${res.peakNativeHeapBytes}", res.peakNativeHeapBytes < 2_000_000L)
            assertTrue("Output file must exist and be non-empty", out.isFile && out.length() > 10_000L)

            val info = DxrSharedAudioDecoder.inspectFile(out).getOrThrow()
            assertEquals(44_100, info.sampleRate)
            assertEquals(2, info.channels)
            assertTrue("Decoded duration must be ~65s (got ${info.durationMs} ms)", abs(info.durationMs - 65_000L) <= 250L)
        }
    }

    @Test
    fun `scenario 25 - export planning and rendering never mutate live ArrangementState AudioMixerConfig or MixerRoutingState`() {
        val f1 = createSineFixture("s25_t1.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 440.0)
        val arr = ArrangementState(
            bpm = 128,
            tracks = listOf(track("t1", 1, volume = 0.77f, pan = -0.25f, isMuted = false), track("t2", 2, isMuted = true)),
            clips = listOf(clip("c1", "t1", f1, 0.0, 500L, bpm = 128)),
            selectedTrackId = "t2"
        )
        val mixer = unityMixerConfig(masterVolume = 0.85f)
        val routing = MixerRoutingState(
            buses = listOf(MixerBusConfig("b1", "Drums", MixerBusType.SUB_BUS, volume = 0.9f)),
            auxSends = listOf(MixerAuxSend("s1", "t1", "b1", level = 0.5f))
        )

        val arrBefore = arr.copy()
        val mixerBefore = mixer.copy()
        val routingBefore = routing.copy()

        ArrangementExportPlanner.buildPlan(arr, mixer, routing, setOf("t1"), ArrangementExportSettings())
        exporter.exportToFile(arr, mixer, routing, setOf("t1"), ArrangementExportSettings(), tempFolder.newFile("s25.wav")).getOrThrow()

        assertEquals(arrBefore, arr)
        assertEquals(mixerBefore, mixer)
        assertEquals(routingBefore, routing)
    }

    @Test
    fun `scenario 26 - existing live ArrangementMixKernel playback remains completely independent and functional`() {
        val f1 = createSineFixture("s26_live.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 1.0, 440.0, ampLeft = 0.5f)
        val arr = ArrangementState(
            bpm = 120,
            tracks = listOf(track("t1", 1)),
            clips = listOf(clip("c1", "t1", f1, 0.0, 1000L))
        )

        // Start a live ArrangementMixKernel snapshot
        val liveKernel = ArrangementMixKernel(decoderOpener = fileDecoderOpener, outputSampleRate = 44_100)
        val liveSnap = ArrangementTimelineScheduler.buildSnapshot(arr, outputSampleRate = 44_100)
        liveKernel.serviceStreams(0L, liveSnap, seekEpoch = 1L)

        // Run an offline export concurrently/independently
        val outFile = tempFolder.newFile("s26_export.flac")
        val exportRes = exporter.exportToFile(
            arr, unityMixerConfig(), MixerRoutingState(), setOf("t1"),
            ArrangementExportSettings(format = DxrExportAudioFormat.FLAC),
            outFile
        )
        assertTrue(exportRes.isSuccess)

        // Live kernel still renders non-silent PCM undisturbed
        val liveLeft = FloatArray(1024)
        val liveRight = FloatArray(1024)
        val rendered = liveKernel.renderTrackPcm(
            trackId = "t1",
            transportFrame = 0L,
            frameCount = 1024,
            snapshot = liveSnap,
            seekEpoch = 1L,
            outLeft = liveLeft,
            outRight = liveRight
        )
        assertTrue("Live ArrangementMixKernel must still render active clips", rendered > 0)
        assertTrue("Live PCM must carry audio energy", computeRms(liveLeft) > 0.1)
        liveKernel.closeAllStreams()
    }

    @Test
    fun `scenario 27 - corrupt or missing clip on a selected track is handled safely without crashing`() {
        val goodFile = createSineFixture("s27_good.wav", DxrExportAudioFormat.WAV, 44_100, DxrExportChannelLayout.STEREO, 0.5, 440.0, ampLeft = 0.5f)
        val corruptFile = tempFolder.newFile("s27_corrupt.mp3").apply { writeBytes(ByteArray(128) { 0x42 }) }
        val missingFile = File(tempFolder.root, "s27_does_not_exist.flac")

        val arr = ArrangementState(
            bpm = 120,
            tracks = listOf(track("t1", 1), track("t2", 2)),
            clips = listOf(
                clip("c_good", "t1", goodFile, 0.0, 500L),
                clip("c_corrupt", "t2", corruptFile, 0.0, 500L),
                clip("c_missing", "t2", missingFile, 0.0, 500L)
            )
        )
        val outFile = tempFolder.newFile("s27_resilient.wav")
        val res = exporter.exportToFile(arr, unityMixerConfig(), MixerRoutingState(), setOf("t1", "t2"), ArrangementExportSettings(), outFile).getOrThrow()
        assertEquals(22_050L, res.framesRendered)
        val dec = decodeEntireFile(outFile)
        assertTrue("Good clip still renders cleanly despite corrupt/missing clip on t2", goertzelAmplitude(dec.left, 44_100, 440.0, 2000, 20_000) > 0.35)
    }
}
