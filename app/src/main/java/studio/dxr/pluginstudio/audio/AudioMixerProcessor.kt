package studio.dxr.pluginstudio.audio

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Pure-Kotlin Audio Mixer configuration, telemetry, and real-time stereo DSP processor.
 * Completely independent of Jetpack Compose and Android UI layers.
 */
data class MixerChannelConfig(
    val id: String,
    val name: String,
    val volume: Float = 0.85f,       // 0.0 .. 1.0 channel fader
    val gainDb: Float = 0f,          // -24.0 .. +12.0 dB digital trim
    val balance: Float = 0f,         // -1.0 Left .. 0.0 Center .. +1.0 Right
    val muted: Boolean = false,
    val soloed: Boolean = false,
    val isConnectedToDsp: Boolean = true,
    val outputBusId: String = MixerRoutingGraph.MASTER_BUS_ID
)

data class AudioMixerConfig(
    val instrumentChannel: MixerChannelConfig = MixerChannelConfig(
        id = "inst_bus",
        name = "Instrument",
        volume = 0.88f,
        gainDb = 0f,
        balance = 0f,
        isConnectedToDsp = true
    ),
    val metronomeChannel: MixerChannelConfig = MixerChannelConfig(
        id = "metro_bus",
        name = "Metronome",
        volume = 0.72f,
        gainDb = 0f,
        balance = 0f,
        isConnectedToDsp = true
    ),
    val masterVolume: Float = 0.85f,      // 0.0 .. 1.0 master fader
    val masterGainDb: Float = 0f,         // -18.0 .. +18.0 dB digital gain
    val masterBalance: Float = 0f,        // -1.0 Left .. 0.0 Center .. +1.0 Right
    val masterMuted: Boolean = false,
    val eq: ParametricEqConfig = ParametricEqConfig()
)

data class MixerMeterSnapshot(
    val inputPeakLeft: Float = 0f,
    val inputPeakRight: Float = 0f,
    val outputPeakLeft: Float = 0f,
    val outputPeakRight: Float = 0f,
    val instrumentPeak: Float = 0f,
    val metronomePeak: Float = 0f,
    val inputDbLeft: Float = -60f,
    val inputDbRight: Float = -60f,
    val outputDbLeft: Float = -60f,
    val outputDbRight: Float = -60f,
    val maxHeldDbLeft: Float = -60f,
    val maxHeldDbRight: Float = -60f,
    val clipLatchedLeft: Boolean = false,
    val clipLatchedRight: Boolean = false,
    val clipCount: Int = 0
)

/**
 * Real-time stereo audio mixer DSP processor.
 * Used both on the live AudioTrack render thread and offline during WAV export so
 * real-time monitoring and exported WAV audio pass through identical math.
 */
class AudioMixerProcessor {
    private val parametricEq = ThreeBandParametricEq()

    @Volatile private var config = AudioMixerConfig()
    @Volatile private var sampleRate = 44100

    // Latched clipping & peak hold state (resettable by user)
    @Volatile private var clipLatchedL = false
    @Volatile private var clipLatchedR = false
    @Volatile private var clipCount = 0
    @Volatile private var maxPeakLinL = 0f
    @Volatile private var maxPeakLinR = 0f

    // Per-block transient peak accumulators (read & reset every meter window)
    private var blockInL = 0f
    private var blockInR = 0f
    private var blockOutL = 0f
    private var blockOutR = 0f
    private var blockInst = 0f
    private var blockMetro = 0f

    fun updateConfig(newConfig: AudioMixerConfig, currentSampleRate: Int = sampleRate) {
        sampleRate = currentSampleRate.coerceAtLeast(8000)
        config = newConfig
        parametricEq.update(newConfig.eq, sampleRate)
    }

    fun getConfig(): AudioMixerConfig = config

    fun resetClipIndicators() {
        clipLatchedL = false
        clipLatchedR = false
        clipCount = 0
        maxPeakLinL = 0f
        maxPeakLinR = 0f
    }

    fun resetDspState() {
        parametricEq.reset()
        blockInL = 0f
        blockInR = 0f
        blockOutL = 0f
        blockOutR = 0f
        blockInst = 0f
        blockMetro = 0f
    }

