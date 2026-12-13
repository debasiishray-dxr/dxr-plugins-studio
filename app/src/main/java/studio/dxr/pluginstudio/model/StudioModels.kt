package studio.dxr.pluginstudio.model

import studio.dxr.pluginstudio.ui.responsive.ScreenModePreset
import studio.dxr.pluginstudio.ui.responsive.UiScaleOptions

enum class AppDestination(val route: String, val label: String) {
    HOME("home", "Home"),
    PROJECTS("projects", "Projects"),
    PLUGINS("plugins", "Plugins"),
    INSTRUMENTS("instruments", "Instruments"),
    MIDI_STUDIO("midi_studio", "MIDI Studio"),
    ARRANGEMENT("arrangement", "Arrangement"),
    MIXER("mixer", "Mixer"),
    AUTOTUNE_TUNER("autotune_tuner", "AutoTune Tuner"),
    SETTINGS("settings", "Settings")
}

enum class InstrumentEngineType {
    ELECTRIC_PIANO,
    ANALOG_SUB_BASS,
    NOVA_POLY_PAD,
    PULSE_PLUCK,
    CRYSTAL_FM_BELL,
    WAV_SAMPLER
}

data class AdsrParameters(
    val attackMs: Float = 12f,
    val decayMs: Float = 180f,
    val sustainLevel: Float = 0.72f,
    val releaseMs: Float = 260f
)

data class InstrumentSpec(
    val id: String,
    val name: String,
    val category: String,
    val description: String,
    val engineType: InstrumentEngineType,
    val supportsAdsr: Boolean = true,
    val defaultAdsr: AdsrParameters = AdsrParameters(),
    val defaultVolume: Float = 0.82f,
    val defaultPan: Float = 0f
)

object BuiltInInstruments {
    val all: List<InstrumentSpec> = listOf(
        InstrumentSpec(
            id = "dxr_grand_ep",
            name = "DXR Electric Grand",
            category = "Keys",
            description = "Warm FM tine electric piano with bell overtones",
            engineType = InstrumentEngineType.ELECTRIC_PIANO,
            supportsAdsr = true,
            defaultAdsr = AdsrParameters(attackMs = 6f, decayMs = 320f, sustainLevel = 0.45f, releaseMs = 340f)
        ),
        InstrumentSpec(
            id = "cobalt_sub_bass",
            name = "Cobalt Sub Bass",
            category = "Bass",
            description = "Analog saw & deep sub-sine mono/poly bass",
            engineType = InstrumentEngineType.ANALOG_SUB_BASS,
            supportsAdsr = true,
            defaultAdsr = AdsrParameters(attackMs = 8f, decayMs = 140f, sustainLevel = 0.85f, releaseMs = 150f)
        ),
        InstrumentSpec(
            id = "nova_poly_pad",
            name = "Nova Poly Pad",
            category = "Synth Pad",
            description = "Detuned lush harmonic pad for chords and beds",
            engineType = InstrumentEngineType.NOVA_POLY_PAD,
            supportsAdsr = true,
            defaultAdsr = AdsrParameters(attackMs = 240f, decayMs = 420f, sustainLevel = 0.78f, releaseMs = 650f)
        ),
        InstrumentSpec(
            id = "pulse_pluck",
            name = "Pulse Pluck Lead",
            category = "Lead",
            description = "Crisp resonant synth pluck for arpeggios",
            engineType = InstrumentEngineType.PULSE_PLUCK,
            supportsAdsr = true,
            defaultAdsr = AdsrParameters(attackMs = 4f, decayMs = 160f, sustainLevel = 0.28f, releaseMs = 190f)
        ),
        InstrumentSpec(
            id = "crystal_fm_bell",
            name = "Crystal FM Bell",
            category = "Mallet / FM",
            description = "Glassy FM bell synthesis with shimmering decay",
            engineType = InstrumentEngineType.CRYSTAL_FM_BELL,
            supportsAdsr = true,
            defaultAdsr = AdsrParameters(attackMs = 5f, decayMs = 520f, sustainLevel = 0.20f, releaseMs = 700f)
        ),
        InstrumentSpec(
            id = "dxr_wav_sampler",
            name = "DXR WAV Sampler",
            category = "Sampler",
            description = "Pitch-shifted stereo/mono playback for imported & bundled WAV, MP3 & FLAC files",
            engineType = InstrumentEngineType.WAV_SAMPLER,
            supportsAdsr = true,
            defaultAdsr = AdsrParameters(attackMs = 5f, decayMs = 220f, sustainLevel = 0.90f, releaseMs = 240f)
        )
    )

    fun byId(id: String): InstrumentSpec = all.firstOrNull { it.id == id } ?: all.first()
}

