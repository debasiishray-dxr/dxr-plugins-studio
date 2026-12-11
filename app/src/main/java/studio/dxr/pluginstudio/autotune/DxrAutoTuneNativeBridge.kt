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
}

/**
 * RAII-style Kotlin handle wrapper around a native C++ `DxrAutoTuneEngine` instance.
 */
class NativeAutoTuneSession(
    initialConfig: PitchEngineConfig = PitchEngineConfig()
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
