package studio.dxr.pluginstudio.autotune

import java.io.Closeable

/**
 * JNI bridge for the independently authored DXR Custom AutoTune native C++ DSP module
 * (`libdxr_autotune.so`).
 *
 * - Keeps all pitch-detection DSP inside C++17 (no Kotlin fallback pitch detector).
 * - Marshals analysis results through a reusable `DoubleArray(16)` to avoid per-block heap churn.
 * - Supports loading an explicit native library path for JVM/JNI automated host verification tests.
 */
object DxrAutoTuneNativeBridge {

    @Volatile
    private var loaded: Boolean = false

    @Volatile
    private var loadError: String? = null

    val isNativeLibraryLoaded: Boolean
        get() = loaded

    val lastLoadError: String?
        get() = loadError

    @Synchronized
    fun ensureLoaded(): Boolean {
        if (loaded) return true
        return try {
            System.loadLibrary("dxr_autotune")
            loaded = true
            loadError = null
            true
        } catch (t: UnsatisfiedLinkError) {
            loadError = t.message ?: "Failed to load libdxr_autotune.so"
            false
        } catch (t: SecurityException) {
            loadError = t.message ?: "Security error loading libdxr_autotune.so"
            false
        }
    }

    /**
     * Loads a specific compiled native shared library path (used by JVM/JNI host tests).
     */
    @Synchronized
    fun loadFromAbsolutePath(absolutePath: String): Boolean {
        if (loaded) return true
        return try {
            System.load(absolutePath)
            loaded = true
            loadError = null
            true
        } catch (t: Throwable) {
            loadError = t.message ?: "Failed to load native library at $absolutePath"
            false
        }
    }

    external fun nativeCreate(
        sampleRate: Int,
        windowSize: Int,
        hopSize: Int,
        minFreqHz: Float,
        maxFreqHz: Float,
        yinThreshold: Float,
        silenceThresholdDb: Float,
        a4ReferenceHz: Float
    ): Long

    external fun nativeConfigure(
        handle: Long,
        sampleRate: Int,
        windowSize: Int,
        hopSize: Int,
        minFreqHz: Float,
        maxFreqHz: Float,
        yinThreshold: Float,
        silenceThresholdDb: Float,
        a4ReferenceHz: Float
    )

    external fun nativeReset(handle: Long)

    external fun nativeDestroy(handle: Long)

    external fun nativeProcessFloatBlock(
        handle: Long,
        pcmSamples: FloatArray,
        offset: Int,
        frameCount: Int,
        outResult: DoubleArray
    ): Boolean

    external fun nativeProcessPcm16Block(
        handle: Long,
        pcm16Samples: ShortArray,
        offset: Int,
        frameCount: Int,
        outResult: DoubleArray
    ): Boolean

    external fun nativePushPcm16ToRing(
        handle: Long,
        pcm16Samples: ShortArray,
        offset: Int,
        frameCount: Int
    ): Int

    external fun nativeDrainRingAndAnalyze(
        handle: Long,
        outResult: DoubleArray
    ): Int

    external fun nativeGetLatestResult(
        handle: Long,
        outResult: DoubleArray
    ): Boolean

    external fun nativeConfigureQuantizer(
        handle: Long,
        rootNote: Int,
        scaleTypeId: Int,
        customScaleMask: Int,
        a4ReferenceHz: Float,
        minOctave: Int,
        maxOctave: Int,
        minConfidence: Float,
        hysteresisCents: Float,
        stabilityHoldHops: Int
    )

    external fun nativeQuantizePitchSequence(
        rootNote: Int,
        scaleTypeId: Int,
        customScaleMask: Int,
        a4ReferenceHz: Float,
        minOctave: Int,
        maxOctave: Int,
        minConfidence: Float,
        hysteresisCents: Float,
        stabilityHoldHops: Int,
        inFreqsHz: FloatArray,
        inConfidences: FloatArray,
        inVoicedFlags: BooleanArray,
        outPackedPoints: DoubleArray
    ): Boolean

    /**
     * Quantizes a sequence of original pitch contour points through the native C++17
     * [DxrNoteQuantizer] without re-decoding audio. Returns a packed DoubleArray of
     * `inFreqsHz.size * PitchDetectionResult.QUANTIZED_POINT_FIELD_COUNT`, or null on failure.
     */
    fun quantizePitchSequence(
        config: AutoTuneQuantizerConfig,
        freqsHz: FloatArray,
        confidences: FloatArray,
        voicedFlags: BooleanArray
    ): DoubleArray? {
        if (!ensureLoaded()) return null
        val count = freqsHz.size
        if (count == 0) return DoubleArray(0)
        if (confidences.size < count || voicedFlags.size < count) return null

        val clean = config.sanitized()
        val out = DoubleArray(count * PitchDetectionResult.QUANTIZED_POINT_FIELD_COUNT)
        val ok = nativeQuantizePitchSequence(
            rootNote = clean.rootNote,
            scaleTypeId = clean.scaleType.nativeId,
            customScaleMask = clean.customScaleMask,
            a4ReferenceHz = clean.a4ReferenceHz,
            minOctave = clean.minOctave,
            maxOctave = clean.maxOctave,
            minConfidence = clean.minConfidence,
            hysteresisCents = clean.hysteresisCents,
            stabilityHoldHops = clean.stabilityHoldHops,
            inFreqsHz = freqsHz,
            inConfidences = confidences,
            inVoicedFlags = voicedFlags,
            outPackedPoints = out
        )
        return if (ok) out else null
    }
}

