package studio.dxr.pluginstudio

import androidx.sqlite.db.SupportSQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import studio.dxr.pluginstudio.arrangement.ArrangementMixKernel
import studio.dxr.pluginstudio.arrangement.ArrangementStateController
import studio.dxr.pluginstudio.arrangement.ArrangementTimelineScheduler
import studio.dxr.pluginstudio.arrangement.ArrangementTrackPcmSource
import studio.dxr.pluginstudio.arrangement.ClipStreamOpener
import studio.dxr.pluginstudio.audio.AudioMixerConfig
import studio.dxr.pluginstudio.audio.BiquadFilterType
import studio.dxr.pluginstudio.audio.EqBandConfig
import studio.dxr.pluginstudio.audio.MidiSequenceAudioSnapshot
import studio.dxr.pluginstudio.audio.MidiSynthPcmSource
import studio.dxr.pluginstudio.audio.MixerChannelConfig
import studio.dxr.pluginstudio.audio.MixerSourceType
import studio.dxr.pluginstudio.audio.ParametricEqConfig
import studio.dxr.pluginstudio.audio.PcmAudioSource
import studio.dxr.pluginstudio.audio.UnifiedAudioMixer
import studio.dxr.pluginstudio.audio.UnifiedMasterConfig
import studio.dxr.pluginstudio.audio.UnifiedMixerChannel
import studio.dxr.pluginstudio.audio.UnifiedMixerSnapshot
import studio.dxr.pluginstudio.data.ProjectPersistenceMapper
import studio.dxr.pluginstudio.data.StudioDatabase
import studio.dxr.pluginstudio.model.AdsrParameters
import studio.dxr.pluginstudio.model.ArrangementSnapMode
import studio.dxr.pluginstudio.model.InstrumentEngineType
import studio.dxr.pluginstudio.model.MidiNoteEvent
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Phase 4.1 Unified Mixer & Real-Time Audio Engine Automated Verification Suite.
 *
 * Exercises real PCM signals (synthesized MIDI waveforms + real WAV files decoded through
 * [ArrangementMixKernel]) mixed through [UnifiedAudioMixer] into one shared stereo PCM output,
 * plus Room persistence round-tripping and explicit non-destructive [StudioDatabase.MIGRATION_3_4].
 */
class UnifiedMixerEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fileOpener = ClipStreamOpener { uriString ->
        val file = File(uriString)
        if (file.exists() && file.canRead()) FileInputStream(file) else null
    }

    private class ConstantPcmSource(
        override val channelId: String,
        private val left: Float,
        private val right: Float = left,
        override val sourceType: MixerSourceType = MixerSourceType.AUDIO_TRACK
    ) : PcmAudioSource {
        override fun renderPcmBlock(
            outLeft: FloatArray,
            outRight: FloatArray,
            frameCount: Int,
            sampleRate: Int,
            transportFrame: Long,
            isTransportPlaying: Boolean
        ): Int {
            for (i in 0 until frameCount) {
                outLeft[i] = left
                outRight[i] = right
            }
            return 1
        }
    }

    // -------------------------------------------------------------------------
    // 1. MIDI-only playback
    // -------------------------------------------------------------------------
    @Test
    fun test01_midiOnlyPlayback_synthesizesRealStereoPcmThroughUnifiedMixer() {
        val sr = 44_100
        val block = 512
        val midiSource = MidiSynthPcmSource(maxBlockSizeFrames = block).apply {
            setInstrument(
                engineType = InstrumentEngineType.ELECTRIC_PIANO,
                volume = 0.85f,
                pan = 0f,
                adsr = AdsrParameters(attackMs = 2f, decayMs = 200f, sustainLevel = 0.8f, releaseMs = 150f)
            )
            updateSequenceSnapshot(
                MidiSequenceAudioSnapshot(
                    notes = listOf(
                        MidiNoteEvent(id = "n1", midiNote = 60, startStep = 0, durationSteps = 4, velocity = 110)
                    ),
                    bpm = 120,
                    stepCount = 16,
                    isLooping = true,
                    metronomeEnabled = false
                )
            )
        }

        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block)
        val snapshot = UnifiedMixerSnapshot(
            channels = listOf(
                UnifiedMixerChannel(
                    id = UnifiedMixerSnapshot.CHANNEL_ID_MIDI,
                    name = "MIDI Instrument",
                    sourceType = MixerSourceType.MIDI_INSTRUMENT,
                    volume = 1.0f
                )
            ),
            master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
        )
        mixer.updateSnapshot(snapshot, sr)
        mixer.resetSmoothers()

        val outPcm = ShortArray(block * 2)
        val summary = mixer.mixBlock(
            sources = listOf(midiSource),
            frameCount = block,
            sampleRate = sr,
            transportFrame = 0L,
            isTransportPlaying = true,
            outPcm16Interleaved = outPcm
        )

        assertTrue("Expected active MIDI voice during playback", summary.activeSourceCount > 0)
        assertTrue("Expected non-zero mixed stereo peak from MIDI synth", summary.masterPeakLeft > 0.05f)
        assertTrue("Expected non-zero right channel peak from MIDI synth", summary.masterPeakRight > 0.05f)
        val maxAbsShort = outPcm.maxOf { abs(it.toInt()) }
        assertTrue("Expected audible PCM16 samples > 1000, got $maxAbsShort", maxAbsShort > 1000)
    }

    // -------------------------------------------------------------------------
    // 2. WAV-only playback
    // -------------------------------------------------------------------------
    @Test
    fun test02_wavOnlyPlayback_streamsRealWavThroughUnifiedMixer() {
        val sr = 44_100
        val block = 512
        val wavFile = writeConstantPcm16Wav("wav_only.wav", sr, channels = 2, frames = 22_050, leftVal = 0.35f, rightVal = 0.25f)

        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val track = controller.state.value.tracks.first()
        controller.addClip(
            trackId = track.id,
            name = "Stereo Pad",
            startBeat = 0.0,
            durationBeats = 1.0,
            durationMs = 500L,
            sourceUri = wavFile.absolutePath,
            sampleRate = sr,
            channels = 2,
            bitDepth = 16
        )

        val arrSnapshot = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sr)
        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sr, maxBlockSizeFrames = block)
        kernel.serviceStreams(0L, arrSnapshot, seekEpoch = 1L)

        val trackSource = ArrangementTrackPcmSource(
            channelId = track.id,
            kernelProvider = { kernel },
            snapshotProvider = { arrSnapshot },
            seekEpochProvider = { 1L }
        )

        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel(
                        id = track.id,
                        name = track.name,
                        sourceType = MixerSourceType.AUDIO_TRACK,
                        volume = 1.0f
                    )
                ),
                master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        mixer.resetSmoothers()

        val outPcm = ShortArray(block * 2)
        val summary = mixer.mixBlock(
            sources = listOf(trackSource),
            frameCount = block,
            sampleRate = sr,
            transportFrame = 0L,
            isTransportPlaying = true,
            outPcm16Interleaved = outPcm
        )

        assertEquals(1, summary.activeSourceCount)
        assertNearShort(0.35f, outPcm[100 * 2], tolerance = 35)
        assertNearShort(0.25f, outPcm[100 * 2 + 1], tolerance = 35)
        kernel.closeAllStreams()
    }

    // -------------------------------------------------------------------------
    // 3. Simultaneous MIDI + WAV playback in ONE shared stereo PCM buffer
    // -------------------------------------------------------------------------
    @Test
    fun test03_simultaneousMidiAndWavPlayback_mixesExactSampleWiseSumIntoSingleBuffer() {
        val sr = 44_100
        val block = 512
        val wavFile = writeConstantPcm16Wav("bass_stem.wav", sr, channels = 2, frames = 22_050, leftVal = 0.25f, rightVal = 0.25f)

        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val track = controller.state.value.tracks.first()
        controller.addClip(
            trackId = track.id,
            name = "Bass Stem",
            startBeat = 0.0,
            durationBeats = 1.0,
            durationMs = 500L,
            sourceUri = wavFile.absolutePath,
            sampleRate = sr,
            channels = 2,
            bitDepth = 16
        )
        val arrSnapshot = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sr)
        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sr, maxBlockSizeFrames = block)
        kernel.serviceStreams(0L, arrSnapshot, seekEpoch = 1L)
        val wavSource = ArrangementTrackPcmSource(track.id, { kernel }, { arrSnapshot }, { 1L })

        fun createFreshMidiSource() = MidiSynthPcmSource(maxBlockSizeFrames = block).apply {
            setInstrument(
                engineType = InstrumentEngineType.ANALOG_SUB_BASS,
                volume = 0.45f,
                pan = 0f,
                adsr = AdsrParameters(attackMs = 1f, decayMs = 200f, sustainLevel = 0.8f, releaseMs = 100f)
            )
            updateSequenceSnapshot(
                MidiSequenceAudioSnapshot(
                    notes = listOf(MidiNoteEvent("m1", midiNote = 57, startStep = 0, durationSteps = 4, velocity = 100)),
                    bpm = 120,
                    stepCount = 16,
                    isLooping = true,
                    metronomeEnabled = false
                )
            )
        }

        // Render reference MIDI-only float buffer
        val refMidi = createFreshMidiSource()
        val midiL = FloatArray(block)
        val midiR = FloatArray(block)
        refMidi.renderPcmBlock(midiL, midiR, block, sr, 0L, true)

        // Mix BOTH live MIDI synth + real WAV track simultaneously through ONE UnifiedAudioMixer
        val liveMidi = createFreshMidiSource()
        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel(UnifiedMixerSnapshot.CHANNEL_ID_MIDI, "MIDI", MixerSourceType.MIDI_INSTRUMENT, volume = 1.0f),
                    UnifiedMixerChannel(track.id, "Audio 1", MixerSourceType.AUDIO_TRACK, volume = 1.0f)
                ),
                master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        mixer.resetSmoothers()

        val outPcm = ShortArray(block * 2)
        mixer.mixBlock(
            sources = listOf(liveMidi, wavSource),
            frameCount = block,
            sampleRate = sr,
            transportFrame = 0L,
            isTransportPlaying = true,
            outPcm16Interleaved = outPcm
        )

        // Verify sample-by-sample that output == midi + wav (0.25f) across the whole block!
        var verifiedActiveSamples = 0
        for (i in 10 until block) {
            val expectedL = midiL[i] + 0.25f
            val expectedR = midiR[i] + 0.25f
            if (abs(midiL[i]) > 0.02f) verifiedActiveSamples++
            assertNearShort(expectedL, outPcm[i * 2], tolerance = 45)
            assertNearShort(expectedR, outPcm[i * 2 + 1], tolerance = 45)
        }
        assertTrue("Expected >100 active MIDI samples summed with WAV", verifiedActiveSamples > 100)
        kernel.closeAllStreams()
    }

    // -------------------------------------------------------------------------
    // 4. Multiple overlapping WAV clips (same track & multi-track + soft limiter)
    // -------------------------------------------------------------------------
    @Test
    fun test04_multipleOverlappingWavClips_sameTrackAndMultiTrackMixAndSoftLimit() {
        val sr = 44_100
        val block = 512
        val wavA = writeConstantPcm16Wav("clipA.wav", sr, 2, 22_050, leftVal = 0.22f, rightVal = 0.22f)
        val wavB = writeConstantPcm16Wav("clipB.wav", sr, 2, 22_050, leftVal = 0.18f, rightVal = 0.18f)
        val wavC = writeConstantPcm16Wav("clipC.wav", sr, 2, 22_050, leftVal = 0.25f, rightVal = 0.25f)

        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val t1 = controller.state.value.tracks[0]
        val t2 = controller.state.value.tracks[1]

        // Overlapping clips on Track 1 (0.22 + 0.18 = 0.40) + overlapping clip on Track 2 (0.25) -> Total = 0.65
        controller.addClip(t1.id, "Clip A", 0.0, 1.0, 500L, wavA.absolutePath, sr, 2, 16)
        controller.addClip(t1.id, "Clip B", 0.0, 1.0, 500L, wavB.absolutePath, sr, 2, 16)
        controller.addClip(t2.id, "Clip C", 0.0, 1.0, 500L, wavC.absolutePath, sr, 2, 16)

        val arrSnapshot = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sr)
        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sr, maxBlockSizeFrames = block)
        kernel.serviceStreams(0L, arrSnapshot, seekEpoch = 1L)

        val src1 = ArrangementTrackPcmSource(t1.id, { kernel }, { arrSnapshot }, { 1L })
        val src2 = ArrangementTrackPcmSource(t2.id, { kernel }, { arrSnapshot }, { 1L })

        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel(t1.id, t1.name, MixerSourceType.AUDIO_TRACK, volume = 1.0f),
                    UnifiedMixerChannel(t2.id, t2.name, MixerSourceType.AUDIO_TRACK, volume = 1.0f)
                ),
                master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        mixer.resetSmoothers()

        val outPcm = ShortArray(block * 2)
        val summary = mixer.mixBlock(listOf(src1, src2), block, sr, 0L, true, outPcm16Interleaved = outPcm)

        assertEquals(3, summary.activeSourceCount)
        assertNearShort(0.65f, outPcm[100 * 2], tolerance = 50)
        assertNearShort(0.65f, outPcm[100 * 2 + 1], tolerance = 50)

        // Push hot overlapping sum (+6 dB on both tracks -> >1.29) and confirm soft limiter prevents wraparound
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel(t1.id, t1.name, MixerSourceType.AUDIO_TRACK, volume = 1.0f, gainDb = 6f),
                    UnifiedMixerChannel(t2.id, t2.name, MixerSourceType.AUDIO_TRACK, volume = 1.0f, gainDb = 6f)
                ),
                master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        mixer.resetSmoothers()
        val hotOut = ShortArray(block * 2)
        mixer.mixBlock(listOf(src1, src2), block, sr, block.toLong(), true, outPcm16Interleaved = hotOut)
        assertTrue("Expected soft-limited positive sample > 28000, got ${hotOut[200]}", hotOut[200].toInt() in 28_000..32_767)
        kernel.closeAllStreams()
    }

    // -------------------------------------------------------------------------
    // 5. Gain processing (linear fader, dB trim, AND click-free exponential ramping)
    // -------------------------------------------------------------------------
    @Test
    fun test05_gainProcessing_linearFaderTrimDbAndSmoothClickFreeRamping() {
        val sr = 44_100
        val block = 512
        val src = ConstantPcmSource("trk_1", 0.5f)
        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block)

        // Linear fader 0.5 + trim -6.02 dB (~0.5) => effective gain ~0.25 => output 0.5 * 0.25 = 0.125
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel("trk_1", "Audio 1", MixerSourceType.AUDIO_TRACK, volume = 0.5f, gainDb = -6.0206f)
                ),
                master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        mixer.resetSmoothers()

        val out1 = ShortArray(block * 2)
        mixer.mixBlock(listOf(src), block, sr, 0L, true, outPcm16Interleaved = out1)
        assertNearShort(0.125f, out1[256 * 2], tolerance = 30)

        // Jump fader live from 0.5 -> 1.0 (gainDb -> 0 dB) WITHOUT calling resetSmoothers():
        // verify smooth monotonic ramp with no single-sample step discontinuity ("click")!
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel("trk_1", "Audio 1", MixerSourceType.AUDIO_TRACK, volume = 1.0f, gainDb = 0f)
                ),
                master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        val outRamp = ShortArray(block * 2)
        mixer.mixBlock(listOf(src), block, sr, block.toLong(), true, outPcm16Interleaved = outRamp)

        val firstSample = outRamp[0].toInt()
        val lastSample = outRamp[(block - 1) * 2].toInt()
        assertTrue("Expected ramp to start near previous level (~4100), got $firstSample", firstSample < 5_000)
        assertTrue("Expected ramp to climb toward 0.5 (~16383), got $lastSample", lastSample > 14_000)

        var maxStepDelta = 0
        for (i in 1 until block) {
            val prev = outRamp[(i - 1) * 2].toInt()
            val curr = outRamp[i * 2].toInt()
            assertTrue("Expected smooth monotonic climb at sample $i ($prev -> $curr)", curr >= prev)
            maxStepDelta = max(maxStepDelta, curr - prev)
        }
        assertTrue("Max single-sample delta should be smooth (< 200), got $maxStepDelta", maxStepDelta < 200)
    }

    // -------------------------------------------------------------------------
    // 6. Stereo panning (hard left, center, hard right, mid pan)
    // -------------------------------------------------------------------------
    @Test
    fun test06_stereoPanning_hardLeftCenterHardRightAndMidPan() {
        val sr = 44_100
        val block = 128
        val src = ConstantPcmSource("trk_pan", 0.5f, 0.5f)
        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block)
        val out = ShortArray(block * 2)

        fun renderWithPan(pan: Float): Pair<Int, Int> {
            mixer.updateSnapshot(
                UnifiedMixerSnapshot(
                    channels = listOf(
                        UnifiedMixerChannel("trk_pan", "Pan Test", MixerSourceType.AUDIO_TRACK, volume = 1.0f, pan = pan)
                    ),
                    master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
                ),
                sr
            )
            mixer.resetSmoothers()
            mixer.mixBlock(listOf(src), block, sr, 0L, true, outPcm16Interleaved = out)
            return out[64 * 2].toInt() to out[64 * 2 + 1].toInt()
        }

        // Center (0.0): L == R == 0.5
        val (cL, cR) = renderWithPan(0f)
        assertNearShort(0.5f, cL.toShort(), 30)
        assertNearShort(0.5f, cR.toShort(), 30)

        // Hard Left (-1.0): L == 0.5, R == 0.0
        val (lL, lR) = renderWithPan(-1.0f)
        assertNearShort(0.5f, lL.toShort(), 30)
        assertEquals(0, lR)

        // Hard Right (+1.0): L == 0.0, R == 0.5
        val (rL, rR) = renderWithPan(1.0f)
        assertEquals(0, rL)
        assertNearShort(0.5f, rR.toShort(), 30)

        // Half Right (+0.5): L == 0.25, R == 0.5
        val (mL, mR) = renderWithPan(0.5f)
        assertNearShort(0.25f, mL.toShort(), 30)
        assertNearShort(0.5f, mR.toShort(), 30)
    }

    // -------------------------------------------------------------------------
    // 7. Mute & Solo behavior (mute, solo, mute overrides solo, live toggle)
    // -------------------------------------------------------------------------
    @Test
    fun test07_muteAndSoloBehavior_isolatesAndMuteOverridesSoloAndLiveMidStreamToggle() {
        val sr = 44_100
        val block = 256
        val srcA = ConstantPcmSource("ch_a", 0.20f, sourceType = MixerSourceType.MIDI_INSTRUMENT)
        val srcB = ConstantPcmSource("ch_b", 0.30f, sourceType = MixerSourceType.AUDIO_TRACK)
        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block)
        val out = ShortArray(block * 2)

        // Both audible -> 0.20 + 0.30 = 0.50
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel("ch_a", "A", MixerSourceType.MIDI_INSTRUMENT),
                    UnifiedMixerChannel("ch_b", "B", MixerSourceType.AUDIO_TRACK)
                ),
                master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        mixer.resetSmoothers()
        mixer.mixBlock(listOf(srcA, srcB), block, sr, 0L, true, outPcm16Interleaved = out)
        assertNearShort(0.50f, out[128 * 2], 35)

        // Mute A -> only B (0.30)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel("ch_a", "A", MixerSourceType.MIDI_INSTRUMENT, muted = true),
                    UnifiedMixerChannel("ch_b", "B", MixerSourceType.AUDIO_TRACK)
                ),
                master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        mixer.resetSmoothers()
        mixer.mixBlock(listOf(srcA, srcB), block, sr, block.toLong(), true, outPcm16Interleaved = out)
        assertNearShort(0.30f, out[128 * 2], 35)

        // Solo A -> only A (0.20)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel("ch_a", "A", MixerSourceType.MIDI_INSTRUMENT, soloed = true),
                    UnifiedMixerChannel("ch_b", "B", MixerSourceType.AUDIO_TRACK)
                ),
                master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        mixer.resetSmoothers()
        mixer.mixBlock(listOf(srcA, srcB), block, sr, block * 2L, true, outPcm16Interleaved = out)
        assertNearShort(0.20f, out[128 * 2], 35)

        // Mute overrides Solo on same channel: A muted + soloed -> complete silence
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel("ch_a", "A", MixerSourceType.MIDI_INSTRUMENT, muted = true, soloed = true),
                    UnifiedMixerChannel("ch_b", "B", MixerSourceType.AUDIO_TRACK)
                ),
                master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        mixer.resetSmoothers()
        mixer.mixBlock(listOf(srcA, srcB), block, sr, block * 3L, true, outPcm16Interleaved = out)
        assertTrue("Expected total silence when only soloed channel is muted", out.all { it == 0.toShort() })
    }

    // -------------------------------------------------------------------------
    // 8. Multiple simultaneous solo channels
    // -------------------------------------------------------------------------
    @Test
    fun test08_multipleSimultaneousSoloChannels_playsAllSoloedChannelsAndSilencesOthers() {
        val sr = 44_100
        val block = 256
        val srcMidi = ConstantPcmSource(UnifiedMixerSnapshot.CHANNEL_ID_MIDI, 0.15f, sourceType = MixerSourceType.MIDI_INSTRUMENT)
        val srcTrack1 = ConstantPcmSource("trk_1", 0.25f)
        val srcTrack2 = ConstantPcmSource("trk_2", 0.40f)

        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel(UnifiedMixerSnapshot.CHANNEL_ID_MIDI, "MIDI", MixerSourceType.MIDI_INSTRUMENT, soloed = true),
                    UnifiedMixerChannel("trk_1", "Track 1", MixerSourceType.AUDIO_TRACK, soloed = true),
                    UnifiedMixerChannel("trk_2", "Track 2", MixerSourceType.AUDIO_TRACK, soloed = false)
                ),
                master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        mixer.resetSmoothers()

        val out = ShortArray(block * 2)
        mixer.mixBlock(listOf(srcMidi, srcTrack1, srcTrack2), block, sr, 0L, true, outPcm16Interleaved = out)

        // MIDI (0.15) + Track 1 (0.25) = 0.40; Track 2 (0.40) MUST be silenced
        assertNearShort(0.40f, out[128 * 2], tolerance = 35)
        val meters = mixer.drainMeterSnapshot()
        assertTrue(meters.channelMeters[UnifiedMixerSnapshot.CHANNEL_ID_MIDI]!!.isAudible)
        assertTrue(meters.channelMeters["trk_1"]!!.isAudible)
        assertFalse(meters.channelMeters["trk_2"]!!.isAudible)
        assertEquals(0f, meters.channelMeters["trk_2"]!!.peakMax, 0.0001f)
    }

    // -------------------------------------------------------------------------
    // 9. Master volume, master mute & clipping latch
    // -------------------------------------------------------------------------
    @Test
    fun test09_masterVolumeGainMuteAndClippingLatchDetection() {
        val sr = 44_100
        val block = 256
        val src = ConstantPcmSource("trk_1", 0.60f)
        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block)
        val out = ShortArray(block * 2)

        // Master volume = 0.5 -> 0.60 * 0.5 = 0.30
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(UnifiedMixerChannel("trk_1", "Track 1", MixerSourceType.AUDIO_TRACK)),
                master = UnifiedMasterConfig(volume = 0.5f, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        mixer.resetSmoothers()
        mixer.mixBlock(listOf(src), block, sr, 0L, true, outPcm16Interleaved = out)
        assertNearShort(0.30f, out[128 * 2], 35)
        mixer.drainMeterSnapshot()

        // Master mute -> exact silence on output while pre-FX input meter still reads 0.60
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(UnifiedMixerChannel("trk_1", "Track 1", MixerSourceType.AUDIO_TRACK)),
                master = UnifiedMasterConfig(volume = 0.5f, muted = true, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        mixer.resetSmoothers()
        mixer.mixBlock(listOf(src), block, sr, block.toLong(), true, outPcm16Interleaved = out)
        assertTrue("Expected total silence when master muted", out.all { it == 0.toShort() })
        val mutedMeters = mixer.drainMeterSnapshot()
        assertTrue("Pre-FX input bus meter should still show signal", mutedMeters.masterMeters.inputPeakLeft > 0.55f)
        assertEquals(0f, mutedMeters.masterMeters.outputPeakLeft, 0.0001f)

        // Push master gain +12 dB -> triggers latching clip indicator
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(UnifiedMixerChannel("trk_1", "Track 1", MixerSourceType.AUDIO_TRACK)),
                master = UnifiedMasterConfig(volume = 1.0f, gainDb = 12f, muted = false, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        mixer.resetSmoothers()
        mixer.mixBlock(listOf(src), block, sr, block * 2L, true, outPcm16Interleaved = out)
        val clippedMeters = mixer.drainMeterSnapshot()
        assertTrue("Expected clipLatchedLeft", clippedMeters.masterMeters.clipLatchedLeft)
        assertTrue("Expected clipCount > 0", clippedMeters.masterMeters.clipCount > 0)

        mixer.resetClipIndicators()
        val afterReset = mixer.drainMeterSnapshot()
        assertFalse("Expected clipLatchedLeft cleared after reset", afterReset.masterMeters.clipLatchedLeft)
        assertEquals(0, afterReset.masterMeters.clipCount)
    }

    // -------------------------------------------------------------------------
    // 10. Transport synchronization (MIDI note & WAV clip start align to exact frame)
    // -------------------------------------------------------------------------
    @Test
    fun test10_transportSynchronization_midiNoteAndWavClipStartAlignToExactSampleFrame() {
        val sr = 44_100
        val bpm = 120
        // At 120 BPM: 1 beat = 0.5 s = 22,050 frames. Step 4 (beat 1.0) starts at EXACT frame 22,050.
        val expectedBeat1Frame = 22_050L
        val block = 512

        val wavFile = writeConstantPcm16Wav("beat1.wav", sr, 2, 22_050, leftVal = 0.30f, rightVal = 0.30f)
        val controller = ArrangementStateController(initialBpm = bpm, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val track = controller.state.value.tracks.first()
        controller.addClip(track.id, "Beat 1 Hit", 1.0, 1.0, 500L, wavFile.absolutePath, sr, 2, 16)

        val arrSnapshot = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sr)
        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sr, maxBlockSizeFrames = block)
        val wavSource = ArrangementTrackPcmSource(track.id, { kernel }, { arrSnapshot }, { 1L })

        val midiSource = MidiSynthPcmSource(maxBlockSizeFrames = block).apply {
            setInstrument(
                engineType = InstrumentEngineType.PULSE_PLUCK,
                volume = 0.8f,
                pan = 0f,
                adsr = AdsrParameters(attackMs = 1f, decayMs = 150f, sustainLevel = 0.7f, releaseMs = 80f)
            )
            updateSequenceSnapshot(
                MidiSequenceAudioSnapshot(
                    notes = listOf(MidiNoteEvent("sync_n1", midiNote = 64, startStep = 4, durationSteps = 4, velocity = 120)),
                    bpm = bpm,
                    stepCount = 16,
                    isLooping = true,
                    metronomeEnabled = false
                )
            )
        }

        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel(UnifiedMixerSnapshot.CHANNEL_ID_MIDI, "MIDI", MixerSourceType.MIDI_INSTRUMENT),
                    UnifiedMixerChannel(track.id, track.name, MixerSourceType.AUDIO_TRACK)
                ),
                master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        mixer.resetSmoothers()

        // Before beat 1 (frame 0..512): BOTH MIDI & WAV must be silent
        kernel.serviceStreams(0L, arrSnapshot, seekEpoch = 1L)
        val outBefore = ShortArray(block * 2)
        val resBefore = mixer.mixBlock(listOf(midiSource, wavSource), block, sr, 0L, true, outPcm16Interleaved = outBefore)
        assertEquals(0, resBefore.activeSourceCount)
        assertTrue("Both MIDI and WAV must be silent before beat 1", outBefore.all { it == 0.toShort() })

        // Right at beat 1 (frame 22,050..22,562): BOTH MIDI note (step 4) and WAV clip (beat 1.0) trigger together!
        kernel.serviceStreams(expectedBeat1Frame, arrSnapshot, seekEpoch = 1L)
        val outAtBeat1 = ShortArray(block * 2)
        val resAtBeat1 = mixer.mixBlock(listOf(midiSource, wavSource), block, sr, expectedBeat1Frame, true, outPcm16Interleaved = outAtBeat1)
        assertTrue("Expected BOTH MIDI and WAV voices active at beat 1 (>= 2)", resAtBeat1.activeSourceCount >= 2)
        val meters = mixer.drainMeterSnapshot()
        assertTrue("Expected MIDI meter active at beat 1", meters.channelMeters[UnifiedMixerSnapshot.CHANNEL_ID_MIDI]!!.peakMax > 0.05f)
        assertTrue("Expected WAV track meter active at beat 1", meters.channelMeters[track.id]!!.peakMax > 0.25f)
        kernel.closeAllStreams()
    }

    // -------------------------------------------------------------------------
    // 11. Seeking while multiple sources are active
    // -------------------------------------------------------------------------
    @Test
    fun test11_seekingWhileMultipleSourcesActive_releasesOldMidiVoicesAndStartsExactMidClipFrame() {
        val sr = 44_100
        val bpm = 120
        val block = 512
        // WAV whose first half (0..22,050) is 0.20f and second half (22,050..44,100) is 0.60f
        val wavFile = writeTwoStagePcm16Wav("two_stage.wav", sr, firstFrames = 22_050, firstVal = 0.20f, secondFrames = 22_050, secondVal = 0.60f)

        val controller = ArrangementStateController(initialBpm = bpm, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val track = controller.state.value.tracks.first()
        controller.addClip(track.id, "Two Stage", 0.0, 2.0, 1000L, wavFile.absolutePath, sr, 2, 16)

        val arrSnapshot = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sr)
        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sr, maxBlockSizeFrames = block)
        var seekEpoch = 1L
        val wavSource = ArrangementTrackPcmSource(track.id, { kernel }, { arrSnapshot }, { seekEpoch })

        val midiSource = MidiSynthPcmSource(maxBlockSizeFrames = block).apply {
            setInstrument(
                engineType = InstrumentEngineType.ELECTRIC_PIANO,
                volume = 0.5f,
                pan = 0f,
                adsr = AdsrParameters(attackMs = 1f, decayMs = 100f, sustainLevel = 0.8f, releaseMs = 10f)
            )
            updateSequenceSnapshot(
                MidiSequenceAudioSnapshot(
                    notes = listOf(
                        MidiNoteEvent("early_note", midiNote = 60, startStep = 0, durationSteps = 4, velocity = 110)
                    ),
                    bpm = bpm,
                    stepCount = 16,
                    isLooping = false,
                    metronomeEnabled = false
                )
            )
        }

        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel(UnifiedMixerSnapshot.CHANNEL_ID_MIDI, "MIDI", MixerSourceType.MIDI_INSTRUMENT),
                    UnifiedMixerChannel(track.id, track.name, MixerSourceType.AUDIO_TRACK)
                ),
                master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        mixer.resetSmoothers()

        // Start playback at frame 0: MIDI step 0 note active + WAV stage 1 (0.20)
        kernel.serviceStreams(0L, arrSnapshot, seekEpoch)
        val outStart = ShortArray(block * 2)
        mixer.mixBlock(listOf(midiSource, wavSource), block, sr, 0L, true, outPcm16Interleaved = outStart)
        assertTrue(midiSource.activeVoiceCount > 0)

        // Seek to beat 1.0 (frame 22,050): past the MIDI note's end (step 4) and into WAV stage 2 (0.60)!
        seekEpoch++
        midiSource.notifyTransportSeekOrStop()
        kernel.serviceStreams(22_050L, arrSnapshot, seekEpoch)

        // Render two blocks after seek so the 10ms MIDI release finishes cleanly and WAV plays exact stage 2 (0.60)
        val outAfterSeek1 = ShortArray(block * 2)
        val outAfterSeek2 = ShortArray(block * 2)
        mixer.mixBlock(listOf(midiSource, wavSource), block, sr, 22_050L, true, outPcm16Interleaved = outAfterSeek1)
        mixer.mixBlock(listOf(midiSource, wavSource), block, sr, 22_050L + block, true, outPcm16Interleaved = outAfterSeek2)

        assertEquals("Old MIDI note must not stay stuck after seek", 0, midiSource.activeVoiceCount)
        assertNearShort(0.60f, outAfterSeek2[256 * 2], tolerance = 45)
        kernel.closeAllStreams()
    }

    // -------------------------------------------------------------------------
    // 12. Room persistence & explicit non-destructive MIGRATION_3_4
    // -------------------------------------------------------------------------
    @Test
    fun test12_roomPersistenceAndExplicitMigration3To4_roundTripsTrackAndProjectMixerSettings() {
        // 12A: Verify explicit MIGRATION_3_4 SQL statements via pure-JVM SupportSQLiteDatabase proxy
        val executedSql = mutableListOf<String>()
        val dbProxy = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java)
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executedSql.add(args[0].toString())
            }
            null
        } as SupportSQLiteDatabase

        assertEquals(3, StudioDatabase.MIGRATION_3_4.startVersion)
        assertEquals(4, StudioDatabase.MIGRATION_3_4.endVersion)
        StudioDatabase.MIGRATION_3_4.migrate(dbProxy)

        assertTrue(
            "MIGRATION_3_4 must non-destructively add gainDb column to audio_tracks",
            executedSql.any { it.contains("ALTER TABLE audio_tracks ADD COLUMN gainDb", ignoreCase = true) }
        )
        assertTrue(
            "MIGRATION_3_4 must create project_mixer_settings table with CASCADE foreign key",
            executedSql.any {
                it.contains("CREATE TABLE IF NOT EXISTS `project_mixer_settings`") &&
                    it.contains("ON DELETE CASCADE")
            }
        )
        assertTrue(
            "MIGRATION_3_4 must NEVER drop existing user tables",
            executedSql.none { it.contains("DROP TABLE", ignoreCase = true) }
        )

        // 12B: Verify full round-trip of track mixer settings + project mixer settings through ProjectPersistenceMapper
        val controller = ArrangementStateController(initialBpm = 126, seedStarterLayout = false)
        controller.setProjectIdentity("proj_mix_41", "Unified Mix Session", 1000L, 2000L)
        val t1 = controller.state.value.tracks[0]
        val t2 = controller.state.value.tracks[1]
        controller.setTrackVolume(t1.id, 0.64f)
        controller.setTrackGainDb(t1.id, -3.5f)
        controller.setTrackPan(t1.id, -0.45f)
        controller.toggleTrackSolo(t1.id)
        controller.setTrackVolume(t2.id, 0.82f)
        controller.setTrackGainDb(t2.id, 4.2f)
        controller.setTrackPan(t2.id, 0.70f)
        controller.toggleTrackMute(t2.id)

        val customMixer = AudioMixerConfig(
            instrumentChannel = MixerChannelConfig("inst_bus", "Instrument", volume = 0.77f, gainDb = 2.5f, balance = -0.3f, muted = false, soloed = true),
            metronomeChannel = MixerChannelConfig("metro_bus", "Metronome", volume = 0.55f, gainDb = -4.0f, balance = 0.25f, muted = true, soloed = false),
            masterVolume = 0.91f,
            masterGainDb = 1.5f,
            masterBalance = -0.1f,
            masterMuted = false,
            eq = ParametricEqConfig(
                enabled = true,
                lowBand = EqBandConfig(BiquadFilterType.LOW_SHELF, frequencyHz = 140f, gainDb = 3.0f, q = 0.707f),
                midBand = EqBandConfig(BiquadFilterType.PEAKING, frequencyHz = 1450f, gainDb = -2.5f, q = 1.8f),
                highBand = EqBandConfig(BiquadFilterType.HIGH_SHELF, frequencyHz = 9200f, gainDb = 4.0f, q = 0.707f)
            )
        )

        val bundle = ProjectPersistenceMapper.toEntities(
            state = controller.state.value,
            sampleRate = 48_000,
            nowMs = 3000L,
            mixerConfig = customMixer
        )
        assertNotNull("Expected ProjectMixerSettingsEntity to be persisted", bundle.mixerSettings)

        val restoredArrangement = ProjectPersistenceMapper.toArrangementState(bundle)
        val restoredT1 = restoredArrangement.tracks.first { it.id == t1.id }
        val restoredT2 = restoredArrangement.tracks.first { it.id == t2.id }

        assertEquals(0.64f, restoredT1.volume, 0.0001f)
        assertEquals(-3.5f, restoredT1.gainDb, 0.0001f)
        assertEquals(-0.45f, restoredT1.pan, 0.0001f)
        assertTrue(restoredT1.isSoloed)
        assertFalse(restoredT1.isMuted)

        assertEquals(0.82f, restoredT2.volume, 0.0001f)
        assertEquals(4.2f, restoredT2.gainDb, 0.0001f)
        assertEquals(0.70f, restoredT2.pan, 0.0001f)
        assertTrue(restoredT2.isMuted)

        val restoredMixer = ProjectPersistenceMapper.toMixerConfig(bundle.mixerSettings)
        assertEquals(0.77f, restoredMixer.instrumentChannel.volume, 0.0001f)
        assertEquals(2.5f, restoredMixer.instrumentChannel.gainDb, 0.0001f)
        assertEquals(-0.3f, restoredMixer.instrumentChannel.balance, 0.0001f)
        assertTrue(restoredMixer.instrumentChannel.soloed)
        assertEquals(0.55f, restoredMixer.metronomeChannel.volume, 0.0001f)
        assertTrue(restoredMixer.metronomeChannel.muted)
        assertEquals(0.91f, restoredMixer.masterVolume, 0.0001f)
        assertEquals(1.5f, restoredMixer.masterGainDb, 0.0001f)
        assertEquals(-0.1f, restoredMixer.masterBalance, 0.0001f)
        assertEquals(140f, restoredMixer.eq.lowBand.frequencyHz, 0.01f)
        assertEquals(3.0f, restoredMixer.eq.lowBand.gainDb, 0.01f)
        assertEquals(1.8f, restoredMixer.eq.midBand.q, 0.01f)
        assertEquals(9200f, restoredMixer.eq.highBand.frequencyHz, 0.01f)

        // Verify project duplication preserves mixer settings under the new project ID
        val duplicated = ProjectPersistenceMapper.duplicateProjectBundle(bundle, "Copy Mix")
        assertNotNull(duplicated.mixerSettings)
        assertEquals(duplicated.project.id, duplicated.mixerSettings!!.projectId)
        assertEquals(0.91f, duplicated.mixerSettings.masterVolume, 0.0001f)
    }

    // -------------------------------------------------------------------------
    // 13. Live parameter updates during continuous multi-block playback
    // -------------------------------------------------------------------------
    @Test
    fun test13_liveParameterEditsDuringPlayback_applySmoothlyWithoutRestartingStream() {
        val sr = 44_100
        val block = 512
        val wavFile = writeConstantPcm16Wav("continuous.wav", sr, 2, 44_100, leftVal = 0.40f, rightVal = 0.40f)

        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val track = controller.state.value.tracks.first()
        controller.addClip(track.id, "Continuous", 0.0, 2.0, 1000L, wavFile.absolutePath, sr, 2, 16)

        val arrSnapshot = ArrangementTimelineScheduler.buildSnapshot(controller.state.value, sr)
        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sr, maxBlockSizeFrames = block)
        val wavSource = ArrangementTrackPcmSource(track.id, { kernel }, { arrSnapshot }, { 1L })
        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block)

        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(UnifiedMixerChannel(track.id, track.name, MixerSourceType.AUDIO_TRACK, volume = 1.0f)),
                master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        mixer.resetSmoothers()

        val out = ShortArray(block * 2)
        // Block 0: full 0.40
        kernel.serviceStreams(0L, arrSnapshot, 1L)
        mixer.mixBlock(listOf(wavSource), block, sr, 0L, true, outPcm16Interleaved = out)
        assertNearShort(0.40f, out[256 * 2], 40)

        // Live mute mid-playback (no seekEpoch change, no stream reopen!)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(UnifiedMixerChannel(track.id, track.name, MixerSourceType.AUDIO_TRACK, volume = 1.0f, muted = true)),
                master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        for (b in 1..4) {
            val frame = b * block.toLong()
            kernel.serviceStreams(frame, arrSnapshot, 1L)
            mixer.mixBlock(listOf(wavSource), block, sr, frame, true, outPcm16Interleaved = out)
        }
        assertNearShort(0.0f, out[(block - 1) * 2], 25)

        // Live unmute mid-playback + pan right -> stream resumes at exact frame seamlessly
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(UnifiedMixerChannel(track.id, track.name, MixerSourceType.AUDIO_TRACK, volume = 1.0f, pan = 1.0f, muted = false)),
                master = UnifiedMasterConfig(volume = 1.0f, eq = ParametricEqConfig(enabled = false))
            ),
            sr
        )
        for (b in 5..8) {
            val frame = b * block.toLong()
            kernel.serviceStreams(frame, arrSnapshot, 1L)
            mixer.mixBlock(listOf(wavSource), block, sr, frame, true, outPcm16Interleaved = out)
        }
        assertNearShort(0.0f, out[(block - 1) * 2], 25)
        assertNearShort(0.40f, out[(block - 1) * 2 + 1], 45)
        assertEquals("Stream should stay open continuously without restart", 1, kernel.openStreamCount)
        kernel.closeAllStreams()
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------
    private fun assertNearShort(expectedNormalized: Float, actual: Short, tolerance: Int) {
        val expectedShort = (expectedNormalized.coerceIn(-1f, 1f) * 32767f).roundToInt()
        val diff = abs(expectedShort - actual.toInt())
        assertTrue(
            "Expected ~$expectedShort ($expectedNormalized) ±$tolerance, got ${actual.toInt()} (diff=$diff)",
            diff <= tolerance
        )
    }

    private fun writeConstantPcm16Wav(
        fileName: String,
        sampleRate: Int,
        channels: Int,
        frames: Int,
        leftVal: Float,
        rightVal: Float
    ): File {
        val pcm = ByteArrayOutputStream(frames * channels * 2)
        val lShort = (leftVal.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
        val rShort = (rightVal.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
        val buf = ByteBuffer.allocate(channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) {
            buf.clear()
            buf.putShort(lShort)
            if (channels >= 2) buf.putShort(rShort)
            pcm.write(buf.array())
        }
        return writeWavContainer(fileName, sampleRate, channels, 16, pcm.toByteArray())
    }

    private fun writeTwoStagePcm16Wav(
        fileName: String,
        sampleRate: Int,
        firstFrames: Int,
        firstVal: Float,
        secondFrames: Int,
        secondVal: Float
    ): File {
        val pcm = ByteArrayOutputStream((firstFrames + secondFrames) * 4)
        val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        val s1 = (firstVal.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
        repeat(firstFrames) {
            buf.clear(); buf.putShort(s1); buf.putShort(s1); pcm.write(buf.array())
        }
        val s2 = (secondVal.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
        repeat(secondFrames) {
            buf.clear(); buf.putShort(s2); buf.putShort(s2); pcm.write(buf.array())
        }
        return writeWavContainer(fileName, sampleRate, 2, 16, pcm.toByteArray())
    }

    private fun writeWavContainer(
        fileName: String,
        sampleRate: Int,
        channels: Int,
        bitDepth: Int,
        dataBytes: ByteArray
    ): File {
        val file = File(tempFolder.root, fileName)
        val byteRate = sampleRate * channels * (bitDepth / 8)
        val blockAlign = channels * (bitDepth / 8)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataBytes.size)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitDepth.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes.size)
        }.array()
        file.outputStream().use { out ->
            out.write(header)
            out.write(dataBytes)
        }
        return file
    }
}