enum class AudioEngineStatus(val displayName: String) {
    RUNNING("Active"),
    STANDBY("Standby"),
    FOCUS_LOST("Focus Lost"),
    PAUSED("Paused"),
    ERROR("Error")
}

data class AudioEngineState(
    val status: AudioEngineStatus = AudioEngineStatus.STANDBY,
    val sampleRate: Int = 44100,
    val bufferFrames: Int = 512,
    val estimatedLatencyMs: Float = 11.6f,
    val activeVoices: Int = 0,
    val masterVolume: Float = 0.85f,
    val peakLeft: Float = 0f,
    val peakRight: Float = 0f,
    val loadedSampleName: String? = null,
    val errorMessage: String? = null
)

enum class InstrumentLoadStatus(val label: String) {
    READY("Engine Ready"),
    LOADING("Loading..."),
    NO_SAMPLE("No Sample Loaded"),
    ENGINE_PAUSED("Engine Paused"),
    ERROR("Load Error")
}

data class MidiActivitySignal(
    val timestampMs: Long = 0L,
    val summary: String = "IDLE",
    val source: String = "None",
    val isExternal: Boolean = false
)

enum class PluginFormat(val badge: String, val displayName: String) {
    WAV("WAV", "Waveform Audio"),
    MP3("MP3", "MPEG Layer III Audio"),
    FLAC("FLAC", "Free Lossless Audio Codec"),
    OGG("OGG", "Ogg Vorbis / Opus Audio"),
    M4A("M4A", "MP4 / M4A / AAC Audio"),
    AIFF("AIFF", "AIFF Audio"),
    WMA("WMA", "Windows Media Audio"),
    MIDI("MID", "Standard MIDI File"),
    SF2("SF2", "SoundFont 2 Bank"),
    SFZ("SFZ", "SFZ Instrument Definition"),
    DLL("DLL", "Windows Plugin Binary (DLL)"),
    VST3("VST3", "VST3 Plugin / Bundle"),
    SO("SO", "Native Shared Library (.so)"),
    OTHER("FILE", "Unrecognized File")
}

enum class CompatibilityStatus(val label: String) {
    SUPPORTED("Supported"),
    RECOGNIZED("Recognized"),
    UNSUPPORTED("Unsupported"),
    NOT_TESTED("Not Tested")
}

data class PluginScanResult(
    val name: String,
    val uriString: String,
    val fileExtension: String,
    val format: PluginFormat,
    val fileSizeBytes: Long,
    val architecture: String,
    val status: CompatibilityStatus,
    val scanNotes: String,
    val headerSignatureHex: String,
    val hasPersistablePermission: Boolean = false,
    val sampleRate: Int? = null,
    val channels: Int? = null,
    val bitDepth: Int? = null,
    val durationMs: Long? = null
)

enum class MidiQuantization(val label: String, val stepDivision: Int) {
    SIXTEENTH("1/16", 1),
    EIGHTH("1/8", 2),
    QUARTER("1/4", 4),
    HALF("1/2", 8)
}

enum class VelocityMode(val label: String) {
    TOUCH_POSITION("Touch Velocity"),
    FIXED("Fixed Velocity")
}

data class MidiNoteEvent(
    val id: String,
    val midiNote: Int,
    val startStep: Int,
    val durationSteps: Int = 1,
    val velocity: Int = 100
)

data class MidiDeviceUiInfo(
    val id: Int,
    val name: String,
    val manufacturer: String,
    val transportType: String,
    val inputPortCount: Int,
    val outputPortCount: Int,
    val isConnected: Boolean,
    val connectionStatus: String
)

data class StudioSettings(
    val masterVolume: Float = 0.85f,
    val sampleRate: Int = 44100,
    val bufferFrames: Int = 512,
    val metronomeEnabled: Boolean = false,
    val metronomeVolume: Float = 0.65f,
    val defaultOctave: Int = 4,
    val showKeyLabels: Boolean = true,
    val pauseAudioInBackground: Boolean = false,
    val screenModePreset: ScreenModePreset = ScreenModePreset.AUTO,
    val uiScalePercent: Int = UiScaleOptions.DEFAULT_PERCENT
)

object MidiNoteUtils {
    private val NOTE_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    fun noteName(midiNote: Int): String {
        val clamped = midiNote.coerceIn(0, 127)
        val octave = (clamped / 12) - 1
        return "${NOTE_NAMES[clamped % 12]}$octave"
    }

    fun isBlackKey(midiNote: Int): Boolean {
        return when (midiNote % 12) {
            1, 3, 6, 8, 10 -> true
            else -> false
        }
    }

    fun midiToFrequency(midiNote: Int): Double {
        return 440.0 * Math.pow(2.0, (midiNote - 69) / 12.0)
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes < 0) return "Unknown"
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(java.util.Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        return String.format(java.util.Locale.US, "%.2f MB", mb)
    }
}
