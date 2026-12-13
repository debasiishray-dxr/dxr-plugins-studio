package studio.dxr.pluginstudio.arrangement

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import studio.dxr.pluginstudio.audio.decoder.DxrSharedAudioDecoder
import studio.dxr.pluginstudio.autotune.decoder.DxrAudioFormat
import studio.dxr.pluginstudio.autotune.decoder.DxrDecodedAudioInfo
import studio.dxr.pluginstudio.autotune.decoder.DxrPcmAudioDecoder
import studio.dxr.pluginstudio.model.ArrangementClipImportSpec
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream

/**
 * Streaming audio inspector and multi-file SAF importer for the Audio Arrangement.
 *
 * Supports WAV (8/16/24/32-bit PCM & 32-bit float), MP3, and FLAC via DXR's single shared
 * [DxrSharedAudioDecoder] architecture.
 *
 * Guarantees:
 * - Uses Android Storage Access Framework URIs (ACTION_OPEN_DOCUMENT / OpenMultipleDocuments).
 * - Preserves persistable read URI permissions whenever the document provider grants them.
 * - Reads bounded header/stream metadata — NEVER loads full audio files into RAM.
 * - Handles invalid, unsupported, corrupt, empty, missing, or inaccessible files gracefully.
 */
object ArrangementWavImporter {

    sealed class InspectionOutcome {
        data class Valid(val spec: ArrangementClipImportSpec) : InspectionOutcome()
        data class Invalid(val fileName: String, val uriString: String, val reason: String) : InspectionOutcome()
    }

    data class BatchImportResult(
        val imported: List<ArrangementClipImportSpec>,
        val failures: List<InspectionOutcome.Invalid>
    )

    private val SUPPORTED_BIT_DEPTHS = setOf(8, 16, 24, 32)
    private const val STREAM_COUNT_CHUNK_FRAMES = 4096

    /**
     * Pure JVM-testable streaming inspection on any [InputStream] (WAV, MP3, or FLAC).
     * Preserves the existing method name for full compatibility with existing callers and tests.
     */
    fun inspectWavStream(
        inputStream: InputStream,
        fileName: String,
        uriString: String,
        hasPersistablePermission: Boolean
    ): InspectionOutcome = inspectAudioStream(
        inputStream = inputStream,
        fileName = fileName,
        uriString = uriString,
        hasPersistablePermission = hasPersistablePermission
    )

    /**
     * Inspects any WAV, MP3, or FLAC [InputStream] through [DxrSharedAudioDecoder] without
     * loading the audio payload into memory.
     */
    fun inspectAudioStream(
        inputStream: InputStream,
        fileName: String,
        uriString: String,
        hasPersistablePermission: Boolean
    ): InspectionOutcome {
        val safeName = fileName.trim().ifEmpty { "Imported_Audio" }
        val openResult = DxrSharedAudioDecoder.openFromStream(inputStream)
        val decoder = openResult.getOrElse { err ->
            return InspectionOutcome.Invalid(
                fileName = safeName,
                uriString = uriString,
                reason = normalizeFailureReason(err.message)
            )
        }
        return decoder.use { dec ->
            validateDecoderAndBuildSpec(
                decoder = dec,
                fileName = safeName,
                uriString = uriString,
                hasPersistablePermission = hasPersistablePermission
            )
        }
    }

    /**
     * Inspects a local WAV, MP3, or FLAC [File] through [DxrSharedAudioDecoder].
     */
    fun inspectFile(
        file: File,
        fileName: String = file.name,
        uriString: String = "file://${file.absolutePath}",
        hasPersistablePermission: Boolean = true
    ): InspectionOutcome {
        val safeName = fileName.trim().ifEmpty { file.name.ifBlank { "Imported_Audio" } }
        if (!file.exists() || !file.canRead()) {
            return InspectionOutcome.Invalid(
                fileName = safeName,
                uriString = uriString,
                reason = "Source file was moved, deleted, or cannot be read."
            )
        }
        val openResult = DxrSharedAudioDecoder.openFromFile(file)
        val decoder = openResult.getOrElse { err ->
            return InspectionOutcome.Invalid(
                fileName = safeName,
                uriString = uriString,
                reason = normalizeFailureReason(err.message)
            )
        }
        return decoder.use { dec ->
            validateDecoderAndBuildSpec(
                decoder = dec,
                fileName = safeName,
                uriString = uriString,
                hasPersistablePermission = hasPersistablePermission
            )
        }
    }

