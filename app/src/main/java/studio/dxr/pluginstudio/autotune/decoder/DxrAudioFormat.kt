package studio.dxr.pluginstudio.autotune.decoder

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.PushbackInputStream
import java.io.RandomAccessFile

/**
 * Audio file formats supported by DXR Custom AutoTune Stage 2.5.
 * Native IDs match `dxr::autotune::AudioCodecFormat` in `dxr_audio_decoder.h`.
 */
enum class DxrAudioFormat(
    val nativeId: Int,
    val displayLabel: String,
    val extension: String,
    val mimeTypes: List<String>
) {
    WAV(
        nativeId = 1,
        displayLabel = "WAV",
        extension = "wav",
        mimeTypes = listOf("audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave")
    ),
    MP3(
        nativeId = 2,
        displayLabel = "MP3",
        extension = "mp3",
        mimeTypes = listOf("audio/mpeg", "audio/mp3", "audio/x-mpeg")
    ),
    FLAC(
        nativeId = 3,
        displayLabel = "FLAC",
        extension = "flac",
        mimeTypes = listOf("audio/flac", "audio/x-flac")
    ),
    UNSUPPORTED(
        nativeId = 0,
        displayLabel = "Unsupported",
        extension = "",
        mimeTypes = emptyList()
    );

    companion object {
        val SAF_SUPPORTED_MIME_TYPES: Array<String> = arrayOf(
            "audio/wav",
            "audio/x-wav",
            "audio/wave",
            "audio/mpeg",
            "audio/mp3",
            "audio/flac",
            "audio/x-flac",
            "audio/*"
        )

        fun fromNativeId(id: Int): DxrAudioFormat {
            return entries.firstOrNull { it.nativeId == id } ?: UNSUPPORTED
        }
    }
}

/**
 * Outcome of inspecting an audio source's magic bytes and container headers.
 */
sealed class DxrFormatDetectionResult {
    data class Supported(
        val format: DxrAudioFormat,
        val detail: String
    ) : DxrFormatDetectionResult()

    data class Unsupported(
        val detectedContainer: String?,
        val reason: String
    ) : DxrFormatDetectionResult()
}

/**
 * Magic-byte & container-header audio format detector.
 *
 * Strictly validates WAV (RIFF/WAVE), FLAC (fLaC), and MP3 (ID3v2 + MPEG Layer III frame sync).
 * Explicitly identifies and rejects unsupported, non-audio, encrypted/DRM, empty, and corrupt files
 * with actionable user-facing diagnostics. Never silently interprets unknown formats as WAV.
 */
object DxrAudioFormatDetector {

    private const val HEADER_PROBE_BYTES = 4096
    private const val MAX_ID3V2_SKIP_BYTES = 16 * 1024 * 1024L // 16 MB max embedded cover art tag

