package studio.dxr.pluginstudio.arrangement

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import studio.dxr.pluginstudio.model.WaveformCacheKey
import studio.dxr.pluginstudio.model.WaveformPeakData
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.InputStream

/**
 * Bounded LRU cache for compact [WaveformPeakData] entries keyed by source identity and file
 * metadata. Automatically evicts stale entries for a URI when file size or modification time changes.
 */
class WaveformPeakCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    private val lock = Any()
    private val map = object : LinkedHashMap<WaveformCacheKey, WaveformPeakData>(maxEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<WaveformCacheKey, WaveformPeakData>?): Boolean {
            return size > maxEntries
        }
    }

    fun get(key: WaveformCacheKey): WaveformPeakData? = synchronized(lock) {
        map[key]
    }

    fun put(key: WaveformCacheKey, peaks: WaveformPeakData) = synchronized(lock) {
        // Evict any older cached fingerprint for the exact same URI so stale data never lingers
        val staleKeys = map.keys.filter { it.sourceUri == key.sourceUri && it != key }
        staleKeys.forEach { map.remove(it) }
        map[key] = peaks
    }

    fun invalidateUri(sourceUri: String) = synchronized(lock) {
        val keys = map.keys.filter { it.sourceUri == sourceUri }
        keys.forEach { map.remove(it) }
    }

    fun size(): Int = synchronized(lock) { map.size }

    fun clear() = synchronized(lock) { map.clear() }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 48
    }
}

/**
 * Coordinates background WAV waveform peak decoding and source-validated caching off the main thread.
 * Completely independent from Jetpack Compose UI and audio playback engines.
 */
class ArrangementWaveformRepository(
    private val context: Context,
    val cache: WaveformPeakCache = WaveformPeakCache()
) {

    data class SourceFingerprint(
        val fileSizeBytes: Long,
        val lastModifiedMs: Long
    )

    suspend fun getOrGenerateWaveform(
        sourceUri: String,
        durationMs: Long,
        sampleRate: Int,
        channels: Int,
        bitDepth: Int,
        bucketCount: Int = ArrangementWaveformGenerator.DEFAULT_BUCKET_COUNT
    ): Result<WaveformPeakData> = withContext(Dispatchers.IO) {
        val fingerprint = querySourceFingerprint(sourceUri)
        val cacheKey = WaveformCacheKey(
            sourceUri = sourceUri,
            fileSizeBytes = fingerprint.fileSizeBytes,
            lastModifiedMs = fingerprint.lastModifiedMs,
            durationMs = durationMs,
            sampleRate = sampleRate,
            channels = channels,
            bitDepth = bitDepth,
            bucketCount = bucketCount
        )

        cache.get(cacheKey)?.let { cached ->
            return@withContext Result.success(cached)
        }

        val ctx = currentCoroutineContext()
        try {
            val stream = openSourceStream(sourceUri)
                ?: return@withContext Result.failure(
                    FileNotFoundException("Unable to open audio source for waveform decoding.")
                )
            stream.use { input ->
                val result = ArrangementWaveformGenerator.generateFromStream(
                    inputStream = input,
                    bucketCount = bucketCount,
                    isCancelled = { !ctx.isActive }
                )
                result.onSuccess { peaks ->
                    cache.put(cacheKey, peaks)
                }
                result
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SecurityException) {
            cache.invalidateUri(sourceUri)
            Result.failure(SecurityException("Read permission denied or revoked for this WAV file."))
        } catch (_: FileNotFoundException) {
            cache.invalidateUri(sourceUri)
            Result.failure(FileNotFoundException("Source WAV file was moved or deleted."))
        } catch (err: Exception) {
            Result.failure(err)
        }
    }

    fun invalidate(sourceUri: String) {
        cache.invalidateUri(sourceUri)
    }

    private fun openSourceStream(sourceUri: String): InputStream? {
        return if (sourceUri.startsWith("file://")) {
            val path = Uri.parse(sourceUri).path ?: return null
            val file = File(path)
            if (!file.exists() || !file.canRead()) return null
            FileInputStream(file)
        } else {
            context.contentResolver.openInputStream(Uri.parse(sourceUri))
        }
    }

    private fun querySourceFingerprint(sourceUri: String): SourceFingerprint {
        if (sourceUri.startsWith("file://")) {
            val path = Uri.parse(sourceUri).path
            val file = path?.let { File(it) }
            return if (file != null && file.exists()) {
                SourceFingerprint(fileSizeBytes = file.length(), lastModifiedMs = file.lastModified())
            } else {
                SourceFingerprint(fileSizeBytes = -1L, lastModifiedMs = -1L)
            }
        }

        var size = -1L
        var modified = -1L
        try {
            val uri = Uri.parse(sourceUri)
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        size = cursor.getLong(sizeIdx)
                    }
                    if (modIdx >= 0 && !cursor.isNull(modIdx)) {
                        modified = cursor.getLong(modIdx)
                    }
                }
            }
        } catch (_: Exception) {
            // Some document providers only expose SIZE without COLUMN_LAST_MODIFIED
            try {
                context.contentResolver.query(
                    Uri.parse(sourceUri),
                    arrayOf(OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            size = cursor.getLong(sizeIdx)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return SourceFingerprint(fileSizeBytes = size, lastModifiedMs = modified)
    }
}
