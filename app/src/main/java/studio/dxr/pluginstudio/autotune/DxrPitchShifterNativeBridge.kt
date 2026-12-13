package studio.dxr.pluginstudio.autotune

import java.io.Closeable

/**
 * Configuration snapshot for [NativePitchShifterSession] backed by C++17 `DxrPitchShifter`.
 */
data class PitchShifterConfig(
    val sampleRate: Int = 48_000,
    val channels: Int = 1,
    val minFrequencyHz: Float = 65.0f,
    val maxFrequencyHz: Float = 1200.0f,
    val minConfidence: Float = 0.65f,
    val maxShiftCents: Float = 1200.0f
)

/**
 * Telemetry returned from the native C++17 `DxrPitchShifter` engine.
 */
data class PitchShifterStats(
    val framesProcessed: Long = 0L,
    val voicedFramesShifted: Long = 0L,
    val bypassedFrames: Long = 0L,
    val peakAbs: Float = 0f,
    val clippedSamples: Long = 0L,
    val memoryBytes: Long = 0L,
    val latencyFrames: Int = 0,
    val lastAppliedRatio: Float = 1f,
    val lastWetMix: Float = 0f
)

/**
 * JNI bridge for the independently authored DXR Custom AutoTune Stage 3 native C++17
 * pitch-shifting engine (`DxrPitchShifter` inside `libdxr_autotune.so`).
 */
object DxrPitchShifterNativeBridge {

    const val STATS_FIELD_COUNT = 9

    fun ensureLoaded(): Boolean = DxrAutoTuneNativeBridge.ensureLoaded()

    external fun nativeCreate(
        sampleRate: Int,
        channels: Int,
        minFreqHz: Float,
        maxFreqHz: Float,
        minConfidence: Float,
        maxShiftCents: Float
    ): Long

    external fun nativeReset(handle: Long)

    external fun nativeDestroy(handle: Long)

    external fun nativeGetLatencyFrames(handle: Long): Int

    external fun nativeSetContour(
        handle: Long,
        frameIndices: LongArray,
        sourceFreqsHz: FloatArray,
        targetFreqsHz: FloatArray,
        correctionCents: FloatArray,
        confidences: FloatArray,
        voicedFlags: BooleanArray,
        targetValidFlags: BooleanArray,
        transitionFlags: BooleanArray
    ): Boolean

    external fun nativeProcessBlock(
        handle: Long,
        inInterleaved: FloatArray,
        outInterleaved: FloatArray,
        frameCount: Int,
        sourceFreqHz: Float,
        targetFreqHz: Float,
        correctionCents: Float,
        confidence: Float,
        voiced: Boolean,
        targetValid: Boolean,
        targetTransition: Boolean
    ): Int

    external fun nativeProcessBlockWithContour(
        handle: Long,
        inInterleaved: FloatArray,
        outInterleaved: FloatArray,
        frameCount: Int,
        firstInputFrameIndex: Long
    ): Int

    external fun nativeGetStats(
        handle: Long,
        outStats: DoubleArray
    ): Boolean
}

/**
 * RAII-style Kotlin handle wrapper around a native C++17 `DxrPitchShifter` instance.
 * Guarantees deterministic native memory release via [close].
 */
