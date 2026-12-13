package studio.dxr.pluginstudio.audio.decoder

import android.content.Context
import android.net.Uri
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioDecoderFactory
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioFormat
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioFormatDetector
import studio.dxr.pluginstudio.autotune.decoder.DxrDecodedAudioInfo
import studio.dxr.pluginstudio.autotune.decoder.DxrFormatDetectionResult
import studio.dxr.pluginstudio.autotune.decoder.DxrPcmAudioDecoder
import java.io.Closeable
import java.io.File
import java.io.InputStream
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Compatibility tier classification produced by the shared DXR audio format policy.
 *
 * Strictly separates:
 * - [SUPPORTED]: Fully integrated in DXR's shared streaming decoder (WAV, MP3, FLAC).
 * - [RECOGNIZED]: Valid container/header recognized, but playback/decoding engine is NOT integrated.
 * - [UNSUPPORTED]: Encrypted/DRM, corrupted, malformed, or incompatible binary format.
 */
enum class DxrAudioSupportTier {
    SUPPORTED,
    RECOGNIZED,
    UNSUPPORTED
}

/**
 * Structured classification returned by [DxrSharedAudioDecoder.classifyHeader].
 */
data class DxrAudioHeaderClassification(
    val tier: DxrAudioSupportTier,
    val formatCode: String,
    val formatLabel: String,
    val reason: String,
    val supportedFormat: DxrAudioFormat? = null
)

/**
 * Platform-independent decoder opener shared across Arrangement playback, Unified Mixer,
 * Waveform generation, DXR Sampler, and JVM / Host-JNI test harnesses.
 *
 * All destinations open WAV, MP3, and FLAC files through this single abstraction backed by
 * [DxrAudioDecoderFactory] (native C++17 `dr_mp3` / `dr_flac` + streaming WAV PCM).
 */
fun interface DxrAudioDecoderOpener {
    fun open(uriString: String): Result<DxrPcmAudioDecoder>

    companion object {
        /**
         * Android runtime opener using SAF `content://` ParcelFileDescriptors (zero-copy POSIX FD
         * seeking for MP3/FLAC/WAV) and local `file://` paths.
         */
        fun forAndroidContext(context: Context): DxrAudioDecoderOpener {
            val appCtx = context.applicationContext
            return DxrAudioDecoderOpener { uriString ->
                DxrAudioDecoderFactory.openFromUri(appCtx, uriString)
            }
        }

        /**
         * Pure-JVM / Host-JNI opener for local filesystem paths and `file://` URIs.
         */
        fun forLocalFiles(): DxrAudioDecoderOpener = DxrAudioDecoderOpener { uriString ->
            val file = resolveLocalFile(uriString)
                ?: return@DxrAudioDecoderOpener Result.failure(
                    IllegalArgumentException("Local audio file not found: $uriString")
                )
            DxrAudioDecoderFactory.openFromFile(file)
        }

        /**
         * Bridges any stream-opening callback (including legacy `ClipStreamOpener` lambdas in tests)
         * onto the shared WAV/MP3/FLAC [DxrAudioDecoderFactory.openFromStream] pipeline.
         */
        fun fromInputStreamProvider(
            openStream: (uriString: String) -> InputStream?
        ): DxrAudioDecoderOpener = DxrAudioDecoderOpener { uriString ->
            val localFile = resolveLocalFile(uriString)
            if (localFile != null && localFile.exists() && localFile.canRead()) {
                DxrAudioDecoderFactory.openFromFile(localFile)
            } else {
                val stream = openStream(uriString)
                    ?: return@DxrAudioDecoderOpener Result.failure(
                        IllegalStateException("Unable to open audio stream for: $uriString")
                    )
                DxrAudioDecoderFactory.openFromStream(stream).onFailure {
                    runCatching { stream.close() }
                }
            }
        }

        private fun resolveLocalFile(uriString: String): File? {
            if (uriString.isBlank()) return null
            val candidatePath = when {
                uriString.startsWith("file://") -> {
                    runCatching { Uri.parse(uriString).path }.getOrNull()
                        ?: uriString.removePrefix("file://")
                }
                uriString.startsWith("/") -> uriString
                else -> return null
            }
            if (candidatePath.isBlank()) return null
            val file = File(candidatePath)
            return if (file.exists() && file.isFile) file else null
        }
    }
}

