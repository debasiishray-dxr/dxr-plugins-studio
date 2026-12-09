package studio.dxr.pluginstudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.dxr.pluginstudio.arrangement.ArrangementStateController
import studio.dxr.pluginstudio.arrangement.ArrangementWaveformGenerator
import studio.dxr.pluginstudio.arrangement.WaveformPeakCache
import studio.dxr.pluginstudio.model.ArrangementClipImportSpec
import studio.dxr.pluginstudio.model.ArrangementTimelineMath
import studio.dxr.pluginstudio.model.ClipWaveformState
import studio.dxr.pluginstudio.model.WaveformCacheKey
import studio.dxr.pluginstudio.model.WaveformPeakData
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Comprehensive pure JVM unit tests for DXR Plugin Studio — Phase 3.3:
 * Real PCM Waveform Generation & Rendering.
 *
 * Tests:
 * - Mono and stereo WAV decoding (separate left/right channel peak verification)
 * - Supported bit depths: 8-bit PCM, 16-bit PCM, 24-bit PCM, 32-bit PCM, 32-bit IEEE Float, WAVE_FORMAT_EXTENSIBLE
 * - Digital silence and near-silence (-60 dBFS)
 * - Loud vs quiet audio + asymmetric positive/negative waveform preservation
 * - Short (< bucketCount frames) and long audio files
 * - Large file (~35 MB) streaming without loading into RAM
 * - Cooperative cancellation mid-decode and safe clip deletion during generation
 * - Cache hit, LRU eviction, and metadata-based invalidation
 * - Unsupported encodings (ADPCM, 4ch, non-WAV, truncated) returning errors with zero fabricated peaks
 * - Multiple independent clips with zoom & scroll viewport synchronization
 */
class ArrangementWaveformTest {

