package studio.dxr.pluginstudio.audio

import android.content.Context
import studio.dxr.pluginstudio.audio.decoder.DxrSharedAudioDecoder
import studio.dxr.pluginstudio.autotune.decoder.DxrPcmAudioDecoder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

data class WavMetadata(
    val sampleRate: Int,
    val channels: Int,
    val bitDepth: Int,
    val audioFormat: Int,
    val dataSizeBytes: Int,
    val durationMs: Long
)

data class DecodedWavSample(
    val name: String,
    val uriString: String,
    val sampleRate: Int,
    val monoSamples: FloatArray,
    val metadata: WavMetadata,
    val leftSamples: FloatArray? = null,
    val rightSamples: FloatArray? = null,
    val formatName: String = "WAV",
    val wasTruncatedByMemoryCap: Boolean = false
) {
    val isStereo: Boolean
        get() = leftSamples != null && rightSamples != null &&
            leftSamples.size == rightSamples.size && leftSamples.size >= 2

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DecodedWavSample) return false
        return uriString == other.uriString && sampleRate == other.sampleRate && formatName == other.formatName
    }

    override fun hashCode(): Int = 31 * uriString.hashCode() + formatName.hashCode()
}

object WavDecoder {

    const val MAX_SAMPLER_FRAMES = 44100 * 12 // Cap at ~12 seconds @ 44.1 kHz (~4.2 MB stereo float max)
    private const val STREAM_READ_CHUNK_FRAMES = 4096

