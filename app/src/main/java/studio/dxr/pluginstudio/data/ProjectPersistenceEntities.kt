package studio.dxr.pluginstudio.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import studio.dxr.pluginstudio.audio.MixerRoutingGraph
import studio.dxr.pluginstudio.autotune.AutoTuneScaleType

/**
 * Persistent Arrangement Project metadata record stored in Room.
 * Never stores playback-engine objects, AudioTrack instances, or audio buffers.
 */
@Entity(
    tableName = "projects",
    indices = [
        Index(value = ["lastModifiedAt"])
    ]
)
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
    val lastModifiedAt: Long,
    val bpm: Int = 120,
    val beatsPerBar: Int = 4,
    val beatUnit: Int = 4,
    val totalBars: Int = 16,
    val sampleRate: Int = 44100,
    val arrangementDurationMs: Long = 32_000L,
    val snapModeName: String = "BEAT",
    val viewportZoomX: Float = 1f,
    val viewportScrollX: Float = 0f,
    val schemaVersion: Int = CURRENT_PROJECT_SCHEMA_VERSION
) {
    val timeSignatureLabel: String
        get() = "$beatsPerBar/$beatUnit"

    companion object {
        const val CURRENT_PROJECT_SCHEMA_VERSION = 1
    }
}

/**
 * Persistent Audio Track record belonging to a [ProjectEntity].
 * Automatically removed via ON DELETE CASCADE when its parent project is deleted.
 */
@Entity(
    tableName = "audio_tracks",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["projectId"]),
        Index(value = ["projectId", "trackOrder"])
    ]
)
data class AudioTrackEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val name: String,
    val trackOrder: Int,
    val isMuted: Boolean = false,
    val isSoloed: Boolean = false,
    val volume: Float = 1.0f,
    val gainDb: Float = 0.0f,
    val pan: Float = 0.0f,
    val colorName: String = "ELECTRIC_BLUE",
    val outputBusId: String = MixerRoutingGraph.MASTER_BUS_ID
)

/**
 * Persistent Audio Clip reference record belonging to both a [ProjectEntity] and an [AudioTrackEntity].
 *
 * Stores only lightweight timing, format metadata, original SAF content URI, and a lightweight
 * waveform cache key hint — NEVER stores raw PCM audio payloads or large waveform peak buffers.
 */
@Entity(
    tableName = "audio_clips",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = AudioTrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["projectId"]),
        Index(value = ["trackId"]),
        Index(value = ["projectId", "trackId", "startBeat"])
    ]
)
data class AudioClipEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val trackId: String,
    val sourceUri: String,
    val fileName: String,
    val startBeat: Double,
    val durationBeats: Double,
    val durationMs: Long,
    val sampleRate: Int? = null,
    val channelCount: Int? = null,
    val bitDepth: Int? = null,
    val hasPersistablePermission: Boolean = false,
    val waveformCacheKey: String? = null,
    val clipOrder: Int = 0
)

/**
 * Project-scoped Unified Mixer settings (MIDI instrument bus, Metronome bus, Master bus,
 * channel output bus assignments, and 3-Band Parametric EQ) stored alongside each [ProjectEntity].
 * Automatically removed via ON DELETE CASCADE when its parent project is deleted.
 */