    /**
     * Inspects an Android SAF `content://` or `file://` URI through [DxrSharedAudioDecoder]
     * using POSIX FD access when available for accurate MP3/FLAC/WAV duration without temp copies.
     */
    fun inspectUri(
        context: Context,
        uriString: String,
        fileName: String,
        hasPersistablePermission: Boolean
    ): InspectionOutcome {
        val safeName = fileName.trim().ifEmpty { "Imported_Audio" }
        val openResult = DxrSharedAudioDecoder.openFromUri(context, uriString)
        val decoder = openResult.getOrElse { err ->
            return InspectionOutcome.Invalid(
                fileName = safeName,
                uriString = uriString,
                reason = when (err) {
                    is SecurityException -> "Read permission denied or revoked for this file."
                    is FileNotFoundException -> "Source file was moved or deleted."
                    else -> normalizeFailureReason(err.message)
                }
            )
        }
        return decoder.use { dec ->
            validateDecoderAndBuildSpec(
                decoder = dec,
                fileName = safeName,
                uriString = uriString,
                hasPersistablePermission = hasPersistablePermission
            )
        }
    }

    private fun validateDecoderAndBuildSpec(
        decoder: DxrPcmAudioDecoder,
        fileName: String,
        uriString: String,
        hasPersistablePermission: Boolean
    ): InspectionOutcome {
        val info: DxrDecodedAudioInfo = decoder.info

        if (info.format == DxrAudioFormat.UNSUPPORTED) {
            return InspectionOutcome.Invalid(
                fileName = fileName,
                uriString = uriString,
                reason = "Unsupported audio format. Supported formats: WAV, MP3, and FLAC."
            )
        }

        if (info.format == DxrAudioFormat.WAV && info.audioFormatTag != 1 && info.audioFormatTag != 3) {
            return InspectionOutcome.Invalid(
                fileName = fileName,
                uriString = uriString,
                reason = "Unsupported compressed WAV codec (format tag ${info.audioFormatTag}). Uncompressed PCM/Float WAV required."
            )
        }

        if (info.channels !in 1..2) {
            return InspectionOutcome.Invalid(
                fileName = fileName,
                uriString = uriString,
                reason = "Unsupported channel count (${info.channels} ch). Mono and stereo audio are supported."
            )
        }

        if (info.sampleRate !in 8_000..192_000) {
            return InspectionOutcome.Invalid(
                fileName = fileName,
                uriString = uriString,
                reason = "Unsupported sample rate (${info.sampleRate} Hz). Supported range: 8 kHz – 192 kHz."
            )
        }

        val normalizedBitDepth = if (info.bitDepth in SUPPORTED_BIT_DEPTHS) info.bitDepth else 16
        if (info.format == DxrAudioFormat.WAV && info.bitDepth !in SUPPORTED_BIT_DEPTHS) {
            return InspectionOutcome.Invalid(
                fileName = fileName,
                uriString = uriString,
                reason = "Unsupported WAV bit depth (${info.bitDepth}-bit)."
            )
        }

        var totalFrames = info.totalFrames
        var durationMs = info.durationMs

        // For non-seekable streams (e.g., ByteArrayInputStream MP3 without Xing header),
        // count decoded frames in bounded chunks so duration is exact without loading PCM into RAM.
        if (totalFrames <= 0L && info.format != DxrAudioFormat.WAV) {
            val scratch = FloatArray(STREAM_COUNT_CHUNK_FRAMES * info.channels)
            var counted = 0L
            while (true) {
                val read = decoder.readInterleavedFloats(scratch, STREAM_COUNT_CHUNK_FRAMES)
                if (read <= 0) break
                counted += read.toLong()
            }
            totalFrames = counted
            durationMs = if (info.sampleRate > 0) (totalFrames * 1000L) / info.sampleRate.toLong() else 0L
        }

        if (totalFrames <= 0L || durationMs <= 0L) {
            return InspectionOutcome.Invalid(
                fileName = fileName,
                uriString = uriString,
                reason = "${info.format.displayLabel} file contains no decodable audio frames (0 ms duration)."
            )
        }

        return InspectionOutcome.Valid(
            ArrangementClipImportSpec(
                name = fileName,
                sourceUri = uriString,
                durationMs = durationMs,
                sampleRate = info.sampleRate,
                channels = info.channels,
                bitDepth = normalizedBitDepth,
                hasPersistablePermission = hasPersistablePermission
            )
        )
    }

