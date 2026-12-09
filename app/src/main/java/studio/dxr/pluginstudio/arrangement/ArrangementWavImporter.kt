package studio.dxr.pluginstudio.arrangement

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import studio.dxr.pluginstudio.audio.WavDecoder
import studio.dxr.pluginstudio.model.ArrangementClipImportSpec
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream

/**
 * Streaming, header-only WAV inspector and multi-file SAF importer for the Audio Arrangement.
 *
 * Guarantees:
 * - Uses Android Storage Access Framework URIs (ACTION_OPEN_DOCUMENT / OpenMultipleDocuments).
 * - Preserves persistable read URI permissions whenever the document provider grants them.
 * - Reads only RIFF/WAVE header & fmt/data chunk metadata — NEVER loads full audio files into RAM.
 * - Handles invalid, non-WAV, unsupported-codec, empty, missing, or inaccessible files gracefully.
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

    /**
     * Pure JVM-testable header inspection on any [InputStream].
     * Parses only RIFF/WAVE header chunks via [WavDecoder.parseMetadata] and validates format support
     * without reading PCM audio payload bytes into memory.
     */
    fun inspectWavStream(
        inputStream: InputStream,
        fileName: String,
        uriString: String,
        hasPersistablePermission: Boolean
    ): InspectionOutcome {
        val safeName = fileName.trim().ifEmpty { "Imported.wav" }
        val meta = WavDecoder.parseMetadata(inputStream)
            ?: return InspectionOutcome.Invalid(
                fileName = safeName,
                uriString = uriString,
                reason = "Not a valid RIFF/WAVE audio file or header is corrupted."
            )

        if (meta.audioFormat != 1 && meta.audioFormat != 3) {
            return InspectionOutcome.Invalid(
                fileName = safeName,
                uriString = uriString,
                reason = "Unsupported compressed WAV codec (format tag ${meta.audioFormat}). Uncompressed PCM/Float WAV required."
            )
        }

        if (meta.bitDepth !in SUPPORTED_BIT_DEPTHS) {
            return InspectionOutcome.Invalid(
                fileName = safeName,
                uriString = uriString,
                reason = "Unsupported WAV bit depth (${meta.bitDepth}-bit)."
            )
        }

        if (meta.dataSizeBytes <= 0 || meta.durationMs <= 0L) {
            return InspectionOutcome.Invalid(
                fileName = safeName,
                uriString = uriString,
                reason = "WAV file contains no audio sample data (0 ms duration)."
            )
        }

        return InspectionOutcome.Valid(
            ArrangementClipImportSpec(
                name = safeName,
                sourceUri = uriString,
                durationMs = meta.durationMs,
                sampleRate = meta.sampleRate,
                channels = meta.channels,
                bitDepth = meta.bitDepth,
                hasPersistablePermission = hasPersistablePermission
            )
        )
    }

    /**
     * Imports one or multiple SAF document URIs off the main thread.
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
                val stream = context.contentResolver.openInputStream(uri)
                if (stream == null) {
                    InspectionOutcome.Invalid(
                        fileName = displayName,
                        uriString = uriStr,
                        reason = "Unable to open file stream (file missing or inaccessible)."
                    )
                } else {
                    stream.use { input ->
                        inspectWavStream(
                            inputStream = input,
                            fileName = displayName,
                            uriString = uriStr,
                            hasPersistablePermission = persisted
                        )
                    }
                }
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
                    reason = err.message?.takeIf { it.isNotBlank() } ?: "Failed to read WAV metadata."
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
            ?: "Imported.wav"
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
