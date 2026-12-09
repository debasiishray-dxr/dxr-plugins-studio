package studio.dxr.pluginstudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import studio.dxr.pluginstudio.arrangement.ArrangementMixKernel
import studio.dxr.pluginstudio.arrangement.ArrangementPlaybackState
import studio.dxr.pluginstudio.arrangement.ArrangementPlaybackStatus
import studio.dxr.pluginstudio.arrangement.ArrangementStateController
import studio.dxr.pluginstudio.arrangement.ArrangementTimelineScheduler
import studio.dxr.pluginstudio.arrangement.ClipStreamOpener
import studio.dxr.pluginstudio.audio.WavPlaybackState
import studio.dxr.pluginstudio.midi.MidiWorkspaceState
import studio.dxr.pluginstudio.model.ArrangementSnapMode
import studio.dxr.pluginstudio.model.AudioEngineState
import studio.dxr.pluginstudio.playback.PlaybackSource
import studio.dxr.pluginstudio.playback.StudioPlaybackHost
import studio.dxr.pluginstudio.viewmodel.InstrumentUiState
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Phase 3.4 Shared Multi-Clip Audio Playback Engine Verification Suite.
 *
 * Tests real WAV files written to disk streamed through [ArrangementMixKernel],
 * [ArrangementTimelineScheduler], and [StudioPlaybackHost.computePlaybackSessionState].
 */
class ArrangementPlaybackEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fileOpener = ClipStreamOpener { uriString ->
        val file = File(uriString)
        if (file.exists() && file.canRead()) FileInputStream(file) else null
    }

    @Test
    fun singleClip_silenceBeforeActiveInsideAndSilenceAfter() {
        val sampleRate = 44_100
        val clipFile = writeConstantPcm16Wav("single.wav", sampleRate, channels = 1, frames = 22_050, leftVal = 0.4f, rightVal = 0.4f)

        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val track = controller.state.value.tracks.first()
        // At 120 BPM, 1 beat = 0.5 s = 22,050 frames. Place 0.5 s clip at beat 1.0 (frames 22,050..44,100)
        controller.addClip(
            trackId = track.id,
            name = "Single",
            startBeat = 1.0,
            durationBeats = 1.0,
            durationMs = 500L,
            sourceUri = clipFile.absolutePath,
            sampleRate = sampleRate,
            channels = 1,
            bitDepth = 16
        )

        val snapshot = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sampleRate)
        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sampleRate, maxBlockSizeFrames = 512)
        val out = ShortArray(512 * 2)

        // Frame 0..512 (before clip start at 22,050): exact silence
        kernel.serviceStreams(0L, snapshot, seekEpoch = 1L)
        val beforeRes = kernel.renderBlock(0L, 512, snapshot, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(0, beforeRes.activeAudibleClipCount)
        assertEquals(0f, beforeRes.peakLevel, 0.0001f)
        assertTrue(out.all { it == 0.toShort() })

        // Seek right into clip at frame 22,050
        kernel.serviceStreams(22_050L, snapshot, seekEpoch = 2L)
        val insideRes = kernel.renderBlock(22_050L, 512, snapshot, seekEpoch = 2L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(1, insideRes.activeAudibleClipCount)
        assertEquals(0.4f, insideRes.peakLevel, 0.01f)
        // Mono upmix: L and R must match ~0.4 * 32767 = 13107
        assertNearInt(13_107, out[0].toInt(), 25)
        assertNearInt(13_107, out[1].toInt(), 25)

        // After clip end (frame 45,000): exact silence & stream cleaned up
        kernel.serviceStreams(45_000L, snapshot, seekEpoch = 3L)
        val afterRes = kernel.renderBlock(45_000L, 512, snapshot, seekEpoch = 3L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(0, afterRes.activeAudibleClipCount)
        assertTrue(out.all { it == 0.toShort() })
        assertEquals(0, kernel.openStreamCount)
        kernel.closeAllStreams()
    }

    @Test
    fun twoSequentialClipsWithGap_playsClip1ThenExactSilenceGapThenClip2() {
        val sr = 44_100
        val wav1 = writeConstantPcm16Wav("seq1.wav", sr, 1, frames = 22_050, leftVal = 0.3f, rightVal = 0.3f)
        val wav2 = writeConstantPcm16Wav("seq2.wav", sr, 1, frames = 22_050, leftVal = -0.5f, rightVal = -0.5f)

        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val track = controller.state.value.tracks.first()
        // Clip 1: beat 0..1 (frames 0..22,050)
        controller.addClip(track.id, "C1", startBeat = 0.0, durationBeats = 1.0, durationMs = 500L, sourceUri = wav1.absolutePath)
        // Gap: beat 1..2 (frames 22,050..44,100)
        // Clip 2: beat 2..3 (frames 44,100..66,150)
        controller.addClip(track.id, "C2", startBeat = 2.0, durationBeats = 1.0, durationMs = 500L, sourceUri = wav2.absolutePath)

        val snapshot = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sr)
        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sr, maxBlockSizeFrames = 512)
        val out = ShortArray(512 * 2)

        // Render continuously from frame 0 through 66,560 across clip 1, gap, and clip 2
        var sawClip1 = false
        var sawGapSilence = false
        var sawClip2Negative = false
        var frame = 0L
        while (frame < 66_560L) {
            kernel.serviceStreams(frame, snapshot, seekEpoch = 1L)
            val res = kernel.renderBlock(frame, 512, snapshot, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
            if (frame in 1024L..20_000L && out[0] > 9000) sawClip1 = true
            if (frame in 24_000L..42_000L && res.activeAudibleClipCount == 0 && out.all { it == 0.toShort() }) {
                sawGapSilence = true
            }
            if (frame in 45_000L..64_000L && out[0] < -15_000) sawClip2Negative = true
            frame += 512L
        }

        assertTrue("Expected positive PCM during clip 1", sawClip1)
        assertTrue("Expected exact silence during gap between sequential clips", sawGapSilence)
        assertTrue("Expected negative PCM during clip 2 after gap", sawClip2Negative)
        assertEquals("Expected zero underruns on sequential playback", 0L, kernel.underrunCount)
        kernel.closeAllStreams()
    }

    @Test
    fun overlappingTwoAndFourClips_sumsAccuratelyAndSoftLimitsWithoutWraparound() {
        val sr = 44_100
        val wavA = writeConstantPcm16Wav("ovA.wav", sr, 1, frames = 22_050, leftVal = 0.25f, rightVal = 0.25f)
        val wavB = writeConstantPcm16Wav("ovB.wav", sr, 1, frames = 22_050, leftVal = 0.30f, rightVal = 0.30f)

        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val tracks = controller.state.value.tracks
        controller.addClip(tracks[0].id, "A", startBeat = 0.0, durationBeats = 1.0, durationMs = 500L, sourceUri = wavA.absolutePath)
        controller.addClip(tracks[1].id, "B", startBeat = 0.0, durationBeats = 1.0, durationMs = 500L, sourceUri = wavB.absolutePath)

        val snap2 = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sr)
        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sr, maxBlockSizeFrames = 512)
        val out = ShortArray(512 * 2)

        kernel.serviceStreams(0L, snap2, seekEpoch = 1L)
        val res2 = kernel.renderBlock(0L, 512, snap2, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(2, res2.activeAudibleClipCount)
        // Inside linear zone (<= 0.85): 0.25 + 0.30 = 0.55 => ~18022
        assertNearInt((0.55f * 32767f).roundToInt(), out[0].toInt(), 40)
        assertNearInt((0.55f * 32767f).roundToInt(), out[1].toInt(), 40)

        // Now overlap 4 hot clips (each +0.90 -> raw sum +3.60!) and confirm soft-limiter prevents clipping wraparound
        val hotWav = writeConstantPcm16Wav("hot.wav", sr, 1, frames = 22_050, leftVal = 0.90f, rightVal = 0.90f)
        val hotCtrl = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        hotCtrl.setSnapMode(ArrangementSnapMode.NONE)
        hotCtrl.state.value.tracks.take(4).forEachIndexed { idx, t ->
            hotCtrl.addClip(t.id, "Hot $idx", startBeat = 0.0, durationBeats = 1.0, durationMs = 500L, sourceUri = hotWav.absolutePath)
        }
        val snap4 = ArrangementTimelineScheduler.buildSnapshot(hotCtrl.state.value, sr)
        kernel.serviceStreams(0L, snap4, seekEpoch = 2L)
        val res4 = kernel.renderBlock(0L, 512, snap4, seekEpoch = 2L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(4, res4.activeAudibleClipCount)
        assertTrue("Soft limiter must clamp peak strictly <= 1.0", res4.peakLevel <= 1.0f)
        assertTrue("All 4-clip summed samples must stay positive (no 16-bit wraparound)", out.all { it > 28_000 })
        kernel.closeAllStreams()
    }

    @Test
    fun seekingMidClipAndIntoEmptyRegion_alignsToExactSourceFrame() {
        val sr = 44_100
        // Linear ramp WAV: sample[i] = i / 44100.0 (from 0.0 to ~1.0 over 1 second)
        val rampFile = writeLinearRampPcm16Wav("ramp.wav", sr, frames = 44_100)

        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val track = controller.state.value.tracks.first()
        // Clip placed at beat 2.0 (1.0 s = frame 44,100), duration 1.0 s (frames 44,100..88,200)
        controller.addClip(track.id, "Ramp", startBeat = 2.0, durationBeats = 2.0, durationMs = 1000L, sourceUri = rampFile.absolutePath)

        val snapshot = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sr)
        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sr, maxBlockSizeFrames = 256)
        val out = ShortArray(256 * 2)

        // 1) Seek into empty region before clip (frame 10,000)
        kernel.serviceStreams(10_000L, snapshot, seekEpoch = 1L)
        val emptyRes = kernel.renderBlock(10_000L, 256, snapshot, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(0, emptyRes.activeAudibleClipCount)
        assertTrue(out.all { it == 0.toShort() })

        // 2) Seek directly into middle of clip (50% through clip = frame 44,100 + 22,050 = 66,150)
        val midFrame = 66_150L
        kernel.serviceStreams(midFrame, snapshot, seekEpoch = 2L)
        val midRes = kernel.renderBlock(midFrame, 256, snapshot, seekEpoch = 2L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(1, midRes.activeAudibleClipCount)
        // Expected ramp amplitude at source frame 22,050 is 0.50 -> ~16,383
        assertNearInt(16_383, out[0].toInt(), 60)

        // 3) Simulate pause at midFrame + 256 (close streams) and resume cleanly at exact preserved frame
        val pausedAtFrame = midFrame + 256L
        kernel.closeAllStreams()
        assertEquals(0, kernel.openStreamCount)

        kernel.serviceStreams(pausedAtFrame, snapshot, seekEpoch = 3L)
        val resumeRes = kernel.renderBlock(pausedAtFrame, 256, snapshot, seekEpoch = 3L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(1, resumeRes.activeAudibleClipCount)
        val expectedResume = (((22_050 + 256).toFloat() / 44_100f) * 32767f).roundToInt()
        assertNearInt(expectedResume, out[0].toInt(), 60)
        kernel.closeAllStreams()
    }

    @Test
    fun trackMuteSoloMultipleSolosAndMuteOverSoloPriority_produceExactAudioOutput() {
        val sr = 44_100
        val wav1 = writeConstantPcm16Wav("t1.wav", sr, 1, 22_050, 0.15f, 0.15f)
        val wav2 = writeConstantPcm16Wav("t2.wav", sr, 1, 22_050, 0.25f, 0.25f)
        val wav3 = writeConstantPcm16Wav("t3.wav", sr, 1, 22_050, 0.35f, 0.35f)

        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val t1 = controller.state.value.tracks[0]
        val t2 = controller.state.value.tracks[1]
        val t3 = controller.state.value.tracks[2]

        controller.addClip(t1.id, "T1", 0.0, 1.0, 500L, wav1.absolutePath)
        controller.addClip(t2.id, "T2", 0.0, 1.0, 500L, wav2.absolutePath)
        controller.addClip(t3.id, "T3", 0.0, 1.0, 500L, wav3.absolutePath)

        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sr, maxBlockSizeFrames = 256)
        val out = ShortArray(256 * 2)

        // All 3 audible: 0.15 + 0.25 + 0.35 = 0.75
        var snap = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sr, version = 1L)
        kernel.serviceStreams(0L, snap, seekEpoch = 1L)
        var res = kernel.renderBlock(0L, 256, snap, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(3, res.activeAudibleClipCount)
        assertNearInt((0.75f * 32767f).roundToInt(), out[0].toInt(), 60)

        // Mute Track 2 -> live atomic snapshot swap on next block: 0.15 + 0.35 = 0.50
        controller.toggleTrackMute(t2.id)
        snap = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sr, version = 2L)
        res = kernel.renderBlock(256L, 256, snap, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(2, res.activeAudibleClipCount)
        assertNearInt((0.50f * 32767f).roundToInt(), out[0].toInt(), 60)

        // Solo Track 1 & Track 3 simultaneously -> 0.15 + 0.35 = 0.50 (even if Track 2 is unmuted)
        controller.toggleTrackMute(t2.id) // unmute T2
        controller.toggleTrackSolo(t1.id)
        controller.toggleTrackSolo(t3.id)
        snap = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sr, version = 3L)
        res = kernel.renderBlock(512L, 256, snap, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(2, res.activeAudibleClipCount)
        assertNearInt((0.50f * 32767f).roundToInt(), out[0].toInt(), 60)

        // Mute-over-Solo priority: Mute Track 1 while Soloed -> ONLY Track 3 (0.35) plays!
        controller.toggleTrackMute(t1.id)
        snap = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sr, version = 4L)
        res = kernel.renderBlock(768L, 256, snap, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(1, res.activeAudibleClipCount)
        assertNearInt((0.35f * 32767f).roundToInt(), out[0].toInt(), 60)

        // Mute Track 3 too -> both soloed tracks muted -> exact 0 silence!
        controller.toggleTrackMute(t3.id)
        snap = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sr, version = 5L)
        res = kernel.renderBlock(1024L, 256, snap, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(0, res.activeAudibleClipCount)
        assertTrue(out.all { it == 0.toShort() })
        kernel.closeAllStreams()
    }

    @Test
    fun monoAndStereoClipsMixedTogether_preserveStereoSeparationAndMonoCenterImage() {
        val sr = 44_100
        // Mono clip: +0.20 on both L and R
        val monoFile = writeConstantPcm16Wav("mono.wav", sr, channels = 1, frames = 22_050, leftVal = 0.20f, rightVal = 0.20f)
        // Stereo clip: +0.40 on Left, -0.30 on Right
        val stereoFile = writeConstantPcm16Wav("stereo.wav", sr, channels = 2, frames = 22_050, leftVal = 0.40f, rightVal = -0.30f)

        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val tracks = controller.state.value.tracks
        controller.addClip(tracks[0].id, "Mono", 0.0, 1.0, 500L, monoFile.absolutePath, sr, 1, 16)
        controller.addClip(tracks[1].id, "Stereo", 0.0, 1.0, 500L, stereoFile.absolutePath, sr, 2, 16)

        val snap = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sr)
        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sr, maxBlockSizeFrames = 256)
        val out = ShortArray(256 * 2)

        kernel.serviceStreams(0L, snap, seekEpoch = 1L)
        kernel.renderBlock(0L, 256, snap, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)

        // Expected Left = 0.20 + 0.40 = +0.60 (~19,660), Expected Right = 0.20 - 0.30 = -0.10 (~ -3,277)
        assertNearInt((0.60f * 32767f).roundToInt(), out[0].toInt(), 50)
        assertNearInt((-0.10f * 32767f).roundToInt(), out[1].toInt(), 50)
        kernel.closeAllStreams()
    }

    @Test
    fun mixedSampleRates22k44k48k_resampleAccuratelyToShared44100Output() {
        val outputSr = 44_100
        // 440 Hz sine wave at 22,050 Hz (0.5 s) and 48,000 Hz (0.5 s)
        val wav22k = writeSinePcm16Wav("sine22k.wav", sampleRate = 22_050, freqHz = 440.0, durationSec = 0.5, amp = 0.5f)
        val wav48k = writeSinePcm16Wav("sine48k.wav", sampleRate = 48_000, freqHz = 440.0, durationSec = 0.5, amp = 0.5f)

        // Verify 22.05 kHz -> 44.1 kHz preserves 440 Hz pitch (~220 positive zero-crossings in 0.5 s)
        val zc22k = measurePositiveZeroCrossings(wav22k, outputSr, durationMs = 500L)
        assertNearInt(220, zc22k, 4, "22.05 kHz resampled to 44.1 kHz should preserve 440 Hz (~220 cycles / 0.5s)")

        // Verify 48 kHz -> 44.1 kHz preserves 440 Hz pitch (~220 positive zero-crossings in 0.5 s)
        val zc48k = measurePositiveZeroCrossings(wav48k, outputSr, durationMs = 500L)
        assertNearInt(220, zc48k, 4, "48 kHz resampled to 44.1 kHz should preserve 440 Hz (~220 cycles / 0.5s)")
    }

    @Test
    fun supportedBitDepths8_16_24_32PcmAnd32Float_decodeAccuratelyIntoSharedMix() {
        val sr = 44_100
        val wav8 = writeConstantWavCustomFormat("pcm8.wav", sr, audioFormat = 1, bitDepth = 8, frames = 2048, value = 0.5f)
        val wav24 = writeConstantWavCustomFormat("pcm24.wav", sr, audioFormat = 1, bitDepth = 24, frames = 2048, value = 0.5f)
        val wav32Int = writeConstantWavCustomFormat("pcm32.wav", sr, audioFormat = 1, bitDepth = 32, frames = 2048, value = 0.5f)
        val wav32Float = writeConstantWavCustomFormat("float32.wav", sr, audioFormat = 3, bitDepth = 32, frames = 2048, value = 0.5f)

        for (file in listOf(wav8, wav24, wav32Int, wav32Float)) {
            val ctrl = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
            ctrl.setSnapMode(ArrangementSnapMode.NONE)
            ctrl.addClip(ctrl.state.value.tracks.first().id, file.name, 0.0, 0.5, 46L, file.absolutePath)
            val snap = ArrangementTimelineScheduler.buildSnapshot(ctrl.state.value, sr)
            val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sr, maxBlockSizeFrames = 256)
            val out = ShortArray(256 * 2)
            kernel.serviceStreams(0L, snap, seekEpoch = 1L)
            kernel.renderBlock(0L, 256, snap, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
            assertNearInt(16_383, out[0].toInt(), 300, "Expected +0.5f decoded for ${file.name}")
            kernel.closeAllStreams()
        }
    }

    @Test
    fun liveClipMoveDeleteUnderrunAndLong64BarArrangement_remainSafeAndClean() {
        val sr = 44_100
        val wav = writeConstantPcm16Wav("long.wav", sr, 2, frames = 44_100, leftVal = 0.4f, rightVal = 0.4f)

        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setTotalBars(64) // 256 beats = 128 seconds at 120 BPM
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val track = controller.state.value.tracks.first()
        val clip = controller.addClip(track.id, "Movable", 0.0, 2.0, 1000L, wav.absolutePath)!!

        val snapInitial = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sr, version = 1L)
        assertEquals(128_000L, snapInitial.totalDurationMs)

        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sr, maxBlockSizeFrames = 512)
        val out = ShortArray(512 * 2)

        // Render without calling serviceStreams first -> must handle underrun gracefully (silence, no crash, counter increments)
        val underrunRes = kernel.renderBlock(0L, 512, snapInitial, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertTrue(underrunRes.underrunFrames > 0)
        assertEquals(1L, kernel.underrunCount)
        assertTrue(out.all { it == 0.toShort() })

        // Now service streams, confirm open, then delete clip mid-playback and verify stream closes cleanly
        kernel.serviceStreams(0L, snapInitial, seekEpoch = 1L)
        assertEquals(1, kernel.openStreamCount)

        controller.deleteClip(clip.id)
        val snapDeleted = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sr, version = 2L)
        kernel.serviceStreams(512L, snapDeleted, seekEpoch = 1L)
        assertEquals("Deleted clip stream must be closed and released immediately", 0, kernel.openStreamCount)

        val afterDelete = kernel.renderBlock(512L, 512, snapDeleted, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
        assertEquals(0, afterDelete.activeAudibleClipCount)
        assertTrue(out.all { it == 0.toShort() })
        kernel.closeAllStreams()
    }

    @Test
    fun studioPlaybackHost_mapsArrangementStateToSeekableBackgroundMediaSession() {
        val arrPlaying = ArrangementPlaybackState(
            status = ArrangementPlaybackStatus.PLAYING,
            positionMs = 4_250L,
            durationMs = 32_000L,
            positionBeat = 8.5,
            activeClipCount = 3,
            totalScheduledClips = 4
        )
        val flags = StudioPlaybackHost.HostControlFlags(
            lastActiveSource = PlaybackSource.ARRANGEMENT,
            isForegroundServiceRunning = true,
            backgroundPlaybackEnabled = true
        )

        val playingSession = StudioPlaybackHost.computePlaybackSessionState(
            wav = WavPlaybackState(),
            midi = MidiWorkspaceState(),
            engine = AudioEngineState(),
            inst = InstrumentUiState(),
            flags = flags,
            arrangement = arrPlaying,
            arrangementTitle = "DXR Arrangement",
            arrangementBpm = 128
        )

        assertEquals(PlaybackSource.ARRANGEMENT, playingSession.activeSource)
        assertTrue(playingSession.isPlaying)
        assertFalse(playingSession.isPaused)
        assertTrue(playingSession.isSessionActive)
        assertTrue(playingSession.isSeekable)
        assertEquals(4_250L, playingSession.positionMs)
        assertEquals(32_000L, playingSession.durationMs)
        assertTrue(playingSession.subtitle.contains("128 BPM"))

        // Verify paused Arrangement keeps MediaSession seekable and resumable
        val pausedSession = StudioPlaybackHost.computePlaybackSessionState(
            wav = WavPlaybackState(),
            midi = MidiWorkspaceState(),
            engine = AudioEngineState(),
            inst = InstrumentUiState(),
            flags = flags,
            arrangement = arrPlaying.copy(status = ArrangementPlaybackStatus.PAUSED),
            arrangementTitle = "DXR Arrangement",
            arrangementBpm = 128
        )
        assertEquals(PlaybackSource.ARRANGEMENT, pausedSession.activeSource)
        assertFalse(pausedSession.isPlaying)
        assertTrue(pausedSession.isPaused)
        assertTrue(pausedSession.isSeekable)
        assertEquals(4_250L, pausedSession.positionMs)
    }

    // --- Test WAV Synthesis Helpers ---

    private fun assertNearInt(expected: Int, actual: Int, tolerance: Int, message: String = "") {
        val diff = abs(expected - actual)
        assertTrue(
            "${if (message.isNotEmpty()) "$message: " else ""}expected $expected ± $tolerance but was $actual (diff=$diff)",
            diff <= tolerance
        )
    }

    private fun measurePositiveZeroCrossings(file: File, outputSr: Int, durationMs: Long): Int {
        val ctrl = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        ctrl.setSnapMode(ArrangementSnapMode.NONE)
        ctrl.addClip(ctrl.state.value.tracks.first().id, file.name, 0.0, 1.0, durationMs, file.absolutePath)
        val snap = ArrangementTimelineScheduler.buildSnapshot(ctrl.state.value, outputSr)
        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = outputSr, maxBlockSizeFrames = 512)
        val totalFrames = ArrangementTimelineScheduler.msToOutputFrames(durationMs, outputSr)
        val out = ShortArray(512 * 2)

        var prevL = 0
        var crossings = 0
        var frame = 0L
        while (frame < totalFrames) {
            kernel.serviceStreams(frame, snap, seekEpoch = 1L)
            val block = minOf(512L, totalFrames - frame).toInt()
            kernel.renderBlock(frame, block, snap, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = out)
            for (i in 0 until block) {
                val curL = out[i * 2].toInt()
                if (prevL <= 0 && curL > 0) crossings++
                prevL = curL
            }
            frame += block.toLong()
        }
        kernel.closeAllStreams()
        return crossings
    }

    private fun writeConstantPcm16Wav(
        fileName: String,
        sampleRate: Int,
        channels: Int,
        frames: Int,
        leftVal: Float,
        rightVal: Float
    ): File {
        val dataBytes = ByteArray(frames * channels * 2)
        val bb = ByteBuffer.wrap(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        val lShort = (leftVal.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
        val rShort = (rightVal.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
        for (i in 0 until frames) {
            bb.putShort(lShort)
            if (channels == 2) bb.putShort(rShort)
        }
        return writeWavFile(fileName, audioFormat = 1, channels = channels, sampleRate = sampleRate, bitDepth = 16, payload = dataBytes)
    }

    private fun writeLinearRampPcm16Wav(fileName: String, sampleRate: Int, frames: Int): File {
        val dataBytes = ByteArray(frames * 2)
        val bb = ByteBuffer.wrap(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val amp = i.toFloat() / frames.toFloat()
            bb.putShort((amp * 32767f).roundToInt().toShort())
        }
        return writeWavFile(fileName, audioFormat = 1, channels = 1, sampleRate = sampleRate, bitDepth = 16, payload = dataBytes)
    }

    private fun writeSinePcm16Wav(
        fileName: String,
        sampleRate: Int,
        freqHz: Double,
        durationSec: Double,
        amp: Float
    ): File {
        val frames = (sampleRate * durationSec).roundToInt()
        val dataBytes = ByteArray(frames * 2)
        val bb = ByteBuffer.wrap(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val s = sin(2.0 * PI * freqHz * i.toDouble() / sampleRate.toDouble()) * amp
            bb.putShort((s * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort())
        }
        return writeWavFile(fileName, audioFormat = 1, channels = 1, sampleRate = sampleRate, bitDepth = 16, payload = dataBytes)
    }

    private fun writeConstantWavCustomFormat(
        fileName: String,
        sampleRate: Int,
        audioFormat: Int,
        bitDepth: Int,
        frames: Int,
        value: Float
    ): File {
        val bytesPerSample = bitDepth / 8
        val payload = ByteArray(frames * bytesPerSample)
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            when {
                audioFormat == 3 && bitDepth == 32 -> bb.putFloat(value)
                bitDepth == 8 -> bb.put(((value * 128f).roundToInt() + 128).coerceIn(0, 255).toByte())
                bitDepth == 16 -> bb.putShort((value * 32767f).roundToInt().toShort())
                bitDepth == 24 -> {
                    val v = (value * 8388607f).roundToInt()
                    bb.put((v and 0xFF).toByte())
                    bb.put(((v ushr 8) and 0xFF).toByte())
                    bb.put(((v ushr 16) and 0xFF).toByte())
                }
                bitDepth == 32 -> bb.putInt((value.toDouble() * 2147483647.0).roundToInt())
            }
        }
        return writeWavFile(fileName, audioFormat, channels = 1, sampleRate = sampleRate, bitDepth = bitDepth, payload = payload)
    }

    private fun writeWavFile(
        fileName: String,
        audioFormat: Int,
        channels: Int,
        sampleRate: Int,
        bitDepth: Int,
        payload: ByteArray
    ): File {
        val blockAlign = channels * (bitDepth / 8)
        val byteRate = sampleRate * blockAlign
        val out = ByteArrayOutputStream()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + payload.size)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(audioFormat.toShort())
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort(blockAlign.toShort())
        header.putShort(bitDepth.toShort())
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(payload.size)
        out.write(header.array())
        out.write(payload)

        val file = tempFolder.newFile(fileName)
        file.writeBytes(out.toByteArray())
        return file
    }
}
