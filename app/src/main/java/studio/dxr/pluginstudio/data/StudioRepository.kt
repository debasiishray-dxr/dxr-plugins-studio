package studio.dxr.pluginstudio.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import studio.dxr.pluginstudio.audio.WavDecoder
import studio.dxr.pluginstudio.model.MidiNoteEvent
import studio.dxr.pluginstudio.model.PluginScanResult
import studio.dxr.pluginstudio.scanner.PluginScanner
import java.util.UUID

class StudioRepository(
    private val context: Context,
    private val database: StudioDatabase,
    val preferences: StudioPreferences
) {
    private val pluginDao = database.pluginDao()
    private val presetDao = database.presetDao()
    private val projectDao = database.midiProjectDao()

    val allPlugins: Flow<List<PluginEntity>> = pluginDao.observeAll()
    val playableWavs: Flow<List<PluginEntity>> = pluginDao.observePlayableWavs()
    val allPresets: Flow<List<PresetEntity>> = presetDao.observeAll()
    val allProjects: Flow<List<MidiProjectEntity>> = projectDao.observeAll()

    suspend fun initializeFactoryContentIfNeeded() = withContext(Dispatchers.IO) {
        // Generate authentic PCM16 WAV starter samples (mono & stereo) on disk and scan any missing ones
        val bundledFiles = WavDecoder.ensureBundledFactoryWavs(context)
        bundledFiles.forEach { file ->
            val fileUri = Uri.fromFile(file).toString()
            if (pluginDao.countByUri(fileUri) == 0) {
                PluginScanner.scanLocalFile(file).onSuccess { scan ->
                    pluginDao.insert(scan.toEntity(isBundled = true))
                }
            }
        }

        if (presetDao.count() == 0) {
            val factoryPresets = listOf(
                PresetEntity(
                    name = "Studio Rhodes 73",
                    instrumentId = "dxr_grand_ep",
                    volume = 0.85f, pan = 0f,
                    attackMs = 6f, decayMs = 340f, sustainLevel = 0.45f, releaseMs = 360f,
                    isFactory = true
                ),
                PresetEntity(
                    name = "Midnight Bell Keys",
                    instrumentId = "dxr_grand_ep",
                    volume = 0.80f, pan = 0.05f,
                    attackMs = 14f, decayMs = 480f, sustainLevel = 0.30f, releaseMs = 520f,
                    isFactory = true
                ),
                PresetEntity(
                    name = "Deep Sub 808",
                    instrumentId = "cobalt_sub_bass",
                    volume = 0.88f, pan = 0f,
                    attackMs = 8f, decayMs = 140f, sustainLevel = 0.85f, releaseMs = 160f,
                    isFactory = true
                ),
                PresetEntity(
                    name = "Horizon Lush Pad",
                    instrumentId = "nova_poly_pad",
                    volume = 0.78f, pan = 0f,
                    attackMs = 280f, decayMs = 450f, sustainLevel = 0.80f, releaseMs = 720f,
                    isFactory = true
                ),
                PresetEntity(
                    name = "Neon Arp Pluck",
                    instrumentId = "pulse_pluck",
                    volume = 0.82f, pan = -0.06f,
                    attackMs = 4f, decayMs = 150f, sustainLevel = 0.25f, releaseMs = 180f,
                    isFactory = true
                ),
                PresetEntity(
                    name = "Glass Harmonics",
                    instrumentId = "crystal_fm_bell",
                    volume = 0.78f, pan = 0.08f,
                    attackMs = 5f, decayMs = 540f, sustainLevel = 0.22f, releaseMs = 720f,
                    isFactory = true
                )
            )
            factoryPresets.forEach { presetDao.insert(it) }
        }

        if (projectDao.count() == 0) {
            val starterNotes1 = listOf(
                MidiNoteEvent("n1", 60, 0, 2, 108),
                MidiNoteEvent("n2", 64, 2, 2, 96),
                MidiNoteEvent("n3", 67, 4, 2, 104),
                MidiNoteEvent("n4", 71, 6, 2, 100),
                MidiNoteEvent("n5", 72, 8, 2, 114),
                MidiNoteEvent("n6", 67, 10, 2, 92),
                MidiNoteEvent("n7", 64, 12, 2, 98),
                MidiNoteEvent("n8", 62, 14, 2, 90)
            )
            val starterNotes2 = listOf(
                MidiNoteEvent("c1", 57, 0, 4, 96),
                MidiNoteEvent("c2", 60, 0, 4, 90),
                MidiNoteEvent("c3", 64, 0, 4, 94),
                MidiNoteEvent("c4", 53, 4, 4, 96),
                MidiNoteEvent("c5", 57, 4, 4, 88),
                MidiNoteEvent("c6", 60, 4, 4, 92),
                MidiNoteEvent("c7", 55, 8, 4, 100),
                MidiNoteEvent("c8", 59, 8, 4, 92),
                MidiNoteEvent("c9", 62, 8, 4, 96),
                MidiNoteEvent("c10", 60, 12, 4, 104),
                MidiNoteEvent("c11", 64, 12, 4, 95),
                MidiNoteEvent("c12", 67, 12, 4, 98)
            )
            projectDao.upsert(
                MidiProjectEntity(
                    name = "Midnight Arp Sketch",
                    bpm = 118,
                    stepCount = 16,
                    instrumentId = "pulse_pluck",
                    notesSerialized = serializeNotes(starterNotes1)
                )
            )
            projectDao.upsert(
                MidiProjectEntity(
                    name = "Electric Rhodes Chords",
                    bpm = 96,
                    stepCount = 16,
                    instrumentId = "dxr_grand_ep",
                    notesSerialized = serializeNotes(starterNotes2)
                )
            )
        }
    }

    suspend fun scanAndImportPlugin(uri: Uri): Result<PluginEntity> = withContext(Dispatchers.IO) {
        val persisted = try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            true
        } catch (_: Exception) {
            // Provider did not grant persistable permission; check if already persisted
            context.contentResolver.persistedUriPermissions.any {
                it.uri == uri && it.isReadPermission
            }
        }

        PluginScanner.scanUri(context, uri, hasPersistablePermission = persisted).map { scan ->
            val existing = pluginDao.findByUri(scan.uriString)
            val entity = scan.toEntity(
                isBundled = false,
                existingId = existing?.id ?: 0L,
                preserveFavorite = existing?.isFavorite ?: false
            )
            val newId = pluginDao.insert(entity)
            entity.copy(id = newId)
        }
    }

    suspend fun scanAndImportBundleTree(treeUri: Uri): Result<PluginEntity> = withContext(Dispatchers.IO) {
        val persisted = try {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            true
        } catch (_: Exception) {
            context.contentResolver.persistedUriPermissions.any {
                it.uri == treeUri && it.isReadPermission
            }
        }

        PluginScanner.scanDirectoryTreeUri(context, treeUri, hasPersistablePermission = persisted).map { scan ->
            val existing = pluginDao.findByUri(scan.uriString)
            val entity = scan.toEntity(
                isBundled = false,
                existingId = existing?.id ?: 0L,
                preserveFavorite = existing?.isFavorite ?: false
            )
            val newId = pluginDao.insert(entity)
            entity.copy(id = newId)
        }
    }

    suspend fun togglePluginFavorite(id: Long, favorite: Boolean) = withContext(Dispatchers.IO) {
        pluginDao.setFavorite(id, favorite)
    }

    suspend fun deletePlugin(plugin: PluginEntity) = withContext(Dispatchers.IO) {
        pluginDao.deleteById(plugin.id)
        if (!plugin.isBundled && plugin.hasPersistablePermission && plugin.uriString.startsWith("content://")) {
            try {
                context.contentResolver.releasePersistableUriPermission(
                    Uri.parse(plugin.uriString),
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
        }
    }

    suspend fun savePreset(preset: PresetEntity): Long = withContext(Dispatchers.IO) {
        presetDao.insert(preset)
    }

    suspend fun deleteUserPreset(id: Long) = withContext(Dispatchers.IO) {
        presetDao.deleteUserPreset(id)
    }

    suspend fun saveProject(project: MidiProjectEntity): Long = withContext(Dispatchers.IO) {
        projectDao.upsert(project.copy(updatedAt = System.currentTimeMillis()))
    }

    suspend fun deleteProject(id: Long) = withContext(Dispatchers.IO) {
        projectDao.deleteById(id)
    }

    companion object {
        fun serializeNotes(notes: List<MidiNoteEvent>): String {
            return notes.joinToString(";") { n ->
                "${n.midiNote},${n.startStep},${n.durationSteps},${n.velocity}"
            }
        }

        fun deserializeNotes(raw: String): List<MidiNoteEvent> {
            if (raw.isBlank()) return emptyList()
            return raw.split(";").mapNotNull { entry ->
                val parts = entry.split(",")
                if (parts.size < 4) return@mapNotNull null
                val note = parts[0].toIntOrNull() ?: return@mapNotNull null
                val start = parts[1].toIntOrNull() ?: return@mapNotNull null
                val dur = parts[2].toIntOrNull() ?: 1
                val vel = parts[3].toIntOrNull() ?: 100
                MidiNoteEvent(
                    id = UUID.randomUUID().toString(),
                    midiNote = note.coerceIn(0, 127),
                    startStep = start.coerceAtLeast(0),
                    durationSteps = dur.coerceIn(1, 16),
                    velocity = vel.coerceIn(1, 127)
                )
            }
        }
    }
}

private fun PluginScanResult.toEntity(
    isBundled: Boolean,
    existingId: Long = 0L,
    preserveFavorite: Boolean = false
): PluginEntity = PluginEntity(
    id = existingId,
    name = name,
    uriString = uriString,
    fileExtension = fileExtension,
    formatName = format.name,
    fileSizeBytes = fileSizeBytes,
    architecture = architecture,
    statusName = status.name,
    scanNotes = scanNotes,
    headerSignatureHex = headerSignatureHex,
    hasPersistablePermission = hasPersistablePermission,
    isFavorite = preserveFavorite,
    isBundled = isBundled,
    sampleRate = sampleRate,
    channels = channels,
    bitDepth = bitDepth,
    durationMs = durationMs
)
