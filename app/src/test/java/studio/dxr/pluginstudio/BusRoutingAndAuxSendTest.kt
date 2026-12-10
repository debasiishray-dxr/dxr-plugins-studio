package studio.dxr.pluginstudio

import androidx.sqlite.db.SupportSQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import studio.dxr.pluginstudio.audio.MidiSequenceAudioSnapshot
import studio.dxr.pluginstudio.audio.MidiSynthPcmSource
import studio.dxr.pluginstudio.audio.MixerAuxSend
import studio.dxr.pluginstudio.audio.MixerBusConfig
import studio.dxr.pluginstudio.audio.MixerBusType
import studio.dxr.pluginstudio.audio.MixerChannelConfig
import studio.dxr.pluginstudio.audio.MixerRoutingGraph
import studio.dxr.pluginstudio.audio.MixerRoutingState
import studio.dxr.pluginstudio.audio.MixerSourceType
import studio.dxr.pluginstudio.audio.ParametricEqConfig
import studio.dxr.pluginstudio.audio.PcmAudioSource
import studio.dxr.pluginstudio.audio.SendTapMode
import studio.dxr.pluginstudio.audio.UnifiedAudioMixer
import studio.dxr.pluginstudio.audio.UnifiedMasterConfig
import studio.dxr.pluginstudio.audio.UnifiedMixBlockSummary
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
 * Phase 4.2 Bus Routing & Auxiliary Send/Return System — Automated JVM PCM & Persistence Test Suite.
 *
 * Verifies real PCM signal routing through [UnifiedAudioMixer] and [MixerRoutingGraph],
 * including Master Bus unity, Sub-Bus grouping & nested Sub-Buses, Auxiliary Sends/Returns,
 * Pre-Fader vs Post-Fader taps, Mute & Solo interactions, stereo pan integrity, live mid-playback
 * rerouting without stream restarts or clicks, cycle & duplicate-send rejection, safe bus deletion
 * rerouting, Room persistence round-trips, and explicit non-destructive [StudioDatabase.MIGRATION_4_5].
 */
class BusRoutingAndAuxSendTest {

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

    private fun mix(
        mixer: UnifiedAudioMixer,
        sources: List<PcmAudioSource>,
        frameCount: Int,
        sampleRate: Int,
        transportFrame: Long,
        outPcm: ShortArray
    ): UnifiedMixBlockSummary = mixer.mixBlock(
        sources = sources,
        frameCount = frameCount,
        sampleRate = sampleRate,
        transportFrame = transportFrame,
        isTransportPlaying = true,
        outPcm16Interleaved = outPcm
    )

    private fun decodeLastFrame(pcm16: ShortArray): Pair<Float, Float> {
        val lastLeftIdx = pcm16.size - 2
        val l = pcm16[lastLeftIdx].toFloat() / 32767f
        val r = pcm16[lastLeftIdx + 1].toFloat() / 32767f
        return l to r
    }

    private fun flatMaster(volume: Float = 1.0f, muted: Boolean = false): UnifiedMasterConfig =
        UnifiedMasterConfig(
            volume = volume,
            gainDb = 0f,
            pan = 0f,
            muted = muted,
            eq = ParametricEqConfig(enabled = false)
        )