class NativePitchShifterSession(
    val config: PitchShifterConfig
) : Closeable {

    private var nativeHandle: Long = 0L
    private val statsScratch = DoubleArray(DxrPitchShifterNativeBridge.STATS_FIELD_COUNT)

    init {
        if (DxrPitchShifterNativeBridge.ensureLoaded()) {
            nativeHandle = DxrPitchShifterNativeBridge.nativeCreate(
                sampleRate = config.sampleRate,
                channels = config.channels,
                minFreqHz = config.minFrequencyHz,
                maxFreqHz = config.maxFrequencyHz,
                minConfidence = config.minConfidence,
                maxShiftCents = config.maxShiftCents
            )
        }
    }

    val isReady: Boolean
        get() = nativeHandle != 0L

    val latencyFrames: Int
        get() {
            val h = nativeHandle
            return if (h != 0L) DxrPitchShifterNativeBridge.nativeGetLatencyFrames(h) else 0
        }

    fun reset() {
        val h = nativeHandle
        if (h != 0L) DxrPitchShifterNativeBridge.nativeReset(h)
    }

    fun setContour(points: List<PitchTimelinePoint>): Boolean {
        val h = nativeHandle
        if (h == 0L) return false
        val n = points.size
        val frames = LongArray(n)
        val srcF = FloatArray(n)
        val tgtF = FloatArray(n)
        val cents = FloatArray(n)
        val confs = FloatArray(n)
        val voiced = BooleanArray(n)
        val valid = BooleanArray(n)
        val trans = BooleanArray(n)
        for (i in 0 until n) {
            val pt = points[i]
            frames[i] = pt.frameIndex
            srcF[i] = pt.frequencyHz
            tgtF[i] = pt.targetFrequencyHz
            cents[i] = pt.correctionCents
            confs[i] = pt.confidence
            voiced[i] = pt.isVoiced
            valid[i] = pt.isTargetValid
            trans[i] = pt.isTargetTransition
        }
        return DxrPitchShifterNativeBridge.nativeSetContour(
            handle = h,
            frameIndices = frames,
            sourceFreqsHz = srcF,
            targetFreqsHz = tgtF,
            correctionCents = cents,
            confidences = confs,
            voicedFlags = voiced,
            targetValidFlags = valid,
            transitionFlags = trans
        )
    }

    fun processBlock(
        inInterleaved: FloatArray,
        outInterleaved: FloatArray,
        frameCount: Int,
        sourceFreqHz: Float,
        targetFreqHz: Float,
        correctionCents: Float,
        confidence: Float,
        voiced: Boolean,
        targetValid: Boolean,
        targetTransition: Boolean = false
    ): Int {
        val h = nativeHandle
        if (h == 0L || frameCount <= 0) return 0
        return DxrPitchShifterNativeBridge.nativeProcessBlock(
            handle = h,
            inInterleaved = inInterleaved,
            outInterleaved = outInterleaved,
            frameCount = frameCount,
            sourceFreqHz = sourceFreqHz,
            targetFreqHz = targetFreqHz,
            correctionCents = correctionCents,
            confidence = confidence,
            voiced = voiced,
            targetValid = targetValid,
            targetTransition = targetTransition
        )
    }

    fun processBlockWithContour(
        inInterleaved: FloatArray,
        outInterleaved: FloatArray,
        frameCount: Int,
        firstInputFrameIndex: Long
    ): Int {
        val h = nativeHandle
        if (h == 0L || frameCount <= 0) return 0
        return DxrPitchShifterNativeBridge.nativeProcessBlockWithContour(
            handle = h,
            inInterleaved = inInterleaved,
            outInterleaved = outInterleaved,
            frameCount = frameCount,
            firstInputFrameIndex = firstInputFrameIndex
        )
    }

    fun getStats(): PitchShifterStats {
        val h = nativeHandle
        if (h == 0L) return PitchShifterStats()
        if (!DxrPitchShifterNativeBridge.nativeGetStats(h, statsScratch)) {
            return PitchShifterStats()
        }
        return PitchShifterStats(
            framesProcessed = statsScratch[0].toLong().coerceAtLeast(0L),
            voicedFramesShifted = statsScratch[1].toLong().coerceAtLeast(0L),
            bypassedFrames = statsScratch[2].toLong().coerceAtLeast(0L),
            peakAbs = statsScratch[3].toFloat().coerceAtLeast(0f),
            clippedSamples = statsScratch[4].toLong().coerceAtLeast(0L),
            memoryBytes = statsScratch[5].toLong().coerceAtLeast(0L),
            latencyFrames = statsScratch[6].toInt().coerceAtLeast(0),
            lastAppliedRatio = statsScratch[7].toFloat(),
            lastWetMix = statsScratch[8].toFloat().coerceIn(0f, 1f)
        )
    }

    @Synchronized
    override fun close() {
        val h = nativeHandle
        if (h != 0L) {
            nativeHandle = 0L
            DxrPitchShifterNativeBridge.nativeDestroy(h)
        }
    }
}