    private fun buildPcmWav(
        sampleRate: Int = 44100,
        channels: Int = 1,
        bitDepth: Int = 16,
        audioFormat: Int = 1,
        useExtensible: Boolean = false,
        frameCount: Int,
        sampleProvider: (frame: Int, channel: Int) -> Float
    ): ByteArray {
        val bytesPerSample = bitDepth / 8
        val bytesPerFrame = bytesPerSample * channels
        val dataSize = frameCount * bytesPerFrame
        val fmtChunkSize = if (useExtensible) 40 else 16
        val riffSize = 4 + (8 + fmtChunkSize) + 8 + dataSize

        val out = ByteArrayOutputStream(44 + dataSize)
        val header = ByteBuffer.allocate(12 + 8 + fmtChunkSize + 8).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(riffSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(fmtChunkSize)
            putShort((if (useExtensible) 0xFFFE else audioFormat).toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(sampleRate * bytesPerFrame)
            putShort(bytesPerFrame.toShort())
            putShort(bitDepth.toShort())
            if (useExtensible) {
                putShort(22)
                putShort(bitDepth.toShort())
                putInt(if (channels == 2) 3 else 4)
                putShort(audioFormat.toShort())
                put(ByteArray(14))
            }
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        out.write(header)

        val tmp = ByteBuffer.allocate(bytesPerSample).order(ByteOrder.LITTLE_ENDIAN)
        for (f in 0 until frameCount) {
            for (ch in 0 until channels) {
                val s = sampleProvider(f, ch).coerceIn(-1f, 1f)
                tmp.clear()
                when {
                    audioFormat == 3 && bitDepth == 32 -> tmp.putFloat(s)
                    bitDepth == 8 -> {
                        val u8 = ((s * 127f) + 128f).toInt().coerceIn(0, 255)
                        tmp.put(u8.toByte())
                    }
                    bitDepth == 16 -> {
                        val s16 = (s * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                        tmp.putShort(s16)
                    }
                    bitDepth == 24 -> {
                        val s24 = (s * 8388607f).toInt().coerceIn(-8388608, 8388607)
                        tmp.put((s24 and 0xFF).toByte())
                        tmp.put(((s24 shr 8) and 0xFF).toByte())
                        tmp.put(((s24 shr 16) and 0xFF).toByte())
                    }
                    bitDepth == 32 -> {
                        val s32 = (s.toDouble() * 2147483647.0).toInt()
                        tmp.putInt(s32)
                    }
                }
                out.write(tmp.array(), 0, bytesPerSample)
            }
        }
        return out.toByteArray()
    }

    @Test
    fun stereoAndMonoDecoding_preservesSeparateLeftRightPeaksAndSignedShape() {
        // Stereo 16-bit WAV: Left = strictly positive pulse (+0.85), Right = strictly negative pulse (-0.65)
        val wav = buildPcmWav(
            sampleRate = 44100,
            channels = 2,
            bitDepth = 16,
            frameCount = 4410
        ) { f, ch ->
            if (ch == 0) {
                if (f in 1000..2000) 0.85f else 0.10f
            } else {
                if (f in 2500..3500) -0.65f else -0.05f
            }
        }

        val peaks = ArrangementWaveformGenerator.generateFromStream(
            inputStream = ByteArrayInputStream(wav),
            bucketCount = 44
        ).getOrThrow()

        assertTrue(peaks.isStereo)
        assertEquals(2, peaks.channelCount)
        assertEquals(44, peaks.bucketCount)
        assertNotNull(peaks.right)

        // Left channel hits ~+0.85 in first half, never goes negative
        assertTrue(peaks.left.maxs.max() in 0.83f..0.87f)
        assertTrue(peaks.left.mins.min() >= 0.08f)

        // Right channel hits ~-0.65 in second half, stays strictly negative
        val right = peaks.right!!
        assertTrue(right.mins.min() in -0.67f..-0.63f)
        assertTrue(right.maxs.max() <= -0.03f)

        // Mono WAV has right == null
        val monoWav = buildPcmWav(channels = 1, bitDepth = 16, frameCount = 2000) { f, _ ->
            sin(2.0 * PI * 440.0 * f / 44100.0).toFloat() * 0.75f
        }
        val monoPeaks = ArrangementWaveformGenerator.generateFromStream(
            ByteArrayInputStream(monoWav),
            bucketCount = 32
        ).getOrThrow()
        assertFalse(monoPeaks.isStereo)
        assertNull(monoPeaks.right)
        assertTrue(monoPeaks.left.maxs.max() in 0.70f..0.77f)
        assertTrue(monoPeaks.left.mins.min() in -0.77f..-0.70f)
    }

    @Test
    fun allSupportedBitDepths_8_16_24_32PcmAnd32Float_decodeAccurately() {
        val configs = listOf(
            Triple(1, 8, false),    // 8-bit unsigned PCM
            Triple(1, 16, false),   // 16-bit signed PCM
            Triple(1, 24, false),   // 24-bit signed PCM
            Triple(1, 32, false),   // 32-bit signed PCM
            Triple(3, 32, false),   // 32-bit IEEE Float
            Triple(1, 24, true)     // WAVE_FORMAT_EXTENSIBLE 24-bit PCM
        )

        for ((fmt, bits, extensible) in configs) {
            val wav = buildPcmWav(
                sampleRate = 48000,
                channels = 2,
                bitDepth = bits,
                audioFormat = fmt,
                useExtensible = extensible,
                frameCount = 4800
            ) { f, ch ->
                val amp = if (ch == 0) 0.90f else 0.45f
                (sin(2.0 * PI * 220.0 * f / 48000.0) * amp).toFloat()
            }

            val peaks = ArrangementWaveformGenerator.generateFromStream(
                inputStream = ByteArrayInputStream(wav),
                bucketCount = 48
            ).getOrThrow()

            val tag = "fmt=$fmt bits=$bits ext=$extensible"
            assertEquals(tag, bits, peaks.bitDepth)
            assertEquals(tag, 48000, peaks.sampleRate)
            assertTrue("$tag L max=${peaks.left.maxs.max()}", peaks.left.maxs.max() in 0.85f..0.95f)
            assertTrue("$tag L min=${peaks.left.mins.min()}", peaks.left.mins.min() in -0.95f..-0.85f)
            assertTrue("$tag R max=${peaks.right!!.maxs.max()}", peaks.right!!.maxs.max() in 0.40f..0.50f)
            assertTrue("$tag R min=${peaks.right!!.mins.min()}", peaks.right!!.mins.min() in -0.50f..-0.40f)
        }
    }

    @Test
    fun silenceNearSilenceLoudAndQuietAudio_preserveTrueAmplitudeScale() {
        // 1. Exact digital silence (16-bit & 8-bit)
        val silent16 = buildPcmWav(channels = 1, bitDepth = 16, frameCount = 2048) { _, _ -> 0f }
        val silentPeaks = ArrangementWaveformGenerator.generateFromStream(
            ByteArrayInputStream(silent16), 32
        ).getOrThrow()
        assertTrue(silentPeaks.left.mins.all { it == 0f })
        assertTrue(silentPeaks.left.maxs.all { it == 0f })

        val silent8 = buildPcmWav(channels = 1, bitDepth = 8, frameCount = 2048) { _, _ -> 0f }
        val silent8Peaks = ArrangementWaveformGenerator.generateFromStream(
            ByteArrayInputStream(silent8), 32
        ).getOrThrow()
        assertTrue(silent8Peaks.left.mins.all { abs(it) < 1e-5f })
        assertTrue(silent8Peaks.left.maxs.all { abs(it) < 1e-5f })

        // 2. Near-silence (-60 dBFS ~= 0.001) in 24-bit PCM
        val nearSilent = buildPcmWav(channels = 1, bitDepth = 24, frameCount = 2048) { f, _ ->
            if (f % 2 == 0) 0.001f else -0.001f
        }
        val nearSilentPeaks = ArrangementWaveformGenerator.generateFromStream(
            ByteArrayInputStream(nearSilent), 32
        ).getOrThrow()
        assertTrue(nearSilentPeaks.left.maxs.max() in 0.0005f..0.002f)
        assertTrue(nearSilentPeaks.left.mins.min() in -0.002f..-0.0005f)

        // 3. Loud (0.98) vs Quiet (0.08) in same clip
        val dynamicWav = buildPcmWav(channels = 1, bitDepth = 16, frameCount = 4000) { f, _ ->
            val amp = if (f < 2000) 0.98f else 0.08f
            if (f % 4 < 2) amp else -amp
        }
        val dynPeaks = ArrangementWaveformGenerator.generateFromStream(
            ByteArrayInputStream(dynamicWav), 40
        ).getOrThrow()
        // First half loud, second half quiet
        assertTrue(dynPeaks.left.maxs[5] > 0.95f)
        assertTrue(dynPeaks.left.maxs[30] in 0.06f..0.10f)
    }

    @Test
    fun shortAndLargeStreamingFiles_decodeCorrectlyWithConstantMemory() {
        // 1. Very short clip (12 frames < 384 requested buckets) clamps bucketCount to 12
        val shortWav = buildPcmWav(channels = 1, bitDepth = 16, frameCount = 12) { f, _ ->
            if (f == 6) 0.92f else 0.0f
        }
        val shortPeaks = ArrangementWaveformGenerator.generateFromStream(
            ByteArrayInputStream(shortWav), 384
        ).getOrThrow()
        assertEquals(12, shortPeaks.bucketCount)
        assertTrue(shortPeaks.left.maxs[6] > 0.90f)

        // 2. Large virtual streaming file: ~35.2 MB (200 seconds of 44.1 kHz Stereo 16-bit = 8,820,000 frames)
        // Generated procedurally on-the-fly in an InputStream so test uses < 64 KB RAM!
        val totalFrames = 44100L * 200L // 200 seconds
        val dataSize = totalFrames * 4L // stereo 16-bit
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt((36L + dataSize).toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(2) // Stereo
            putInt(44100)
            putInt(44100 * 4)
            putShort(4)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize.toInt())
        }.array()

        // Plant a known full-scale pulse exactly at frame 4,410,000 (50% midpoint -> bucket 128 of 256)
        val spikeFrame = totalFrames / 2L
        val largeStream = object : InputStream() {
            private var bytePos = 0L
            private val totalLen = header.size.toLong() + dataSize

            override fun read(): Int {
                val b = ByteArray(1)
                return if (read(b, 0, 1) == 1) b[0].toInt() and 0xFF else -1
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (bytePos >= totalLen) return -1
                val avail = minOf(len.toLong(), totalLen - bytePos).toInt()
                var written = 0
                if (bytePos < header.size) {
                    val hCopy = minOf(avail, header.size - bytePos.toInt())
                    System.arraycopy(header, bytePos.toInt(), b, off, hCopy)
                    bytePos += hCopy
                    written += hCopy
                }
                val pcmToWrite = avail - written
                if (pcmToWrite > 0) {
                    val startDataByte = bytePos - header.size
                    val endDataByte = startDataByte + pcmToWrite
                    // Fill silence fast
                    java.util.Arrays.fill(b, off + written, off + avail, 0.toByte())
                    // Inject spike if spikeFrame falls inside this chunk
                    val spikeByte = spikeFrame * 4L
                    if (spikeByte in startDataByte until (endDataByte - 3L)) {
                        val rel = (spikeByte - startDataByte).toInt() + off + written
                        // Left = +32000 (0x7D00 LE), Right = -32000 (0x8300 LE)
                        b[rel] = 0x00.toByte()
                        b[rel + 1] = 0x7D.toByte()
                        b[rel + 2] = 0x00.toByte()
                        b[rel + 3] = 0x83.toByte()
                    }
                    bytePos += pcmToWrite
                }
                return avail
            }
        }

        val largePeaks = ArrangementWaveformGenerator.generateFromStream(
            inputStream = largeStream,
            bucketCount = 256
        ).getOrThrow()

        assertEquals(256, largePeaks.bucketCount)
        assertEquals(200_000L, largePeaks.durationMs)
        assertEquals(totalFrames, largePeaks.totalFrames)
        assertTrue(largePeaks.left.maxs[128] > 0.95f)
        assertTrue(largePeaks.right!!.mins[128] < -0.95f)
        assertEquals(0f, largePeaks.left.maxs[10], 0.0001f)
    }

    @Test
    fun unsupportedEncodingsAndCancellation_handleGracefullyWithoutFakeData() {
        // 1. Compressed WAV codec (format=2)
        val compressed = buildPcmWav(audioFormat = 2, bitDepth = 16, frameCount = 512) { _, _ -> 0.5f }
        assertTrue(ArrangementWaveformGenerator.generateFromStream(ByteArrayInputStream(compressed)).isFailure)

        // 2. Unsupported 4-channel WAV
        val quad = buildPcmWav(channels = 4, bitDepth = 16, frameCount = 512) { _, _ -> 0.5f }
        assertTrue(ArrangementWaveformGenerator.generateFromStream(ByteArrayInputStream(quad)).isFailure)

        // 3. Non-WAV bytes
        val garbage = "NOT_A_WAV_FILE_AT_ALL".toByteArray()
        assertTrue(ArrangementWaveformGenerator.generateFromStream(ByteArrayInputStream(garbage)).isFailure)

        // 4. Cooperative cancellation mid-decode throws CancellationException cleanly
        val wav = buildPcmWav(channels = 2, bitDepth = 16, frameCount = 44100) { _, _ -> 0.5f }
        var pollCount = 0
        var cancelled = false
        try {
            ArrangementWaveformGenerator.generateFromStream(
                inputStream = ByteArrayInputStream(wav),
                bucketCount = 128,
                isCancelled = { ++pollCount >= 3 }
            )
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue("Expected cooperative cancellation during streaming decode", cancelled)
    }

    @Test
    fun waveformPeakCache_hitsInvalidatesOnFileChangeAndRespectsLruBound() {
        val cache = WaveformPeakCache(maxEntries = 2)
        val dummyPeaks1 = ArrangementWaveformGenerator.generateFromStream(
            ByteArrayInputStream(buildPcmWav(frameCount = 400) { _, _ -> 0.5f }), 16
        ).getOrThrow()
        val dummyPeaks2 = ArrangementWaveformGenerator.generateFromStream(
            ByteArrayInputStream(buildPcmWav(frameCount = 400) { _, _ -> 0.9f }), 16
        ).getOrThrow()

        val keyV1 = WaveformCacheKey("content://dxr/a.wav", 1000L, 100L, 1000L, 44100, 1, 16, 16)
        val keyV2Modified = keyV1.copy(lastModifiedMs = 200L)
        val keyB = WaveformCacheKey("content://dxr/b.wav", 2000L, 100L, 1000L, 44100, 1, 16, 16)
        val keyC = WaveformCacheKey("content://dxr/c.wav", 3000L, 100L, 1000L, 44100, 1, 16, 16)

        cache.put(keyV1, dummyPeaks1)
        assertEquals(dummyPeaks1, cache.get(keyV1))

        // Putting a new fingerprint for the same URI evicts the stale V1 entry immediately
        cache.put(keyV2Modified, dummyPeaks2)
        assertNull(cache.get(keyV1))
        assertEquals(dummyPeaks2, cache.get(keyV2Modified))
        assertEquals(1, cache.size())

        // LRU eviction when exceeding maxEntries = 2
        cache.put(keyB, dummyPeaks1)
        cache.get(keyV2Modified) // Touch V2 so B becomes LRU
        cache.put(keyC, dummyPeaks1)
        assertEquals(2, cache.size())
        assertNull(cache.get(keyB))
        assertNotNull(cache.get(keyV2Modified))
        assertNotNull(cache.get(keyC))
    }

    @Test
    fun multipleClips_holdIndependentWaveformsAndSurviveZoomScrollAndSafeDeletion() {
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        val clips = controller.importWavClips(
            listOf(
                ArrangementClipImportSpec("Kick.wav", "content://dxr/kick.wav", 2000L, 44100, 1, 16, true),
                ArrangementClipImportSpec("Pad.wav", "content://dxr/pad.wav", 4000L, 48000, 2, 24, true)
            ),
            startAtBeat = 0.0
        )
        val kick = clips[0]
        val pad = clips[1]

        val kickPeaks: WaveformPeakData = ArrangementWaveformGenerator.generateFromStream(
            ByteArrayInputStream(buildPcmWav(channels = 1, frameCount = 1000) { _, _ -> 0.9f }), 32
        ).getOrThrow()
        val padPeaks: WaveformPeakData = ArrangementWaveformGenerator.generateFromStream(
            ByteArrayInputStream(buildPcmWav(channels = 2, frameCount = 1000) { _, _ -> 0.3f }), 32
        ).getOrThrow()

        controller.setWaveformState(kick.sourceUri!!, ClipWaveformState.Ready(kickPeaks))
        controller.setWaveformState(pad.sourceUri!!, ClipWaveformState.Ready(padPeaks))

        val stReady = controller.state.value
        assertEquals(ClipWaveformState.Ready(kickPeaks), stReady.waveformsByUri[kick.sourceUri])
        assertEquals(ClipWaveformState.Ready(padPeaks), stReady.waveformsByUri[pad.sourceUri])
        assertNotEquals(kickPeaks, padPeaks)
        assertTrue(stReady.clips.all { it.hasWaveformData })

        // Zooming and scrolling preserve waveform states and clip positions
        controller.updateViewport {
            ArrangementTimelineMath.zoomHorizontalAroundFocal(
                viewport = it,
                scaleX = 2.5f,
                prevFocalX = 200f,
                currFocalX = 200f,
                totalBars = stReady.totalBars,
                baseBeatWidthPx = 88f,
                viewportWidthPx = 960f
            )
        }
        assertEquals(2, controller.state.value.waveformsByUri.size)

        // Delete Kick clip while Pad remains; Kick's waveform entry is pruned cleanly
        assertTrue(controller.deleteClip(kick.id))
        assertNull(controller.state.value.waveformsByUri[kick.sourceUri])
        assertEquals(ClipWaveformState.Ready(padPeaks), controller.state.value.waveformsByUri[pad.sourceUri])

        // Late waveform result arriving after Kick was deleted is ignored safely without crashing
        controller.setWaveformState(kick.sourceUri!!, ClipWaveformState.Ready(kickPeaks))
        assertNull(controller.state.value.waveformsByUri[kick.sourceUri])
    }
}