    fun parseMetadata(inputStream: InputStream): WavMetadata? {
        return try {
            val header = ByteArray(12)
            if (readFully(inputStream, header) < 12) return null
            val riff = String(header, 0, 4, Charsets.US_ASCII)
            val wave = String(header, 8, 4, Charsets.US_ASCII)
            if (riff != "RIFF" || wave != "WAVE") return null

            var audioFormat = 1
            var channels = 1
            var sampleRate = 44100
            var bitDepth = 16
            var dataSizeBytesLong = 0L
            var foundFmt = false
            var foundData = false

            val chunkHeader = ByteArray(8)
            while (readFully(inputStream, chunkHeader) == 8) {
                val chunkId = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                val chunkSize = ByteBuffer.wrap(chunkHeader, 4, 4)
                    .order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                val paddedSize = chunkSize + (chunkSize and 1L)

                when (chunkId) {
                    "fmt " -> {
                        if (chunkSize < 16L) return null
                        val toRead = min(chunkSize, 64L).toInt()
                        val fmtBytes = ByteArray(toRead)
                        if (readFully(inputStream, fmtBytes) < 16) return null
                        val bb = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
                        var formatTag = bb.short.toInt() and 0xFFFF
                        channels = bb.short.toInt() and 0xFFFF
                        sampleRate = bb.int
                        bb.int // byteRate
                        bb.short // blockAlign
                        bitDepth = bb.short.toInt() and 0xFFFF
                        // Resolve WAVE_FORMAT_EXTENSIBLE (0xFFFE) true subformat tag if present
                        if (formatTag == 0xFFFE && fmtBytes.size >= 26) {
                            formatTag = ByteBuffer.wrap(fmtBytes, 24, 2)
                                .order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                        }
                        audioFormat = formatTag
                        val remaining = paddedSize - fmtBytes.size.toLong()
                        if (remaining > 0L) skipFully(inputStream, remaining)
                        foundFmt = true
                        if (foundData) break
                    }
                    "data" -> {
                        dataSizeBytesLong = chunkSize
                        foundData = true
                        if (foundFmt) break
                        // Rare case: data chunk appeared before fmt chunk; skip payload without buffering in RAM
                        if (paddedSize > 0L) skipFully(inputStream, paddedSize)
                    }
                    else -> {
                        if (paddedSize > 0L) skipFully(inputStream, paddedSize)
                    }
                }
            }

            if (!foundFmt || !foundData || channels !in 1..16 || sampleRate !in 4000..384000 || bitDepth <= 0) {
                return null
            }
            val bytesPerSample = (bitDepth / 8).coerceAtLeast(1)
            val bytesPerFrame = channels.toLong() * bytesPerSample.toLong()
            val totalFrames = if (bytesPerFrame > 0L) dataSizeBytesLong / bytesPerFrame else 0L
            val durationMs = if (sampleRate > 0) (totalFrames * 1000L) / sampleRate.toLong() else 0L
            WavMetadata(
                sampleRate = sampleRate,
                channels = channels,
                bitDepth = bitDepth,
                audioFormat = audioFormat,
                dataSizeBytes = dataSizeBytesLong.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                durationMs = durationMs
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Decodes a supported WAV, MP3, or FLAC audio URI into a bounded [DecodedWavSample] for the
     * DXR Sampler using the shared [DxrSharedAudioDecoder] architecture.
     */
    fun decodeFromUri(
        context: Context,
        uriString: String,
        displayName: String,
        maxFrames: Int = MAX_SAMPLER_FRAMES
    ): Result<DecodedWavSample> {
        return DxrSharedAudioDecoder.openFromUri(context, uriString).mapCatching { decoder ->
            decoder.use { decodeFromDecoder(it, uriString, displayName, maxFrames) }
        }
    }

    /**
     * Decodes a local WAV, MP3, or FLAC [File] into a bounded [DecodedWavSample] for the DXR Sampler
     * (pure JVM + Host-JNI testable).
     */
    fun decodeFromFile(
        file: File,
        displayName: String = file.name,
        maxFrames: Int = MAX_SAMPLER_FRAMES
    ): Result<DecodedWavSample> {
        return DxrSharedAudioDecoder.openFromFile(file).mapCatching { decoder ->
            decoder.use { decodeFromDecoder(it, "file://${file.absolutePath}", displayName, maxFrames) }
        }
    }

    /**
     * Decodes a WAV, MP3, or FLAC [InputStream] into a bounded [DecodedWavSample] via [DxrSharedAudioDecoder].
     */
    fun decodeFromStream(
        inputStream: InputStream,
        uriString: String,
        displayName: String,
        maxFrames: Int = MAX_SAMPLER_FRAMES
    ): Result<DecodedWavSample> {
        return DxrSharedAudioDecoder.openFromStream(inputStream).mapCatching { decoder ->
            decoder.use { decodeFromDecoder(it, uriString, displayName, maxFrames) }
        }
    }

    /**
     * Streams up to [maxFrames] float PCM frames from any [DxrPcmAudioDecoder] (WAV, MP3, or FLAC)
     * in fixed-size chunks, preserving separate Left/Right stereo channels while also producing a
     * mono mixdown in [DecodedWavSample.monoSamples].
     */
    fun decodeFromDecoder(
        decoder: DxrPcmAudioDecoder,
        uriString: String,
        displayName: String,
        maxFrames: Int = MAX_SAMPLER_FRAMES
    ): DecodedWavSample {
        val info = decoder.info
        val channels = info.channels.coerceIn(1, 2)
        val sampleRate = info.sampleRate.coerceIn(8_000, 192_000)
        val capFrames = maxFrames.coerceIn(64, MAX_SAMPLER_FRAMES)

        val initialCapacity = if (info.totalFrames > 0L) {
            min(info.totalFrames, capFrames.toLong()).toInt().coerceAtLeast(1)
        } else {
            min(capFrames, sampleRate * 2)
        }

        var monoBuf = FloatArray(initialCapacity)
        var leftBuf = if (channels == 2) FloatArray(initialCapacity) else null
        var rightBuf = if (channels == 2) FloatArray(initialCapacity) else null
        val chunkBuf = FloatArray(STREAM_READ_CHUNK_FRAMES * channels)

        var framesCollected = 0
        var truncatedByCap = false

        while (framesCollected < capFrames) {
            val remainingCap = capFrames - framesCollected
            val toRead = min(STREAM_READ_CHUNK_FRAMES, remainingCap)
            val read = decoder.readInterleavedFloats(chunkBuf, toRead)
            if (read <= 0) break

            val needed = framesCollected + read
            if (needed > monoBuf.size) {
                val nextSize = min(capFrames, maxOf(needed, monoBuf.size * 2))
                monoBuf = monoBuf.copyOf(nextSize)
                if (leftBuf != null && rightBuf != null) {
                    leftBuf = leftBuf.copyOf(nextSize)
                    rightBuf = rightBuf.copyOf(nextSize)
                }
            }

            if (channels == 1) {
                for (f in 0 until read) {
                    val s = chunkBuf[f].let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
                    monoBuf[framesCollected + f] = s
                }
            } else {
                val lArr = leftBuf!!
                val rArr = rightBuf!!
                for (f in 0 until read) {
                    val base = f * 2
                    val l = chunkBuf[base].let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
                    val r = chunkBuf[base + 1].let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
                    lArr[framesCollected + f] = l
                    rArr[framesCollected + f] = r
                    monoBuf[framesCollected + f] = ((l + r) * 0.5f).coerceIn(-1f, 1f)
                }
            }
            framesCollected += read
        }

        if (framesCollected == 0) {
            error("Audio file contains no decodable PCM frames.")
        }

        // Detect if source exceeds the bounded sampler frame cap
        if (framesCollected >= capFrames) {
            truncatedByCap = if (info.totalFrames > 0L) {
                info.totalFrames > capFrames.toLong()
            } else {
                decoder.readInterleavedFloats(chunkBuf, 1) > 0
            }
        }

        val finalMono = if (framesCollected == monoBuf.size) monoBuf else monoBuf.copyOf(framesCollected)
        val finalLeft = leftBuf?.let { if (framesCollected == it.size) it else it.copyOf(framesCollected) }
        val finalRight = rightBuf?.let { if (framesCollected == it.size) it else it.copyOf(framesCollected) }

        val effectiveTotalFrames = if (info.totalFrames > 0L) info.totalFrames else framesCollected.toLong()
        val durationMs = if (info.durationMs > 0L) {
            info.durationMs
        } else {
            (effectiveTotalFrames * 1000L) / sampleRate.toLong()
        }
        val bitDepth = info.bitDepth.coerceAtLeast(16)
        val approxDataBytes = (effectiveTotalFrames * channels.toLong() * (bitDepth / 8).coerceAtLeast(2).toLong())
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

        val metadata = WavMetadata(
            sampleRate = sampleRate,
            channels = channels,
            bitDepth = bitDepth,
            audioFormat = info.audioFormatTag,
            dataSizeBytes = approxDataBytes,
            durationMs = durationMs
        )
        return DecodedWavSample(
            name = displayName,
            uriString = uriString,
            sampleRate = sampleRate,
            monoSamples = finalMono,
            metadata = metadata,
            leftSamples = finalLeft,
            rightSamples = finalRight,
            formatName = info.format.name,
            wasTruncatedByMemoryCap = truncatedByCap
        )
    }

    /**
     * Writes a genuine 16-bit PCM mono WAV file to disk (used for bundled starter factory samples).
     */
    fun writeMonoPcm16Wav(file: File, samples: FloatArray, sampleRate: Int = 44100) {
        val dataSize = samples.size * 2
        val byteRate = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM fmt chunk size
            putShort(1) // PCM
            putShort(1) // Mono
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2) // Block align
            putShort(16) // Bits per sample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        val pcmBuffer = ByteArrayOutputStream(dataSize)
        val tmp = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) {
            val clamped = (s.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            tmp.clear()
            tmp.putShort(clamped)
            pcmBuffer.write(tmp.array())
        }

        file.parentFile?.mkdirs()
        FileOutputStream(file).use { out ->
            out.write(header)
            out.write(pcmBuffer.toByteArray())
        }
    }

    /**
     * Writes a genuine 16-bit PCM stereo WAV file to disk.
     */
    fun writeStereoPcm16Wav(
        file: File,
        leftSamples: FloatArray,
        rightSamples: FloatArray,
        sampleRate: Int = 44100
    ) {
        val frameCount = min(leftSamples.size, rightSamples.size)
        val dataSize = frameCount * 4 // 2 channels * 2 bytes
        val byteRate = sampleRate * 4
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM fmt chunk size
            putShort(1) // PCM
            putShort(2) // Stereo
            putInt(sampleRate)
            putInt(byteRate)
            putShort(4) // Block align (2ch * 16bit)
            putShort(16) // Bits per sample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        val pcmBuffer = ByteArrayOutputStream(dataSize)
        val tmp = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frameCount) {
            val l = (leftSamples[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            val r = (rightSamples[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            tmp.clear()
            tmp.putShort(l)
            tmp.putShort(r)
            pcmBuffer.write(tmp.array())
        }

        file.parentFile?.mkdirs()
        FileOutputStream(file).use { out ->
            out.write(header)
            out.write(pcmBuffer.toByteArray())
        }
    }

    /**
     * Generates genuine local 16-bit PCM factory WAV files (mono and stereo) in internal storage
     * so users can immediately test AudioTrack WAV playback, pause/resume, progress, and sampler.
     */
    fun ensureBundledFactoryWavs(context: Context): List<File> {
        val dir = File(context.filesDir, "factory_samples").apply { mkdirs() }
        val sampleRate = 44100

        val stereoPadFile = File(dir, "DXR_Stereo_Studio_Pad.wav")
        if (!stereoPadFile.exists()) {
            val count = (sampleRate * 4.2).toInt()
            val left = FloatArray(count)
            val right = FloatArray(count)
            val freqs = doubleArrayOf(220.0, 261.6256, 329.6276, 391.9954) // Am7 lush pad
            for (i in 0 until count) {
                val t = i.toDouble() / sampleRate
                val fadeIn = min(1.0, t / 0.35)
                val fadeOut = min(1.0, (4.2 - t).coerceAtLeast(0.0) / 0.85)
                val env = fadeIn * fadeOut
                val panLfo = 0.5 + 0.35 * sin(2 * PI * 0.45 * t)
                var sigL = 0.0
                var sigR = 0.0
                for ((idx, f) in freqs.withIndex()) {
                    val detune = 1.0 + (idx - 1.5) * 0.0025
                    sigL += sin(2 * PI * f * t) * 0.22
                    sigR += sin(2 * PI * f * detune * t + 0.7) * 0.22
                }
                left[i] = (sigL * env * (0.65 + 0.35 * panLfo)).toFloat()
                right[i] = (sigR * env * (1.0 - 0.35 * panLfo)).toFloat()
            }
            writeStereoPcm16Wav(stereoPadFile, left, right, sampleRate)
        }

        val chordFile = File(dir, "DXR_Warm_Synth_C4.wav")
        if (!chordFile.exists()) {
            val count = (sampleRate * 1.4).toInt()
            val buf = FloatArray(count) { i ->
                val t = i.toDouble() / sampleRate
                val env = (min(1.0, t / 0.015) * exp(-t * 2.2))
                val f0 = 261.6256 // C4
                val sig = 0.55 * sin(2 * PI * f0 * t) +
                    0.28 * sin(2 * PI * f0 * 2.0 * t + 0.4 * sin(2 * PI * 3.0 * t)) +
                    0.15 * sin(2 * PI * f0 * 3.0 * t) * exp(-t * 4.5)
                (sig * env * 0.85).toFloat()
            }
            writeMonoPcm16Wav(chordFile, buf, sampleRate)
        }

        val pluckFile = File(dir, "DXR_Analog_Pluck_C4.wav")
        if (!pluckFile.exists()) {
            val count = (sampleRate * 0.9).toInt()
            val buf = FloatArray(count) { i ->
                val t = i.toDouble() / sampleRate
                val env = min(1.0, t / 0.005) * exp(-t * 5.2)
                val f0 = 261.6256
                val brightness = exp(-t * 8.0)
                val sig = 0.5 * sin(2 * PI * f0 * t) +
                    0.3 * brightness * sin(2 * PI * f0 * 2.0 * t) +
                    0.2 * brightness * sin(2 * PI * f0 * 3.0 * t) +
                    0.12 * brightness * sin(2 * PI * f0 * 4.0 * t)
                (sig * env * 0.9).toFloat()
            }
            writeMonoPcm16Wav(pluckFile, buf, sampleRate)
        }

        val kickFile = File(dir, "DXR_Studio_SubKick.wav")
        if (!kickFile.exists()) {
            val count = (sampleRate * 0.55).toInt()
            var phase = 0.0
            val buf = FloatArray(count) { i ->
                val t = i.toDouble() / sampleRate
                val freq = 48.0 + 145.0 * exp(-t * 36.0)
                phase += 2.0 * PI * freq / sampleRate
                val env = min(1.0, t / 0.002) * exp(-t * 8.5)
                val click = 0.25 * sin(2 * PI * 1400.0 * t) * exp(-t * 90.0)
                ((sin(phase) * env + click) * 0.92).toFloat()
            }
            writeMonoPcm16Wav(kickFile, buf, sampleRate)
        }

        return listOf(stereoPadFile, chordFile, pluckFile, kickFile)
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = input.read(buffer, total, buffer.size - total)
            if (read == -1) break
            total += read
        }
        return total
    }

    private fun skipFully(input: InputStream, bytes: Long) {
        var remaining = bytes
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped <= 0) {
                if (input.read() == -1) break
                remaining -= 1
            } else {
                remaining -= skipped
            }
        }
    }
}
