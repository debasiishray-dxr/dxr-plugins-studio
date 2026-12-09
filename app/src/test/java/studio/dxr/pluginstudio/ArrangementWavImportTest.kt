package studio.dxr.pluginstudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.dxr.pluginstudio.arrangement.ArrangementStateController
import studio.dxr.pluginstudio.arrangement.ArrangementWavImporter
import studio.dxr.pluginstudio.model.ArrangementClipImportSpec
import studio.dxr.pluginstudio.model.ArrangementSnapMode
import studio.dxr.pluginstudio.model.ArrangementTimelineMath
import studio.dxr.pluginstudio.model.ArrangementViewport
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure JVM unit tests for DXR Plugin Studio — Phase 3.2: Multiple WAV Import & Clip Management.
 *
 * Verifies:
 * 1. Header-only streaming WAV metadata extraction (proving full audio payloads are never read into RAM).
 * 2. Graceful handling of invalid, compressed, truncated, empty, and inaccessible files.
 * 3. Single and multi-WAV batch import, track auto-expansion, and bar length auto-expansion.
 * 4. Clip duplication (new stable ID, preserved source URI & WAV metadata, safe bounds).
 * 5. Selection, horizontal & cross-track moves, snap-to-grid, deletion, and source accessibility updates.
 */
class ArrangementWavImportTest {