@Entity(
    tableName = "project_mixer_settings",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class ProjectMixerSettingsEntity(
    @PrimaryKey val projectId: String,
    val midiVolume: Float = 0.88f,
    val midiGainDb: Float = 0.0f,
    val midiPan: Float = 0.0f,
    val midiMuted: Boolean = false,
    val midiSoloed: Boolean = false,
    val midiOutputBusId: String = MixerRoutingGraph.MASTER_BUS_ID,
    val metronomeVolume: Float = 0.72f,
    val metronomeGainDb: Float = 0.0f,
    val metronomePan: Float = 0.0f,
    val metronomeMuted: Boolean = false,
    val metronomeSoloed: Boolean = false,
    val metronomeOutputBusId: String = MixerRoutingGraph.MASTER_BUS_ID,
    val masterVolume: Float = 0.85f,
    val masterGainDb: Float = 0.0f,
    val masterPan: Float = 0.0f,
    val masterMuted: Boolean = false,
    val eqEnabled: Boolean = true,
    val eqLowFreq: Float = 110f,
    val eqLowGainDb: Float = 0.0f,
    val eqMidFreq: Float = 1000f,
    val eqMidGainDb: Float = 0.0f,
    val eqMidQ: Float = 1.2f,
    val eqHighFreq: Float = 7500f,
    val eqHighGainDb: Float = 0.0f
)

/**
 * Persistent Sub-Bus (Group) or Auxiliary Return Bus belonging to a [ProjectEntity].
 * Automatically removed via ON DELETE CASCADE when its parent project is deleted.
 */
@Entity(
    tableName = "mixer_buses",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["projectId"]),
        Index(value = ["projectId", "sortOrder"])
    ]
)
data class MixerBusEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val name: String,
    val busType: String,
    val volume: Float = 1.0f,
    val gainDb: Float = 0.0f,
    val pan: Float = 0.0f,
    val isMuted: Boolean = false,
    val isSoloed: Boolean = false,
    val outputBusId: String = MixerRoutingGraph.MASTER_BUS_ID,
    val sortOrder: Int = 0
)

/**
 * Persistent Auxiliary Send connection from a mixer source channel (`sourceChannelId`) to a
 * shared Auxiliary Bus (`targetAuxBusId`) within a [ProjectEntity].
 * Enforces uniqueness per `(projectId, sourceChannelId, targetAuxBusId)` so duplicate sends
 * cannot exist in persistence.
 */
@Entity(
    tableName = "mixer_aux_sends",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = MixerBusEntity::class,
            parentColumns = ["id"],
            childColumns = ["targetAuxBusId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["projectId"]),
        Index(value = ["targetAuxBusId"]),
        Index(value = ["projectId", "sourceChannelId", "targetAuxBusId"], unique = true)
    ]
)
data class MixerAuxSendEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val sourceChannelId: String,
    val targetAuxBusId: String,
    val sendLevel: Float = 0.5f,
    val tapMode: String = "POST_FADER",
    val isEnabled: Boolean = true
)

/**
 * Project-scoped DXR Custom AutoTune Stage 2 Key, Scale, Custom Scale, Tuning Reference,
 * Octave Range, and quantization stability settings stored alongside each [ProjectEntity].
 * Automatically removed via ON DELETE CASCADE when its parent project is deleted.
 */