/**
 * Shared Studio-Wide Audio Decoder Facade.
 *
 * Reuses the verified Stage 2.5 native C++17 `dr_mp3` + `dr_flac` and streaming WAV decoder
 * ([DxrAudioDecoderFactory] / [DxrAudioFormatDetector]) across all DXR Plugin Studio modules:
 * 1. Audio Arrangement / Playlist
 * 2. DXR WAV Sampler
 * 3. Unified Mixer & Bus Routing
 * 4. DXR AutoTune (Audio File mode)
 * 5. Plugin Manager & Compatibility Scanner
 */
object DxrSharedAudioDecoder {

    /** SAF MIME types accepted for universal WAV, MP3, and FLAC import. */
    val SAF_AUDIO_MIME_TYPES: Array<String> = DxrAudioFormat.SAF_SUPPORTED_MIME_TYPES

    fun openFromFile(file: File): Result<DxrPcmAudioDecoder> =
        DxrAudioDecoderFactory.openFromFile(file)

    fun openFromStream(inputStream: InputStream): Result<DxrPcmAudioDecoder> =
        DxrAudioDecoderFactory.openFromStream(inputStream)

    fun openFromUri(context: Context, uriString: String): Result<DxrPcmAudioDecoder> =
        DxrAudioDecoderFactory.openFromUri(context, uriString)

    fun inspectFile(file: File): Result<DxrDecodedAudioInfo> =
        DxrAudioDecoderFactory.inspectFile(file)

    fun inspectStream(inputStream: InputStream): Result<DxrDecodedAudioInfo> =
        DxrAudioDecoderFactory.inspectStream(inputStream)

    fun inspectUri(context: Context, uriString: String): Result<DxrDecodedAudioInfo> =
        DxrAudioDecoderFactory.inspectUri(context, uriString)

    /**
     * Classifies an audio/container header byte buffer strictly into [DxrAudioSupportTier.SUPPORTED],
     * [DxrAudioSupportTier.RECOGNIZED], or [DxrAudioSupportTier.UNSUPPORTED].
     *
     * Recognized formats (OGG, M4A/MP4/AAC, AIFF, WMA, WebM, MIDI) are NEVER reported as SUPPORTED.
     */
    fun classifyHeader(header: ByteArray, length: Int = header.size): DxrAudioHeaderClassification {
        return when (val det = DxrAudioFormatDetector.detectBytes(header, length)) {
            is DxrFormatDetectionResult.Supported -> DxrAudioHeaderClassification(
                tier = DxrAudioSupportTier.SUPPORTED,
                formatCode = det.format.name,
                formatLabel = det.format.displayLabel,
                reason = "Verified ${det.format.displayLabel} header supported by DXR shared decoder.",
                supportedFormat = det.format
            )
            is DxrFormatDetectionResult.Unsupported -> {
                val hint = det.detectedContainer?.uppercase().orEmpty()
                when {
                    hint.contains("DRM") || hint.contains("ENCRYPTED") -> DxrAudioHeaderClassification(
                        tier = DxrAudioSupportTier.UNSUPPORTED,
                        formatCode = "DRM",
                        formatLabel = "Encrypted / DRM Audio",
                        reason = det.reason
                    )
                    hint.contains("OGG") -> DxrAudioHeaderClassification(
                        tier = DxrAudioSupportTier.RECOGNIZED,
                        formatCode = "OGG",
                        formatLabel = "Ogg Vorbis / Opus Audio",
                        reason = "Ogg container recognized. Playback engine is not integrated — convert to WAV, MP3, or FLAC."
                    )
                    hint.contains("MP4") || hint.contains("M4A") || hint.contains("AAC") -> DxrAudioHeaderClassification(
                        tier = DxrAudioSupportTier.RECOGNIZED,
                        formatCode = "M4A",
                        formatLabel = "MP4 / M4A / AAC Audio",
                        reason = "MP4/M4A/AAC container recognized. Playback engine is not integrated — convert to WAV, MP3, or FLAC."
                    )
                    hint.contains("AIFF") -> DxrAudioHeaderClassification(
                        tier = DxrAudioSupportTier.RECOGNIZED,
                        formatCode = "AIFF",
                        formatLabel = "AIFF Audio",
                        reason = "AIFF header recognized. Playback engine is not integrated — convert to WAV, MP3, or FLAC."
                    )
                    hint.contains("WMA") || hint.contains("ASF") -> DxrAudioHeaderClassification(
                        tier = DxrAudioSupportTier.RECOGNIZED,
                        formatCode = "WMA",
                        formatLabel = "Windows Media Audio (WMA)",
                        reason = "WMA/ASF container recognized. Playback engine is not integrated — convert to WAV, MP3, or FLAC."
                    )
                    hint.contains("WEBM") || hint.contains("MATROSKA") -> DxrAudioHeaderClassification(
                        tier = DxrAudioSupportTier.RECOGNIZED,
                        formatCode = "WEBM",
                        formatLabel = "WebM / Matroska Audio",
                        reason = "WebM/Matroska container recognized. Playback engine is not integrated — convert to WAV, MP3, or FLAC."
                    )
                    hint.contains("MIDI") -> DxrAudioHeaderClassification(
                        tier = DxrAudioSupportTier.RECOGNIZED,
                        formatCode = "MID",
                        formatLabel = "Standard MIDI File",
                        reason = "Standard MIDI file recognized. Import MIDI files in the MIDI Studio workspace."
                    )
                    hint.contains("MPEG LAYER I") || hint.contains("MP1") || hint.contains("MP2") -> DxrAudioHeaderClassification(
                        tier = DxrAudioSupportTier.RECOGNIZED,
                        formatCode = "MP2",
                        formatLabel = "MPEG Layer I/II Audio",
                        reason = "MPEG Layer I/II stream recognized, but only MPEG Layer III (.mp3), WAV, and FLAC are supported for playback."
                    )
                    else -> DxrAudioHeaderClassification(
                        tier = DxrAudioSupportTier.UNSUPPORTED,
                        formatCode = det.detectedContainer ?: "UNKNOWN",
                        formatLabel = det.detectedContainer ?: "Unsupported File",
                        reason = det.reason
                    )
                }
            }
        }
    }
}