    fun detectFile(file: File): DxrFormatDetectionResult {
        if (!file.exists() || !file.isFile) {
            return DxrFormatDetectionResult.Unsupported(
                detectedContainer = null,
                reason = "Source audio file does not exist or cannot be accessed."
            )
        }
        val length = file.length()
        if (length <= 0L) {
            return DxrFormatDetectionResult.Unsupported(
                detectedContainer = "Empty",
                reason = "Audio file is empty (0 bytes)."
            )
        }
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val head = ByteArray(minOf(length, HEADER_PROBE_BYTES.toLong()).toInt())
                val read = readFully(raf, head)
                if (read <= 0) {
                    return DxrFormatDetectionResult.Unsupported("Empty", "Audio file is empty (0 bytes).")
                }
                detectFromHeaderAndRandomAccess(head, read, length, raf)
            }
        } catch (err: Exception) {
            DxrFormatDetectionResult.Unsupported(
                detectedContainer = null,
                reason = err.message?.takeIf { it.isNotBlank() } ?: "Failed to read audio file header."
            )
        }
    }

    /**
     * Detects format from a stream and returns a replayable [InputStream] positioned at byte 0
     * (unless the stream has an ID3v2 tag larger than [HEADER_PROBE_BYTES], in which case
     * [detectBytes] still validates the ID3v2 header).
     */
    fun detectAndRewind(inputStream: InputStream): Pair<DxrFormatDetectionResult, PushbackInputStream> {
        val pushback = PushbackInputStream(inputStream, HEADER_PROBE_BYTES)
        val probe = ByteArray(HEADER_PROBE_BYTES)
        var total = 0
        // Fast magic peek (12 bytes) so RIFF/WAVE and fLaC header-only inspections
        // never pull audio payload bytes from the underlying InputStream.
        while (total < 12) {
            val n = pushback.read(probe, total, 12 - total)
            if (n == -1) break
            total += n
        }
        val isRiffWave = total >= 12 &&
            matchesAscii(probe, total, 0, "RIFF") &&
            matchesAscii(probe, total, 8, "WAVE")
        val isFlac = total >= 4 && matchesAscii(probe, total, 0, "fLaC")
        val targetProbeBytes = when {
            isRiffWave -> 12
            isFlac -> 42
            else -> probe.size
        }
        if (total < targetProbeBytes && total == 12) {
            while (total < targetProbeBytes) {
                val n = pushback.read(probe, total, targetProbeBytes - total)
                if (n == -1) break
                total += n
            }
        }
        if (total > 0) {
            pushback.unread(probe, 0, total)
        }
        return detectBytes(probe, total) to pushback
    }

    /**
     * Pure byte-buffer format detection (ideal for header inspection & unit testing).
     */
    fun detectBytes(data: ByteArray, length: Int = data.size): DxrFormatDetectionResult {
        return detectFromHeaderAndRandomAccess(data, length.coerceIn(0, data.size), length.toLong(), raf = null)
    }

    private fun detectFromHeaderAndRandomAccess(
        head: ByteArray,
        readLen: Int,
        totalFileLength: Long,
        raf: RandomAccessFile?
    ): DxrFormatDetectionResult {
        if (readLen <= 0) {
            return DxrFormatDetectionResult.Unsupported("Empty", "Audio file is empty (0 bytes).")
        }
        if (readLen < 4) {
            return DxrFormatDetectionResult.Unsupported(
                "Truncated",
                "Audio file is truncated ($readLen bytes) and does not contain a valid header."
            )
        }

        // 1. RIFF / WAVE (WAV) vs other RIFF containers (AVI, WebP, etc.)
        if (matchesAscii(head, readLen, 0, "RIFF")) {
            if (readLen < 12) {
                return DxrFormatDetectionResult.Unsupported(
                    "Truncated WAV",
                    "WAV header is truncated (expected at least 12 bytes for RIFF/WAVE)."
                )
            }
            return if (matchesAscii(head, readLen, 8, "WAVE")) {
                DxrFormatDetectionResult.Supported(DxrAudioFormat.WAV, "RIFF/WAVE audio")
            } else {
                val sub = asciiSlice(head, 8, 4)
                DxrFormatDetectionResult.Unsupported(
                    "RIFF/$sub",
                    "Unsupported RIFF container ('$sub'). Supported formats: WAV, MP3, and FLAC."
                )
            }
        }

        // 2. Native FLAC stream marker ("fLaC")
        if (matchesAscii(head, readLen, 0, "fLaC")) {
            if (readLen < 42) {
                return DxrFormatDetectionResult.Unsupported(
                    "Truncated FLAC",
                    "FLAC file is truncated before the required STREAMINFO metadata block."
                )
            }
            val firstBlockType = head[4].toInt() and 0x7F
            if (firstBlockType != 0) {
                return DxrFormatDetectionResult.Unsupported(
                    "Corrupt FLAC",
                    "Invalid FLAC header (first metadata block is not STREAMINFO)."
                )
            }
            return DxrFormatDetectionResult.Supported(DxrAudioFormat.FLAC, "Native FLAC lossless audio")
        }

        // 3. Explicit rejection of known unsupported & DRM/encrypted containers
        detectUnsupportedContainer(head, readLen)?.let { return it }

        // 4. ID3v2 tag prefix (commonly wraps MP3; validate tag & verify MPEG Layer III frames after it)
        if (matchesAscii(head, readLen, 0, "ID3")) {
            if (readLen < 10) {
                return DxrFormatDetectionResult.Unsupported(
                    "Truncated MP3",
                    "ID3v2 tag header is truncated."
                )
            }
            val majorVer = head[3].toInt() and 0xFF
            val revVer = head[4].toInt() and 0xFF
            val b6 = head[6].toInt() and 0xFF
            val b7 = head[7].toInt() and 0xFF
            val b8 = head[8].toInt() and 0xFF
            val b9 = head[9].toInt() and 0xFF
            if (majorVer == 0xFF || revVer == 0xFF ||
                (b6 and 0x80) != 0 || (b7 and 0x80) != 0 ||
                (b8 and 0x80) != 0 || (b9 and 0x80) != 0
            ) {
                return DxrFormatDetectionResult.Unsupported(
                    "Corrupt ID3",
                    "Corrupted ID3v2 header in audio file."
                )
            }

            // Detect ID3v2 ENCR (Encryption Method Registration) frame in header probe
            if (containsAscii(head, readLen, "ENCR")) {
                return DxrFormatDetectionResult.Unsupported(
                    "Encrypted MP3",
                    "Encrypted or DRM-protected audio files are not supported."
                )
            }

            val flags = head[5].toInt() and 0xFF
            val hasFooter = (flags and 0x10) != 0
            val tagBodySize = ((b6.toLong() shl 21) or (b7.toLong() shl 14) or (b8.toLong() shl 7) or b9.toLong())
            val audioStartOffset = 10L + tagBodySize + if (hasFooter) 10L else 0L

            if (audioStartOffset > MAX_ID3V2_SKIP_BYTES) {
                return DxrFormatDetectionResult.Unsupported(
                    "Corrupt MP3",
                    "ID3v2 metadata header size ($audioStartOffset bytes) is invalid."
                )
            }

            if (audioStartOffset < readLen.toLong()) {
                val startIdx = audioStartOffset.toInt()
                if (matchesAscii(head, readLen, startIdx, "fLaC")) {
                    return DxrFormatDetectionResult.Unsupported(
                        "ID3-wrapped FLAC",
                        "Non-standard ID3-prefixed FLAC container is not supported. Use standard native FLAC."
                    )
                }
                if (hasValidMpegLayer3Sync(head, startIdx, readLen)) {
                    return DxrFormatDetectionResult.Supported(DxrAudioFormat.MP3, "MP3 audio (ID3v2)")
                }
                if (hasAdtsAacSync(head, startIdx, readLen)) {
                    return DxrFormatDetectionResult.Unsupported(
                        "AAC (ADTS)",
                        "AAC (ADTS) audio is not supported. Supported formats: WAV, MP3, and FLAC."
                    )
                }
                return DxrFormatDetectionResult.Unsupported(
                    "Corrupt MP3",
                    "ID3 tag found, but no valid MPEG Layer III (MP3) audio frames follow it."
                )
            }

            // ID3v2 tag extends past initial probe window (e.g., large embedded artwork)
            if (raf != null) {
                if (audioStartOffset >= totalFileLength) {
                    return DxrFormatDetectionResult.Unsupported(
                        "Empty MP3",
                        "File contains an ID3 metadata tag with no audio data."
                    )
                }
                raf.seek(audioStartOffset)
                val postTag = ByteArray(minOf(HEADER_PROBE_BYTES.toLong(), totalFileLength - audioStartOffset).toInt())
                val postRead = readFully(raf, postTag)
                if (hasValidMpegLayer3Sync(postTag, 0, postRead)) {
                    return DxrFormatDetectionResult.Supported(DxrAudioFormat.MP3, "MP3 audio (ID3v2)")
                }
                return DxrFormatDetectionResult.Unsupported(
                    "Corrupt MP3",
                    "ID3 tag found, but no valid MPEG Layer III (MP3) frames were detected after metadata."
                )
            }

            // Stream-only probe where ID3v2 tag exceeds probe buffer: let native MP3 decoder validate frames
            return DxrFormatDetectionResult.Supported(DxrAudioFormat.MP3, "MP3 audio (ID3v2)")
        }

        // 5. Raw MPEG Layer III frame sync (MP3 without ID3v2 header)
        if (hasValidMpegLayer3Sync(head, 0, readLen)) {
            return DxrFormatDetectionResult.Supported(DxrAudioFormat.MP3, "MP3 audio (MPEG Layer III)")
        }

        // 6. Distinguish ADTS AAC / MPEG Layer I or II explicitly from MP3
        if (hasAdtsAacSync(head, 0, readLen)) {
            return DxrFormatDetectionResult.Unsupported(
                "AAC (ADTS)",
                "AAC (ADTS) audio is not supported. Supported formats: WAV, MP3, and FLAC."
            )
        }
        if (hasMpegLayer1Or2Sync(head, 0, readLen)) {
            return DxrFormatDetectionResult.Unsupported(
                "MPEG Layer I/II",
                "MPEG Layer I/II (MP1/MP2) audio is not supported. Supported formats: WAV, MP3, and FLAC."
            )
        }

        return DxrFormatDetectionResult.Unsupported(
            detectedContainer = null,
            reason = "Unsupported or corrupted audio file. DXR AutoTune supports WAV, MP3, and FLAC."
        )
    }

    private fun detectUnsupportedContainer(head: ByteArray, len: Int): DxrFormatDetectionResult.Unsupported? {
        // OGG (Vorbis / Opus / Ogg-FLAC)
        if (matchesAscii(head, len, 0, "OggS")) {
            return DxrFormatDetectionResult.Unsupported(
                "OGG",
                "OGG/Opus/Vorbis audio is not supported. Supported formats: WAV, MP3, and FLAC."
            )
        }
        // ISO BMFF / MP4 / M4A / ALAC / FairPlay DRM
        if (len >= 12 && matchesAscii(head, len, 4, "ftyp")) {
            val encrypted = containsAscii(head, len, "sinf") ||
                containsAscii(head, len, "enca") ||
                containsAscii(head, len, "encv") ||
                containsAscii(head, len, "drmi") ||
                matchesAscii(head, len, 8, "M4P ")
            return if (encrypted) {
                DxrFormatDetectionResult.Unsupported(
                    "Encrypted MP4/M4P",
                    "Encrypted or DRM-protected MP4/M4P audio is not supported."
                )
            } else {
                DxrFormatDetectionResult.Unsupported(
                    "MP4/M4A",
                    "MP4/M4A/AAC container is not supported. Supported formats: WAV, MP3, and FLAC."
                )
            }
        }
        // ASF / WMA (Windows Media Audio / WMDRM)
        if (len >= 8 &&
            (head[0].toInt() and 0xFF) == 0x30 &&
            (head[1].toInt() and 0xFF) == 0x26 &&
            (head[2].toInt() and 0xFF) == 0xB2 &&
            (head[3].toInt() and 0xFF) == 0x75 &&
            (head[4].toInt() and 0xFF) == 0x8E &&
            (head[5].toInt() and 0xFF) == 0x66 &&
            (head[6].toInt() and 0xFF) == 0xCF &&
            (head[7].toInt() and 0xFF) == 0x11
        ) {
            return DxrFormatDetectionResult.Unsupported(
                "WMA/ASF",
                "WMA/ASF audio (including WMDRM) is not supported. Supported formats: WAV, MP3, and FLAC."
            )
        }
        // AIFF / AIFC
        if (matchesAscii(head, len, 0, "FORM") && len >= 12 &&
            (matchesAscii(head, len, 8, "AIFF") || matchesAscii(head, len, 8, "AIFC"))
        ) {
            return DxrFormatDetectionResult.Unsupported(
                "AIFF",
                "AIFF audio is not supported. Supported formats: WAV, MP3, and FLAC."
            )
        }
        // WebM / Matroska
        if (len >= 4 &&
            (head[0].toInt() and 0xFF) == 0x1A &&
            (head[1].toInt() and 0xFF) == 0x45 &&
            (head[2].toInt() and 0xFF) == 0xDF &&
            (head[3].toInt() and 0xFF) == 0xA3
        ) {
            return DxrFormatDetectionResult.Unsupported(
                "WebM/Matroska",
                "WebM/Matroska container is not supported. Supported formats: WAV, MP3, and FLAC."
            )
        }
        // Standard MIDI file
        if (matchesAscii(head, len, 0, "MThd")) {
            return DxrFormatDetectionResult.Unsupported(
                "MIDI",
                "MIDI files (.mid) are musical event files, not audio recordings. Select a WAV, MP3, or FLAC audio file."
            )
        }
        // OMA DRM / Common non-audio document & image formats
        if (matchesAscii(head, len, 0, "odcf") || matchesAscii(head, len, 4, "odcf")) {
            return DxrFormatDetectionResult.Unsupported(
                "OMA DRM",
                "DRM-encrypted audio files are not supported."
            )
        }
        if (matchesAscii(head, len, 0, "%PDF")) {
            return DxrFormatDetectionResult.Unsupported(
                "PDF",
                "PDF documents are not audio files. Select a WAV, MP3, or FLAC audio file."
            )
        }
        if (len >= 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
            head[2] == 0x03.toByte() && head[3] == 0x04.toByte()
        ) {
            return DxrFormatDetectionResult.Unsupported(
                "ZIP",
                "ZIP archives are not audio files. Select a WAV, MP3, or FLAC audio file."
            )
        }
        if (len >= 4 && (head[0].toInt() and 0xFF) == 0x89 && matchesAscii(head, len, 1, "PNG")) {
            return DxrFormatDetectionResult.Unsupported(
                "PNG",
                "PNG images are not audio files. Select a WAV, MP3, or FLAC audio file."
            )
        }
        if (len >= 3 && (head[0].toInt() and 0xFF) == 0xFF &&
            (head[1].toInt() and 0xFF) == 0xD8 && (head[2].toInt() and 0xFF) == 0xFF
        ) {
            return DxrFormatDetectionResult.Unsupported(
                "JPEG",
                "JPEG images are not audio files. Select a WAV, MP3, or FLAC audio file."
            )
        }
        return null
    }

    /**
     * Validates an MPEG-1/2/2.5 Layer III frame header (and verifies a second consecutive frame
     * boundary when enough bytes are present in the probe window to eliminate false sync positives).
     */
    private fun hasValidMpegLayer3Sync(buf: ByteArray, start: Int, len: Int): Boolean {
        val searchLimit = minOf(len - 4, start + 2048)
        var i = start
        while (i <= searchLimit) {
            val frameLen = parseMpegLayer3FrameLength(buf, i)
            if (frameLen > 0) {
                val nextOffset = i + frameLen
                // If probe buffer contains the next frame header, verify consecutive frame sync too
                if (nextOffset + 4 <= len) {
                    if (parseMpegLayer3FrameLength(buf, nextOffset) > 0) {
                        return true
                    }
                } else {
                    // File or probe buffer ends before next frame (e.g., short 1-frame MP3 or large frame)
                    return true
                }
            }
            i++
        }
        return false
    }

    private fun parseMpegLayer3FrameLength(buf: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 4 > buf.size) return -1
        val b0 = buf[offset].toInt() and 0xFF
        val b1 = buf[offset + 1].toInt() and 0xFF
        val b2 = buf[offset + 2].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) return -1

        val versionBits = (b1 ushr 3) and 0x03
        val layerBits = (b1 ushr 1) and 0x03
        val bitrateIdx = (b2 ushr 4) and 0x0F
        val sampleRateIdx = (b2 ushr 2) and 0x03
        val padding = (b2 ushr 1) and 0x01

        // Must be valid MPEG version (!= 01), strictly Layer III (== 01), valid bitrate & sample rate
        if (versionBits == 0x01 || layerBits != 0x01) return -1
        if (bitrateIdx == 0 || bitrateIdx == 0x0F || sampleRateIdx == 0x03) return -1

        val sampleRate = when (versionBits) {
            0x03 -> MPEG1_SAMPLE_RATES[sampleRateIdx]    // MPEG-1
            0x02 -> MPEG2_SAMPLE_RATES[sampleRateIdx]    // MPEG-2
            0x00 -> MPEG25_SAMPLE_RATES[sampleRateIdx]   // MPEG-2.5
            else -> return -1
        }
        val bitrateKbps = if (versionBits == 0x03) {
            MPEG1_L3_BITRATES[bitrateIdx]
        } else {
            MPEG2_L3_BITRATES[bitrateIdx]
        }
        if (sampleRate <= 0 || bitrateKbps <= 0) return -1

        val coeff = if (versionBits == 0x03) 144 else 72
        val frameSize = (coeff * bitrateKbps * 1000) / sampleRate + padding
        return if (frameSize in 24..4096) frameSize else -1
    }

    private fun hasAdtsAacSync(buf: ByteArray, start: Int, len: Int): Boolean {
        if (start + 7 > len) return false
        val b0 = buf[start].toInt() and 0xFF
        val b1 = buf[start + 1].toInt() and 0xFF
        val b2 = buf[start + 2].toInt() and 0xFF
        // ADTS sync: 0xFFFx with layer == 00 and valid sampling_frequency_index (0..12)
        val syncOk = b0 == 0xFF && (b1 and 0xF6) == 0xF0
        val srIdx = (b2 ushr 2) and 0x0F
        return syncOk && srIdx <= 12
    }

    private fun hasMpegLayer1Or2Sync(buf: ByteArray, start: Int, len: Int): Boolean {
        if (start + 4 > len) return false
        val b0 = buf[start].toInt() and 0xFF
        val b1 = buf[start + 1].toInt() and 0xFF
        val b2 = buf[start + 2].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) return false
        val versionBits = (b1 ushr 3) and 0x03
        val layerBits = (b1 ushr 1) and 0x03
        val bitrateIdx = (b2 ushr 4) and 0x0F
        val sampleRateIdx = (b2 ushr 2) and 0x03
        return versionBits != 0x01 && (layerBits == 0x02 || layerBits == 0x03) &&
            bitrateIdx in 1..14 && sampleRateIdx != 0x03
    }

    private fun matchesAscii(buf: ByteArray, len: Int, offset: Int, text: String): Boolean {
        if (offset < 0 || offset + text.length > len) return false
        for (i in text.indices) {
            if (buf[offset + i].toInt().toChar() != text[i]) return false
        }
        return true
    }

    private fun containsAscii(buf: ByteArray, len: Int, needle: String): Boolean {
        if (needle.isEmpty() || len < needle.length) return false
        val limit = len - needle.length
        for (i in 0..limit) {
            if (matchesAscii(buf, len, i, needle)) return true
        }
        return false
    }

    private fun asciiSlice(buf: ByteArray, offset: Int, count: Int): String {
        val sb = StringBuilder(count)
        for (i in 0 until count) {
            val c = (buf[offset + i].toInt() and 0xFF)
            sb.append(if (c in 32..126) c.toChar() else '?')
        }
        return sb.toString()
    }

    private fun readFully(raf: RandomAccessFile, dst: ByteArray): Int {
        var total = 0
        while (total < dst.size) {
            val n = raf.read(dst, total, dst.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private val MPEG1_SAMPLE_RATES = intArrayOf(44100, 48000, 32000, 0)
    private val MPEG2_SAMPLE_RATES = intArrayOf(22050, 24000, 16000, 0)
    private val MPEG25_SAMPLE_RATES = intArrayOf(11025, 12000, 8000, 0)
    private val MPEG1_L3_BITRATES = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
    private val MPEG2_L3_BITRATES = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)
}