    private fun normalizeFailureReason(rawMessage: String?): String {
        val msg = rawMessage?.trim().orEmpty()
        if (msg.isEmpty()) return "Not a valid WAV, MP3, or FLAC audio file or header is corrupted."
        // Preserve clear 'codec' terminology for compressed WAV rejection
        if (msg.contains("format tag", ignoreCase = true) ||
            msg.contains("format=", ignoreCase = true) ||
            msg.contains("encoding", ignoreCase = true)
        ) {
            return if (msg.contains("codec", ignoreCase = true)) msg else "Unsupported WAV codec: $msg"
        }
        return msg
    }

    /**
     * Imports one or multiple SAF document URIs (WAV, MP3, FLAC) off the main thread.
     * Continues processing all selected URIs even if individual files fail validation or access checks.
     */
    suspend fun importFromUris(
        context: Context,
        uris: List<Uri>
    ): BatchImportResult = withContext(Dispatchers.IO) {
        val imported = mutableListOf<ArrangementClipImportSpec>()
        val failures = mutableListOf<InspectionOutcome.Invalid>()

        for (uri in uris) {
            val uriStr = uri.toString()
            val persisted = takeOrVerifyPersistableReadPermission(context, uri)
            val displayName = queryDisplayName(context, uri)

            val outcome = try {
                inspectUri(
                    context = context,
                    uriString = uriStr,
                    fileName = displayName,
                    hasPersistablePermission = persisted
                )
            } catch (_: SecurityException) {
                InspectionOutcome.Invalid(
                    fileName = displayName,
                    uriString = uriStr,
                    reason = "Read permission denied or revoked for this file."
                )
            } catch (_: FileNotFoundException) {
                InspectionOutcome.Invalid(
                    fileName = displayName,
                    uriString = uriStr,
                    reason = "Source file was moved or deleted."
                )
            } catch (err: Exception) {
                InspectionOutcome.Invalid(
                    fileName = displayName,
                    uriString = uriStr,
                    reason = err.message?.takeIf { it.isNotBlank() } ?: "Failed to read audio metadata."
                )
            }

            when (outcome) {
                is InspectionOutcome.Valid -> imported.add(outcome.spec)
                is InspectionOutcome.Invalid -> failures.add(outcome)
            }
        }

        BatchImportResult(imported = imported, failures = failures)
    }

    /**
     * Lightweight availability check that confirms whether a clip's source URI can still be opened
     * without reading audio samples into RAM.
     */
    suspend fun checkSourcesAccessibility(
        context: Context,
        uriStrings: Set<String>
    ): Map<String, Boolean> = withContext(Dispatchers.IO) {
        uriStrings.associateWith { uriStr -> isSourceAccessibleSync(context, uriStr) }
    }

    fun isSourceAccessibleSync(context: Context, uriString: String): Boolean {
        if (uriString.isBlank()) return false
        return try {
            if (uriString.startsWith("file://")) {
                val path = Uri.parse(uriString).path ?: return false
                val file = File(path)
                file.exists() && file.canRead() && file.length() > 12L
            } else {
                val uri = Uri.parse(uriString)
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    afd.parcelFileDescriptor.statSize != 0L
                } ?: context.contentResolver.openInputStream(uri)?.use { true } ?: false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun takeOrVerifyPersistableReadPermission(context: Context, uri: Uri): Boolean {
        if (uri.scheme != "content") return true
        return try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            true
        } catch (_: Exception) {
            try {
                context.contentResolver.persistedUriPermissions.any {
                    it.uri == uri && it.isReadPermission
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String {
        val fallback = uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.substringAfterLast(':')
            ?.takeIf { it.isNotBlank() }
            ?: "Imported_Audio"
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && idx >= 0) {
                    cursor.getString(idx)?.takeIf { it.isNotBlank() } ?: fallback
                } else {
                    fallback
                }
            } ?: fallback
        } catch (_: Exception) {
            fallback
        }
    }
}