    /**
     * Synthetic RIFF/WAVE stream that reports a huge data chunk size in the header while tracking
     * exact bytes consumed by the parser, verifying zero PCM audio bytes are loaded into RAM.
     */
    private class CountingHeaderOnlyWavStream(
        private val headerBytes: ByteArray,
        private val virtualPayloadBytes: Long
    ) : InputStream() {
        var bytesReadCount: Long = 0L
            private set
        private var pos: Long = 0L
        private val totalLen: Long = headerBytes.size.toLong() + virtualPayloadBytes

        override fun read(): Int {
            if (pos >= totalLen) return -1
            val value = if (pos < headerBytes.size) headerBytes[pos.toInt()].toInt() and 0xFF else 0
            pos++
            bytesReadCount++
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= totalLen) return -1
            val remaining = totalLen - pos
            val toRead = minOf(len.toLong(), remaining).toInt()
            for (i in 0 until toRead) {
                val p = pos + i
                b[off + i] = if (p < headerBytes.size) headerBytes[p.toInt()] else 0
            }
            pos += toRead
            bytesReadCount += toRead
            return toRead
        }
    }

    private fun buildWavHeaderBytes(
        sampleRate: Int = 44100,
        channels: Int = 2,
        bitDepth: Int = 16,
        audioFormat: Int = 1,
        dataSizeBytes: Int = 44100 * 4 * 2, // 2.0 seconds of 44.1kHz stereo 16-bit
        includeExtraMetadataChunk: Boolean = false,
        useExtensibleFmt: Boolean = false
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val fmtChunkSize = if (useExtensibleFmt) 40 else 16
        val byteRate = sampleRate * channels * (bitDepth / 8)
        val blockAlign = channels * (bitDepth / 8)
        val junkPayload = if (includeExtraMetadataChunk) ByteArray(24) { 0x20 } else ByteArray(0)
        val junkChunkTotal = if (includeExtraMetadataChunk) 8 + junkPayload.size else 0
        val riffSize = 4 + (8 + fmtChunkSize) + junkChunkTotal + 8 + dataSizeBytes

        val riffHeader = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(riffSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
        }.array()
        out.write(riffHeader)

        if (includeExtraMetadataChunk) {
            val junkHeader = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("JUNK".toByteArray(Charsets.US_ASCII))
                putInt(junkPayload.size)
            }.array()
            out.write(junkHeader)
            out.write(junkPayload)
        }

        val fmtChunk = ByteBuffer.allocate(8 + fmtChunkSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(fmtChunkSize)
            putShort((if (useExtensibleFmt) 0xFFFE else audioFormat).toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitDepth.toShort())
            if (useExtensibleFmt) {
                putShort(22) // cbSize
                putShort(bitDepth.toShort()) // validBitsPerSample
                putInt(3) // channelMask
                putShort(audioFormat.toShort()) // SubFormat tag (PCM=1 or Float=3)
                put(ByteArray(14)) // Remaining GUID bytes
            }
        }.array()
        out.write(fmtChunk)

        val dataHeader = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSizeBytes)
        }.array()
        out.write(dataHeader)

        return out.toByteArray()
    }

    @Test
    fun wavMetadataExtraction_readsOnlyHeadersWithoutLoadingAudioIntoRam() {
        // Simulate a 60-second 48kHz 24-bit stereo WAV (~17.2 MB payload)
        val sixtySecPayloadBytes = 48000 * 2 * 3 * 60
        val header = buildWavHeaderBytes(
            sampleRate = 48000,
            channels = 2,
            bitDepth = 24,
            audioFormat = 1,
            dataSizeBytes = sixtySecPayloadBytes,
            includeExtraMetadataChunk = true
        )
        val stream = CountingHeaderOnlyWavStream(header, sixtySecPayloadBytes.toLong())

        val outcome = ArrangementWavImporter.inspectWavStream(
            inputStream = stream,
            fileName = "Studio_Stem_48k24b.wav",
            uriString = "content://com.android.externalstorage/Studio_Stem_48k24b.wav",
            hasPersistablePermission = true
        )

        assertTrue(outcome is ArrangementWavImporter.InspectionOutcome.Valid)
        val spec = (outcome as ArrangementWavImporter.InspectionOutcome.Valid).spec
        assertEquals("Studio_Stem_48k24b.wav", spec.name)
        assertEquals(48000, spec.sampleRate)
        assertEquals(2, spec.channels)
        assertEquals(24, spec.bitDepth)
        assertEquals(60_000L, spec.durationMs)
        assertTrue(spec.hasPersistablePermission)

        // Prove parser stopped right at the data chunk header (~76 bytes) and NEVER read the 17.2 MB payload
        assertTrue(
            "Expected header-only read (< 256 bytes), but read ${stream.bytesReadCount} bytes",
            stream.bytesReadCount <= 256L
        )
    }

    @Test
    fun wavMetadataExtraction_supportsWaveFormatExtensibleAndFloat() {
        val twoSecFloatBytes = 44100 * 2 * 4 * 2 // 2s of 32-bit float stereo
        val header = buildWavHeaderBytes(
            sampleRate = 44100,
            channels = 2,
            bitDepth = 32,
            audioFormat = 3, // IEEE Float
            dataSizeBytes = twoSecFloatBytes,
            useExtensibleFmt = true
        )

        val outcome = ArrangementWavImporter.inspectWavStream(
            inputStream = ByteArrayInputStream(header),
            fileName = "Master_Float32.wav",
            uriString = "content://dxr/Master_Float32.wav",
            hasPersistablePermission = true
        )

        assertTrue(outcome is ArrangementWavImporter.InspectionOutcome.Valid)
        val spec = (outcome as ArrangementWavImporter.InspectionOutcome.Valid).spec
        assertEquals(44100, spec.sampleRate)
        assertEquals(2, spec.channels)
        assertEquals(32, spec.bitDepth)
        assertEquals(2000L, spec.durationMs)
    }

    @Test
    fun invalidOrUnsupportedFiles_areRejectedGracefullyWithClearReasons() {
        // 1. Non-WAV file (e.g., MP3 header renamed to .wav)
        val mp3Bytes = "ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0020fake_mp3_data".toByteArray()
        val nonWav = ArrangementWavImporter.inspectWavStream(
            ByteArrayInputStream(mp3Bytes), "fake.wav", "content://dxr/fake.wav", false
        )
        assertTrue(nonWav is ArrangementWavImporter.InspectionOutcome.Invalid)

        // 2. Truncated/empty file
        val truncated = ArrangementWavImporter.inspectWavStream(
            ByteArrayInputStream(byteArrayOf(0x52, 0x49, 0x46)), "tiny.wav", "content://dxr/tiny.wav", false
        )
        assertTrue(truncated is ArrangementWavImporter.InspectionOutcome.Invalid)

        // 3. Unsupported compressed WAV codec (format tag 2 = MS-ADPCM)
        val compressedHeader = buildWavHeaderBytes(audioFormat = 2, dataSizeBytes = 4096)
        val compressed = ArrangementWavImporter.inspectWavStream(
            ByteArrayInputStream(compressedHeader), "adpcm.wav", "content://dxr/adpcm.wav", false
        )
        assertTrue(compressed is ArrangementWavImporter.InspectionOutcome.Invalid)
        assertTrue((compressed as ArrangementWavImporter.InspectionOutcome.Invalid).reason.contains("codec", ignoreCase = true))

        // 4. Zero-length audio data chunk
        val emptyDataHeader = buildWavHeaderBytes(audioFormat = 1, dataSizeBytes = 0)
        val emptyData = ArrangementWavImporter.inspectWavStream(
            ByteArrayInputStream(emptyDataHeader), "empty.wav", "content://dxr/empty.wav", false
        )
        assertTrue(emptyData is ArrangementWavImporter.InspectionOutcome.Invalid)
    }

    @Test
    fun importSingleAndMultipleWavs_placesClipsWithMetadataAndAutoExpandsTracks() {
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        assertTrue(controller.state.value.clips.isEmpty())
        assertEquals(4, controller.state.value.tracks.size)

        // Import 1 WAV file at bar 2 (beat 4.0)
        controller.setSnapMode(ArrangementSnapMode.BEAT)
        controller.setPlayheadBeat(4.0)
        val singleSpec = ArrangementClipImportSpec(
            name = "Kick_Loop.wav",
            sourceUri = "content://dxr/kick.wav",
            durationMs = 2000L, // 4 beats at 120 BPM
            sampleRate = 44100,
            channels = 1,
            bitDepth = 16,
            hasPersistablePermission = true
        )
        val singleAdded = controller.importWavClips(listOf(singleSpec))
        assertEquals(1, singleAdded.size)
        val kick = singleAdded.first()
        assertEquals("Kick_Loop.wav", kick.name)
        assertEquals("content://dxr/kick.wav", kick.sourceUri)
        assertEquals(4.0, kick.startBeat, 0.0001)
        assertEquals(4.0, kick.durationBeats, 0.0001)
        assertEquals(44100, kick.sampleRate)
        assertEquals(1, kick.channels)
        assertEquals(16, kick.bitDepth)
        assertEquals("44.1 kHz · Mono · 16-bit", kick.formatMetadataSummary())
        assertFalse(kick.hasWaveformData)

        // Import 5 WAV files simultaneously starting at track 2 -> should auto-expand tracks to 6
        val track2Id = controller.state.value.tracks[1].id
        val batchSpecs = (1..5).map { idx ->
            ArrangementClipImportSpec(
                name = "Stem_$idx.wav",
                sourceUri = "content://dxr/stem_$idx.wav",
                durationMs = 4000L, // 8 beats at 120 BPM
                sampleRate = 48000,
                channels = 2,
                bitDepth = 24,
                hasPersistablePermission = true
            )
        }
        val batchAdded = controller.importWavClips(batchSpecs, preferredTrackId = track2Id, startAtBeat = 8.0)
        assertEquals(5, batchAdded.size)
        assertEquals(6, controller.state.value.tracks.size)
        assertEquals(6, controller.state.value.clips.size)
        // Unique stable IDs across all clips
        assertEquals(6, controller.state.value.clips.map { it.id }.distinct().size)
        // Each batch clip was assigned to a distinct consecutive track
        assertEquals(5, batchAdded.map { it.trackId }.distinct().size)
        assertTrue(batchAdded.all { it.startBeat == 8.0 && it.durationBeats == 8.0 })
        assertEquals("48 kHz · Stereo · 24-bit", batchAdded.first().formatMetadataSummary())
    }

    @Test
    fun duplicateClip_createsNewIdRetainsOriginalUriAndClampsSafely() {
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        controller.setSnapMode(ArrangementSnapMode.BEAT)

        val original = controller.importWavClips(
            listOf(
                ArrangementClipImportSpec(
                    name = "Vocal_Hook.wav",
                    sourceUri = "content://dxr/vocal_hook.wav",
                    durationMs = 4000L, // 8 beats at 120 BPM
                    sampleRate = 48000,
                    channels = 2,
                    bitDepth = 16,
                    hasPersistablePermission = true
                )
            ),
            startAtBeat = 0.0
        ).first()

        // Duplicate while plenty of timeline room remains -> places immediately after original at beat 8.0
        val dup1 = controller.duplicateSelectedClip()
        assertNotNull(dup1)
        assertNotEquals(original.id, dup1!!.id)
        assertEquals(original.sourceUri, dup1.sourceUri)
        assertEquals(original.name, dup1.name)
        assertEquals(original.sampleRate, dup1.sampleRate)
        assertEquals(original.channels, dup1.channels)
        assertEquals(original.bitDepth, dup1.bitDepth)
        assertEquals(original.durationMs, dup1.durationMs)
        assertEquals(original.trackId, dup1.trackId)
        assertEquals(8.0, dup1.startBeat, 0.0001)
        assertEquals(dup1.id, controller.state.value.selectedClipId)

        // Move dup1 to the very end of the 16-bar timeline (beat 56..64) and duplicate again
        controller.moveClip(dup1.id, targetTrackId = original.trackId, rawStartBeat = 56.0)
        val dupAtEnd = controller.duplicateClip(dup1.id)
        assertNotNull(dupAtEnd)
        assertNotEquals(dup1.id, dupAtEnd!!.id)
        assertEquals(original.sourceUri, dupAtEnd.sourceUri)
        // Must stay strictly inside [0.0 .. totalBeats - durationBeats] and shift to an adjacent track
        assertTrue(dupAtEnd.startBeat >= 0.0)
        assertTrue(dupAtEnd.endBeat <= controller.state.value.totalBeats)
        assertNotEquals(dup1.trackId, dupAtEnd.trackId)

        // Deleting one duplicate leaves the original and other duplicate intact
        assertTrue(controller.deleteClip(dupAtEnd.id))
        assertEquals(2, controller.state.value.clips.size)
        assertTrue(controller.state.value.clips.any { it.id == original.id })
        assertTrue(controller.state.value.clips.any { it.id == dup1.id })
    }

    @Test
    fun sourceAccessibilityUpdate_flagsMissingFilesSafelyWithoutCrashingOrDeletingClips() {
        val controller = ArrangementStateController(initialBpm = 120, seedStarterLayout = false)
        val added = controller.importWavClips(
            listOf(
                ArrangementClipImportSpec(
                    name = "Lead.wav",
                    sourceUri = "content://dxr/lead.wav",
                    durationMs = 2000L,
                    sampleRate = 44100,
                    channels = 2,
                    bitDepth = 16,
                    hasPersistablePermission = true
                )
            )
        ).first()
        val copy = controller.duplicateClip(added.id)!!

        // Simulate source file being deleted or permission revoked
        controller.updateSourceAccessibility(mapOf("content://dxr/lead.wav" to false))
        val afterRevoke = controller.state.value.clips
        assertEquals(2, afterRevoke.size)
        assertTrue(afterRevoke.all { !it.isSourceAccessible })
        assertTrue(afterRevoke.all { it.sourceStatusNote != null })

        // Verify clip can still be moved or deleted cleanly even while inaccessible
        controller.moveClip(copy.id, targetTrackId = controller.state.value.tracks[2].id, rawStartBeat = -10.0)
        val movedCopy = controller.state.value.clips.first { it.id == copy.id }
        assertEquals(0.0, movedCopy.startBeat, 0.0001)
        assertEquals(controller.state.value.tracks[2].id, movedCopy.trackId)

        // Restoring accessibility clears the warning flag cleanly
        controller.updateSourceAccessibility(mapOf("content://dxr/lead.wav" to true))
        assertTrue(controller.state.value.clips.all { it.isSourceAccessible && it.sourceStatusNote == null })
    }

    @Test
    fun viewportZoomAndNavigation_preserveImportedClipsAndTrackAssignments() {
        val controller = ArrangementStateController(initialBpm = 128, seedStarterLayout = false)
        val imported = controller.importWavClips(
            listOf(
                ArrangementClipImportSpec("Drums.wav", "content://dxr/drums.wav", 8000L, 44100, 2, 16, true),
                ArrangementClipImportSpec("Bass.wav", "content://dxr/bass.wav", 8000L, 44100, 1, 24, true)
            ),
            startAtBeat = 4.0
        )
        val snapshotClips = controller.state.value.clips

        // Perform horizontal zoom, pan, fit-to-project, and reset
        controller.updateViewport {
            ArrangementTimelineMath.zoomHorizontalAroundFocal(
                viewport = it,
                scaleX = 2.0f,
                prevFocalX = 300f,
                currFocalX = 300f,
                totalBars = controller.state.value.totalBars,
                baseBeatWidthPx = 88f,
                viewportWidthPx = 960f
            )
        }
        controller.updateViewport {
            ArrangementTimelineMath.fitToProject(
                clips = controller.state.value.clips,
                totalBars = controller.state.value.totalBars,
                baseBeatWidthPx = 88f,
                viewportWidthPx = 960f
            )
        }
        controller.updateViewport { ArrangementViewport(zoomX = 1f, scrollX = 0f) }

        assertEquals(2, imported.size)
        assertEquals(snapshotClips, controller.state.value.clips)
        assertNull(controller.state.value.importFeedback)
    }
}