@Entity(
    tableName = "project_autotune_settings",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class ProjectAutoTuneSettingsEntity(
    @PrimaryKey val projectId: String,
    val rootNote: Int = 0,
    val scaleTypeName: String = AutoTuneScaleType.CHROMATIC.name,
    val customScaleMask: Int = 0x0FFF,
    val a4ReferenceHz: Float = 440.0f,
    val minOctave: Int = 1,
    val maxOctave: Int = 6,
    val minConfidence: Float = 0.72f,
    val hysteresisCents: Float = 18.0f,
    val stabilityHoldHops: Int = 2
)

/**
 * Lightweight projection for the Project Browser list displaying track & clip counts
 * without loading full child tables into memory.
 */
data class ProjectSummaryRow(
    @Embedded val project: ProjectEntity,
    val trackCount: Int,
    val clipCount: Int
)

/**
 * Complete relational bundle for loading, saving, or duplicating a single Arrangement project
 * including tracks, clips, unified mixer settings, Sub-Buses, Auxiliary Return Buses, Sends,
 * and AutoTune Stage 2 quantization settings.
 */
data class ProjectWithArrangement(
    val project: ProjectEntity,
    val tracks: List<AudioTrackEntity>,
    val clips: List<AudioClipEntity>,
    val mixerSettings: ProjectMixerSettingsEntity? = null,
    val buses: List<MixerBusEntity> = emptyList(),
    val auxSends: List<MixerAuxSendEntity> = emptyList(),
    val autoTuneSettings: ProjectAutoTuneSettingsEntity? = null
)

@Dao
interface ProjectAutoTuneSettingsDao {
    @Query("SELECT * FROM project_autotune_settings WHERE projectId = :projectId LIMIT 1")
    suspend fun getForProject(projectId: String): ProjectAutoTuneSettingsEntity?

    @Query("SELECT * FROM project_autotune_settings WHERE projectId = :projectId LIMIT 1")
    fun observeForProject(projectId: String): Flow<ProjectAutoTuneSettingsEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(settings: ProjectAutoTuneSettingsEntity)

    @Query("DELETE FROM project_autotune_settings WHERE projectId = :projectId")
    suspend fun deleteForProject(projectId: String)
}

@Dao
interface ProjectMixerSettingsDao {
    @Query("SELECT * FROM project_mixer_settings WHERE projectId = :projectId LIMIT 1")
    suspend fun getForProject(projectId: String): ProjectMixerSettingsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(settings: ProjectMixerSettingsEntity)

    @Query("DELETE FROM project_mixer_settings WHERE projectId = :projectId")
    suspend fun deleteForProject(projectId: String)
}

@Dao
interface MixerBusDao {
    @Query("SELECT * FROM mixer_buses WHERE projectId = :projectId ORDER BY sortOrder ASC")
    suspend fun getBusesForProject(projectId: String): List<MixerBusEntity>

    @Query("SELECT * FROM mixer_buses WHERE projectId = :projectId ORDER BY sortOrder ASC")
    fun observeBusesForProject(projectId: String): Flow<List<MixerBusEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBuses(buses: List<MixerBusEntity>)

    @Query("DELETE FROM mixer_buses WHERE projectId = :projectId")
    suspend fun deleteBusesForProject(projectId: String)
}

@Dao
interface MixerAuxSendDao {
    @Query("SELECT * FROM mixer_aux_sends WHERE projectId = :projectId ORDER BY id ASC")
    suspend fun getSendsForProject(projectId: String): List<MixerAuxSendEntity>

    @Query("SELECT * FROM mixer_aux_sends WHERE projectId = :projectId ORDER BY id ASC")
    fun observeSendsForProject(projectId: String): Flow<List<MixerAuxSendEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSends(sends: List<MixerAuxSendEntity>)

    @Query("DELETE FROM mixer_aux_sends WHERE projectId = :projectId")
    suspend fun deleteSendsForProject(projectId: String)
}

@Dao
interface AudioTrackDao {
    @Query("SELECT * FROM audio_tracks WHERE projectId = :projectId ORDER BY trackOrder ASC")
    suspend fun getTracksForProject(projectId: String): List<AudioTrackEntity>

    @Query("SELECT * FROM audio_tracks WHERE projectId = :projectId ORDER BY trackOrder ASC")
    fun observeTracksForProject(projectId: String): Flow<List<AudioTrackEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTracks(tracks: List<AudioTrackEntity>)

    @Query("DELETE FROM audio_tracks WHERE projectId = :projectId")
    suspend fun deleteTracksForProject(projectId: String)
}

@Dao
interface AudioClipDao {
    @Query("SELECT * FROM audio_clips WHERE projectId = :projectId ORDER BY clipOrder ASC, startBeat ASC")
    suspend fun getClipsForProject(projectId: String): List<AudioClipEntity>

    @Query("SELECT * FROM audio_clips WHERE projectId = :projectId ORDER BY clipOrder ASC, startBeat ASC")
    fun observeClipsForProject(projectId: String): Flow<List<AudioClipEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertClips(clips: List<AudioClipEntity>)

    @Query("DELETE FROM audio_clips WHERE projectId = :projectId")
    suspend fun deleteClipsForProject(projectId: String)

    @Query(
        """
        UPDATE audio_clips
        SET sourceUri = :newSourceUri,
            fileName = :newFileName,
            durationMs = :newDurationMs,
            durationBeats = :newDurationBeats,
            sampleRate = :sampleRate,
            channelCount = :channelCount,
            bitDepth = :bitDepth,
            hasPersistablePermission = :hasPersistablePermission,
            waveformCacheKey = :waveformCacheKey
        WHERE id = :clipId
        """
    )
    suspend fun relinkClip(
        clipId: String,
        newSourceUri: String,
        newFileName: String,
        newDurationMs: Long,
        newDurationBeats: Double,
        sampleRate: Int?,
        channelCount: Int?,
        bitDepth: Int?,
        hasPersistablePermission: Boolean,
        waveformCacheKey: String?
    )
}

@Dao
interface ProjectDao {
    @Query(
        """
        SELECT p.*,
               (SELECT COUNT(*) FROM audio_tracks t WHERE t.projectId = p.id) AS trackCount,
               (SELECT COUNT(*) FROM audio_clips c WHERE c.projectId = p.id) AS clipCount
        FROM projects p
        ORDER BY p.lastModifiedAt DESC
        """
    )
    fun observeProjectSummaries(): Flow<List<ProjectSummaryRow>>

    @Query("SELECT * FROM projects ORDER BY lastModifiedAt DESC")
    fun observeAllProjects(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects ORDER BY lastModifiedAt DESC LIMIT 1")
    suspend fun getMostRecentProject(): ProjectEntity?

    @Query("SELECT * FROM projects WHERE id = :projectId LIMIT 1")
    suspend fun getProjectById(projectId: String): ProjectEntity?

    @Query("SELECT COUNT(*) FROM projects")
    suspend fun countProjects(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertProjectIgnore(project: ProjectEntity): Long

    @Update
    suspend fun updateProject(project: ProjectEntity)

    @Query("UPDATE projects SET name = :newName, lastModifiedAt = :updatedAt WHERE id = :projectId")
    suspend fun renameProject(projectId: String, newName: String, updatedAt: Long)

    @Query("DELETE FROM projects WHERE id = :projectId")
    suspend fun deleteProjectById(projectId: String)

    @Query("DELETE FROM audio_clips WHERE projectId = :projectId")
    suspend fun deleteClipsForProject(projectId: String)

    @Query("DELETE FROM audio_tracks WHERE projectId = :projectId")
    suspend fun deleteTracksForProject(projectId: String)

    @Query("DELETE FROM mixer_aux_sends WHERE projectId = :projectId")
    suspend fun deleteAuxSendsForProject(projectId: String)

    @Query("DELETE FROM mixer_buses WHERE projectId = :projectId")
    suspend fun deleteBusesForProject(projectId: String)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTracks(tracks: List<AudioTrackEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertClips(clips: List<AudioClipEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBuses(buses: List<MixerBusEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAuxSends(sends: List<MixerAuxSendEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMixerSettings(settings: ProjectMixerSettingsEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAutoTuneSettings(settings: ProjectAutoTuneSettingsEntity)

    /**
     * Atomically saves a project along with all of its tracks, audio clips, unified mixer
     * settings, Sub-Buses, Auxiliary Return Buses, Auxiliary Sends, and AutoTune Stage 2 settings
     * inside one SQLite transaction.
     * Uses INSERT-or-UPDATE on [projects] (never INSERT OR REPLACE) so parent rows never fire
     * spurious ON DELETE CASCADE triggers before child synchronization.
     */
    @Transaction
    suspend fun saveFullProjectTransaction(
        project: ProjectEntity,
        tracks: List<AudioTrackEntity>,
        clips: List<AudioClipEntity>,
        mixerSettings: ProjectMixerSettingsEntity? = null,
        buses: List<MixerBusEntity> = emptyList(),
        auxSends: List<MixerAuxSendEntity> = emptyList(),
        autoTuneSettings: ProjectAutoTuneSettingsEntity? = null
    ) {
        val insertedRowId = insertProjectIgnore(project)
        if (insertedRowId == -1L) {
            updateProject(project)
        }
        deleteClipsForProject(project.id)
        deleteTracksForProject(project.id)
        deleteAuxSendsForProject(project.id)
        deleteBusesForProject(project.id)
        if (tracks.isNotEmpty()) {
            insertTracks(tracks)
        }
        if (clips.isNotEmpty()) {
            insertClips(clips)
        }
        if (buses.isNotEmpty()) {
            insertBuses(buses)
        }
        if (auxSends.isNotEmpty()) {
            insertAuxSends(auxSends)
        }
        if (mixerSettings != null) {
            upsertMixerSettings(mixerSettings)
        }
        if (autoTuneSettings != null) {
            upsertAutoTuneSettings(autoTuneSettings)
        }
    }
}
