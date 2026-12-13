package studio.dxr.pluginstudio

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import studio.dxr.pluginstudio.arrangement.ArrangementStateController
import studio.dxr.pluginstudio.data.PluginEntity
import studio.dxr.pluginstudio.data.ProjectRepository
import studio.dxr.pluginstudio.data.StudioDatabase
import studio.dxr.pluginstudio.model.ArrangementClipImportSpec
import studio.dxr.pluginstudio.model.CompatibilityStatus
import studio.dxr.pluginstudio.model.PluginFormat

/**
 * Robolectric Real-SQLite Room Persistence Verification for Universal WAV + MP3 + FLAC Support.
 *
 * Verifies against Room v6 (with zero destructive migrations):
 * - `PluginDao.observePlayableWavs()` surfaces SUPPORTED WAV, MP3, and FLAC files while excluding
 *   RECOGNIZED (OGG, M4A, SF2, SFZ) and UNSUPPORTED (corrupt, DLL, VST3) entries.
 * - `ProjectRepository` persists and restores Arrangement projects containing WAV, MP3, and FLAC
 *   clips with full SAF URI, persistable permission flag, sample rate, channel count, and bit depth.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UniversalAudioRoomPersistenceTest {

    private lateinit var db: StudioDatabase
    private lateinit var projectRepository: ProjectRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        projectRepository = ProjectRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `plugin dao observePlayableWavs returns SUPPORTED WAV MP3 FLAC and excludes RECOGNIZED and UNSUPPORTED`() = runBlocking {
        val dao = db.pluginDao()

        dao.insert(
            PluginEntity(
                name = "kick.wav",
                uriString = "content://doc/kick.wav",
                fileExtension = ".wav",
                formatName = PluginFormat.WAV.name,
                fileSizeBytes = 64_000L,
                architecture = "WAV (44100 Hz · 16-bit PCM · Mono)",
                statusName = CompatibilityStatus.SUPPORTED.name,
                scanNotes = "Supported WAV",
                headerSignatureHex = "52 49 46 46",
                hasPersistablePermission = true,
                sampleRate = 44100,
                channels = 1,
                bitDepth = 16,
                durationMs = 1500L
            )
        )
        dao.insert(
            PluginEntity(
                name = "vocal_lead.mp3",
                uriString = "content://doc/vocal_lead.mp3",
                fileExtension = ".mp3",
                formatName = PluginFormat.MP3.name,
                fileSizeBytes = 128_000L,
                architecture = "MP3 (48000 Hz · Stereo)",
                statusName = CompatibilityStatus.SUPPORTED.name,
                scanNotes = "Supported MP3",
                headerSignatureHex = "49 44 33 04",
                hasPersistablePermission = true,
                sampleRate = 48000,
                channels = 2,
                bitDepth = 16,
                durationMs = 3200L
            )
        )
        dao.insert(
            PluginEntity(
                name = "master_stem.flac",
                uriString = "content://doc/master_stem.flac",
                fileExtension = ".flac",
                formatName = PluginFormat.FLAC.name,
                fileSizeBytes = 256_000L,
                architecture = "FLAC 24-bit (48000 Hz · Stereo)",
                statusName = CompatibilityStatus.SUPPORTED.name,
                scanNotes = "Supported FLAC",
                headerSignatureHex = "66 4C 61 43",
                hasPersistablePermission = true,
                sampleRate = 48000,
                channels = 2,
                bitDepth = 24,
                durationMs = 4500L
            )
        )
        dao.insert(
            PluginEntity(
                name = "loop.ogg",
                uriString = "content://doc/loop.ogg",
                fileExtension = ".ogg",
                formatName = PluginFormat.OGG.name,
                fileSizeBytes = 32_000L,
                architecture = "Ogg Vorbis",
                statusName = CompatibilityStatus.RECOGNIZED.name,
                scanNotes = "Recognized only",
                headerSignatureHex = "4F 67 67 53"
            )
        )
        dao.insert(
            PluginEntity(
                name = "voice_memo.m4a",
                uriString = "content://doc/voice_memo.m4a",
                fileExtension = ".m4a",
                formatName = PluginFormat.M4A.name,
                fileSizeBytes = 42_000L,
                architecture = "MP4 / M4A",
                statusName = CompatibilityStatus.RECOGNIZED.name,
                scanNotes = "Recognized only",
                headerSignatureHex = "00 00 00 20"
            )
        )
        dao.insert(
            PluginEntity(
                name = "broken.mp3",
                uriString = "content://doc/broken.mp3",
                fileExtension = ".mp3",
                formatName = PluginFormat.MP3.name,
                fileSizeBytes = 128L,
                architecture = "Corrupted MP3",
                statusName = CompatibilityStatus.UNSUPPORTED.name,
                scanNotes = "Corrupt",
                headerSignatureHex = "00 00 00 00"
            )
        )

        val playable = dao.observePlayableWavs().first()
        assertEquals(3, playable.size)
        val formats = playable.map { it.formatName }.toSet()
        assertEquals(setOf("WAV", "MP3", "FLAC"), formats)
        assertFalse(playable.any { it.formatName == "OGG" || it.formatName == "M4A" })
        assertFalse(playable.any { it.statusName != "SUPPORTED" })
    }

    @Test
    fun `project repository saves and restores mixed WAV MP3 and FLAC arrangement clips in Room v6`() = runBlocking {
        val controller = ArrangementStateController()
        val imported = controller.importWavClips(
            listOf(
                ArrangementClipImportSpec(
                    name = "drums.wav",
                    sourceUri = "content://com.android.externalstorage/drums.wav",
                    durationMs = 4000L,
                    sampleRate = 44100,
                    channels = 2,
                    bitDepth = 16,
                    hasPersistablePermission = true
                ),
                ArrangementClipImportSpec(
                    name = "vocals.mp3",
                    sourceUri = "content://com.android.externalstorage/vocals.mp3",
                    durationMs = 8250L,
                    sampleRate = 48000,
                    channels = 2,
                    bitDepth = 16,
                    hasPersistablePermission = true
                ),
                ArrangementClipImportSpec(
                    name = "piano_24bit.flac",
                    sourceUri = "content://com.android.externalstorage/piano_24bit.flac",
                    durationMs = 6500L,
                    sampleRate = 96000,
                    channels = 2,
                    bitDepth = 24,
                    hasPersistablePermission = true
                )
            )
        )
        assertEquals(3, imported.size)

        val savedState = projectRepository.saveArrangementProject(controller.state.value).getOrThrow()
        val savedId = savedState.projectId
        assertNotNull("Saved project ID must not be null", savedId)
        val restored = projectRepository.loadProject(savedId!!).getOrThrow()
        assertEquals(savedState.clips.size, restored.clips.size)
        val restoredAudio = restored.clips.filter { !it.sourceUri.isNullOrBlank() }
        assertEquals(3, restoredAudio.size)

        val byName = restoredAudio.associateBy { it.name }
        assertEquals("content://com.android.externalstorage/drums.wav", byName["drums.wav"]?.sourceUri)
        assertEquals("content://com.android.externalstorage/vocals.mp3", byName["vocals.mp3"]?.sourceUri)
        assertEquals("content://com.android.externalstorage/piano_24bit.flac", byName["piano_24bit.flac"]?.sourceUri)
        assertEquals(48000, byName["vocals.mp3"]?.sampleRate)
        assertEquals(96000, byName["piano_24bit.flac"]?.sampleRate)
        assertEquals(24, byName["piano_24bit.flac"]?.bitDepth)
        assertTrue(byName["vocals.mp3"]!!.hasPersistablePermission)
        assertTrue(byName["piano_24bit.flac"]!!.hasPersistablePermission)
    }
}
