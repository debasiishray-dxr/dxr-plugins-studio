package studio.dxr.pluginstudio

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import studio.dxr.pluginstudio.autotune.AutoTuneQuantizerConfig
import studio.dxr.pluginstudio.autotune.AutoTuneScaleType
import studio.dxr.pluginstudio.data.ProjectAutoTuneSettingsEntity
import studio.dxr.pluginstudio.data.ProjectPersistenceMapper
import studio.dxr.pluginstudio.data.ProjectRepository
import studio.dxr.pluginstudio.data.StudioDatabase

/**
 * Genuine SQLite Room Migration Verification Suite (v5 -> v6 & full v1 -> v6 chain).
 *
 * Uses Robolectric's real Android SQLite engine and Room's real [Room.databaseBuilder] +
 * [StudioDatabase.MIGRATION_5_6] (with NO destructive fallback) so Room's own generated
 * `StudioDatabase_Impl.onValidateSchema` validates every table, column, affinity, primary key,
 * foreign key, and index after executing actual SQLite DDL against populated v5 databases.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RoomMigration5To6Test {

    private val createdDbNames = mutableListOf<String>()

    @After
    fun cleanupDatabases() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (name in createdDbNames) {
            context.deleteDatabase(name)
        }
        createdDbNames.clear()
    }

    private fun openMigratedRoomDatabase(context: Context, dbName: String): StudioDatabase {
        return Room.databaseBuilder(context, StudioDatabase::class.java, dbName)
            .addMigrations(
                StudioDatabase.MIGRATION_1_2,
                StudioDatabase.MIGRATION_2_3,
                StudioDatabase.MIGRATION_3_4,
                StudioDatabase.MIGRATION_4_5,
                StudioDatabase.MIGRATION_5_6
            )
            .allowMainThreadQueries()
            .build()
    }

    private fun createPopulatedV5SqliteDatabase(context: Context, dbName: String) {
        createdDbNames.add(dbName)
        context.deleteDatabase(dbName)

        val helper = object : SQLiteOpenHelper(context, dbName, null, 5) {
            override fun onConfigure(db: SQLiteDatabase) {
                super.onConfigure(db)
                db.setForeignKeyConstraintsEnabled(true)
            }

            override fun onCreate(db: SQLiteDatabase) {
                // Exact Room schema v5 tables (all 9 tables; NO project_autotune_settings table yet)
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `plugins` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `uriString` TEXT NOT NULL,
                        `fileExtension` TEXT NOT NULL,
                        `formatName` TEXT NOT NULL,
                        `fileSizeBytes` INTEGER NOT NULL,
                        `architecture` TEXT NOT NULL,
                        `statusName` TEXT NOT NULL,
                        `scanNotes` TEXT NOT NULL,
                        `headerSignatureHex` TEXT NOT NULL,
                        `hasPersistablePermission` INTEGER NOT NULL,
                        `isFavorite` INTEGER NOT NULL,
                        `isBundled` INTEGER NOT NULL,
                        `sampleRate` INTEGER,
                        `channels` INTEGER,
                        `bitDepth` INTEGER,
                        `durationMs` INTEGER,
                        `importedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `presets` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `instrumentId` TEXT NOT NULL,
                        `volume` REAL NOT NULL,
                        `pan` REAL NOT NULL,
                        `attackMs` REAL NOT NULL,
                        `decayMs` REAL NOT NULL,
                        `sustainLevel` REAL NOT NULL,
                        `releaseMs` REAL NOT NULL,
                        `sampleUri` TEXT,
                        `isFactory` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `midi_projects` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `bpm` INTEGER NOT NULL,
                        `stepCount` INTEGER NOT NULL,
                        `instrumentId` TEXT NOT NULL,
                        `notesSerialized` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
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
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_projects_lastModifiedAt` ON `projects` (`lastModifiedAt`)")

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
                        `gainDb` REAL NOT NULL,
                        `pan` REAL NOT NULL,
                        `colorName` TEXT NOT NULL,
                        `outputBusId` TEXT NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`projectId`) REFERENCES `projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_audio_tracks_projectId` ON `audio_tracks` (`projectId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_audio_tracks_projectId_trackOrder` ON `audio_tracks` (`projectId`, `trackOrder`)")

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
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_audio_clips_projectId` ON `audio_clips` (`projectId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_audio_clips_trackId` ON `audio_clips` (`trackId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_audio_clips_projectId_trackId_startBeat` ON `audio_clips` (`projectId`, `trackId`, `startBeat`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `project_mixer_settings` (
                        `projectId` TEXT NOT NULL,
                        `midiVolume` REAL NOT NULL,
                        `midiGainDb` REAL NOT NULL,
                        `midiPan` REAL NOT NULL,
                        `midiMuted` INTEGER NOT NULL,
                        `midiSoloed` INTEGER NOT NULL,
                        `midiOutputBusId` TEXT NOT NULL,
                        `metronomeVolume` REAL NOT NULL,
                        `metronomeGainDb` REAL NOT NULL,
                        `metronomePan` REAL NOT NULL,
                        `metronomeMuted` INTEGER NOT NULL,
                        `metronomeSoloed` INTEGER NOT NULL,
                        `metronomeOutputBusId` TEXT NOT NULL,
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
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_mixer_buses_projectId` ON `mixer_buses` (`projectId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_mixer_buses_projectId_sortOrder` ON `mixer_buses` (`projectId`, `sortOrder`)")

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
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_mixer_aux_sends_projectId` ON `mixer_aux_sends` (`projectId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_mixer_aux_sends_targetAuxBusId` ON `mixer_aux_sends` (`targetAuxBusId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_mixer_aux_sends_projectId_sourceChannelId_targetAuxBusId` ON `mixer_aux_sends` (`projectId`, `sourceChannelId`, `targetAuxBusId`)")

                db.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                db.execSQL("INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES(42, 'v5_pre_autotune_hash')")

                // Seed realistic v5 user data across all tables
                db.execSQL(
                    """
                    INSERT INTO `plugins`
                    (id, name, uriString, fileExtension, formatName, fileSizeBytes, architecture, statusName, scanNotes, headerSignatureHex, hasPersistablePermission, isFavorite, isBundled, sampleRate, channels, bitDepth, durationMs, importedAt)
                    VALUES
                    (1, 'LeadVocal.wav', 'content://dxr/vocal.wav', '.wav', 'WAV', 524288, 'PCM', 'SUPPORTED', 'Verified WAV', '52494646', 1, 1, 0, 48000, 1, 24, 12000, 1700000001000)
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO `presets`
                    (id, name, instrumentId, volume, pan, attackMs, decayMs, sustainLevel, releaseMs, sampleUri, isFactory, createdAt)
                    VALUES
                    (1, 'Warm Pad', 'synth_pad', 0.85, -0.1, 20.0, 120.0, 0.75, 250.0, NULL, 0, 1700000002000)
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO `midi_projects`
                    (id, name, bpm, stepCount, instrumentId, notesSerialized, updatedAt)
                    VALUES
                    (1, 'Chords Loop', 124, 32, 'synth_pad', '60:0:4;64:0:4', 1700000003000)
                    """.trimIndent()
                )

                // Two independent v5 projects
                db.execSQL(
                    """
                    INSERT INTO `projects`
                    (id, name, createdAt, lastModifiedAt, bpm, beatsPerBar, beatUnit, totalBars, sampleRate, arrangementDurationMs, snapModeName, viewportZoomX, viewportScrollX, schemaVersion)
                    VALUES
                    ('proj_v5_main', 'Studio Vocal Mix', 1700000100000, 1700000200000, 128, 4, 4, 32, 48000, 60000, 'BEAT', 1.5, 48.0, 1),
                    ('proj_v5_secondary', 'Acoustic Sketch', 1700000050000, 1700000090000, 96, 3, 4, 16, 44100, 30000, 'HALF_BEAT', 1.0, 0.0, 1)
                    """.trimIndent()
                )

                // Sub-bus + Aux bus for proj_v5_main
                db.execSQL(
                    """
                    INSERT INTO `mixer_buses`
                    (id, projectId, name, busType, volume, gainDb, pan, isMuted, isSoloed, outputBusId, sortOrder)
                    VALUES
                    ('bus_sub_vocals', 'proj_v5_main', 'Vocals Bus', 'SUB_BUS', 0.92, 1.5, 0.0, 0, 0, 'master_bus', 0),
                    ('bus_aux_reverb', 'proj_v5_main', 'Hall Reverb', 'AUX_BUS', 0.65, -2.0, 0.05, 0, 0, 'master_bus', 1)
                    """.trimIndent()
                )

                // Tracks for both projects (one routed to sub-bus)
                db.execSQL(
                    """
                    INSERT INTO `audio_tracks`
                    (id, projectId, name, trackOrder, isMuted, isSoloed, volume, gainDb, pan, colorName, outputBusId)
                    VALUES
                    ('trk_v5_vocal', 'proj_v5_main', 'Lead Vocal', 0, 0, 1, 0.95, 2.5, -0.05, 'ELECTRIC_BLUE', 'bus_sub_vocals'),
                    ('trk_v5_drums', 'proj_v5_main', 'Drums', 1, 1, 0, 0.80, -1.0, 0.15, 'AMBER_GOLD', 'master_bus'),
                    ('trk_v5_gtr', 'proj_v5_secondary', 'Acoustic Guitar', 0, 0, 0, 0.88, 0.0, 0.0, 'EMERALD_MINT', 'master_bus')
                    """.trimIndent()
                )

                // Audio clips belonging to tracks
                db.execSQL(
                    """
                    INSERT INTO `audio_clips`
                    (id, projectId, trackId, sourceUri, fileName, startBeat, durationBeats, durationMs, sampleRate, channelCount, bitDepth, hasPersistablePermission, waveformCacheKey, clipOrder)
                    VALUES
                    ('clip_v5_1', 'proj_v5_main', 'trk_v5_vocal', 'content://dxr/vocal_take1.wav', 'vocal_take1.wav', 4.0, 8.0, 3750, 48000, 1, 24, 1, 'wf_v5_1', 0),
                    ('clip_v5_2', 'proj_v5_main', 'trk_v5_drums', 'content://dxr/drum_loop.wav', 'drum_loop.wav', 0.0, 16.0, 7500, 48000, 2, 16, 1, 'wf_v5_2', 1),
                    ('clip_v5_3', 'proj_v5_secondary', 'trk_v5_gtr', 'content://dxr/gtr_riff.wav', 'gtr_riff.wav', 0.0, 12.0, 7500, 44100, 2, 16, 0, 'wf_v5_3', 0)
                    """.trimIndent()
                )

                // Unified mixer settings for proj_v5_main
                db.execSQL(
                    """
                    INSERT INTO `project_mixer_settings`
                    (projectId, midiVolume, midiGainDb, midiPan, midiMuted, midiSoloed, midiOutputBusId, metronomeVolume, metronomeGainDb, metronomePan, metronomeMuted, metronomeSoloed, metronomeOutputBusId, masterVolume, masterGainDb, masterPan, masterMuted, eqEnabled, eqLowFreq, eqLowGainDb, eqMidFreq, eqMidGainDb, eqMidQ, eqHighFreq, eqHighGainDb)
                    VALUES
                    ('proj_v5_main', 0.82, 1.0, -0.2, 0, 0, 'bus_sub_vocals', 0.60, -3.0, 0.0, 1, 0, 'master_bus', 0.90, 0.5, 0.0, 0, 1, 100.0, 2.0, 1200.0, -1.5, 1.4, 8000.0, 3.0)
                    """.trimIndent()
                )

                // Aux send from Lead Vocal track to Hall Reverb Aux Bus
                db.execSQL(
                    """
                    INSERT INTO `mixer_aux_sends`
                    (id, projectId, sourceChannelId, targetAuxBusId, sendLevel, tapMode, isEnabled)
                    VALUES
                    ('send_v5_1', 'proj_v5_main', 'trk_v5_vocal', 'bus_aux_reverb', 0.42, 'POST_FADER', 1)
                    """.trimIndent()
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }

        val rawDb = helper.writableDatabase
        rawDb.rawQuery("PRAGMA user_version", null).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("Pre-migration DB must be version 5", 5, c.getInt(0))
        }
        rawDb.rawQuery(
            "SELECT name FROM sqlite_master WHERE type='table' AND name='project_autotune_settings'",
            null
        ).use { c ->
            assertFalse("project_autotune_settings must NOT exist in v5 DB", c.moveToFirst())
        }
        rawDb.close()
        helper.close()
    }

    @Test
    fun migrateRealV5DatabaseToV6_preservesAllExistingDataAndMatchesV6Schema() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "dxr_real_migration_v5_to_v6.db"
        createPopulatedV5SqliteDatabase(context, dbName)

        // Open the genuine v5 SQLite file with Room v6 + MIGRATION_5_6 (strict schema validation!)
        val db = openMigratedRoomDatabase(context, dbName)
        try {
            // 1. Trigger open + MIGRATION_5_6 + RoomOpenDelegate.onValidateSchema
            val sqliteDb = db.openHelper.writableDatabase
            sqliteDb.query("PRAGMA user_version").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Migrated SQLite user_version must be 6", 6, c.getInt(0))
            }

            // 2. Verify migrated project_autotune_settings table columns and foreign key via SQLite PRAGMAs
            val columns = mutableMapOf<String, Pair<String, Int>>()
            sqliteDb.query("PRAGMA table_info(`project_autotune_settings`)").use { c ->
                while (c.moveToNext()) {
                    val colName = c.getString(1)
                    val colType = c.getString(2)
                    val notNull = c.getInt(3)
                    columns[colName] = colType to notNull
                }
            }
            assertEquals(10, columns.size)
            assertEquals("TEXT" to 1, columns["projectId"])
            assertEquals("INTEGER" to 1, columns["rootNote"])
            assertEquals("TEXT" to 1, columns["scaleTypeName"])
            assertEquals("INTEGER" to 1, columns["customScaleMask"])
            assertEquals("REAL" to 1, columns["a4ReferenceHz"])
            assertEquals("INTEGER" to 1, columns["minOctave"])
            assertEquals("INTEGER" to 1, columns["maxOctave"])
            assertEquals("REAL" to 1, columns["minConfidence"])
            assertEquals("REAL" to 1, columns["hysteresisCents"])
            assertEquals("INTEGER" to 1, columns["stabilityHoldHops"])

            var foundCascadeFk = false
            sqliteDb.query("PRAGMA foreign_key_list(`project_autotune_settings`)").use { c ->
                while (c.moveToNext()) {
                    val refTable = c.getString(2)
                    val fromCol = c.getString(3)
                    val toCol = c.getString(4)
                    val onUpdate = c.getString(5)
                    val onDelete = c.getString(6)
                    if (refTable == "projects" && fromCol == "projectId" && toCol == "id" &&
                        onUpdate == "NO ACTION" && onDelete == "CASCADE"
                    ) {
                        foundCascadeFk = true
                    }
                }
            }
            assertTrue("project_autotune_settings must have ON DELETE CASCADE FK to projects(id)", foundCascadeFk)

            // 3. Verify ALL pre-existing v5 data survived intact through MIGRATION_5_6
            assertEquals(2, db.projectDao().countProjects())
            val mainProject = db.projectDao().getProjectById("proj_v5_main")
            assertNotNull(mainProject)
            assertEquals("Studio Vocal Mix", mainProject!!.name)
            assertEquals(128, mainProject.bpm)
            assertEquals(48000, mainProject.sampleRate)
            assertEquals(1.5f, mainProject.viewportZoomX, 0.0001f)

            val secondaryProject = db.projectDao().getProjectById("proj_v5_secondary")
            assertNotNull(secondaryProject)
            assertEquals("Acoustic Sketch", secondaryProject!!.name)
            assertEquals(96, secondaryProject.bpm)

            val mainTracks = db.audioTrackDao().getTracksForProject("proj_v5_main")
            assertEquals(2, mainTracks.size)
            assertEquals("Lead Vocal", mainTracks[0].name)
            assertEquals("bus_sub_vocals", mainTracks[0].outputBusId)
            assertEquals(2.5f, mainTracks[0].gainDb, 0.0001f)
            assertTrue(mainTracks[0].isSoloed)
            assertEquals("Drums", mainTracks[1].name)
            assertTrue(mainTracks[1].isMuted)

            val mainClips = db.audioClipDao().getClipsForProject("proj_v5_main")
            assertEquals(2, mainClips.size)
            assertEquals("vocal_take1.wav", mainClips[0].fileName)
            assertEquals(4.0, mainClips[0].startBeat, 0.0001)
            assertEquals(24, mainClips[0].bitDepth)
            assertEquals("drum_loop.wav", mainClips[1].fileName)

            val mixer = db.projectMixerSettingsDao().getForProject("proj_v5_main")
            assertNotNull(mixer)
            assertEquals(0.82f, mixer!!.midiVolume, 0.0001f)
            assertEquals("bus_sub_vocals", mixer.midiOutputBusId)
            assertEquals(0.90f, mixer.masterVolume, 0.0001f)
            assertEquals(3.0f, mixer.eqHighGainDb, 0.0001f)

            val buses = db.mixerBusDao().getBusesForProject("proj_v5_main")
            assertEquals(2, buses.size)
            assertEquals("Vocals Bus", buses[0].name)
            assertEquals("SUB_BUS", buses[0].busType)
            assertEquals("Hall Reverb", buses[1].name)
            assertEquals("AUX_BUS", buses[1].busType)

            val sends = db.mixerAuxSendDao().getSendsForProject("proj_v5_main")
            assertEquals(1, sends.size)
            assertEquals("trk_v5_vocal", sends[0].sourceChannelId)
            assertEquals("bus_aux_reverb", sends[0].targetAuxBusId)
            assertEquals(0.42f, sends[0].sendLevel, 0.0001f)

            assertEquals(1, db.pluginDao().count())
            assertEquals(1, db.presetDao().count())
            assertEquals(1, db.midiProjectDao().count())

            // 4. Existing v5 project has null AutoTune settings -> safely defaults via mapper & ProjectRepository
            assertNull(db.projectAutoTuneSettingsDao().getForProject("proj_v5_main"))
            assertEquals(AutoTuneQuantizerConfig(), ProjectPersistenceMapper.toAutoTuneQuantizerConfig(null))

            val repo = ProjectRepository(db)
            val loadedV5Bundle = repo.loadProjectWithMixer("proj_v5_main").getOrThrow()
            assertEquals("Studio Vocal Mix", loadedV5Bundle.arrangementState.projectName)
            assertEquals(AutoTuneQuantizerConfig(), loadedV5Bundle.autoTuneConfig)
            assertEquals(1, loadedV5Bundle.routingState.subBuses.size)
            assertEquals(1, loadedV5Bundle.routingState.auxBuses.size)
            assertEquals(1, loadedV5Bundle.routingState.auxSends.size)

            // 5. Persist custom Stage 2 AutoTune settings on the migrated v6 database and read back
            val customAutoTune = AutoTuneQuantizerConfig(
                rootNote = 9, // A
                scaleType = AutoTuneScaleType.CUSTOM,
                customScaleMask = 0x05AD,
                a4ReferenceHz = 432.0f,
                minOctave = 2,
                maxOctave = 5,
                minConfidence = 0.81f,
                hysteresisCents = 22.0f,
                stabilityHoldHops = 3
            )
            db.projectAutoTuneSettingsDao().upsert(
                ProjectPersistenceMapper.toAutoTuneSettingsEntity("proj_v5_main", customAutoTune)
            )
            val reloadedBundle = repo.loadProjectWithMixer("proj_v5_main").getOrThrow()
            assertEquals(customAutoTune, reloadedBundle.autoTuneConfig)

            // 6. Verify real SQLite ON DELETE CASCADE removes AutoTune & child rows for deleted project only
            db.projectDao().deleteProjectById("proj_v5_main")
            assertNull(db.projectDao().getProjectById("proj_v5_main"))
            assertNull(db.projectAutoTuneSettingsDao().getForProject("proj_v5_main"))
            assertTrue(db.audioTrackDao().getTracksForProject("proj_v5_main").isEmpty())
            assertTrue(db.audioClipDao().getClipsForProject("proj_v5_main").isEmpty())
            assertNull(db.projectMixerSettingsDao().getForProject("proj_v5_main"))
            assertTrue(db.mixerBusDao().getBusesForProject("proj_v5_main").isEmpty())
            assertTrue(db.mixerAuxSendDao().getSendsForProject("proj_v5_main").isEmpty())

            // Secondary project and its tracks/clips must remain completely untouched
            assertNotNull(db.projectDao().getProjectById("proj_v5_secondary"))
            assertEquals(1, db.audioTrackDao().getTracksForProject("proj_v5_secondary").size)
            assertEquals(1, db.audioClipDao().getClipsForProject("proj_v5_secondary").size)
        } finally {
            db.close()
        }
    }

    @Test
    fun migrateRealV1DatabaseThroughFullChainToV6_succeedsAndPreservesLegacyData() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "dxr_real_migration_v1_to_v6.db"
        createdDbNames.add(dbName)
        context.deleteDatabase(dbName)

        // Create genuine Room v1 SQLite database (pre-fileExtension plugins, presets, midi_projects)
        val helper = object : SQLiteOpenHelper(context, dbName, null, 1) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `plugins` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `uriString` TEXT NOT NULL,
                        `formatName` TEXT NOT NULL,
                        `fileSizeBytes` INTEGER NOT NULL,
                        `architecture` TEXT NOT NULL,
                        `statusName` TEXT NOT NULL,
                        `scanNotes` TEXT NOT NULL,
                        `headerSignatureHex` TEXT NOT NULL,
                        `isFavorite` INTEGER NOT NULL,
                        `isBundled` INTEGER NOT NULL,
                        `sampleRate` INTEGER,
                        `channels` INTEGER,
                        `bitDepth` INTEGER,
                        `durationMs` INTEGER,
                        `importedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `presets` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `instrumentId` TEXT NOT NULL,
                        `volume` REAL NOT NULL,
                        `pan` REAL NOT NULL,
                        `attackMs` REAL NOT NULL,
                        `decayMs` REAL NOT NULL,
                        `sustainLevel` REAL NOT NULL,
                        `releaseMs` REAL NOT NULL,
                        `sampleUri` TEXT,
                        `isFactory` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `midi_projects` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `bpm` INTEGER NOT NULL,
                        `stepCount` INTEGER NOT NULL,
                        `instrumentId` TEXT NOT NULL,
                        `notesSerialized` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO `plugins`
                    (id, name, uriString, formatName, fileSizeBytes, architecture, statusName, scanNotes, headerSignatureHex, isFavorite, isBundled, sampleRate, channels, bitDepth, durationMs, importedAt)
                    VALUES
                    (1, 'LegacySynth.vst3', 'content://dxr/legacy.vst3', 'VST3', 102400, 'x86_64', 'UNVERIFIED', 'v1 import', '504B0304', 0, 0, NULL, NULL, NULL, NULL, 1690000000000)
                    """.trimIndent()
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        helper.writableDatabase.close()
        helper.close()

        // Migrate v1 -> v2 -> v3 -> v4 -> v5 -> v6 via real Room migrations & schema validation
        val db = openMigratedRoomDatabase(context, dbName)
        try {
            val sqliteDb = db.openHelper.writableDatabase
            sqliteDb.query("PRAGMA user_version").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(6, c.getInt(0))
            }
            val legacyPlugin = db.pluginDao().findByUri("content://dxr/legacy.vst3")
            assertNotNull(legacyPlugin)
            assertEquals("RECOGNIZED", legacyPlugin!!.statusName)
            assertEquals(".vst3", legacyPlugin.fileExtension)
            assertFalse(legacyPlugin.hasPersistablePermission)
        } finally {
            db.close()
        }
    }

    @Test
    fun migratedV6Database_enforcesForeignKeyConstraintOnAutoTuneSettings() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "dxr_real_migration_v5_to_v6_fk.db"
        createPopulatedV5SqliteDatabase(context, dbName)

        val db = openMigratedRoomDatabase(context, dbName)
        try {
            try {
                db.projectAutoTuneSettingsDao().upsert(
                    ProjectAutoTuneSettingsEntity(
                        projectId = "non_existent_project_id",
                        rootNote = 2,
                        scaleTypeName = AutoTuneScaleType.MAJOR.name
                    )
                )
                fail("Expected SQLiteConstraintException due to foreign key on project_autotune_settings(projectId)")
            } catch (_: SQLiteConstraintException) {
                // Expected: foreign key integrity is actively enforced on the migrated v6 SQLite database
            }
        } finally {
            db.close()
        }
    }
}