/**
 * Bounded streaming float PCM reader + linear-interpolation sample-rate converter wrapping any
 * [DxrPcmAudioDecoder] (WAV, MP3, or FLAC).
 *
 * Guarantees:
 * - Constant bounded heap footprint (`sourceChunkFrames` interleaved floats, default 2048 frames).
 * - Never loads entire audio files into RAM.
 * - Preserves original source metadata ([sourceInfo]) separately from normalized playback
 *   [outputSampleRate] and stereo output (`outLeft` / `outRight`).
 * - Handles mono -> stereo upmix cleanly (`L = R = mono`) and stereo preservation (`L, R`).
 * - Supports sample-accurate seeking via [seekToSourceFrame] (native seek when available, with
 *   safe forward-skip fallback for non-seekable streams).
 */
class DxrStreamingPcmResampler(
    private val decoder: DxrPcmAudioDecoder,
    val outputSampleRate: Int,
    sourceChunkFrames: Int = DEFAULT_SOURCE_CHUNK_FRAMES
) : Closeable {

    val sourceInfo: DxrDecodedAudioInfo = decoder.info
    val sourceSampleRate: Int = sourceInfo.sampleRate.coerceAtLeast(8_000)
    val sourceChannels: Int = sourceInfo.channels.coerceIn(1, 2)
    val stepRatio: Double = sourceSampleRate.toDouble() / outputSampleRate.coerceAtLeast(8_000).toDouble()

    private val chunkFrames = sourceChunkFrames.coerceIn(256, 8192)
    private val interleavedBuf = FloatArray(chunkFrames * sourceChannels)

    private var bufStartSourceFrame: Long = 0L
    private var bufValidFrames: Int = 0
    private var eofReached: Boolean = false
    private var closed: Boolean = false

    private var srcPos: Double = 0.0
    private var hasLastSample: Boolean = false
    private var lastSampleL: Float = 0f
    private var lastSampleR: Float = 0f

    val isEof: Boolean get() = eofReached
    val currentSourceFrame: Double get() = srcPos

    /**
     * Seeks the underlying decoder to [targetSourceFrame] (clamped to `>= 0`).
     * Uses native/file random-access seek when supported by the decoder, or forward-skips
     * bounded chunks if the stream is forward-only.
     */
    fun seekToSourceFrame(targetSourceFrame: Long): Boolean {
        return seekToSourcePosition(targetSourceFrame.coerceAtLeast(0L).toDouble())
    }

    /**
     * Seeks the underlying decoder to [exactSourcePos] (preserving fractional sub-sample phase
     * for sample-accurate resampled playback alignment).
     */
    fun seekToSourcePosition(exactSourcePos: Double): Boolean {
        if (closed) return false
        val safePos = exactSourcePos.coerceAtLeast(0.0)
        val target = floor(safePos).toLong()
        val frac = (safePos - target.toDouble()).coerceIn(0.0, 0.9999999)
        bufValidFrames = 0
        hasLastSample = false
        lastSampleL = 0f
        lastSampleR = 0f
        eofReached = false

        if (decoder.seekToFrame(target)) {
            bufStartSourceFrame = target
            srcPos = target.toDouble() + frac
            return true
        }

        // Non-seekable stream fallback: only forward skipping from current decoder frame is possible
        val current = decoder.currentFrame()
        if (target < current) {
            bufStartSourceFrame = current
            srcPos = current.toDouble()
            return false
        }
        var remaining = target - current
        while (remaining > 0L) {
            val toRead = min(remaining, chunkFrames.toLong()).toInt()
            val read = decoder.readInterleavedFloats(interleavedBuf, toRead)
            if (read <= 0) {
                eofReached = true
                break
            }
            remaining -= read.toLong()
        }
        val actual = decoder.currentFrame()
        bufStartSourceFrame = actual
        srcPos = if (actual == target) actual.toDouble() + frac else actual.toDouble()
        return !eofReached
    }

    /**
     * Reads up to [maxOutputFrames] resampled stereo float PCM frames into `outLeft` / `outRight`
     * starting at index `0`. Returns the number of output frames written (`0` indicates EOF).
     */
    fun readStereoResampled(
        outLeft: FloatArray,
        outRight: FloatArray,
        maxOutputFrames: Int,
        isCancelled: () -> Boolean = { false }
    ): Int {
        if (closed || eofReached || maxOutputFrames <= 0) return 0
        val limit = min(maxOutputFrames, min(outLeft.size, outRight.size))
        var produced = 0

        while (produced < limit) {
            if (isCancelled()) break

            val idx0 = floor(srcPos).toLong()
            val frac = (srcPos - idx0.toDouble()).toFloat()
            val idx1 = idx0 + 1L

            if (!ensureSourceFrameAvailable(idx0)) {
                eofReached = true
                break
            }

            val (l0, r0) = readCachedStereoSample(idx0)
            val (l1, r1) = if (ensureSourceFrameAvailable(idx1)) {
                readCachedStereoSample(idx1)
            } else {
                l0 to r0
            }

            outLeft[produced] = l0 + (l1 - l0) * frac
            outRight[produced] = r0 + (r1 - r0) * frac
            produced++
            srcPos += stepRatio
        }
        return produced
    }

    private fun ensureSourceFrameAvailable(frameIndex: Long): Boolean {
        if (frameIndex < bufStartSourceFrame) {
            return hasLastSample && frameIndex == bufStartSourceFrame - 1L
        }
        while (frameIndex >= bufStartSourceFrame + bufValidFrames.toLong()) {
            if (eofReached) return false
            if (bufValidFrames > 0) {
                val lastIdx = bufValidFrames - 1
                if (sourceChannels == 1) {
                    val m = interleavedBuf[lastIdx]
                    lastSampleL = m
                    lastSampleR = m
                } else {
                    lastSampleL = interleavedBuf[lastIdx * 2]
                    lastSampleR = interleavedBuf[lastIdx * 2 + 1]
                }
                hasLastSample = true
                bufStartSourceFrame += bufValidFrames.toLong()
                bufValidFrames = 0
            }
            val read = decoder.readInterleavedFloats(interleavedBuf, chunkFrames)
            if (read <= 0) {
                eofReached = true
                return false
            }
            bufValidFrames = read
        }
        return true
    }

    private fun readCachedStereoSample(frameIndex: Long): Pair<Float, Float> {
        if (frameIndex == bufStartSourceFrame - 1L && hasLastSample) {
            return lastSampleL to lastSampleR
        }
        val rel = (frameIndex - bufStartSourceFrame).toInt().coerceIn(0, max(0, bufValidFrames - 1))
        return if (sourceChannels == 1) {
            val m = interleavedBuf[rel]
            m to m
        } else {
            val base = rel * 2
            interleavedBuf[base] to interleavedBuf[base + 1]
        }
    }

    override fun close() {
        if (!closed) {
            closed = true
            runCatching { decoder.close() }
        }
    }

    companion object {
        const val DEFAULT_SOURCE_CHUNK_FRAMES = 2048
    }
}
