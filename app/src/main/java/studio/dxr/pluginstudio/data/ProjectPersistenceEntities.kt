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
    val pan: Float = 0.0f,
    val colorName: String = "ELECTRIC_BLUE"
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
 * Lightweight projection for the Project Browser list displaying track & clip counts
 * without loading full child tables into memory.
 */
data class ProjectSummaryRow(
    @Embedded val project: ProjectEntity,
    val trackCount: Int,
    val clipCount: Int
)

/**
 * Complete relational bundle for loading, saving, or duplicating a single Arrangement project.
 */
data class ProjectWithArrangement(
    val project: ProjectEntity,
    val tracks: List<AudioTrackEntity>,
    val clips: List<AudioClipEntity>
)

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

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTracks(tracks: List<AudioTrackEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertClips(clips: List<AudioClipEntity>)

    /**
     * Atomically saves a project along with all of its tracks and audio clips inside one
     * SQLite transaction. Uses INSERT-or-UPDATE on [projects] (never INSERT OR REPLACE) so
     * parent rows never fire spurious ON DELETE CASCADE triggers before child synchronization.
     */
    @Transaction
    suspend fun saveFullProjectTransaction(
        project: ProjectEntity,
        tracks: List<AudioTrackEntity>,
        clips: List<AudioClipEntity>
    ) {
        val insertedRowId = insertProjectIgnore(project)
        if (insertedRowId == -1L) {
            updateProject(project)
        }
        deleteClipsForProject(project.id)
        deleteTracksForProject(project.id)
        if (tracks.isNotEmpty()) {
            insertTracks(tracks)
        }
        if (clips.isNotEmpty()) {
            insertClips(clips)
        }
    }
}
