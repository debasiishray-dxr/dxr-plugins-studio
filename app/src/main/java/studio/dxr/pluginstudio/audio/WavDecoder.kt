package studio.dxr.pluginstudio.audio

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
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
    val metadata: WavMetadata
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DecodedWavSample) return false
        return uriString == other.uriString && sampleRate == other.sampleRate
    }

    override fun hashCode(): Int = uriString.hashCode()
}

object WavDecoder {

    private const val MAX_DECODE_SAMPLES = 44100 * 12 // Cap at ~12 seconds for responsive RAM usage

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

    fun decodeFromUri(context: Context, uriString: String, displayName: String): Result<DecodedWavSample> {
        return runCatching {
            val stream: InputStream = if (uriString.startsWith("file://")) {
                FileInputStream(File(Uri.parse(uriString).path ?: error("Invalid file path")))
            } else {
                context.contentResolver.openInputStream(Uri.parse(uriString))
                    ?: error("Unable to open WAV audio stream")
            }
            stream.use { input ->
                decodeStream(input, uriString, displayName)
            }
        }
    }

    private fun decodeStream(inputStream: InputStream, uriString: String, displayName: String): DecodedWavSample {
        val header = ByteArray(12)
        if (readFully(inputStream, header) < 12) error("File too short for WAV header")
        val riff = String(header, 0, 4, Charsets.US_ASCII)
        val wave = String(header, 8, 4, Charsets.US_ASCII)
        if (riff != "RIFF" || wave != "WAVE") error("Invalid RIFF/WAVE signature")

        var audioFormat = 1
        var channels = 1
        var sampleRate = 44100
        var bitDepth = 16
        var dataSize = 0
        var foundFmt = false
        var foundData = false

        val chunkHeader = ByteArray(8)
        while (readFully(inputStream, chunkHeader) == 8) {
            val chunkId = String(chunkHeader, 0, 4, Charsets.US_ASCII)
            val chunkSize = ByteBuffer.wrap(chunkHeader, 4, 4)
                .order(ByteOrder.LITTLE_ENDIAN).int.coerceAtLeast(0)

            when (chunkId) {
                "fmt " -> {
                    val fmtBytes = ByteArray(min(chunkSize, 64))
                    if (readFully(inputStream, fmtBytes) < 16) error("Truncated WAV fmt chunk")
                    val bb = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
                    audioFormat = bb.short.toInt() and 0xFFFF
                    channels = bb.short.toInt() and 0xFFFF
                    sampleRate = bb.int
                    bb.int
                    bb.short
                    bitDepth = bb.short.toInt() and 0xFFFF
                    val remaining = chunkSize - fmtBytes.size
                    if (remaining > 0) skipFully(inputStream, remaining.toLong())
                    foundFmt = true
                }
                "data" -> {
                    dataSize = chunkSize
                    foundData = true
                    break
                }
                else -> {
                    skipFully(inputStream, chunkSize.toLong() + (chunkSize and 1))
                }
            }
        }

        if (!foundFmt || !foundData) error("Missing fmt or data chunk in WAV file")
        if (audioFormat != 1 && audioFormat != 3) {
            error("Unsupported WAV codec (format=$audioFormat). Standard PCM & Float WAV are supported.")
        }

        val bytesPerSample = (bitDepth / 8).coerceAtLeast(1)
        val bytesPerFrame = bytesPerSample * channels.coerceAtLeast(1)
        val totalFramesInFile = if (bytesPerFrame > 0) dataSize / bytesPerFrame else 0
        val framesToRead = min(totalFramesInFile, MAX_DECODE_SAMPLES)
        val rawBytes = ByteArray(framesToRead * bytesPerFrame)
        val actuallyRead = readFully(inputStream, rawBytes)
        val actualFrames = actuallyRead / bytesPerFrame

        val mono = FloatArray(actualFrames)
        val bb = ByteBuffer.wrap(rawBytes, 0, actualFrames * bytesPerFrame).order(ByteOrder.LITTLE_ENDIAN)

        for (frame in 0 until actualFrames) {
            var sum = 0f
            for (ch in 0 until channels) {
                val sample = when {
                    audioFormat == 3 && bitDepth == 32 -> bb.float.coerceIn(-1f, 1f)
                    bitDepth == 8 -> ((bb.get().toInt() and 0xFF) - 128) / 128f
                    bitDepth == 16 -> bb.short.toFloat() / 32768f
                    bitDepth == 24 -> {
                        val b0 = bb.get().toInt() and 0xFF
                        val b1 = bb.get().toInt() and 0xFF
                        val b2 = bb.get().toInt()
                        val value = (b2 shl 16) or (b1 shl 8) or b0
                        value / 8388608f
                    }
                    bitDepth == 32 -> bb.int.toFloat() / 2147483648f
                    else -> {
                        repeat(bytesPerSample) { bb.get() }
                        0f
                    }
                }
                sum += sample
            }
            mono[frame] = (sum / channels.coerceAtLeast(1)).coerceIn(-1f, 1f)
        }

        val durationMs = if (sampleRate > 0) (totalFramesInFile.toLong() * 1000L) / sampleRate else 0L
        val metadata = WavMetadata(
            sampleRate = sampleRate,
            channels = channels,
            bitDepth = bitDepth,
            audioFormat = audioFormat,
            dataSizeBytes = dataSize,
            durationMs = durationMs
        )
        return DecodedWavSample(
            name = displayName,
            uriString = uriString,
            sampleRate = sampleRate,
            monoSamples = mono,
            metadata = metadata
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
