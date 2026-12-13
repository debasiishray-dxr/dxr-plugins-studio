package studio.dxr.pluginstudio.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "plugins")
data class PluginEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val uriString: String,
    val fileExtension: String = "",
    val formatName: String,
    val fileSizeBytes: Long,
    val architecture: String,
    val statusName: String,
    val scanNotes: String,
    val headerSignatureHex: String,
    val hasPersistablePermission: Boolean = false,
    val isFavorite: Boolean = false,
    val isBundled: Boolean = false,
    val sampleRate: Int? = null,
    val channels: Int? = null,
    val bitDepth: Int? = null,
    val durationMs: Long? = null,
    val importedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "presets")
data class PresetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val instrumentId: String,
    val volume: Float,
    val pan: Float,
    val attackMs: Float,
    val decayMs: Float,
    val sustainLevel: Float,
    val releaseMs: Float,
    val sampleUri: String? = null,
    val isFactory: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "midi_projects")
data class MidiProjectEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val bpm: Int,
    val stepCount: Int,
    val instrumentId: String,
    val notesSerialized: String,
    val updatedAt: Long = System.currentTimeMillis()
)

@Dao
interface PluginDao {
    @Query("SELECT * FROM plugins ORDER BY isFavorite DESC, importedAt DESC")
    fun observeAll(): Flow<List<PluginEntity>>

    @Query("SELECT * FROM plugins WHERE formatName IN ('WAV', 'MP3', 'FLAC') AND statusName = 'SUPPORTED' ORDER BY isFavorite DESC, importedAt DESC")
    fun observePlayableWavs(): Flow<List<PluginEntity>>

    @Query("SELECT COUNT(*) FROM plugins")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM plugins WHERE uriString = :uriString")
    suspend fun countByUri(uriString: String): Int

    @Query("SELECT * FROM plugins WHERE uriString = :uriString LIMIT 1")
    suspend fun findByUri(uriString: String): PluginEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(plugin: PluginEntity): Long

