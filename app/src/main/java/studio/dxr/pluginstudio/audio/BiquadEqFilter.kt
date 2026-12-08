package studio.dxr.pluginstudio.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin stereo biquad filter implementing RBJ Audio EQ Cookbook formulas
 * (Low Shelf, Peaking EQ, High Shelf) with zero UI dependencies.
 */
enum class BiquadFilterType {
    LOW_SHELF,
    PEAKING,
    HIGH_SHELF
}

data class EqBandConfig(
    val type: BiquadFilterType,
    val frequencyHz: Float,
    val gainDb: Float,
    val q: Float = 1.0f
)

data class ParametricEqConfig(
    val enabled: Boolean = true,
    val lowBand: EqBandConfig = EqBandConfig(BiquadFilterType.LOW_SHELF, frequencyHz = 110f, gainDb = 0f, q = 0.707f),
    val midBand: EqBandConfig = EqBandConfig(BiquadFilterType.PEAKING, frequencyHz = 1000f, gainDb = 0f, q = 1.2f),
    val highBand: EqBandConfig = EqBandConfig(BiquadFilterType.HIGH_SHELF, frequencyHz = 7500f, gainDb = 0f, q = 0.707f)
)

class StereoBiquadFilter {
    @Volatile private var b0 = 1.0
    @Volatile private var b1 = 0.0
    @Volatile private var b2 = 0.0
    @Volatile private var a1 = 0.0
    @Volatile private var a2 = 0.0

    // Direct Form II Transposed stereo delay state
    private var z1L = 0.0
    private var z2L = 0.0
    private var z1R = 0.0
    private var z2R = 0.0

    fun configure(config: EqBandConfig, sampleRate: Int) {
        val sr = sampleRate.coerceAtLeast(8000).toDouble()
        val freq = config.frequencyHz.toDouble().coerceIn(20.0, sr * 0.45)
        val gainDb = config.gainDb.toDouble().coerceIn(-15.0, 15.0)
        val q = config.q.toDouble().coerceIn(0.3, 6.0)

        if (kotlin.math.abs(gainDb) < 0.05) {
            b0 = 1.0
            b1 = 0.0
            b2 = 0.0
            a1 = 0.0
            a2 = 0.0
            return
        }

        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * freq / sr
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)

        val nb0: Double
        val nb1: Double
        val nb2: Double
        val na0: Double
        val na1: Double
        val na2: Double

        when (config.type) {
            BiquadFilterType.PEAKING -> {
                val alpha = sinW0 / (2.0 * q)
                nb0 = 1.0 + alpha * a
                nb1 = -2.0 * cosW0
                nb2 = 1.0 - alpha * a
                na0 = 1.0 + alpha / a
                na1 = -2.0 * cosW0
                na2 = 1.0 - alpha / a
            }
            BiquadFilterType.LOW_SHELF -> {
                val alpha = sinW0 / 2.0 * sqrt((a + 1.0 / a) * (1.0 / q.coerceIn(0.4, 1.4) - 1.0) + 2.0)
                val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                nb0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)
                nb1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)
                nb2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)
                na0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
                na1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0)
                na2 = (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha
            }
            BiquadFilterType.HIGH_SHELF -> {
                val alpha = sinW0 / 2.0 * sqrt((a + 1.0 / a) * (1.0 / q.coerceIn(0.4, 1.4) - 1.0) + 2.0)
                val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                nb0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)
                nb1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)
                nb2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)
                na0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
                na1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0)
                na2 = (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha
            }
        }

        val invA0 = 1.0 / na0
        b0 = nb0 * invA0
        b1 = nb1 * invA0
        b2 = nb2 * invA0
        a1 = na1 * invA0
        a2 = na2 * invA0
    }

    fun processLeft(input: Double): Double {
        val out = b0 * input + z1L
        z1L = b1 * input - a1 * out + z2L
        z2L = b2 * input - a2 * out
        return out
    }

    fun processRight(input: Double): Double {
        val out = b0 * input + z1R
        z1R = b1 * input - a1 * out + z2R
        z2R = b2 * input - a2 * out
        return out
    }

    fun resetState() {
        z1L = 0.0
        z2L = 0.0
        z1R = 0.0
        z2R = 0.0
    }

    /**
     * Exact analytical frequency magnitude response |H(e^(j*omega))| in dB for UI curve plotting.
     */
    fun magnitudeDbAt(freqHz: Double, sampleRate: Int): Float {
        val w = 2.0 * PI * freqHz / sampleRate.coerceAtLeast(8000)
        val cosW = cos(w)
        val sinW = sin(w)
        val cos2W = cos(2.0 * w)
        val sin2W = sin(2.0 * w)

        val numRe = b0 + b1 * cosW + b2 * cos2W
        val numIm = -(b1 * sinW + b2 * sin2W)
        val denRe = 1.0 + a1 * cosW + a2 * cos2W
        val denIm = -(a1 * sinW + a2 * sin2W)

        val numMagSq = numRe * numRe + numIm * numIm
        val denMagSq = (denRe * denRe + denIm * denIm).coerceAtLeast(1e-12)
        val mag = sqrt(numMagSq / denMagSq).coerceAtLeast(1e-6)
        return (20.0 * log10(mag)).toFloat()
    }
}

/**
 * 3-Band Stereo Parametric Equalizer DSP chain (Low Shelf -> Mid Peak -> High Shelf).
 */
class ThreeBandParametricEq {
    private val low = StereoBiquadFilter()
    private val mid = StereoBiquadFilter()
    private val high = StereoBiquadFilter()

    @Volatile private var enabled = true
    @Volatile private var currentSampleRate = 44100
    @Volatile private var currentConfig = ParametricEqConfig()

    fun update(config: ParametricEqConfig, sampleRate: Int) {
        currentConfig = config
        currentSampleRate = sampleRate.coerceAtLeast(8000)
        enabled = config.enabled
        low.configure(config.lowBand, currentSampleRate)
        mid.configure(config.midBand, currentSampleRate)
        high.configure(config.highBand, currentSampleRate)
    }

    fun processLeft(sample: Double): Double {
        if (!enabled) return sample
        var s = low.processLeft(sample)
        s = mid.processLeft(s)
        return high.processLeft(s)
    }

    fun processRight(sample: Double): Double {
        if (!enabled) return sample
        var s = low.processRight(sample)
        s = mid.processRight(s)
        return high.processRight(s)
    }

    fun reset() {
        low.resetState()
        mid.resetState()
        high.resetState()
    }

    companion object {
        /**
         * Computes exact combined 3-band EQ magnitude response in dB at freqHz for plotting.
         */
        fun computeCurveDb(config: ParametricEqConfig, freqHz: Double, sampleRate: Int = 44100): Float {
            if (!config.enabled) return 0f
            val fLow = StereoBiquadFilter().apply { configure(config.lowBand, sampleRate) }
            val fMid = StereoBiquadFilter().apply { configure(config.midBand, sampleRate) }
            val fHigh = StereoBiquadFilter().apply { configure(config.highBand, sampleRate) }
            return fLow.magnitudeDbAt(freqHz, sampleRate) +
                fMid.magnitudeDbAt(freqHz, sampleRate) +
                fHigh.magnitudeDbAt(freqHz, sampleRate)
        }
    }
}