    private fun writeConstantPcm16Wav(
        fileName: String,
        sampleRate: Int,
        channels: Int,
        frames: Int,
        leftVal: Float,
        rightVal: Float = leftVal
    ): File {
        val file = tempFolder.newFile(fileName)
        val dataBytes = frames * channels * 2
        val baos = ByteArrayOutputStream(44 + dataBytes)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataBytes)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(sampleRate * channels * 2)
            putShort((channels * 2).toShort())
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes)
        }
        baos.write(header.array())

        val lShort = (leftVal.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
        val rShort = (rightVal.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
        val sampleBuf = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (f in 0 until frames) {
            sampleBuf.putShort(lShort)
            if (channels >= 2) sampleBuf.putShort(rShort)
        }
        baos.write(sampleBuf.array())
        file.writeBytes(baos.toByteArray())
        return file
    }

    // =========================================================================
    // 1. Single channel -> Master Bus (no duplicate signal paths)
    // =========================================================================
    @Test
    fun test01_singleChannelToMaster_preservesExactUnityLevelWithoutDuplication() {
        val sr = 44_100
        val block = 512
        val src = ConstantPcmSource("trk_1", left = 0.25f, right = 0.25f)
        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block, smoothingTimeMs = 0f)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel(
                        id = "trk_1",
                        name = "Audio 1",
                        sourceType = MixerSourceType.AUDIO_TRACK,
                        volume = 1.0f,
                        outputBusId = MixerRoutingGraph.MASTER_BUS_ID
                    )
                ),
                master = flatMaster(volume = 1.0f)
            ),
            sr
        )
        mixer.resetSmoothers()

        val pcm = ShortArray(block * 2)
        val summary = mix(mixer, listOf(src), block, sr, 0L, pcm)
        val (lastL, lastR) = decodeLastFrame(pcm)

        assertEquals(0.25f, lastL, 0.01f)
        assertEquals(0.25f, lastR, 0.01f)
        assertFalse(summary.clipped)
    }

    // =========================================================================
    // 2. Multiple channels (MIDI + WAV / multiple tracks) -> one Sub-Bus -> Master
    // =========================================================================
    @Test
    fun test02_multipleChannelsRoutedToSingleSubBus_sumCleanlyAndScaleBySubBusFader() {
        val sr = 44_100
        val block = 512
        val subBus = MixerBusConfig(
            id = "sub_drums",
            name = "Drums",
            type = MixerBusType.SUB_BUS,
            volume = 0.5f,
            outputBusId = MixerRoutingGraph.MASTER_BUS_ID
        )
        val ch1 = ConstantPcmSource("trk_1", left = 0.20f, right = 0.20f)
        val ch2 = ConstantPcmSource("trk_2", left = 0.16f, right = 0.16f)

        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block, smoothingTimeMs = 0f)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel("trk_1", "Kick", MixerSourceType.AUDIO_TRACK, volume = 1.0f, outputBusId = subBus.id),
                    UnifiedMixerChannel("trk_2", "Snare", MixerSourceType.AUDIO_TRACK, volume = 1.0f, outputBusId = subBus.id)
                ),
                buses = listOf(subBus),
                master = flatMaster(volume = 1.0f)
            ),
            sr
        )
        mixer.resetSmoothers()

        val pcm = ShortArray(block * 2)
        mix(mixer, listOf(ch1, ch2), block, sr, 0L, pcm)
        val (lastL, lastR) = decodeLastFrame(pcm)
        val meters = mixer.drainMeterSnapshot()

        // (0.20 + 0.16) * subBus.volume(0.5) = 0.18 (confirming channels did NOT also sum dry to Master!)
        assertEquals(0.18f, lastL, 0.01f)
        assertEquals(0.18f, lastR, 0.01f)
        assertEquals(2, meters.busInputCounts[subBus.id])
        val busMeter = meters.busMeters[subBus.id]
        assertTrue("Expected live Sub-Bus meter telemetry ~0.18, got $busMeter", busMeter != null && abs(busMeter.peakLeft - 0.18f) < 0.02f)

        // Also verify real MIDI Synth + real WAV clip routed together into a shared Sub-Bus
        val wavFile = writeConstantPcm16Wav("sub_wav.wav", sr, channels = 2, frames = 8_192, leftVal = 0.15f, rightVal = 0.15f)
        val arrCtrl = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        arrCtrl.setSnapMode(ArrangementSnapMode.NONE)
        val trk = arrCtrl.state.value.tracks.first()
        arrCtrl.setTrackOutputBus(trk.id, subBus.id)
        arrCtrl.addClip(
            trackId = trk.id,
            name = "Loop",
            startBeat = 0.0,
            durationBeats = 1.0,
            durationMs = 500L,
            sourceUri = wavFile.absolutePath,
            sampleRate = sr,
            channels = 2,
            bitDepth = 16
        )
        val arrSnapshot = ArrangementTimelineScheduler.buildSnapshot(arrCtrl.state.value, sr)
        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sr, maxBlockSizeFrames = block)
        kernel.serviceStreams(0L, arrSnapshot, seekEpoch = 1L)
        val wavSource = ArrangementTrackPcmSource(
            channelId = trk.id,
            kernelProvider = { kernel },
            snapshotProvider = { arrSnapshot },
            seekEpochProvider = { 1L }
        )

        val midiSource = MidiSynthPcmSource(maxBlockSizeFrames = block).apply {
            setInstrument(
                engineType = InstrumentEngineType.ELECTRIC_PIANO,
                volume = 0.8f,
                pan = 0f,
                adsr = AdsrParameters(attackMs = 2f, decayMs = 200f, sustainLevel = 0.8f, releaseMs = 150f)
            )
            updateSequenceSnapshot(
                MidiSequenceAudioSnapshot(
                    notes = listOf(MidiNoteEvent("m1", midiNote = 60, startStep = 0, durationSteps = 4, velocity = 110)),
                    bpm = 120,
                    stepCount = 16,
                    isLooping = true,
                    metronomeEnabled = false
                )
            )
        }

        val realMixer = UnifiedAudioMixer(maxBlockSizeFrames = block, smoothingTimeMs = 0f)
        realMixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel(UnifiedMixerSnapshot.CHANNEL_ID_MIDI, "MIDI", MixerSourceType.MIDI_INSTRUMENT, volume = 1.0f, outputBusId = subBus.id),
                    UnifiedMixerChannel(trk.id, trk.name, MixerSourceType.AUDIO_TRACK, volume = 1.0f, outputBusId = subBus.id)
                ),
                buses = listOf(subBus.copy(volume = 1.0f)),
                master = flatMaster(volume = 1.0f)
            ),
            sr
        )
        realMixer.resetSmoothers()
        val realPcm = ShortArray(block * 2)
        val realSummary = mix(realMixer, listOf(midiSource, wavSource), block, sr, 0L, realPcm)
        val realMeters = realMixer.drainMeterSnapshot()
        assertTrue("Expected combined MIDI+WAV signal through Sub-Bus", realSummary.masterPeakLeft > 0.15f)
        assertTrue("Expected Sub-Bus meter active", (realMeters.busMeters[subBus.id]?.peakMax ?: 0f) > 0.15f)
        kernel.closeAllStreams()
    }

    // =========================================================================
    // 3. Multiple Sub-Buses -> Master & Nested Sub-Bus A -> Sub-Bus B -> Master
    // =========================================================================
    @Test
    fun test03_multipleSubBusesAndNestedSubBusChain_processInTopologicalOrder() {
        val sr = 44_100
        val block = 512

        // Intentionally supply buses OUT OF ORDER in the list (parent before child) to prove
        // Kahn's topological sort processes child (sub_synths) strictly before parent (sub_music).
        val subParent = MixerBusConfig(
            id = "sub_music",
            name = "Music Stem",
            type = MixerBusType.SUB_BUS,
            volume = 0.5f,
            outputBusId = MixerRoutingGraph.MASTER_BUS_ID,
            sortOrder = 0
        )
        val subChild = MixerBusConfig(
            id = "sub_synths",
            name = "Synths",
            type = MixerBusType.SUB_BUS,
            volume = 0.5f,
            outputBusId = subParent.id,
            sortOrder = 1
        )
        val subIndependent = MixerBusConfig(
            id = "sub_vocals",
            name = "Vocals",
            type = MixerBusType.SUB_BUS,
            volume = 1.0f,
            outputBusId = MixerRoutingGraph.MASTER_BUS_ID,
            sortOrder = 2
        )

        val srcSynth = ConstantPcmSource("ch_synth", left = 0.40f, right = 0.40f)
        val srcVox = ConstantPcmSource("ch_vox", left = 0.15f, right = 0.15f)

        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block, smoothingTimeMs = 0f)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel("ch_synth", "Synth", MixerSourceType.MIDI_INSTRUMENT, volume = 1.0f, outputBusId = subChild.id),
                    UnifiedMixerChannel("ch_vox", "Vocal", MixerSourceType.AUDIO_TRACK, volume = 1.0f, outputBusId = subIndependent.id)
                ),
                buses = listOf(subParent, subChild, subIndependent),
                master = flatMaster(volume = 1.0f)
            ),
            sr
        )
        mixer.resetSmoothers()

        val pcm = ShortArray(block * 2)
        mix(mixer, listOf(srcSynth, srcVox), block, sr, 0L, pcm)
        val (lastL, lastR) = decodeLastFrame(pcm)

        // Expected: (0.40 * 0.5 [Synths] * 0.5 [Music Stem]) + (0.15 * 1.0 [Vocals]) = 0.10 + 0.15 = 0.25
        assertEquals(0.25f, lastL, 0.01f)
        assertEquals(0.25f, lastR, 0.01f)
    }

    // =========================================================================
    // 4. Channel -> Auxiliary Send -> Return -> Master (Dry + Wet summed cleanly)
    // =========================================================================
    @Test
    fun test04_channelAuxSendReturnToMaster_preservesDrySignalAndAddsWetReturn() {
        val sr = 44_100
        val block = 512
        val aux1 = MixerBusConfig(
            id = "aux_1",
            name = "Aux 1",
            type = MixerBusType.AUX_BUS,
            volume = 0.5f,
            outputBusId = MixerRoutingGraph.MASTER_BUS_ID
        )
        val send = MixerAuxSend(
            id = "send_1",
            sourceChannelId = "trk_1",
            targetAuxBusId = aux1.id,
            level = 0.5f,
            tapMode = SendTapMode.POST_FADER,
            enabled = true
        )
        val src = ConstantPcmSource("trk_1", left = 0.20f, right = 0.20f)
        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block, smoothingTimeMs = 0f)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel("trk_1", "Guitar", MixerSourceType.AUDIO_TRACK, volume = 1.0f)
                ),
                buses = listOf(aux1),
                auxSends = listOf(send),
                master = flatMaster(volume = 1.0f)
            ),
            sr
        )
        mixer.resetSmoothers()

        val pcm = ShortArray(block * 2)
        mix(mixer, listOf(src), block, sr, 0L, pcm)
        val (lastL, _) = decodeLastFrame(pcm)
        val meters = mixer.drainMeterSnapshot()

        // Dry = 0.20; Wet Aux Return = 0.20 * send(0.5) * auxReturn(0.5) = 0.05; Total = 0.25
        assertEquals(0.25f, lastL, 0.01f)
        val auxMeter = meters.busMeters[aux1.id]
        assertTrue("Expected Aux Return meter ~0.05, got $auxMeter", auxMeter != null && abs(auxMeter.peakLeft - 0.05f) < 0.015f)
    }

    // =========================================================================
    // 5. Multiple Channels -> Shared Aux Return (and Aux Return -> Sub-Bus -> Master)
    // =========================================================================
    @Test
    fun test05_multipleChannelsFeedSharedAuxBus_andAuxReturnRoutesIntoSubBus() {
        val sr = 44_100
        val block = 512
        val subFx = MixerBusConfig(
            id = "sub_fx",
            name = "FX Group",
            type = MixerBusType.SUB_BUS,
            volume = 0.5f,
            outputBusId = MixerRoutingGraph.MASTER_BUS_ID
        )
        val sharedAux = MixerBusConfig(
            id = "aux_shared",
            name = "Shared Aux",
            type = MixerBusType.AUX_BUS,
            volume = 1.0f,
            outputBusId = subFx.id
        )
        val sends = listOf(
            MixerAuxSend("s1", "ch_a", sharedAux.id, level = 0.5f, tapMode = SendTapMode.POST_FADER, enabled = true),
            MixerAuxSend("s2", "ch_b", sharedAux.id, level = 0.5f, tapMode = SendTapMode.POST_FADER, enabled = true)
        )
        val srcA = ConstantPcmSource("ch_a", left = 0.20f, right = 0.20f)
        val srcB = ConstantPcmSource("ch_b", left = 0.12f, right = 0.12f)

        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block, smoothingTimeMs = 0f)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel("ch_a", "Ch A", MixerSourceType.AUDIO_TRACK, volume = 1.0f),
                    UnifiedMixerChannel("ch_b", "Ch B", MixerSourceType.MIDI_INSTRUMENT, volume = 1.0f)
                ),
                buses = listOf(subFx, sharedAux),
                auxSends = sends,
                master = flatMaster(volume = 1.0f)
            ),
            sr
        )
        mixer.resetSmoothers()

        val pcm = ShortArray(block * 2)
        mix(mixer, listOf(srcA, srcB), block, sr, 0L, pcm)
        val (lastL, _) = decodeLastFrame(pcm)
        val meters = mixer.drainMeterSnapshot()

        // Dry: 0.20 + 0.12 = 0.32
        // Shared Aux sum: (0.20 * 0.5) + (0.12 * 0.5) = 0.16 -> routed into sub_fx (vol 0.5) = 0.08
        // Master total: 0.32 + 0.08 = 0.40
        assertEquals(0.40f, lastL, 0.012f)
        assertEquals(2, meters.busInputCounts[sharedAux.id])
        assertEquals(1, meters.busInputCounts[subFx.id])
    }

    // =========================================================================
    // 6. Pre-Fader vs Post-Fader Send Behavior
    // =========================================================================
    @Test
    fun test06_preFaderVsPostFader_preIgnoresChannelFaderWhilePostTracksChannelFader() {
        val sr = 44_100
        val block = 512
        val auxPre = MixerBusConfig("aux_pre", "Aux Pre", MixerBusType.AUX_BUS, volume = 1.0f)
        val auxPost = MixerBusConfig("aux_post", "Aux Post", MixerBusType.AUX_BUS, volume = 1.0f)
        val src = ConstantPcmSource("ch_1", left = 0.40f, right = 0.40f)

        // Case A: Channel fader pulled completely down to 0.0
        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block, smoothingTimeMs = 0f)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel("ch_1", "Vox", MixerSourceType.AUDIO_TRACK, volume = 0.0f)
                ),
                buses = listOf(auxPre, auxPost),
                auxSends = listOf(
                    MixerAuxSend("s_pre", "ch_1", auxPre.id, level = 0.5f, tapMode = SendTapMode.PRE_FADER, enabled = true),
                    MixerAuxSend("s_post", "ch_1", auxPost.id, level = 0.5f, tapMode = SendTapMode.POST_FADER, enabled = true)
                ),
                master = flatMaster(volume = 1.0f)
            ),
            sr
        )
        mixer.resetSmoothers()

        val pcmZeroFader = ShortArray(block * 2)
        mix(mixer, listOf(src), block, sr, 0L, pcmZeroFader)
        val (outZeroL, _) = decodeLastFrame(pcmZeroFader)
        val metersZero = mixer.drainMeterSnapshot()

        // Dry = 0.0; Post-Fader Aux = 0.0; Pre-Fader Aux = 0.40 * 0.5 = 0.20
        assertEquals(0.20f, outZeroL, 0.01f)
        assertEquals(0.20f, metersZero.busMeters[auxPre.id]?.peakLeft ?: -1f, 0.015f)
        assertEquals(0.0f, metersZero.busMeters[auxPost.id]?.peakLeft ?: -1f, 0.005f)

        // Case B: Channel fader raised to 0.25
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel("ch_1", "Vox", MixerSourceType.AUDIO_TRACK, volume = 0.25f)
                ),
                buses = listOf(auxPre, auxPost),
                auxSends = listOf(
                    MixerAuxSend("s_pre", "ch_1", auxPre.id, level = 0.5f, tapMode = SendTapMode.PRE_FADER, enabled = true),
                    MixerAuxSend("s_post", "ch_1", auxPost.id, level = 0.5f, tapMode = SendTapMode.POST_FADER, enabled = true)
                ),
                master = flatMaster(volume = 1.0f)
            ),
            sr
        )
        mixer.resetSmoothers()

        val pcmQuarterFader = ShortArray(block * 2)
        mix(mixer, listOf(src), block, sr, block.toLong(), pcmQuarterFader)
        val (outQuarterL, _) = decodeLastFrame(pcmQuarterFader)
        val metersQuarter = mixer.drainMeterSnapshot()

        // Dry = 0.40 * 0.25 = 0.10
        // Pre-Fader Aux = 0.40 * 0.50 = 0.20 (unchanged!)
        // Post-Fader Aux = 0.40 * 0.25 * 0.50 = 0.05
        // Total = 0.35
        assertEquals(0.35f, outQuarterL, 0.012f)
        assertEquals(0.20f, metersQuarter.busMeters[auxPre.id]?.peakLeft ?: -1f, 0.015f)
        assertEquals(0.05f, metersQuarter.busMeters[auxPost.id]?.peakLeft ?: -1f, 0.015f)
    }

    // =========================================================================
    // 7. Send Level Changes & Enable/Disable Toggle (Smooth Click-Free Ramping)
    // =========================================================================
    @Test
    fun test07_sendLevelChangesAndEnableDisable_rampSmoothlyWithoutClicks() {
        val sr = 44_100
        val block = 512
        val aux1 = MixerBusConfig("aux_1", "Aux 1", MixerBusType.AUX_BUS, volume = 1.0f)
        val src = ConstantPcmSource("ch_1", left = 0.25f, right = 0.25f)

        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block, smoothingTimeMs = 10f)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(UnifiedMixerChannel("ch_1", "Pad", MixerSourceType.AUDIO_TRACK, volume = 1.0f)),
                buses = listOf(aux1),
                auxSends = listOf(
                    MixerAuxSend("s1", "ch_1", aux1.id, level = 0.0f, tapMode = SendTapMode.POST_FADER, enabled = true)
                ),
                master = flatMaster(volume = 1.0f)
            ),
            sr
        )
        mixer.resetSmoothers()

        val pcm = ShortArray(block * 2)
        mix(mixer, listOf(src), block, sr, 0L, pcm)
        val (beforeL, _) = decodeLastFrame(pcm)
        assertEquals(0.25f, beforeL, 0.01f)

        // Jump send level abruptly from 0.0 -> 1.0 and verify sample-to-sample transitions are smooth
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(UnifiedMixerChannel("ch_1", "Pad", MixerSourceType.AUDIO_TRACK, volume = 1.0f)),
                buses = listOf(aux1),
                auxSends = listOf(
                    MixerAuxSend("s1", "ch_1", aux1.id, level = 1.0f, tapMode = SendTapMode.POST_FADER, enabled = true)
                ),
                master = flatMaster(volume = 1.0f)
            ),
            sr
        )

        var maxStepDelta = 0f
        var prevSample = beforeL
        for (b in 0 until 8) {
            mix(mixer, listOf(src), block, sr, ((b + 1) * block).toLong(), pcm)
            for (f in 0 until block) {
                val sample = pcm[f * 2].toFloat() / 32767f
                maxStepDelta = max(maxStepDelta, abs(sample - prevSample))
                prevSample = sample
            }
        }
        assertTrue("Expected smooth click-free send ramp (max step < 0.01), got $maxStepDelta", maxStepDelta < 0.01f)
        assertEquals(0.50f, prevSample, 0.015f)

        // Disable send: settles smoothly back to dry-only 0.25
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(UnifiedMixerChannel("ch_1", "Pad", MixerSourceType.AUDIO_TRACK, volume = 1.0f)),
                buses = listOf(aux1),
                auxSends = listOf(
                    MixerAuxSend("s1", "ch_1", aux1.id, level = 1.0f, tapMode = SendTapMode.POST_FADER, enabled = false)
                ),
                master = flatMaster(volume = 1.0f)
            ),
            sr
        )
        for (b in 0 until 8) {
            mix(mixer, listOf(src), block, sr, ((b + 10) * block).toLong(), pcm)
        }
        val (disabledL, _) = decodeLastFrame(pcm)
        assertEquals(0.25f, disabledL, 0.01f)
    }

    // =========================================================================
    // 8. Mute & Solo Interactions Across Channels, Sub-Buses, and Aux Returns
    // =========================================================================
    @Test
    fun test08_muteAndSoloInteractions_channelsSubBusesAndAuxReturnsBehaveDeterministically() {
        val sr = 44_100
        val block = 512
        val subDrums = MixerBusConfig("sub_drums", "Drums", MixerBusType.SUB_BUS, volume = 1.0f)
        val auxRoom = MixerBusConfig("aux_room", "Room", MixerBusType.AUX_BUS, volume = 1.0f)

        val srcDrum = ConstantPcmSource("ch_drum", left = 0.20f, right = 0.20f)
        val srcBass = ConstantPcmSource("ch_bass", left = 0.15f, right = 0.15f)
        val sources = listOf(srcDrum, srcBass)

        val baseChannels = listOf(
            UnifiedMixerChannel("ch_drum", "Drums", MixerSourceType.AUDIO_TRACK, volume = 1.0f, outputBusId = subDrums.id),
            UnifiedMixerChannel("ch_bass", "Bass", MixerSourceType.AUDIO_TRACK, volume = 1.0f, outputBusId = MixerRoutingGraph.MASTER_BUS_ID)
        )
        val sends = listOf(
            MixerAuxSend("s_drum", "ch_drum", auxRoom.id, level = 0.5f, tapMode = SendTapMode.POST_FADER, enabled = true)
        )

        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block, smoothingTimeMs = 0f)
        val pcm = ShortArray(block * 2)

        // (A) Muting Sub-Bus silences dry sub-bus output while Bass (Master) & Drum->Aux remain intact
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(baseChannels, flatMaster(), listOf(subDrums.copy(muted = true), auxRoom), sends),
            sr
        )
        mixer.resetSmoothers()
        mix(mixer, sources, block, sr, 0L, pcm)
        // Bass dry (0.15) + Drum aux send (0.20 * 0.5 = 0.10) = 0.25
        assertEquals(0.25f, decodeLastFrame(pcm).first, 0.012f)

        // (B) Soloing Sub-Bus plays only channels routed to Sub-Bus (0.20), muting Bass (0.15) & Aux (0.10)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(baseChannels, flatMaster(), listOf(subDrums.copy(soloed = true), auxRoom), sends),
            sr
        )
        mixer.resetSmoothers()
        mix(mixer, sources, block, sr, block.toLong(), pcm)
        assertEquals(0.20f, decodeLastFrame(pcm).first, 0.012f)

        // (C) Soloing Aux Return silences dry paths and outputs ONLY wet return (0.20 * 0.5 = 0.10)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(baseChannels, flatMaster(), listOf(subDrums, auxRoom.copy(soloed = true)), sends),
            sr
        )
        mixer.resetSmoothers()
        mix(mixer, sources, block, sr, (block * 2).toLong(), pcm)
        assertEquals(0.10f, decodeLastFrame(pcm).first, 0.012f)

        // (D) Soloing Drum channel plays Drum through its Sub-Bus (0.20) AND its Aux Send (0.10) = 0.30, muting Bass
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                listOf(baseChannels[0].copy(soloed = true), baseChannels[1]),
                flatMaster(),
                listOf(subDrums, auxRoom),
                sends
            ),
            sr
        )
        mixer.resetSmoothers()
        mix(mixer, sources, block, sr, (block * 3).toLong(), pcm)
        assertEquals(0.30f, decodeLastFrame(pcm).first, 0.012f)

        // (E) Mute overrides Solo on a bus
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(baseChannels, flatMaster(), listOf(subDrums.copy(muted = true, soloed = true), auxRoom), sends),
            sr
        )
        mixer.resetSmoothers()
        mix(mixer, sources, block, sr, (block * 4).toLong(), pcm)
        assertEquals(0.0f, decodeLastFrame(pcm).first, 0.005f)
    }

    // =========================================================================
    // 9. Stereo Routing & Signal Integrity (L/R Preservation + Bus Pan)
    // =========================================================================
    @Test
    fun test09_stereoRoutingAndPan_preservesDistinctLeftRightThroughSubBusAndAuxReturn() {
        val sr = 44_100
        val block = 512

        // Distinct L/R source: L = 0.40, R = 0.10
        val stereoSrc = ConstantPcmSource("ch_stereo", left = 0.40f, right = 0.10f)
        val subHardLeft = MixerBusConfig("sub_l", "Left Group", MixerBusType.SUB_BUS, volume = 1.0f, pan = -1.0f)
        val auxHardRight = MixerBusConfig("aux_r", "Right Aux", MixerBusType.AUX_BUS, volume = 1.0f, pan = 1.0f)

        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block, smoothingTimeMs = 0f)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(
                    UnifiedMixerChannel("ch_stereo", "Stereo", MixerSourceType.AUDIO_TRACK, volume = 1.0f, outputBusId = subHardLeft.id)
                ),
                buses = listOf(subHardLeft, auxHardRight),
                auxSends = listOf(
                    MixerAuxSend("s_r", "ch_stereo", auxHardRight.id, level = 1.0f, tapMode = SendTapMode.POST_FADER, enabled = true)
                ),
                master = flatMaster(volume = 1.0f)
            ),
            sr
        )
        mixer.resetSmoothers()

        val pcm = ShortArray(block * 2)
        mix(mixer, listOf(stereoSrc), block, sr, 0L, pcm)
        val (outL, outR) = decodeLastFrame(pcm)

        // Sub-Bus panned hard Left keeps L (0.40) and zeros R (0.0)
        // Aux Return panned hard Right zeros L (0.0) and keeps R (0.10)
        assertEquals(0.40f, outL, 0.015f)
        assertEquals(0.10f, outR, 0.015f)
    }

    // =========================================================================
    // 10. Live Routing Changes During Continuous Multi-Block Playback
    // =========================================================================
    @Test
    fun test10_liveRoutingChangesDuringPlayback_switchBusesAndSendsMidStreamWithoutRestarts() {
        val sr = 44_100
        val block = 256
        val subQuiet = MixerBusConfig("sub_quiet", "Quiet Bus", MixerBusType.SUB_BUS, volume = 0.25f)
        val auxLift = MixerBusConfig("aux_lift", "Lift Aux", MixerBusType.AUX_BUS, volume = 1.0f)
        val src = ConstantPcmSource("ch_live", left = 0.40f, right = 0.40f)

        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = block, smoothingTimeMs = 4f)
        val pcm = ShortArray(block * 2)

        // Phase 1: Channel -> Master directly (expected 0.40)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(UnifiedMixerChannel("ch_live", "Live", MixerSourceType.AUDIO_TRACK, volume = 1.0f, outputBusId = MixerRoutingGraph.MASTER_BUS_ID)),
                buses = listOf(subQuiet, auxLift),
                master = flatMaster(volume = 1.0f)
            ),
            sr
        )
        mixer.resetSmoothers()
        for (i in 0 until 4) {
            mix(mixer, listOf(src), block, sr, (i * block).toLong(), pcm)
        }
        assertEquals(0.40f, decodeLastFrame(pcm).first, 0.015f)

        // Phase 2 (live swap mid-playback, NO resetSmoothers / NO engine restart): Channel -> subQuiet (expected 0.10)
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(UnifiedMixerChannel("ch_live", "Live", MixerSourceType.AUDIO_TRACK, volume = 1.0f, outputBusId = subQuiet.id)),
                buses = listOf(subQuiet, auxLift),
                master = flatMaster(volume = 1.0f)
            ),
            sr
        )
        for (i in 4 until 16) {
            mix(mixer, listOf(src), block, sr, (i * block).toLong(), pcm)
        }
        assertEquals(0.10f, decodeLastFrame(pcm).first, 0.015f)

        // Phase 3 (live send addition mid-playback): add send at 0.5 -> total 0.10 + 0.20 = 0.30
        mixer.updateSnapshot(
            UnifiedMixerSnapshot(
                channels = listOf(UnifiedMixerChannel("ch_live", "Live", MixerSourceType.AUDIO_TRACK, volume = 1.0f, outputBusId = subQuiet.id)),
                buses = listOf(subQuiet, auxLift),
                auxSends = listOf(MixerAuxSend("s_live", "ch_live", auxLift.id, level = 0.5f, tapMode = SendTapMode.POST_FADER, enabled = true)),
                master = flatMaster(volume = 1.0f)
            ),
            sr
        )
        for (i in 16 until 28) {
            mix(mixer, listOf(src), block, sr, (i * block).toLong(), pcm)
        }
        assertEquals(0.30f, decodeLastFrame(pcm).first, 0.015f)
    }

    // =========================================================================
    // 11. Cycle Detection (Direct & Indirect), Duplicate Sends, Invalid Destination Fallback
    // =========================================================================
    @Test
    fun test11_cycleDetectionDuplicateSendRejectionAndInvalidDestinationFallback() {
        val busA = MixerBusConfig("sub_a", "Bus A", MixerBusType.SUB_BUS, outputBusId = "sub_b", sortOrder = 0)
        val busB = MixerBusConfig("sub_b", "Bus B", MixerBusType.SUB_BUS, outputBusId = "sub_c", sortOrder = 1)
        val busC = MixerBusConfig("sub_c", "Bus C", MixerBusType.SUB_BUS, outputBusId = MixerRoutingGraph.MASTER_BUS_ID, sortOrder = 2)
        val aux1 = MixerBusConfig("aux_1", "Aux 1", MixerBusType.AUX_BUS, outputBusId = MixerRoutingGraph.MASTER_BUS_ID, sortOrder = 3)
        val buses = listOf(busA, busB, busC, aux1)

        // Direct self-loop rejected
        assertTrue(MixerRoutingGraph.wouldCreateCycle(buses, "sub_a", "sub_a"))
        assertFalse(MixerRoutingGraph.validateBusOutputRoute(buses, "sub_a", "sub_a").isValid)

        // Indirect 3-node cycle (C -> A -> B -> C) rejected
        assertTrue(MixerRoutingGraph.wouldCreateCycle(buses, "sub_c", "sub_a"))
        assertFalse(MixerRoutingGraph.validateBusOutputRoute(buses, "sub_c", "sub_a").isValid)
        assertFalse(MixerRoutingGraph.validateBusOutputRoute(buses, "sub_b", "sub_a").isValid)

        // Routing primary output into an AUX bus rejected
        assertFalse(MixerRoutingGraph.validateChannelOutputRoute(buses, "aux_1").isValid)
        assertFalse(MixerRoutingGraph.validateBusOutputRoute(buses, "sub_c", "aux_1").isValid)

        // Valid destinations for Bus C exclude A, B, C, and Aux 1 (only Master remains)
        val validForC = MixerRoutingGraph.validDestinationsForBus(buses, "sub_c").map { it.first }
        assertEquals(listOf(MixerRoutingGraph.MASTER_BUS_ID), validForC)

        // Duplicate send between same (channel, aux) rejected
        val stateWithSend = MixerRoutingState(
            buses = buses,
            auxSends = listOf(MixerAuxSend("s1", "trk_1", "aux_1", level = 0.5f))
        )
        assertFalse(MixerRoutingGraph.validateNewAuxSend(stateWithSend, "trk_1", "aux_1").isValid)
        assertTrue(MixerRoutingGraph.validateNewAuxSend(stateWithSend, "trk_2", "aux_1").isValid)
        assertFalse(MixerRoutingGraph.validateNewAuxSend(stateWithSend, "trk_1", "sub_a").isValid)

        // Defensive compileRoutingPlan breaks forced cycles & falls back missing destinations to Master (never drops audio!)
        val corruptedBuses = listOf(
            busA,
            busB,
            busC.copy(outputBusId = "sub_a") // Forced cycle
        )
        val chOrphan = UnifiedMixerChannel("trk_orphan", "Orphan", MixerSourceType.AUDIO_TRACK, volume = 1.0f, outputBusId = "deleted_bus_999")
        val plan = MixerRoutingGraph.compileRoutingPlan(listOf(chOrphan), corruptedBuses, emptyList())
        assertEquals(MixerRoutingGraph.MASTER_BUS_ID, plan.channelRoutes["trk_orphan"]?.outputBusId)
        assertTrue("Expected compiled bus order to remain strictly acyclic", plan.orderedBuses.all { node ->
            node.outputTargetIndex == -1 || node.outputTargetIndex > node.poolIndex
        })

        // Verify audio from the orphan-routed channel still reaches Master cleanly
        val mixer = UnifiedAudioMixer(maxBlockSizeFrames = 256, smoothingTimeMs = 0f)
        mixer.updateSnapshot(UnifiedMixerSnapshot(listOf(chOrphan), flatMaster(), corruptedBuses), 44_100)
        mixer.resetSmoothers()
        val pcm = ShortArray(256 * 2)
        mix(mixer, listOf(ConstantPcmSource("trk_orphan", 0.30f)), 256, 44_100, 0L, pcm)
        assertEquals(0.30f, decodeLastFrame(pcm).first, 0.01f)
    }

    // =========================================================================
    // 12. Bus Deletion & Safe Rerouting (Sub-Bus & Aux Bus)
    // =========================================================================
    @Test
    fun test12_busDeletionSafelyReroutesDependentChannelsAndBusesAndCleansAuxSends() {
        val subDrums = MixerBusConfig("sub_drums", "Drums", MixerBusType.SUB_BUS, outputBusId = MixerRoutingGraph.MASTER_BUS_ID, sortOrder = 0)
        val subKicks = MixerBusConfig("sub_kicks", "Kicks", MixerBusType.SUB_BUS, outputBusId = subDrums.id, sortOrder = 1)
        val subMusic = MixerBusConfig("sub_music", "Music", MixerBusType.SUB_BUS, outputBusId = MixerRoutingGraph.MASTER_BUS_ID, sortOrder = 2)
        val auxVerb = MixerBusConfig("aux_verb", "Room", MixerBusType.AUX_BUS, outputBusId = subDrums.id, sortOrder = 3)

        val routing = MixerRoutingState(
            buses = listOf(subDrums, subKicks, subMusic, auxVerb),
            auxSends = listOf(
                MixerAuxSend("s1", "trk_1", auxVerb.id, level = 0.6f),
                MixerAuxSend("s2", "trk_2", auxVerb.id, level = 0.4f)
            )
        )
        val assignments = mapOf(
            "trk_1" to subDrums.id,
            "trk_2" to subMusic.id
        )

        // Delete subDrums and request reroute to subMusic
        val subOutcome = MixerRoutingGraph.deleteBusSafely(
            routing = routing,
            channelOutputAssignments = assignments,
            busIdToDelete = subDrums.id,
            requestedRerouteBusId = subMusic.id
        )
        assertEquals(subMusic.id, subOutcome.resolvedFallbackBusId)
        assertEquals(setOf("trk_1"), subOutcome.reroutedChannelIds)
        assertEquals(2, subOutcome.reroutedBusCount) // subKicks and auxVerb both pointed to subDrums
        assertEquals(0, subOutcome.removedSendCount)
        assertEquals(subMusic.id, subOutcome.updatedRouting.buses.first { it.id == subKicks.id }.outputBusId)
        assertEquals(subMusic.id, subOutcome.updatedRouting.buses.first { it.id == auxVerb.id }.outputBusId)

        // Now delete auxVerb -> both aux sends removed cleanly, dry routing untouched
        val auxOutcome = MixerRoutingGraph.deleteBusSafely(
            routing = subOutcome.updatedRouting,
            channelOutputAssignments = mapOf("trk_1" to subMusic.id, "trk_2" to subMusic.id),
            busIdToDelete = auxVerb.id,
            requestedRerouteBusId = MixerRoutingGraph.MASTER_BUS_ID
        )
        assertEquals(2, auxOutcome.removedSendCount)
        assertTrue(auxOutcome.updatedRouting.auxSends.isEmpty())
        assertTrue(auxOutcome.updatedRouting.buses.none { it.id == auxVerb.id })
    }

    // =========================================================================
    // 13. Room Persistence Round-Trip, Duplication & Non-Destructive MIGRATION_4_5
    // =========================================================================
    @Test
    fun test13_roomPersistenceRoundTripDuplicationAndNonDestructiveMigration4To5() {
        val controller = ArrangementStateController(initialBpm = 128, seedStarterLayout = false)
        val t1 = controller.state.value.tracks.first()
        val t2 = controller.addTrack("Vocals")

        val subGroup = MixerBusConfig("sub_group", "Band", MixerBusType.SUB_BUS, volume = 0.82f, gainDb = -1.5f, pan = -0.25f, muted = false, soloed = false, outputBusId = MixerRoutingGraph.MASTER_BUS_ID, sortOrder = 0)
        val auxSendBus = MixerBusConfig("aux_par", "Parallel", MixerBusType.AUX_BUS, volume = 0.65f, gainDb = 2.0f, pan = 0.3f, muted = false, soloed = false, outputBusId = subGroup.id, sortOrder = 1)
        val routingState = MixerRoutingState(
            buses = listOf(subGroup, auxSendBus),
            auxSends = listOf(
                MixerAuxSend("send_a", t1.id, auxSendBus.id, level = 0.42f, tapMode = SendTapMode.PRE_FADER, enabled = true),
                MixerAuxSend("send_b", UnifiedMixerSnapshot.CHANNEL_ID_MIDI, auxSendBus.id, level = 0.77f, tapMode = SendTapMode.POST_FADER, enabled = false)
            )
        )

        controller.setTrackOutputBus(t1.id, subGroup.id)
        controller.setTrackOutputBus(t2.id, MixerRoutingGraph.MASTER_BUS_ID)

        val mixerCfg = AudioMixerConfig(
            instrumentChannel = MixerChannelConfig("inst_bus", "Instrument", volume = 0.88f, gainDb = 1.5f, balance = -0.1f, outputBusId = subGroup.id),
            metronomeChannel = MixerChannelConfig("metro_bus", "Metronome", volume = 0.55f, outputBusId = MixerRoutingGraph.MASTER_BUS_ID),
            masterVolume = 0.90f
        )

        // Round-trip save -> load via ProjectPersistenceMapper
        val persisted = ProjectPersistenceMapper.toEntities(
            state = controller.state.value.copy(projectId = "proj_p42", projectName = "Phase 4.2 Mix"),
            sampleRate = 48_000,
            mixerConfig = mixerCfg,
            routingState = routingState
        )
        assertEquals(2, persisted.buses.size)
        assertEquals(2, persisted.auxSends.size)
        assertEquals(subGroup.id, persisted.mixerSettings?.midiOutputBusId)
        assertEquals(subGroup.id, persisted.tracks.first { it.id == t1.id }.outputBusId)

        val restoredRouting = ProjectPersistenceMapper.toRoutingState(persisted.buses, persisted.auxSends)
        val validSubIds = restoredRouting.subBuses.map { it.id }.toSet()
        val restoredArr = ProjectPersistenceMapper.toArrangementState(persisted)
        val restoredMixer = ProjectPersistenceMapper.toMixerConfig(persisted.mixerSettings, validSubIds)

        assertEquals(2, restoredRouting.buses.size)
        assertEquals("Band", restoredRouting.subBuses.first().name)
        assertEquals(0.82f, restoredRouting.subBuses.first().volume, 0.001f)
        assertEquals(-0.25f, restoredRouting.subBuses.first().pan, 0.001f)
        assertEquals(subGroup.id, restoredRouting.auxBuses.first().outputBusId)
        assertEquals(2, restoredRouting.auxSends.size)
        val restoredSendA = restoredRouting.auxSends.first { it.id == "send_a" }
        assertEquals(SendTapMode.PRE_FADER, restoredSendA.tapMode)
        assertEquals(0.42f, restoredSendA.level, 0.001f)
        assertTrue(restoredSendA.enabled)
        val restoredSendB = restoredRouting.auxSends.first { it.id == "send_b" }
        assertEquals(SendTapMode.POST_FADER, restoredSendB.tapMode)
        assertFalse(restoredSendB.enabled)
        assertEquals(subGroup.id, restoredArr.tracks.first { it.id == t1.id }.outputBusId)
        assertEquals(subGroup.id, restoredMixer.instrumentChannel.outputBusId)

        // Project duplication remaps bus, track, and send IDs cleanly without colliding with original project
        val duplicated = ProjectPersistenceMapper.duplicateProjectBundle(persisted, newName = "Phase 4.2 Copy")
        assertNotEquals(persisted.project.id, duplicated.project.id)
        assertEquals(2, duplicated.buses.size)
        assertEquals(2, duplicated.auxSends.size)
        assertTrue(duplicated.buses.none { dupBus -> persisted.buses.any { it.id == dupBus.id } })
        assertTrue(duplicated.auxSends.none { dupSend -> persisted.auxSends.any { it.id == dupSend.id } })
        val dupSubId = duplicated.buses.first { it.busType == MixerBusType.SUB_BUS.name }.id
        val dupAuxId = duplicated.buses.first { it.busType == MixerBusType.AUX_BUS.name }.id
        assertEquals(dupSubId, duplicated.buses.first { it.id == dupAuxId }.outputBusId)
        assertEquals(dupSubId, duplicated.mixerSettings?.midiOutputBusId)
        assertEquals(dupAuxId, duplicated.auxSends.first().targetAuxBusId)

        // Explicit non-destructive StudioDatabase.MIGRATION_4_5 SQL audit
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

        assertEquals(4, StudioDatabase.MIGRATION_4_5.startVersion)
        assertEquals(5, StudioDatabase.MIGRATION_4_5.endVersion)
        StudioDatabase.MIGRATION_4_5.migrate(fakeDb)

        assertTrue("Expected ALTER TABLE audio_tracks ADD COLUMN outputBusId", executedSql.any {
            it.contains("ALTER TABLE audio_tracks ADD COLUMN outputBusId", ignoreCase = true)
        })
        assertTrue("Expected ALTER TABLE project_mixer_settings ADD COLUMN midiOutputBusId", executedSql.any {
            it.contains("ALTER TABLE project_mixer_settings ADD COLUMN midiOutputBusId", ignoreCase = true)
        })
        assertTrue("Expected ALTER TABLE project_mixer_settings ADD COLUMN metronomeOutputBusId", executedSql.any {
            it.contains("ALTER TABLE project_mixer_settings ADD COLUMN metronomeOutputBusId", ignoreCase = true)
        })
        assertTrue("Expected CREATE TABLE mixer_buses with ON DELETE CASCADE", executedSql.any {
            it.contains("CREATE TABLE IF NOT EXISTS `mixer_buses`") && it.contains("ON DELETE CASCADE")
        })
        assertTrue("Expected CREATE TABLE mixer_aux_sends with ON DELETE CASCADE", executedSql.any {
            it.contains("CREATE TABLE IF NOT EXISTS `mixer_aux_sends`") && it.contains("ON DELETE CASCADE")
        })
        assertTrue("Expected UNIQUE INDEX on mixer_aux_sends (projectId, sourceChannelId, targetAuxBusId)", executedSql.any {
            it.contains("CREATE UNIQUE INDEX IF NOT EXISTS `index_mixer_aux_sends_projectId_sourceChannelId_targetAuxBusId`")
        })
        assertTrue("Migration 4->5 MUST be non-destructive (no DROP TABLE)", executedSql.none {
            it.contains("DROP TABLE", ignoreCase = true)
        })
    }
}
