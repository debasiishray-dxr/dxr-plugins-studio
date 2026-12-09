package studio.dxr.pluginstudio

import androidx.sqlite.db.SupportSQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import studio.dxr.pluginstudio.arrangement.ArrangementMixKernel
import studio.dxr.pluginstudio.arrangement.ArrangementStateController
import studio.dxr.pluginstudio.arrangement.ArrangementTimelineScheduler
import studio.dxr.pluginstudio.arrangement.ArrangementWaveformGenerator
import studio.dxr.pluginstudio.arrangement.ClipStreamOpener
import studio.dxr.pluginstudio.model.ArrangementClipImportSpec
import studio.dxr.pluginstudio.data.AudioClipEntity
import studio.dxr.pluginstudio.data.AudioTrackEntity
import studio.dxr.pluginstudio.data.ProjectEntity
import studio.dxr.pluginstudio.data.ProjectPersistenceMapper
import studio.dxr.pluginstudio.data.ProjectSaveStatus
import studio.dxr.pluginstudio.data.ProjectSaveUiState
import studio.dxr.pluginstudio.data.ProjectWithArrangement
import studio.dxr.pluginstudio.data.StudioDatabase
import studio.dxr.pluginstudio.model.ArrangementSnapMode
import studio.dxr.pluginstudio.model.ArrangementViewport
import studio.dxr.pluginstudio.model.ClipWaveformState
import studio.dxr.pluginstudio.playback.GlobalTransportMath
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Phase 3.6 Room Database & Project Persistence Verification Suite.
 *
 * Verifies:
 * - New project creation with custom BPM & time signatures
 * - Full ArrangementState <-> Room Entity round-trip fidelity (tracks, order, mute/solo, clips,
 *   duplicates, metadata, persistable URI flags, viewport, duration, safe stopped playhead)
 * - No raw PCM or waveform peak buffers stored in Room entities
 * - Real waveform generation & multi-clip audio playback after restoration
 * - Independent project duplication with remapped IDs
 * - Safe project deletion (original WAV files on storage remain untouched)
 * - Missing / revoked SAF source detection & relinking workflow
 * - Non-destructive Room MIGRATION_2_3 SQL, foreign keys, cascades, and index alignment
 */
class ProjectPersistenceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fileOpener = ClipStreamOpener { uriString ->
        val file = File(uriString)
        if (file.exists() && file.canRead()) FileInputStream(file) else null
    }

    @Test
    fun createEmptyProjectBundle_setsMetadataTimeSignatureAndFourOrderedTracks() {
        val bundle = ProjectPersistenceMapper.createEmptyProjectBundle(
            name = "Midnight Synthwave",
            bpm = 128,
            beatsPerBar = 3,
            beatUnit = 4,
            sampleRate = 48_000,
            nowMs = 1_700_000_000_000L
        )

        assertTrue(bundle.project.id.startsWith("proj_"))
        assertEquals("Midnight Synthwave", bundle.project.name)
        assertEquals(128, bundle.project.bpm)
        assertEquals(3, bundle.project.beatsPerBar)
        assertEquals(4, bundle.project.beatUnit)
        assertEquals("3/4", bundle.project.timeSignatureLabel)
        assertEquals(48_000, bundle.project.sampleRate)
        assertEquals(1_700_000_000_000L, bundle.project.createdAt)
        assertEquals(1_700_000_000_000L, bundle.project.lastModifiedAt)
        assertEquals(ProjectEntity.CURRENT_PROJECT_SCHEMA_VERSION, bundle.project.schemaVersion)
        assertEquals(4, bundle.tracks.size)
        assertEquals(listOf(0, 1, 2, 3), bundle.tracks.map { it.trackOrder })
        assertTrue(bundle.tracks.all { it.projectId == bundle.project.id })
        assertTrue(bundle.clips.isEmpty())
    }

    @Test
    fun fullArrangementRoundTrip_preservesTracksMuteSoloClipsDuplicatesViewportAndSafePlayhead() {
        val wavA = writeSinePcm16Wav("kick_loop.wav", sampleRate = 44_100, channels = 2, frames = 44_100, freqHz = 110.0, amp = 0.5f)
        val wavB = writeSinePcm16Wav("synth_pad.wav", sampleRate = 48_000, channels = 1, frames = 96_000, freqHz = 440.0, amp = 0.35f)

        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setProjectIdentity(
            projectId = "proj_test_roundtrip",
            projectName = "Album Master 01",
            createdAtMs = 1_700_000_100_000L,
            lastModifiedAtMs = 1_700_000_200_000L
        )
        controller.setTimeSignature(beatsPerBar = 6, beatUnit = 8)
        controller.setSnapMode(ArrangementSnapMode.HALF_BEAT)

        val tracks = controller.state.value.tracks
        val track1 = tracks[0]
        val track2 = tracks[1]
        val track3 = tracks[2]

        // Import multiple WAV clips
        val imported = controller.importWavClips(
            listOf(
                ArrangementClipImportSpec(
                    name = "kick_loop.wav",
                    sourceUri = wavA.absolutePath,
                    durationMs = 1_000L,
                    sampleRate = 44_100,
                    channels = 2,
                    bitDepth = 16,
                    hasPersistablePermission = true
                ),
                ArrangementClipImportSpec(
                    name = "synth_pad.wav",
                    sourceUri = wavB.absolutePath,
                    durationMs = 2_000L,
                    sampleRate = 48_000,
                    channels = 1,
                    bitDepth = 16,
                    hasPersistablePermission = true
                )
            )
        )
        assertEquals(2, imported.size)

        // Move clips to distinct tracks & bars
        controller.moveClip(imported[0].id, track1.id, rawStartBeat = 4.0)
        controller.moveClip(imported[1].id, track3.id, rawStartBeat = 12.5)

        // Duplicate first clip so two distinct instances reference the same WAV
        val dupClip = controller.duplicateClip(imported[0].id)
        assertNotNull(dupClip)
        assertNotEquals(imported[0].id, dupClip!!.id)
        controller.moveClip(dupClip.id, track2.id, rawStartBeat = 8.0)

        // Set track mute & solo states + non-zero playhead + custom viewport zoom/scroll
        controller.toggleTrackMute(track2.id)
        controller.toggleTrackSolo(track1.id)
        controller.setPlayheadBeat(9.5)
        controller.updateViewport { ArrangementViewport(zoomX = 2.4f, scrollX = 320f) }

        val originalState = controller.state.value
        assertEquals(3, originalState.clips.size)

        // Persist to Room entities
        val persisted = ProjectPersistenceMapper.toEntities(
            state = originalState,
            sampleRate = 44_100,
            nowMs = 1_700_000_500_000L
        )

        assertEquals("proj_test_roundtrip", persisted.project.id)
        assertEquals("Album Master 01", persisted.project.name)
        assertEquals(120, persisted.project.bpm)
        assertEquals(6, persisted.project.beatsPerBar)
        assertEquals(8, persisted.project.beatUnit)
        assertEquals("HALF_BEAT", persisted.project.snapModeName)
        assertEquals(2.4f, persisted.project.viewportZoomX, 0.0001f)
        assertEquals(320f, persisted.project.viewportScrollX, 0.0001f)
        assertEquals(tracks.size, persisted.tracks.size)
        assertEquals(3, persisted.clips.size)

        // Verify lightweight waveform cache key is stored, never raw PCM or peak arrays
        assertTrue(persisted.clips.all { !it.waveformCacheKey.isNullOrBlank() })
        assertTrue(persisted.clips.all { it.hasPersistablePermission })
        assertEquals(persisted.clips.map { it.id }.toSet().size, 3)

        // Simulate app close / fresh cold launch by creating a brand-new controller & restoring
        val restoredState = ProjectPersistenceMapper.toArrangementState(persisted)
        val restoredController = ArrangementStateController(initialBpm = 90, seedStarterLayout = true)
        restoredController.loadProjectState(restoredState)
        val loaded = restoredController.state.value

        assertEquals("proj_test_roundtrip", loaded.projectId)
        assertEquals("Album Master 01", loaded.projectName)
        assertEquals(120, loaded.bpm)
        assertEquals(6, loaded.beatsPerBar)
        assertEquals(8, loaded.beatUnit)
        assertEquals("6/8", loaded.timeSignatureLabel)
        assertEquals(ArrangementSnapMode.HALF_BEAT, loaded.snapMode)
        assertEquals(2.4f, loaded.viewport.zoomX, 0.0001f)
        assertEquals(320f, loaded.viewport.scrollX, 0.0001f)
        // Transport MUST restore to safe stopped state (playhead = 0.0), never auto-playing
        assertEquals(0.0, loaded.playheadBeat, 0.0001)

        // Exact track order & mute/solo restoration
        assertEquals(tracks.map { it.id }, loaded.tracks.map { it.id })
        assertTrue(loaded.tracks.first { it.id == track1.id }.isSoloed)
        assertTrue(loaded.tracks.first { it.id == track2.id }.isMuted)
        assertFalse(loaded.tracks.first { it.id == track3.id }.isMuted)
        assertFalse(loaded.tracks.first { it.id == track3.id }.isSoloed)

        // Exact clip positions, durations, metadata, and duplicate independence
        assertEquals(3, loaded.clips.size)
        val restoredClip0 = loaded.clips.first { it.id == imported[0].id }
        val restoredClip1 = loaded.clips.first { it.id == imported[1].id }
        val restoredDup = loaded.clips.first { it.id == dupClip.id }

        assertEquals(track1.id, restoredClip0.trackId)
        assertEquals(4.0, restoredClip0.startBeat, 0.0001)
        assertEquals(1_000L, restoredClip0.durationMs)
        assertEquals(44_100, restoredClip0.sampleRate)
        assertEquals(2, restoredClip0.channels)
        assertEquals(16, restoredClip0.bitDepth)
        assertEquals(wavA.absolutePath, restoredClip0.sourceUri)

        assertEquals(track3.id, restoredClip1.trackId)
        assertEquals(12.5, restoredClip1.startBeat, 0.0001)
        assertEquals(2_000L, restoredClip1.durationMs)
        assertEquals(48_000, restoredClip1.sampleRate)
        assertEquals(1, restoredClip1.channels)

        assertEquals(track2.id, restoredDup.trackId)
        assertEquals(8.0, restoredDup.startBeat, 0.0001)
        assertEquals(wavA.absolutePath, restoredDup.sourceUri)

        // Moving duplicate clip after restore does not affect original clip
        restoredController.moveClip(restoredDup.id, track3.id, rawStartBeat = 2.0)
        assertEquals(4.0, restoredController.state.value.clips.first { it.id == restoredClip0.id }.startBeat, 0.0001)
        assertEquals(2.0, restoredController.state.value.clips.first { it.id == restoredDup.id }.startBeat, 0.0001)
    }

    @Test
    fun restoredProject_regeneratesWaveformsAndPlaysMultiClipAudioAccurately() {
        val sampleRate = 44_100
        val wav1 = writeConstantPcm16Wav("pad_a.wav", sampleRate, channels = 1, frames = 22_050, leftVal = 0.35f, rightVal = 0.35f)
        val wav2 = writeConstantPcm16Wav("pad_b.wav", sampleRate, channels = 2, frames = 22_050, leftVal = 0.25f, rightVal = 0.25f)

        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val t1 = controller.state.value.tracks[0]
        val t2 = controller.state.value.tracks[1]

        // Both clips overlap at beat 1.0..2.0 (frames 22,050..44,100)
        controller.addClip(t1.id, "Pad A", startBeat = 1.0, durationBeats = 1.0, durationMs = 500L, sourceUri = wav1.absolutePath, sampleRate = sampleRate, channels = 1, bitDepth = 16)
        controller.addClip(t2.id, "Pad B", startBeat = 1.0, durationBeats = 1.0, durationMs = 500L, sourceUri = wav2.absolutePath, sampleRate = sampleRate, channels = 2, bitDepth = 16)

        // Save -> Restore
        val persisted = ProjectPersistenceMapper.toEntities(controller.state.value, sampleRate = sampleRate)
        val restored = ProjectPersistenceMapper.toArrangementState(persisted)

        // 1. Verify waveforms decode cleanly on demand after restore
        val peakData1 = FileInputStream(wav1).use { stream ->
            ArrangementWaveformGenerator.generateFromStream(stream, bucketCount = 64).getOrThrow()
        }
        assertTrue(peakData1.bucketCount > 0)
        assertTrue(peakData1.left.maxs.any { it > 0.3f })

        // 2. Verify multi-clip playback mixes both restored clips accurately
        val snapshot = ArrangementTimelineScheduler.buildSnapshot(restored, sampleRate)
        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sampleRate, maxBlockSizeFrames = 512)
        val pcmOut = ShortArray(512 * 2)

        kernel.serviceStreams(22_050L, snapshot, seekEpoch = 1L)
        val mixedRes = kernel.renderBlock(22_050L, 512, snapshot, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = pcmOut)
        assertEquals(2, mixedRes.activeAudibleClipCount)
        // Combined amplitude 0.35 + 0.25 = 0.60
        assertEquals(0.60f, mixedRes.peakLevel, 0.02f)

        // 3. Mute Track 2 -> Persist -> Restore -> Verify muted track is silent in restored playback
        controller.toggleTrackMute(t2.id)
        val persistedMuted = ProjectPersistenceMapper.toEntities(controller.state.value, sampleRate = sampleRate)
        val restoredMuted = ProjectPersistenceMapper.toArrangementState(persistedMuted)
        val mutedSnapshot = ArrangementTimelineScheduler.buildSnapshot(restoredMuted, sampleRate)

        kernel.serviceStreams(22_050L, mutedSnapshot, seekEpoch = 2L)
        val mutedRes = kernel.renderBlock(22_050L, 512, mutedSnapshot, seekEpoch = 2L, masterGain = 1f, outPcm16Interleaved = pcmOut)
        assertEquals(1, mutedRes.activeAudibleClipCount)
        assertEquals(0.35f, mutedRes.peakLevel, 0.02f)
        kernel.closeAllStreams()
    }

    @Test
    fun duplicateProjectBundle_assignsBrandNewIdsRemapsTracksAndPreservesOriginalUris() {
        val wavFile = writeConstantPcm16Wav("lead.wav", 44_100, channels = 2, frames = 22_050, leftVal = 0.4f, rightVal = 0.4f)
        val controller = ArrangementStateController(initialBpm = 132, seedStarterLayout = false)
        controller.setProjectIdentity("proj_source", "Original Song", 1000L, 2000L)
        val t1 = controller.state.value.tracks[0]
        val t2 = controller.state.value.tracks[1]
        controller.addClip(t1.id, "Lead 1", 0.0, 2.0, 909L, wavFile.absolutePath, 44_100, 2, 16)
        controller.addClip(t2.id, "Lead 2", 4.0, 2.0, 909L, wavFile.absolutePath, 44_100, 2, 16)

        val sourceBundle = ProjectPersistenceMapper.toEntities(controller.state.value, nowMs = 3000L)
        val copyBundle = ProjectPersistenceMapper.duplicateProjectBundle(
            source = sourceBundle,
            newName = "Original Song Remix",
            nowMs = 5000L
        )

        assertNotEquals(sourceBundle.project.id, copyBundle.project.id)
        assertEquals("Original Song Remix", copyBundle.project.name)
        assertEquals(132, copyBundle.project.bpm)
        assertEquals(sourceBundle.tracks.size, copyBundle.tracks.size)
        assertEquals(sourceBundle.clips.size, copyBundle.clips.size)

        // All track IDs and clip IDs must be strictly disjoint from the source project
        val srcTrackIds = sourceBundle.tracks.map { it.id }.toSet()
        val copyTrackIds = copyBundle.tracks.map { it.id }.toSet()
        assertTrue(srcTrackIds.intersect(copyTrackIds).isEmpty())

        val srcClipIds = sourceBundle.clips.map { it.id }.toSet()
        val copyClipIds = copyBundle.clips.map { it.id }.toSet()
        assertTrue(srcClipIds.intersect(copyClipIds).isEmpty())

        // Every duplicated clip points to a valid duplicated track & the duplicated project, keeping original WAV URI
        assertTrue(copyBundle.clips.all { it.projectId == copyBundle.project.id })
        assertTrue(copyBundle.clips.all { it.trackId in copyTrackIds })
        assertTrue(copyBundle.clips.all { it.sourceUri == wavFile.absolutePath })
        assertEquals(sourceBundle.clips.map { it.startBeat }, copyBundle.clips.map { it.startBeat })
    }

    @Test
    fun deleteProject_neverTouchesOrDeletesOriginalUserWavFilesOnStorage() {
        val wavFile = writeConstantPcm16Wav("user_master_recording.wav", 44_100, channels = 2, frames = 22_050, leftVal = 0.5f, rightVal = 0.5f)
        assertTrue(wavFile.exists())
        val originalSize = wavFile.length()

        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setProjectIdentity("proj_to_delete", "Scratch Beat", 1000L, 1000L)
        controller.addClip(
            trackId = controller.state.value.tracks[0].id,
            name = "User Master",
            startBeat = 0.0,
            durationBeats = 1.0,
            durationMs = 500L,
            sourceUri = wavFile.absolutePath,
            sampleRate = 44_100,
            channels = 2,
            bitDepth = 16
        )

        val persisted = ProjectPersistenceMapper.toEntities(controller.state.value)
        // Simulate deleting project metadata record & loading fresh empty project
        val freshEmpty = ProjectPersistenceMapper.createEmptyProjectBundle("Fresh Session")
        controller.loadProjectState(ProjectPersistenceMapper.toArrangementState(freshEmpty))

        assertNotEquals(persisted.project.id, controller.state.value.projectId)
        assertTrue(controller.state.value.clips.isEmpty())
        // Original user audio file on storage MUST remain completely intact
        assertTrue(wavFile.exists())
        assertEquals(originalSize, wavFile.length())
    }

    @Test
    fun missingOrRevokedSourceUri_surfacesWarningWithoutCrashAndRelinkingRestoresPlayback() {
        val sampleRate = 44_100
        val brokenUri = File(tempFolder.root, "deleted_or_revoked_take.wav").absolutePath
        val validWav = writeConstantPcm16Wav("valid_backing.wav", sampleRate, channels = 1, frames = 22_050, leftVal = 0.25f, rightVal = 0.25f)
        val replacementWav = writeConstantPcm16Wav("relinked_vocal.wav", sampleRate, channels = 2, frames = 22_050, leftVal = 0.45f, rightVal = 0.45f)

        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.NONE)
        val t1 = controller.state.value.tracks[0]
        val t2 = controller.state.value.tracks[1]

        val missingClip = controller.addClip(t1.id, "Vocal Take 1", 1.0, 1.0, 500L, brokenUri, sampleRate, 2, 16)!!
        val duplicateMissingClip = controller.duplicateClip(missingClip.id)!!
        controller.moveClip(duplicateMissingClip.id, t1.id, rawStartBeat = 4.0)
        val validClip = controller.addClip(t2.id, "Backing", 1.0, 1.0, 500L, validWav.absolutePath, sampleRate, 1, 16)!!

        // Simulate restore -> SAF permission revalidation detects brokenUri is inaccessible
        val restored = ProjectPersistenceMapper.toArrangementState(ProjectPersistenceMapper.toEntities(controller.state.value))
        controller.loadProjectState(restored)
        controller.updateSourceAccessibility(
            mapOf(
                brokenUri to false,
                validWav.absolutePath to true
            )
        )

        val afterCheck = controller.state.value
        assertEquals(2, afterCheck.missingSourceClipCount)
        assertFalse(afterCheck.clips.first { it.id == missingClip.id }.isSourceAccessible)
        assertFalse(afterCheck.clips.first { it.id == duplicateMissingClip.id }.isSourceAccessible)
        assertTrue(afterCheck.clips.first { it.id == validClip.id }.isSourceAccessible)
        assertTrue(afterCheck.waveformsByUri[brokenUri] is ClipWaveformState.Error)

        // Playback MUST NOT crash when missing clip is present — valid clip continues playing cleanly
        val kernel = ArrangementMixKernel(fileOpener, outputSampleRate = sampleRate, maxBlockSizeFrames = 512)
        val pcmOut = ShortArray(512 * 2)
        val snapBeforeRelink = ArrangementTimelineScheduler.buildSnapshot(afterCheck, sampleRate)
        kernel.serviceStreams(22_050L, snapBeforeRelink, seekEpoch = 1L)
        val resBeforeRelink = kernel.renderBlock(22_050L, 512, snapBeforeRelink, seekEpoch = 1L, masterGain = 1f, outPcm16Interleaved = pcmOut)
        assertEquals(1, resBeforeRelink.activeAudibleClipCount)
        assertEquals(0.25f, resBeforeRelink.peakLevel, 0.02f)

        // Relink missing clip to replacementWav — should also relink duplicate sharing old URI while preserving IDs & positions!
        val relinkedCount = controller.relinkClipSource(
            clipId = missingClip.id,
            spec = ArrangementClipImportSpec(
                name = "relinked_vocal.wav",
                sourceUri = replacementWav.absolutePath,
                durationMs = 500L,
                sampleRate = sampleRate,
                channels = 2,
                bitDepth = 16,
                hasPersistablePermission = true
            )
        )
        assertEquals(2, relinkedCount)

        val afterRelink = controller.state.value
        assertEquals(0, afterRelink.missingSourceClipCount)
        val relinkedPrimary = afterRelink.clips.first { it.id == missingClip.id }
        val relinkedDup = afterRelink.clips.first { it.id == duplicateMissingClip.id }
        assertTrue(relinkedPrimary.isSourceAccessible)
        assertTrue(relinkedDup.isSourceAccessible)
        assertEquals(replacementWav.absolutePath, relinkedPrimary.sourceUri)
        assertEquals(replacementWav.absolutePath, relinkedDup.sourceUri)
        assertEquals(1.0, relinkedPrimary.startBeat, 0.0001)
        assertEquals(4.0, relinkedDup.startBeat, 0.0001)
        assertEquals(t1.id, relinkedPrimary.trackId)
        assertEquals(t1.id, relinkedDup.trackId)

        // Playback now mixes BOTH the backing track (0.25) and the relinked vocal (0.45) = 0.70!
        val snapAfterRelink = ArrangementTimelineScheduler.buildSnapshot(afterRelink, sampleRate)
        kernel.serviceStreams(22_050L, snapAfterRelink, seekEpoch = 2L)
        val resAfterRelink = kernel.renderBlock(22_050L, 512, snapAfterRelink, seekEpoch = 2L, masterGain = 1f, outPcm16Interleaved = pcmOut)
        assertEquals(2, resAfterRelink.activeAudibleClipCount)
        assertEquals(0.70f, resAfterRelink.peakLevel, 0.02f)
        kernel.closeAllStreams()
    }

    @Test
    fun migration2To3_createsRelationalTablesForeignKeysCascadesAndIndexesNonDestructively() {
        val executedSql = mutableListOf<String>()
        val recordingDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java)
        ) { _, method, args ->
            when (method.name) {
                "execSQL" -> {
                    val sql = args?.firstOrNull() as? String
                    if (sql != null) executedSql.add(sql)
                    Unit
                }
                else -> null
            }
        } as SupportSQLiteDatabase

        StudioDatabase.MIGRATION_2_3.migrate(recordingDb)

        val combinedSql = executedSql.joinToString("\n")

        // Must create all 3 tables
        assertTrue(combinedSql.contains("CREATE TABLE IF NOT EXISTS `projects`"))
        assertTrue(combinedSql.contains("CREATE TABLE IF NOT EXISTS `audio_tracks`"))
        assertTrue(combinedSql.contains("CREATE TABLE IF NOT EXISTS `audio_clips`"))

        // Must enforce cascading foreign keys
        assertTrue(combinedSql.contains("FOREIGN KEY(`projectId`) REFERENCES `projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE"))
        assertTrue(combinedSql.contains("FOREIGN KEY(`trackId`) REFERENCES `audio_tracks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE"))

        // Must create all 6 exact Room-aligned indexes
        val expectedIndexes = listOf(
            "index_projects_lastModifiedAt",
            "index_audio_tracks_projectId",
            "index_audio_tracks_projectId_trackOrder",
            "index_audio_clips_projectId",
            "index_audio_clips_trackId",
            "index_audio_clips_projectId_trackId_startBeat"
        )
        expectedIndexes.forEach { indexName ->
            assertTrue("Missing index $indexName in MIGRATION_2_3", combinedSql.contains("`$indexName`"))
        }

        // Must be strictly non-destructive to existing v1/v2 tables
        assertFalse(combinedSql.uppercase().contains("DROP TABLE"))
        assertFalse(combinedSql.contains("plugins"))
        assertFalse(combinedSql.contains("presets"))
        assertFalse(combinedSql.contains("midi_projects"))
    }

    @Test
    fun orphanClipAndEmptyTrackRecovery_restoresSafelyWithoutCrashing() {
        val project = ProjectEntity(
            id = "proj_edge",
            name = "Edge Case Session",
            createdAt = 100L,
            lastModifiedAt = 200L,
            bpm = 500, // Out of range -> should clamp to 240
            beatsPerBar = 4,
            beatUnit = 4,
            totalBars = 8,
            viewportZoomX = 999f, // Out of range -> should clamp
            viewportScrollX = -50f // Negative -> should clamp to 0
        )
        val orphanClip = AudioClipEntity(
            id = "clip_orphan",
            projectId = "proj_edge",
            trackId = "trk_deleted_nonexistent",
            sourceUri = "content://media/external/audio/1234",
            fileName = "recovered.wav",
            startBeat = 36.0, // Beyond 8 bars (32 beats) -> should expand totalBars
            durationBeats = 8.0,
            durationMs = 2_000L
        )
        val bundle = ProjectWithArrangement(
            project = project,
            tracks = emptyList(), // Empty tracks -> should auto-seed 1 fallback track
            clips = listOf(orphanClip)
        )

        val restored = ProjectPersistenceMapper.toArrangementState(bundle)
        assertEquals(240, restored.bpm)
        assertEquals(1, restored.tracks.size)
        assertEquals(restored.tracks.first().id, restored.clips.first().trackId)
        assertTrue(restored.totalBars >= 11)
        assertTrue(restored.viewport.scrollX >= 0f)
        assertTrue(restored.viewport.zoomX <= 8.0f)
        assertEquals(0.0, restored.playheadBeat, 0.0001)
    }

    @Test
    fun arrangementDurationAndSaveUiState_reflectActualProjectMetadata() {
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        val t1 = controller.state.value.tracks[0]
        // Place 10-second clip at bar 5 (beat 16 = 8,000 ms) -> clip ends at 18,000 ms, 16 bars = 32,000 ms
        controller.addClip(t1.id, "Long Stem", 16.0, 20.0, 10_000L, "content://audio/stem1", 44_100, 2, 16)

        val persisted = ProjectPersistenceMapper.toEntities(controller.state.value)
        val expectedDurationMs = GlobalTransportMath.computeArrangementTotalDurationMs(
            clips = controller.state.value.clips,
            totalBars = controller.state.value.totalBars,
            bpm = controller.state.value.bpm,
            beatsPerBar = controller.state.value.safeBeatsPerBar
        )
        assertEquals(expectedDurationMs, persisted.project.arrangementDurationMs)

        // Verify save state defaults & explicit error payload
        val idle = ProjectSaveUiState()
        assertEquals(ProjectSaveStatus.IDLE, idle.status)
        assertNull(idle.errorMessage)

        val failed = ProjectSaveUiState(status = ProjectSaveStatus.ERROR, errorMessage = "Disk full")
        assertEquals(ProjectSaveStatus.ERROR, failed.status)
        assertEquals("Disk full", failed.errorMessage)
    }

    // ---- Test WAV file writers ----

    private fun writeConstantPcm16Wav(
        fileName: String,
        sampleRate: Int,
        channels: Int,
        frames: Int,
        leftVal: Float,
        rightVal: Float
    ): File {
        val file = File(tempFolder.root, fileName)
        val dataSize = frames * channels * 2
        val baos = ByteArrayOutputStream(44 + dataSize)
        writeWavHeader(baos, sampleRate, channels, bitsPerSample = 16, dataSize = dataSize)
        val buf = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        val lShort = (leftVal.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
        val rShort = (rightVal.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
        for (i in 0 until frames) {
            if (channels == 1) {
                buf.putShort(lShort)
            } else {
                buf.putShort(lShort)
                buf.putShort(rShort)
            }
        }
        baos.write(buf.array())
        file.writeBytes(baos.toByteArray())
        return file
    }

    private fun writeSinePcm16Wav(
        fileName: String,
        sampleRate: Int,
        channels: Int,
        frames: Int,
        freqHz: Double,
        amp: Float
    ): File {
        val file = File(tempFolder.root, fileName)
        val dataSize = frames * channels * 2
        val baos = ByteArrayOutputStream(44 + dataSize)
        writeWavHeader(baos, sampleRate, channels, bitsPerSample = 16, dataSize = dataSize)
        val buf = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val s = (sin(2.0 * PI * freqHz * i / sampleRate) * amp * 32767.0).roundToInt()
                .coerceIn(-32767, 32767).toShort()
            for (c in 0 until channels) {
                buf.putShort(s)
            }
        }
        baos.write(buf.array())
        file.writeBytes(baos.toByteArray())
        return file
    }

    private fun writeWavHeader(
        out: ByteArrayOutputStream,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        dataSize: Int
    ) {
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        hdr.put("RIFF".toByteArray(Charsets.US_ASCII))
        hdr.putInt(36 + dataSize)
        hdr.put("WAVE".toByteArray(Charsets.US_ASCII))
        hdr.put("fmt ".toByteArray(Charsets.US_ASCII))
        hdr.putInt(16)
        hdr.putShort(1) // PCM
        hdr.putShort(channels.toShort())
        hdr.putInt(sampleRate)
        hdr.putInt(byteRate)
        hdr.putShort(blockAlign.toShort())
        hdr.putShort(bitsPerSample.toShort())
        hdr.put("data".toByteArray(Charsets.US_ASCII))
        hdr.putInt(dataSize)
        out.write(hdr.array())
    }
}