    /**
     * Processes one stereo frame from active buses through Channel Trim/Fader/Balance/Mute/Solo,
     * pre-master Input Metering, Master Digital Gain, 3-Band Parametric EQ, Master Stereo Balance,
     * Master Volume/Mute, and Output Metering + True Sample Clipping Detection.
     *
     * Writes final clamped stereo values into outFrame[0] (L) and outFrame[1] (R).
     */
    fun processStereoFrame(
        instLeft: Float,
        instRight: Float,
        metroLeft: Float,
        metroRight: Float,
        duckFactor: Float,
        outFrame: FloatArray
    ) {
        val cfg = config
        val anySolo = cfg.instrumentChannel.soloed || cfg.metronomeChannel.soloed

        // Channel 1: Instrument Bus
        val instActive = !cfg.instrumentChannel.muted && (!anySolo || cfg.instrumentChannel.soloed)
        var ch1L = 0f
        var ch1R = 0f
        if (instActive) {
            val trim = dbToLinear(cfg.instrumentChannel.gainDb) * cfg.instrumentChannel.volume
            val balL = balanceLeftGain(cfg.instrumentChannel.balance)
            val balR = balanceRightGain(cfg.instrumentChannel.balance)
            ch1L = instLeft * trim * balL
            ch1R = instRight * trim * balR
        }
        val instMag = max(abs(ch1L), abs(ch1R))
        if (instMag > blockInst) blockInst = instMag

        // Channel 2: Metronome Bus
        val metroActive = !cfg.metronomeChannel.muted && (!anySolo || cfg.metronomeChannel.soloed)
        var ch2L = 0f
        var ch2R = 0f
        if (metroActive) {
            val trim = dbToLinear(cfg.metronomeChannel.gainDb) * cfg.metronomeChannel.volume
            val balL = balanceLeftGain(cfg.metronomeChannel.balance)
            val balR = balanceRightGain(cfg.metronomeChannel.balance)
            ch2L = metroLeft * trim * balL
            ch2R = metroRight * trim * balR
        }
        val metroMag = max(abs(ch2L), abs(ch2R))
        if (metroMag > blockMetro) blockMetro = metroMag

        // Master Bus Input (pre-master gain, pre-EQ, pre-master fader)
        val sumInL = ch1L + ch2L
        val sumInR = ch1R + ch2R
        val absInL = abs(sumInL)
        val absInR = abs(sumInR)
        if (absInL > blockInL) blockInL = absInL
        if (absInR > blockInR) blockInR = absInR

        if (cfg.masterMuted) {
            outFrame[0] = 0f
            outFrame[1] = 0f
            return
        }

        // Master Digital Gain (pre-EQ trim, -18..+18 dB)
        val masterTrim = dbToLinear(cfg.masterGainDb)
        var procL = (sumInL * masterTrim).toDouble()
        var procR = (sumInR * masterTrim).toDouble()

        // Real 3-Band Parametric Equalizer DSP
        procL = parametricEq.processLeft(procL)
        procR = parametricEq.processRight(procR)

        // Master Stereo Balance + Master Volume + Android AudioFocus Ducking
        val masterGain = cfg.masterVolume * duckFactor
        val mBalL = balanceLeftGain(cfg.masterBalance)
        val mBalR = balanceRightGain(cfg.masterBalance)

        val finalL = (procL * masterGain * mBalL).toFloat()
        val finalR = (procR * masterGain * mBalR).toFloat()

        // True peak output metering & digital full-scale (0 dBFS) clipping detection
        val absOutL = abs(finalL)
        val absOutR = abs(finalR)
        if (absOutL > blockOutL) blockOutL = absOutL
        if (absOutR > blockOutR) blockOutR = absOutR
        if (absOutL > maxPeakLinL) maxPeakLinL = absOutL
        if (absOutR > maxPeakLinR) maxPeakLinR = absOutR

        var clippedThisFrame = false
        if (absOutL >= 0.995f) {
            clipLatchedL = true
            clippedThisFrame = true
        }
        if (absOutR >= 0.995f) {
            clipLatchedR = true
            clippedThisFrame = true
        }
        if (clippedThisFrame) {
            clipCount++
        }

        // Hard-safe PCM bounds after true clipping measurement
        outFrame[0] = finalL.coerceIn(-1f, 1f)
        outFrame[1] = finalR.coerceIn(-1f, 1f)
    }

    /**
     * Harvests and resets block-window meter peaks into an immutable snapshot for UI telemetry.
     */
    fun drainMeterSnapshot(): MixerMeterSnapshot {
        val inL = blockInL
        val inR = blockInR
        val outL = blockOutL
        val outR = blockOutR
        val instP = blockInst
        val metroP = blockMetro

        blockInL = 0f
        blockInR = 0f
        blockOutL = 0f
        blockOutR = 0f
        blockInst = 0f
        blockMetro = 0f

        return MixerMeterSnapshot(
            inputPeakLeft = sqrt(inL.coerceIn(0f, 1f)),
            inputPeakRight = sqrt(inR.coerceIn(0f, 1f)),
            outputPeakLeft = sqrt(outL.coerceIn(0f, 1f)),
            outputPeakRight = sqrt(outR.coerceIn(0f, 1f)),
            instrumentPeak = sqrt(instP.coerceIn(0f, 1f)),
            metronomePeak = sqrt(metroP.coerceIn(0f, 1f)),
            inputDbLeft = linearToDb(inL),
            inputDbRight = linearToDb(inR),
            outputDbLeft = linearToDb(outL),
            outputDbRight = linearToDb(outR),
            maxHeldDbLeft = linearToDb(maxPeakLinL),
            maxHeldDbRight = linearToDb(maxPeakLinR),
            clipLatchedLeft = clipLatchedL,
            clipLatchedRight = clipLatchedR,
            clipCount = clipCount
        )
    }

    companion object {
        fun dbToLinear(db: Float): Float = 10.0.pow(db.toDouble() / 20.0).toFloat()

        fun linearToDb(linear: Float): Float {
            if (linear <= 0.0001f) return -60f
            return (20.0 * log10(linear.toDouble())).toFloat().coerceIn(-60f, 12f)
        }

        /**
         * Standard stereo balance attenuation law:
         * balance = 0 -> L=1, R=1
         * balance = -1 -> L=1, R=0
         * balance = +1 -> L=0, R=1
         */
        fun balanceLeftGain(balance: Float): Float =
            if (balance > 0f) (1f - balance).coerceIn(0f, 1f) else 1f

        fun balanceRightGain(balance: Float): Float =
            if (balance < 0f) (1f + balance).coerceIn(0f, 1f) else 1f
    }
}