    @Query("UPDATE plugins SET isFavorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: Long, favorite: Boolean)

    @Query("DELETE FROM plugins WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface PresetDao {
    @Query("SELECT * FROM presets ORDER BY isFactory ASC, createdAt DESC")
    fun observeAll(): Flow<List<PresetEntity>>

    @Query("SELECT COUNT(*) FROM presets")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(preset: PresetEntity): Long

    @Query("DELETE FROM presets WHERE id = :id AND isFactory = 0")
    suspend fun deleteUserPreset(id: Long)
}

@Dao
interface MidiProjectDao {
    @Query("SELECT * FROM midi_projects ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<MidiProjectEntity>>

    @Query("SELECT COUNT(*) FROM midi_projects")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(project: MidiProjectEntity): Long

    @Query("DELETE FROM midi_projects WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Database(
    entities = [
        PluginEntity::class,
        PresetEntity::class,
        MidiProjectEntity::class,
        ProjectEntity::class,
        AudioTrackEntity::class,
        AudioClipEntity::class,
        ProjectMixerSettingsEntity::class,
        MixerBusEntity::class,
        MixerAuxSendEntity::class,
        ProjectAutoTuneSettingsEntity::class
    ],
    version = 6,
    exportSchema = false
)
abstract class StudioDatabase : RoomDatabase() {
    abstract fun pluginDao(): PluginDao
    abstract fun presetDao(): PresetDao
    abstract fun midiProjectDao(): MidiProjectDao
    abstract fun projectDao(): ProjectDao
    abstract fun audioTrackDao(): AudioTrackDao
    abstract fun audioClipDao(): AudioClipDao
    abstract fun projectMixerSettingsDao(): ProjectMixerSettingsDao
    abstract fun mixerBusDao(): MixerBusDao
    abstract fun mixerAuxSendDao(): MixerAuxSendDao
    abstract fun projectAutoTuneSettingsDao(): ProjectAutoTuneSettingsDao

    companion object {
        @Volatile private var INSTANCE: StudioDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE plugins ADD COLUMN fileExtension TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE plugins ADD COLUMN hasPersistablePermission INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE plugins SET statusName = 'RECOGNIZED' WHERE statusName = 'UNVERIFIED'")
                db.execSQL("UPDATE plugins SET fileExtension = '.' || LOWER(formatName) WHERE fileExtension = '' AND formatName != 'OTHER'")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `projects` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `lastModifiedAt` INTEGER NOT NULL,
                        `bpm` INTEGER NOT NULL,
                        `beatsPerBar` INTEGER NOT NULL,
                        `beatUnit` INTEGER NOT NULL,
                        `totalBars` INTEGER NOT NULL,
                        `sampleRate` INTEGER NOT NULL,
                        `arrangementDurationMs` INTEGER NOT NULL,
                        `snapModeName` TEXT NOT NULL,
                        `viewportZoomX` REAL NOT NULL,
                        `viewportScrollX` REAL NOT NULL,
                        `schemaVersion` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_projects_lastModifiedAt` ON `projects` (`lastModifiedAt`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `audio_tracks` (
                        `id` TEXT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `trackOrder` INTEGER NOT NULL,
                        `isMuted` INTEGER NOT NULL,
                        `isSoloed` INTEGER NOT NULL,
                        `volume` REAL NOT NULL,
                        `pan` REAL NOT NULL,
                        `colorName` TEXT NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`projectId`) REFERENCES `projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_audio_tracks_projectId` ON `audio_tracks` (`projectId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_audio_tracks_projectId_trackOrder` ON `audio_tracks` (`projectId`, `trackOrder`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `audio_clips` (
                        `id` TEXT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `trackId` TEXT NOT NULL,
                        `sourceUri` TEXT NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `startBeat` REAL NOT NULL,
                        `durationBeats` REAL NOT NULL,
                        `durationMs` INTEGER NOT NULL,
                        `sampleRate` INTEGER,
                        `channelCount` INTEGER,
                        `bitDepth` INTEGER,
                        `hasPersistablePermission` INTEGER NOT NULL,
                        `waveformCacheKey` TEXT,
                        `clipOrder` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`projectId`) REFERENCES `projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`trackId`) REFERENCES `audio_tracks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_audio_clips_projectId` ON `audio_clips` (`projectId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_audio_clips_trackId` ON `audio_clips` (`trackId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_audio_clips_projectId_trackId_startBeat` ON `audio_clips` (`projectId`, `trackId`, `startBeat`)"
                )
            }
        }

        /**
         * Explicit non-destructive migration from schema v3 -> v4 (Phase 4.1 Unified Mixer).
         * Adds per-track trim gain (`gainDb`) to `audio_tracks` and creates the
         * `project_mixer_settings` table while preserving all existing projects, tracks, and clips.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE audio_tracks ADD COLUMN gainDb REAL NOT NULL DEFAULT 0.0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `project_mixer_settings` (
                        `projectId` TEXT NOT NULL,
                        `midiVolume` REAL NOT NULL,
                        `midiGainDb` REAL NOT NULL,
                        `midiPan` REAL NOT NULL,
                        `midiMuted` INTEGER NOT NULL,
                        `midiSoloed` INTEGER NOT NULL,
                        `metronomeVolume` REAL NOT NULL,
                        `metronomeGainDb` REAL NOT NULL,
                        `metronomePan` REAL NOT NULL,
                        `metronomeMuted` INTEGER NOT NULL,
                        `metronomeSoloed` INTEGER NOT NULL,
                        `masterVolume` REAL NOT NULL,
                        `masterGainDb` REAL NOT NULL,
                        `masterPan` REAL NOT NULL,
                        `masterMuted` INTEGER NOT NULL,
                        `eqEnabled` INTEGER NOT NULL,
                        `eqLowFreq` REAL NOT NULL,
                        `eqLowGainDb` REAL NOT NULL,
                        `eqMidFreq` REAL NOT NULL,
                        `eqMidGainDb` REAL NOT NULL,
                        `eqMidQ` REAL NOT NULL,
                        `eqHighFreq` REAL NOT NULL,
                        `eqHighGainDb` REAL NOT NULL,
                        PRIMARY KEY(`projectId`),
                        FOREIGN KEY(`projectId`) REFERENCES `projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * Explicit non-destructive migration from schema v4 -> v5 (Phase 4.2 Bus Routing & Aux Sends).
         * Adds `outputBusId` columns to `audio_tracks` and `project_mixer_settings` (defaulting
         * safely to `'master_bus'`) and creates `mixer_buses` and `mixer_aux_sends` tables with
         * cascading foreign keys and indexes while preserving all existing projects, tracks, clips,
         * and Phase 4.1 mixer settings.
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE audio_tracks ADD COLUMN outputBusId TEXT NOT NULL DEFAULT 'master_bus'")
                db.execSQL("ALTER TABLE project_mixer_settings ADD COLUMN midiOutputBusId TEXT NOT NULL DEFAULT 'master_bus'")
                db.execSQL("ALTER TABLE project_mixer_settings ADD COLUMN metronomeOutputBusId TEXT NOT NULL DEFAULT 'master_bus'")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `mixer_buses` (
                        `id` TEXT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `busType` TEXT NOT NULL,
                        `volume` REAL NOT NULL,
                        `gainDb` REAL NOT NULL,
                        `pan` REAL NOT NULL,
                        `isMuted` INTEGER NOT NULL,
                        `isSoloed` INTEGER NOT NULL,
                        `outputBusId` TEXT NOT NULL,
                        `sortOrder` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`projectId`) REFERENCES `projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_mixer_buses_projectId` ON `mixer_buses` (`projectId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_mixer_buses_projectId_sortOrder` ON `mixer_buses` (`projectId`, `sortOrder`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `mixer_aux_sends` (
                        `id` TEXT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `sourceChannelId` TEXT NOT NULL,
                        `targetAuxBusId` TEXT NOT NULL,
                        `sendLevel` REAL NOT NULL,
                        `tapMode` TEXT NOT NULL,
                        `isEnabled` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`projectId`) REFERENCES `projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`targetAuxBusId`) REFERENCES `mixer_buses`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_mixer_aux_sends_projectId` ON `mixer_aux_sends` (`projectId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_mixer_aux_sends_targetAuxBusId` ON `mixer_aux_sends` (`targetAuxBusId`)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_mixer_aux_sends_projectId_sourceChannelId_targetAuxBusId` ON `mixer_aux_sends` (`projectId`, `sourceChannelId`, `targetAuxBusId`)"
                )
            }
        }

        /**
         * Explicit non-destructive migration from schema v5 -> v6 (DXR Custom AutoTune Stage 2).
         * Creates `project_autotune_settings` with cascading foreign key to `projects(id)` so each
         * project persists its selected musical root note, scale, custom 12-semitone mask,
         * A4 tuning reference, octave range, and stability parameters while preserving all
         * existing v5 projects, tracks, clips, mixer settings, buses, and aux sends untouched.
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `project_autotune_settings` (
                        `projectId` TEXT NOT NULL,
                        `rootNote` INTEGER NOT NULL,
                        `scaleTypeName` TEXT NOT NULL,
                        `customScaleMask` INTEGER NOT NULL,
                        `a4ReferenceHz` REAL NOT NULL,
                        `minOctave` INTEGER NOT NULL,
                        `maxOctave` INTEGER NOT NULL,
                        `minConfidence` REAL NOT NULL,
                        `hysteresisCents` REAL NOT NULL,
                        `stabilityHoldHops` INTEGER NOT NULL,
                        PRIMARY KEY(`projectId`),
                        FOREIGN KEY(`projectId`) REFERENCES `projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): StudioDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    StudioDatabase::class.java,
                    "dxr_plugin_studio.db"
                )
                    .addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6
                    )
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
