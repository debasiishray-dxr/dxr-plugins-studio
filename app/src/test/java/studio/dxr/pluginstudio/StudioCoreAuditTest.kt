package studio.dxr.pluginstudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.dxr.pluginstudio.audio.AudioMixerConfig
import studio.dxr.pluginstudio.audio.AudioMixerProcessor
import studio.dxr.pluginstudio.audio.AudioWavExporter
import studio.dxr.pluginstudio.audio.BiquadFilterType
import studio.dxr.pluginstudio.audio.EqBandConfig
import studio.dxr.pluginstudio.audio.MixerChannelConfig
import studio.dxr.pluginstudio.audio.ParametricEqConfig
import studio.dxr.pluginstudio.audio.ThreeBandParametricEq
import studio.dxr.pluginstudio.audio.WavDecoder
import studio.dxr.pluginstudio.data.StudioRepository
import studio.dxr.pluginstudio.midi.MidiFileCodec
import studio.dxr.pluginstudio.model.AdsrParameters
import studio.dxr.pluginstudio.model.InstrumentEngineType
import studio.dxr.pluginstudio.model.MidiNoteEvent
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class StudioCoreAuditTest {

    @Test
    fun `three band parametric EQ boosts target band and bypasses cleanly`() {
        val boostedConfig = ParametricEqConfig(
            enabled = true,
            lowBand = EqBandConfig(BiquadFilterType.LOW_SHELF, 110f, 6f, 0.707f),
            midBand = EqBandConfig(BiquadFilterType.PEAKING, 1000f, -6f, 1.2f),
            highBand = EqBandConfig(BiquadFilterType.HIGH_SHELF, 7500f, 4f, 0.707f)
        )
        val lowResponse = ThreeBandParametricEq.computeCurveDb(boostedConfig, 40.0, 44100)
        val midResponse = ThreeBandParametricEq.computeCurveDb(boostedConfig, 1000.0, 44100)
        val highResponse = ThreeBandParametricEq.computeCurveDb(boostedConfig, 14000.0, 44100)

        assertTrue("Expected low shelf boost near +6 dB, got $lowResponse", lowResponse > 4.5f)
        assertTrue("Expected mid peak cut near -6 dB, got $midResponse", midResponse < -4.5f)
        assertTrue("Expected high shelf boost near +4 dB, got $highResponse", highResponse > 2.5f)

        val bypassedConfig = boostedConfig.copy(enabled = false)
        assertEquals(0f, ThreeBandParametricEq.computeCurveDb(bypassedConfig, 1000.0, 44100), 0.001f)

        val eq = ThreeBandParametricEq().apply { update(bypassedConfig, 44100) }
        assertEquals(0.42, eq.processLeft(0.42), 1e-9)
        assertEquals(-0.37, eq.processRight(-0.37), 1e-9)
    }

    @Test
    fun `audio mixer handles mute solo balance gain and latching clip detection`() {
        val processor = AudioMixerProcessor()
        val out = FloatArray(2)

        // Stereo balance hard-right silences left channel
        processor.updateConfig(
            AudioMixerConfig(
                instrumentChannel = MixerChannelConfig(id = "inst", name = "Inst", volume = 1f, gainDb = 0f),
                masterVolume = 1f,
                masterBalance = 1f,
                eq = ParametricEqConfig(enabled = false)
            ),
            44100
        )
        processor.processStereoFrame(0.5f, 0.5f, 0f, 0f, 1f, out)
        assertEquals(0f, out[0], 0.001f)
        assertEquals(0.5f, out[1], 0.001f)

        // Solo metronome mutes instrument bus
        processor.updateConfig(
            AudioMixerConfig(
                instrumentChannel = MixerChannelConfig(id = "inst", name = "Inst", volume = 1f, soloed = false),
                metronomeChannel = MixerChannelConfig(id = "metro", name = "Metro", volume = 1f, soloed = true),
                masterVolume = 1f,
                masterBalance = 0f,
                eq = ParametricEqConfig(enabled = false)
            ),
            44100
        )
        processor.processStereoFrame(0.8f, 0.8f, 0.25f, 0.25f, 1f, out)
        assertEquals(0.25f, out[0], 0.001f)
        assertEquals(0.25f, out[1], 0.001f)

        // Master mute zeros output
        processor.updateConfig(
            AudioMixerConfig(masterMuted = true, eq = ParametricEqConfig(enabled = false)),
            44100
        )
        processor.processStereoFrame(0.8f, 0.8f, 0.8f, 0.8f, 1f, out)
        assertEquals(0f, out[0], 0.0001f)
        assertEquals(0f, out[1], 0.0001f)

        // Digital gain +18 dB triggers peak clipping latch & resets cleanly
        processor.resetClipIndicators()
        processor.updateConfig(
            AudioMixerConfig(
                instrumentChannel = MixerChannelConfig(id = "inst", name = "Inst", volume = 1f),
                masterVolume = 1f,
                masterGainDb = 18f,
                eq = ParametricEqConfig(enabled = false)
            ),
            44100
        )
        processor.processStereoFrame(0.6f, 0.6f, 0f, 0f, 1f, out)
        val clippedSnap = processor.drainMeterSnapshot()
        assertTrue(clippedSnap.clipLatchedLeft)
        assertTrue(clippedSnap.clipLatchedRight)
        assertTrue(clippedSnap.clipCount >= 1)

        processor.resetClipIndicators()
        val resetSnap = processor.drainMeterSnapshot()
        assertFalse(resetSnap.clipLatchedLeft)
        assertFalse(resetSnap.clipLatchedRight)
        assertEquals(0, resetSnap.clipCount)
    }

    @Test
    fun `MIDI codec round-trips notes including 16-step duration and long track names`() {
        val originalNotes = listOf(
            MidiNoteEvent(id = "n1", midiNote = 60, startStep = 0, durationSteps = 16, velocity = 112),
            MidiNoteEvent(id = "n2", midiNote = 67, startStep = 4, durationSteps = 6, velocity = 88)
        )
        val longName = "DXR_Track_" + "A".repeat(200)
        val bos = ByteArrayOutputStream()
        MidiFileCodec.exportMidi(bos, bpm = 128, notes = originalNotes, trackName = longName)

        val imported = MidiFileCodec.importMidi(ByteArrayInputStream(bos.toByteArray())).getOrThrow()
        assertEquals(128, imported.bpm)
        assertEquals(2, imported.notes.size)
        val n60 = imported.notes.first { it.midiNote == 60 }
        assertEquals(0, n60.startStep)
        assertEquals(16, n60.durationSteps)
        assertEquals(112, n60.velocity)
    }

    @Test
    fun `MIDI codec safely handles malformed headerLength and negative chunkLen without crashing`() {
        // Crafted SMF with huge headerLength (0x7FFFFFFF)
        val hugeHeader = ByteBuffer.allocate(22).order(ByteOrder.BIG_ENDIAN).apply {
            put("MThd".toByteArray(Charsets.US_ASCII))
            putInt(Int.MAX_VALUE)
            putShort(0)
            putShort(1)
            putShort(480)
            put("MTrk".toByteArray(Charsets.US_ASCII))
            putInt(-100)
        }.array()

        val result = MidiFileCodec.importMidi(ByteArrayInputStream(hugeHeader))
        assertTrue("Malformed SMF should not crash with unhandled Buffer/IAE", result.isSuccess)
    }

    @Test
    fun `repository note serializer preserves up to 16-step note durations`() {
        val notes = listOf(
            MidiNoteEvent(id = "a", midiNote = 64, startStep = 0, durationSteps = 14, velocity = 105),
            MidiNoteEvent(id = "b", midiNote = 71, startStep = 14, durationSteps = 2, velocity = 90)
        )
        val serialized = StudioRepository.serializeNotes(notes)
        val restored = StudioRepository.deserializeNotes(serialized)
        assertEquals(2, restored.size)
        assertEquals(14, restored[0].durationSteps)
        assertEquals(64, restored[0].midiNote)
        assertEquals(105, restored[0].velocity)
        assertEquals(2, restored[1].durationSteps)
    }

    @Test
    fun `offline MIDI WAV exporter writes valid 16-bit stereo RIFF WAVE audio`() {
        val notes = listOf(
            MidiNoteEvent(id = "c4", midiNote = 60, startStep = 0, durationSteps = 4, velocity = 110),
            MidiNoteEvent(id = "e4", midiNote = 64, startStep = 4, durationSteps = 4, velocity = 100)
        )
        val out = ByteArrayOutputStream()
        val report = AudioWavExporter.exportMidiSequenceWav(
            outputStream = out,
            notes = notes,
            bpm = 120,
            stepCount = 16,
            engineType = InstrumentEngineType.ELECTRIC_PIANO,
            instrumentVolume = 0.85f,
            instrumentPan = 0f,
            adsr = AdsrParameters(attackMs = 10f, decayMs = 200f, sustainLevel = 0.6f, releaseMs = 250f),
            samplerWav = null,
            mixerConfig = AudioMixerConfig(),
            sampleRate = 44100,
            sourceLabel = "Audit Bounce"
        ).getOrThrow()

        val wavBytes = out.toByteArray()
        assertTrue("WAV output must exceed 44-byte header", wavBytes.size > 44)
        assertEquals(wavBytes.size.toLong(), report.bytesWritten)

        val meta = WavDecoder.parseMetadata(ByteArrayInputStream(wavBytes))
        assertNotNull(meta)
        assertEquals(1, meta!!.audioFormat)
        assertEquals(2, meta.channels)
        assertEquals(44100, meta.sampleRate)
        assertEquals(16, meta.bitDepth)
        assertTrue("Exported audio should contain non-silent energy", abs(report.peakDb) < 55f)
    }

    @Test
    fun `plugin scanner classifies wav sf2 sfz dll vst3 so and guards crafted PE overflow`() {
        // 1. Valid 16-bit PCM WAV
        val wavOut = ByteArrayOutputStream()
        AudioWavExporter.exportMidiSequenceWav(
            outputStream = wavOut,
            notes = listOf(MidiNoteEvent(id = "n1", midiNote = 60, startStep = 0, durationSteps = 2, velocity = 100)),
            bpm = 120,
            stepCount = 16,
            engineType = InstrumentEngineType.ELECTRIC_PIANO,
            instrumentVolume = 0.8f,
            instrumentPan = 0f,
            adsr = AdsrParameters(),
            samplerWav = null,
            mixerConfig = AudioMixerConfig(),
            sampleRate = 44100
        ).getOrThrow()
        val wavBytes = wavOut.toByteArray()
        val wavMeta = WavDecoder.parseMetadata(ByteArrayInputStream(wavBytes))
        val wavScan = studio.dxr.pluginstudio.scanner.PluginScanner.analyzeBytes(
            displayName = "audit_piano.wav",
            uriString = "file:///audit_piano.wav",
            sizeBytes = wavBytes.size.toLong(),
            header = wavBytes.copyOf(minOf(512, wavBytes.size)),
            wavMeta = wavMeta,
            hasPersistablePermission = true
        )
        assertEquals(studio.dxr.pluginstudio.model.PluginFormat.WAV, wavScan.format)
        assertEquals(studio.dxr.pluginstudio.model.CompatibilityStatus.SUPPORTED, wavScan.status)

        // 2. SF2 SoundFont
        val sf2Bytes = "RIFF\u0020\u0000\u0000\u0000sfbkLIST".toByteArray(Charsets.US_ASCII)
        val sf2Scan = studio.dxr.pluginstudio.scanner.PluginScanner.analyzeBytes(
            displayName = "grand.sf2",
            uriString = "content://doc/grand.sf2",
            sizeBytes = sf2Bytes.size.toLong(),
            header = sf2Bytes,
            wavMeta = null,
            hasPersistablePermission = true
        )
        assertEquals(studio.dxr.pluginstudio.model.PluginFormat.SF2, sf2Scan.format)
        assertEquals(studio.dxr.pluginstudio.model.CompatibilityStatus.RECOGNIZED, sf2Scan.status)

        // 3. SFZ Definition
        val sfzBytes = "<group>\n<region> sample=violin_c4.wav lokey=48 hikey=72\n".toByteArray(Charsets.UTF_8)
        val sfzScan = studio.dxr.pluginstudio.scanner.PluginScanner.analyzeBytes(
            displayName = "strings.sfz",
            uriString = "content://doc/strings.sfz",
            sizeBytes = sfzBytes.size.toLong(),
            header = sfzBytes,
            wavMeta = null,
            hasPersistablePermission = true
        )
        assertEquals(studio.dxr.pluginstudio.model.PluginFormat.SFZ, sfzScan.format)
        assertEquals(studio.dxr.pluginstudio.model.CompatibilityStatus.RECOGNIZED, sfzScan.status)

        // 4. Crafted Windows DLL with PE offset = Int.MAX_VALUE - 1 (must not overflow/crash)
        val peBytes = ByteArray(128)
        peBytes[0] = 'M'.code.toByte()
        peBytes[1] = 'Z'.code.toByte()
        ByteBuffer.wrap(peBytes, 0x3C, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(Int.MAX_VALUE - 1)
        val dllScan = studio.dxr.pluginstudio.scanner.PluginScanner.analyzeBytes(
            displayName = "crafted_overflow.dll",
            uriString = "content://doc/crafted_overflow.dll",
            sizeBytes = peBytes.size.toLong(),
            header = peBytes,
            wavMeta = null,
            hasPersistablePermission = false
        )
        assertEquals(studio.dxr.pluginstudio.model.PluginFormat.DLL, dllScan.format)
        assertEquals(studio.dxr.pluginstudio.model.CompatibilityStatus.UNSUPPORTED, dllScan.status)

        // 5. Desktop Windows VST3
        val vst3Scan = studio.dxr.pluginstudio.scanner.PluginScanner.analyzeBytes(
            displayName = "synth_win.vst3",
            uriString = "content://doc/synth_win.vst3",
            sizeBytes = peBytes.size.toLong(),
            header = peBytes,
            wavMeta = null,
            hasPersistablePermission = false
        )
        assertEquals(studio.dxr.pluginstudio.model.PluginFormat.VST3, vst3Scan.format)
        assertEquals(studio.dxr.pluginstudio.model.CompatibilityStatus.UNSUPPORTED, vst3Scan.status)

        // 6. Native ARM64 ELF .so library (classified NOT_TESTED and never executed)
        val elfBytes = ByteArray(64)
        elfBytes[0] = 0x7F
        elfBytes[1] = 'E'.code.toByte()
        elfBytes[2] = 'L'.code.toByte()
        elfBytes[3] = 'F'.code.toByte()
        elfBytes[4] = 2 // 64-bit
        ByteBuffer.wrap(elfBytes, 18, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(0xB7) // AArch64
        val soScan = studio.dxr.pluginstudio.scanner.PluginScanner.analyzeBytes(
            displayName = "libcustom_dsp.so",
            uriString = "content://doc/libcustom_dsp.so",
            sizeBytes = elfBytes.size.toLong(),
            header = elfBytes,
            wavMeta = null,
            hasPersistablePermission = false
        )
        assertEquals(studio.dxr.pluginstudio.model.PluginFormat.SO, soScan.format)
        assertEquals(studio.dxr.pluginstudio.model.CompatibilityStatus.NOT_TESTED, soScan.status)
        assertTrue(soScan.architecture.contains("ARM64"))
    }
}