/**
 * RAII-style Kotlin handle wrapper around a native C++ `DxrAutoTuneEngine` instance.
 */
class NativeAutoTuneSession(
    initialConfig: PitchEngineConfig = PitchEngineConfig(),
    initialQuantizerConfig: AutoTuneQuantizerConfig = AutoTuneQuantizerConfig()
) : Closeable {

    private var nativeHandle: Long = 0L
    private val packedOut = DoubleArray(PitchDetectionResult.PACKED_FIELD_COUNT)

    init {
        if (DxrAutoTuneNativeBridge.ensureLoaded()) {
            nativeHandle = DxrAutoTuneNativeBridge.nativeCreate(
                sampleRate = initialConfig.sampleRate,
                windowSize = initialConfig.analysisWindowSize,
                hopSize = initialConfig.hopSize,
                minFreqHz = initialConfig.minFrequencyHz,
                maxFreqHz = initialConfig.maxFrequencyHz,
                yinThreshold = initialConfig.yinThreshold,
                silenceThresholdDb = initialConfig.silenceThresholdDb,
                a4ReferenceHz = initialConfig.a4ReferenceHz
            )
            if (nativeHandle != 0L) {
                configureQuantizer(initialQuantizerConfig)
            }
        }
    }

    val isReady: Boolean
        get() = nativeHandle != 0L

    val rawHandle: Long
        get() = nativeHandle

    fun configure(config: PitchEngineConfig) {
        val h = nativeHandle
        if (h == 0L) return
        DxrAutoTuneNativeBridge.nativeConfigure(
            handle = h,
            sampleRate = config.sampleRate,
            windowSize = config.analysisWindowSize,
            hopSize = config.hopSize,
            minFreqHz = config.minFrequencyHz,
            maxFreqHz = config.maxFrequencyHz,
            yinThreshold = config.yinThreshold,
            silenceThresholdDb = config.silenceThresholdDb,
            a4ReferenceHz = config.a4ReferenceHz
        )
    }

    fun configureQuantizer(config: AutoTuneQuantizerConfig) {
        val h = nativeHandle
        if (h == 0L) return
        val clean = config.sanitized()
        DxrAutoTuneNativeBridge.nativeConfigureQuantizer(
            handle = h,
            rootNote = clean.rootNote,
            scaleTypeId = clean.scaleType.nativeId,
            customScaleMask = clean.customScaleMask,
            a4ReferenceHz = clean.a4ReferenceHz,
            minOctave = clean.minOctave,
            maxOctave = clean.maxOctave,
            minConfidence = clean.minConfidence,
            hysteresisCents = clean.hysteresisCents,
            stabilityHoldHops = clean.stabilityHoldHops
        )
    }

    fun reset() {
        val h = nativeHandle
        if (h != 0L) DxrAutoTuneNativeBridge.nativeReset(h)
    }

    fun processFloatBlock(
        samples: FloatArray,
        offset: Int = 0,
        frameCount: Int = samples.size - offset
    ): PitchDetectionResult? {
        val h = nativeHandle
        if (h == 0L) return null
        val ok = DxrAutoTuneNativeBridge.nativeProcessFloatBlock(h, samples, offset, frameCount, packedOut)
        return if (ok) PitchDetectionResult.fromPackedDoubles(packedOut) else null
    }

    fun processPcm16Block(
        samples: ShortArray,
        offset: Int = 0,
        frameCount: Int = samples.size - offset
    ): PitchDetectionResult? {
        val h = nativeHandle
        if (h == 0L) return null
        val ok = DxrAutoTuneNativeBridge.nativeProcessPcm16Block(h, samples, offset, frameCount, packedOut)
        return if (ok) PitchDetectionResult.fromPackedDoubles(packedOut) else null
    }

    fun pushPcm16ToRing(samples: ShortArray, offset: Int = 0, frameCount: Int = samples.size - offset): Int {
        val h = nativeHandle
        if (h == 0L) return 0
        return DxrAutoTuneNativeBridge.nativePushPcm16ToRing(h, samples, offset, frameCount)
    }

    fun drainRingAndAnalyze(): Pair<Int, PitchDetectionResult?> {
        val h = nativeHandle
        if (h == 0L) return 0 to null
        val drained = DxrAutoTuneNativeBridge.nativeDrainRingAndAnalyze(h, packedOut)
        return drained to PitchDetectionResult.fromPackedDoubles(packedOut)
    }

    fun getLatestResult(): PitchDetectionResult? {
        val h = nativeHandle
        if (h == 0L) return null
        val ok = DxrAutoTuneNativeBridge.nativeGetLatestResult(h, packedOut)
        return if (ok) PitchDetectionResult.fromPackedDoubles(packedOut) else null
    }

    @Synchronized
    override fun close() {
        val h = nativeHandle
        if (h != 0L) {
            nativeHandle = 0L
            DxrAutoTuneNativeBridge.nativeDestroy(h)
        }
    }
}
