package studio.dxr.pluginstudio.arrangement

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import studio.dxr.pluginstudio.model.ArrangementClip
import studio.dxr.pluginstudio.model.ArrangementClipImportSpec
import studio.dxr.pluginstudio.model.ArrangementImportFeedback
import studio.dxr.pluginstudio.model.ArrangementSnapMode
import studio.dxr.pluginstudio.model.ArrangementState
import studio.dxr.pluginstudio.model.ArrangementTimelineMath
import studio.dxr.pluginstudio.model.ArrangementTrack
import studio.dxr.pluginstudio.model.ArrangementTrackColor
import studio.dxr.pluginstudio.model.ArrangementViewport
import studio.dxr.pluginstudio.model.ClipWaveformState
import java.util.UUID
import kotlin.math.ceil

/**
 * Dedicated state controller for the Phase 3.1 Audio Arrangement / Playlist UI.
 *
 * Intentionally separated from [studio.dxr.pluginstudio.audio.DspAudioEngine] and
 * [studio.dxr.pluginstudio.audio.WavAudioPlayerController] — manages track layout, clip placement,
 * snapping, playhead position, and horizontal viewport state without creating AudioTracks or
 * performing premature multi-clip playback.
 */
class ArrangementStateController(
    initialBpm: Int = 120,
    seedStarterLayout: Boolean = true
) {
    private val _state = MutableStateFlow(createInitialState(initialBpm, seedStarterLayout))
    val state: StateFlow<ArrangementState> = _state.asStateFlow()

    fun addTrack(customName: String? = null): ArrangementTrack {
        val colorPalette = ArrangementTrackColor.entries
        var createdTrack: ArrangementTrack? = null
        _state.update { st ->
            val nextNumber = st.tracks.size + 1
            val name = customName?.trim()?.takeIf { it.isNotEmpty() } ?: "Audio $nextNumber"
            val track = ArrangementTrack(
                id = "trk_${UUID.randomUUID()}",
                number = nextNumber,
                name = name,
                color = colorPalette[(nextNumber - 1) % colorPalette.size]
            )
            createdTrack = track
            st.copy(
                tracks = st.tracks + track,
                selectedTrackId = track.id
            )
        }
        return createdTrack!!
    }

    /**
     * Removes an empty track by [trackId]. Preserves at least one track and refuses to delete
     * tracks that still contain clips so users cannot lose arrangement blocks accidentally.
     */
    fun removeEmptyTrack(trackId: String): Boolean {
        val current = _state.value
        if (current.tracks.size <= 1) return false
        if (current.tracks.none { it.id == trackId }) return false
        if (current.clips.any { it.trackId == trackId }) return false

        _state.update { st ->
            val remaining = st.tracks
                .filterNot { it.id == trackId }
                .mapIndexed { idx, track -> track.copy(number = idx + 1) }
            val nextSelectedTrack = if (st.selectedTrackId == trackId) {
                remaining.firstOrNull()?.id
            } else {
                st.selectedTrackId
            }
            st.copy(
                tracks = remaining,
                selectedTrackId = nextSelectedTrack
            )
        }
        return true
    }

    fun selectTrack(trackId: String) {
        if (_state.value.tracks.none { it.id == trackId }) return
        _state.update { it.copy(selectedTrackId = trackId) }
    }

    fun toggleTrackMute(trackId: String) {
        _state.update { st ->
            st.copy(
                tracks = st.tracks.map { t ->
                    if (t.id == trackId) t.copy(isMuted = !t.isMuted) else t
                }
            )
        }
    }

    fun toggleTrackSolo(trackId: String) {
        _state.update { st ->
            st.copy(
                tracks = st.tracks.map { t ->
                    if (t.id == trackId) t.copy(isSoloed = !t.isSoloed) else t
                }
            )
        }
    }

    fun setTrackVolume(trackId: String, volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _state.update { st ->
            st.copy(
                tracks = st.tracks.map { t ->
                    if (t.id == trackId) t.copy(volume = clamped) else t
                }
            )
        }
    }

    fun setTrackGainDb(trackId: String, gainDb: Float) {
        val clamped = gainDb.coerceIn(-24f, 12f)
        _state.update { st ->
            st.copy(
                tracks = st.tracks.map { t ->
                    if (t.id == trackId) t.copy(gainDb = clamped) else t
                }
            )
        }
    }

    fun setTrackPan(trackId: String, pan: Float) {
        val clamped = pan.coerceIn(-1f, 1f)
        _state.update { st ->
            st.copy(
                tracks = st.tracks.map { t ->
                    if (t.id == trackId) t.copy(pan = clamped) else t
                }
            )
        }
    }

    fun setTrackOutputBus(trackId: String, outputBusId: String) {
        val safeTarget = outputBusId.trim().ifEmpty { studio.dxr.pluginstudio.audio.MixerRoutingGraph.MASTER_BUS_ID }
        _state.update { st ->
            st.copy(
                tracks = st.tracks.map { t ->
                    if (t.id == trackId) t.copy(outputBusId = safeTarget) else t
                }
            )
        }
    }

    fun rerouteTracksFromBus(deletedBusId: String, fallbackBusId: String) {
        val safeFallback = fallbackBusId.trim().ifEmpty { studio.dxr.pluginstudio.audio.MixerRoutingGraph.MASTER_BUS_ID }
        _state.update { st ->
            st.copy(
                tracks = st.tracks.map { t ->
                    if (t.outputBusId == deletedBusId) t.copy(outputBusId = safeFallback) else t
                }
            )
        }
    }

    fun addClip(
        trackId: String? = null,
        name: String,
        startBeat: Double = _state.value.playheadBeat,
        durationBeats: Double = 4.0,
        durationMs: Long? = null,
        sourceUri: String? = null,
        sampleRate: Int? = null,
        channels: Int? = null,
        bitDepth: Int? = null,
        hasPersistablePermission: Boolean = false
    ): ArrangementClip? {
        val st = _state.value
        val targetTrack = st.tracks.firstOrNull { it.id == trackId }
            ?: st.tracks.firstOrNull { it.id == st.selectedTrackId }
            ?: st.tracks.firstOrNull()
            ?: return null

        val safeDurBeats = durationBeats.coerceAtLeast(ArrangementTimelineMath.MIN_CLIP_DURATION_BEATS)
        val snappedStart = ArrangementTimelineMath.snapBeat(startBeat, st.snapMode, st.safeBeatsPerBar)
        val requiredBars = requiredBarsForEndBeat(
            endBeat = snappedStart + safeDurBeats,
            currentBars = st.totalBars,
            beatsPerBar = st.safeBeatsPerBar,
            tailBars = 4
        )
        val effectiveTotalBeats = requiredBars * st.safeBeatsPerBar.toDouble()
        val clampedStart = ArrangementTimelineMath.clampClipStartBeat(
            rawStartBeat = snappedStart,
            clipDurationBeats = safeDurBeats,
            totalBeats = effectiveTotalBeats
        )
        val resolvedMs = durationMs ?: ArrangementTimelineMath.beatsToDurationMs(safeDurBeats, st.bpm)

        val clip = ArrangementClip(
            id = "clip_${UUID.randomUUID()}",
            trackId = targetTrack.id,
            name = name.trim().ifEmpty { "Audio Clip" },
            sourceUri = sourceUri,
            startBeat = clampedStart,
            durationBeats = safeDurBeats,
            durationMs = resolvedMs,
            sampleRate = sampleRate,
            channels = channels,
            bitDepth = bitDepth,
            hasPersistablePermission = hasPersistablePermission,
            isSourceAccessible = true,
            sourceStatusNote = null,
            hasWaveformData = false
        )

        _state.update { current ->
            current.copy(
                totalBars = maxOf(current.totalBars, requiredBars),
                clips = current.clips + clip,
                selectedTrackId = targetTrack.id,
                selectedClipId = clip.id
            )
        }
        return clip
    }

    /**
     * Imports one or multiple validated WAV clip specifications onto the arrangement timeline.
     *
     * When multiple WAV files are imported together, each clip is placed on consecutive tracks
     * starting from [preferredTrackId] (or the selected track), automatically creating additional
     * tracks if needed, aligned to [startAtBeat] (or the current playhead) with snap-to-grid and
     * strict timeline boundary clamping.
     */
    fun importWavClips(
        specs: List<ArrangementClipImportSpec>,
        preferredTrackId: String? = null,
        startAtBeat: Double? = null
    ): List<ArrangementClip> {
        if (specs.isEmpty()) return emptyList()
        val createdClips = mutableListOf<ArrangementClip>()
        val colorPalette = ArrangementTrackColor.entries

        _state.update { st ->
            val tracksMutable = st.tracks.toMutableList()
            if (tracksMutable.isEmpty()) {
                tracksMutable.add(
                    ArrangementTrack(
                        id = "trk_${UUID.randomUUID()}",
                        number = 1,
                        name = "Audio 1",
                        color = colorPalette[0]
                    )
                )
            }

            val anchorTrackIdx = tracksMutable.indexOfFirst {
                it.id == (preferredTrackId ?: st.selectedTrackId)
            }.takeIf { it >= 0 } ?: 0

            // Ensure there are enough consecutive tracks for multi-file imports
            val requiredTrackCount = anchorTrackIdx + specs.size
            while (tracksMutable.size < requiredTrackCount) {
                val nextNum = tracksMutable.size + 1
                tracksMutable.add(
                    ArrangementTrack(
                        id = "trk_${UUID.randomUUID()}",
                        number = nextNum,
                        name = "Audio $nextNum",
                        color = colorPalette[(nextNum - 1) % colorPalette.size]
                    )
                )
            }

            val rawStart = (startAtBeat ?: st.playheadBeat).coerceAtLeast(0.0)
            val snappedStart = ArrangementTimelineMath.snapBeat(rawStart, st.snapMode, st.safeBeatsPerBar)

            // Dynamically expand timeline bars without any artificial 64-bar cap so arbitrarily long
            // audio files (e.g., 182s WAV = 45.5 bars @ 60 BPM or 91.0 bars @ 120 BPM) keep their
            // exact duration and have immediate room to be dragged later along the timeline.
            val maxNeededEndBeat = specs.maxOf { spec ->
                snappedStart + ArrangementTimelineMath.durationMsToBeats(spec.durationMs, st.bpm)
            }
            val expandedBars = requiredBarsForEndBeat(
                endBeat = maxNeededEndBeat,
                currentBars = st.totalBars,
                beatsPerBar = st.safeBeatsPerBar,
                tailBars = 8
            )
            val effectiveTotalBeats = expandedBars * st.safeBeatsPerBar.toDouble()

            specs.forEachIndexed { idx, spec ->
                val targetTrack = tracksMutable[anchorTrackIdx + idx]
                val durBeats = ArrangementTimelineMath.durationMsToBeats(spec.durationMs, st.bpm)
                    .coerceAtLeast(ArrangementTimelineMath.MIN_CLIP_DURATION_BEATS)
                val clampedStart = ArrangementTimelineMath.clampClipStartBeat(
                    rawStartBeat = snappedStart,
                    clipDurationBeats = durBeats,
                    totalBeats = effectiveTotalBeats
                )
                val cleanName = spec.name.trim().ifEmpty { "Imported WAV" }
                val clip = ArrangementClip(
                    id = "clip_${UUID.randomUUID()}",
                    trackId = targetTrack.id,
                    name = cleanName,
                    sourceUri = spec.sourceUri,
                    startBeat = clampedStart,
                    durationBeats = durBeats,
                    durationMs = spec.durationMs,
                    sampleRate = spec.sampleRate,
                    channels = spec.channels,
                    bitDepth = spec.bitDepth,
                    hasPersistablePermission = spec.hasPersistablePermission,
                    isSourceAccessible = true,
                    sourceStatusNote = null,
                    hasWaveformData = false
                )
                createdClips.add(clip)
            }

            val firstCreated = createdClips.firstOrNull()
            st.copy(
                totalBars = expandedBars,
                tracks = tracksMutable,
                clips = st.clips + createdClips,
                selectedTrackId = firstCreated?.trackId ?: st.selectedTrackId,
                selectedClipId = firstCreated?.id ?: st.selectedClipId
            )
        }
        return createdClips
    }

    /**
     * Duplicates an existing clip with a brand-new stable clip ID while preserving the original
     * [ArrangementClip.sourceUri] and all WAV metadata. Places the duplicate immediately after the
     * source clip (snapped and clamped strictly inside valid timeline bounds).
     */
    fun duplicateClip(clipId: String): ArrangementClip? {
        var duplicated: ArrangementClip? = null
        _state.update { st ->
            val source = st.clips.firstOrNull { it.id == clipId } ?: return@update st
            val desiredStart = ArrangementTimelineMath.snapBeat(source.endBeat, st.snapMode)
            val fitsOnSameTrack = desiredStart + source.durationBeats <= st.totalBeats + 0.0001
            val clampedStart = ArrangementTimelineMath.clampClipStartBeat(
                rawStartBeat = if (fitsOnSameTrack) desiredStart else source.startBeat,
                clipDurationBeats = source.durationBeats,
                totalBeats = st.totalBeats
            )
            // If duplicating right after the clip would overflow the timeline end, prefer placing
            // the duplicate on an adjacent track at the same start beat if one exists.
            val targetTrackId = if (!fitsOnSameTrack && st.tracks.size > 1) {
                val srcTrackIdx = st.tracks.indexOfFirst { it.id == source.trackId }.coerceAtLeast(0)
                st.tracks[(srcTrackIdx + 1) % st.tracks.size].id
            } else {
                source.trackId
            }

            val copyClip = source.copy(
                id = "clip_${UUID.randomUUID()}",
                trackId = targetTrackId,
                startBeat = clampedStart
            )
            duplicated = copyClip
            st.copy(
                clips = st.clips + copyClip,
                selectedClipId = copyClip.id,
                selectedTrackId = targetTrackId
            )
        }
        return duplicated
    }

    fun duplicateSelectedClip(): ArrangementClip? {
        val id = _state.value.selectedClipId ?: return null
        return duplicateClip(id)
    }

    fun updateSourceAccessibility(accessibilityByUri: Map<String, Boolean>) {
        if (accessibilityByUri.isEmpty()) return
        _state.update { st ->
            var changed = false
            val waveformsMutable = st.waveformsByUri.toMutableMap()
            val updatedClips = st.clips.map { clip ->
                val uri = clip.sourceUri
                if (uri != null && accessibilityByUri.containsKey(uri)) {
                    val accessible = accessibilityByUri[uri] == true
                    val note = if (accessible) null else "Source file missing or permission revoked"
                    if (!accessible) {
                        waveformsMutable[uri] = ClipWaveformState.Error(note ?: "Source inaccessible")
                    }
                    val hasWave = if (accessible) {
                        waveformsMutable[uri] is ClipWaveformState.Ready
                    } else {
                        false
                    }
                    if (clip.isSourceAccessible != accessible ||
                        clip.sourceStatusNote != note ||
                        clip.hasWaveformData != hasWave
                    ) {
                        changed = true
                        clip.copy(
                            isSourceAccessible = accessible,
                            sourceStatusNote = note,
                            hasWaveformData = hasWave
                        )
                    } else {
                        clip
                    }
                } else {
                    clip
                }
            }
            if (!changed && waveformsMutable == st.waveformsByUri) {
                st
            } else {
                st.copy(clips = updatedClips, waveformsByUri = waveformsMutable)
            }
        }
    }

    /**
     * Updates waveform generation state for [sourceUri]. Safely ignores late updates if all clips
     * referencing [sourceUri] were already deleted while decoding was in progress.
     */
    fun setWaveformState(sourceUri: String, waveformState: ClipWaveformState) {
        _state.update { st ->
            if (st.clips.none { it.sourceUri == sourceUri }) {
                return@update st
            }
            val isReady = waveformState is ClipWaveformState.Ready
            st.copy(
                waveformsByUri = st.waveformsByUri + (sourceUri to waveformState),
                clips = st.clips.map { clip ->
                    if (clip.sourceUri == sourceUri && clip.hasWaveformData != isReady) {
                        clip.copy(hasWaveformData = isReady)
                    } else {
                        clip
                    }
                }
            )
        }
    }

    fun setImportingWavs(importing: Boolean) {
        _state.update { if (it.isImportingWavs == importing) it else it.copy(isImportingWavs = importing) }
    }

    fun setImportFeedback(feedback: ArrangementImportFeedback?) {
        _state.update { it.copy(importFeedback = feedback) }
    }

    fun dismissImportFeedback() {
        _state.update { if (it.importFeedback == null) it else it.copy(importFeedback = null) }
    }

    fun selectClip(clipId: String?) {
        _state.update { st ->
            if (clipId == null) {
                st.copy(selectedClipId = null)
            } else {
                val clip = st.clips.firstOrNull { it.id == clipId }
                if (clip != null) {
                    st.copy(selectedClipId = clip.id, selectedTrackId = clip.trackId)
                } else {
                    st
                }
            }
        }
    }

    /**
     * Moves a clip to [targetTrackId] and [rawStartBeat] while honoring snap-to-grid, preventing
     * negative timeline positions, preserving duration/URI/metadata, and automatically expanding
     * the timeline when a clip is dragged beyond the current bar count (up to [ArrangementTimelineMath.MAX_TOTAL_BARS]).
     */
    fun moveClip(
        clipId: String,
        targetTrackId: String? = null,
        rawStartBeat: Double,
        applySnap: Boolean = true,
        autoExpandTimeline: Boolean = true
    ) {
        _state.update { st ->
            val existing = st.clips.firstOrNull { it.id == clipId } ?: return@update st
            val resolvedTrackId = if (targetTrackId != null && st.tracks.any { it.id == targetTrackId }) {
                targetTrackId
            } else {
                existing.trackId
            }
            val snapped = if (applySnap) {
                ArrangementTimelineMath.snapBeat(rawStartBeat, st.snapMode, st.safeBeatsPerBar)
            } else {
                rawStartBeat.coerceAtLeast(0.0)
            }
            val maxAllowedBeats = ArrangementTimelineMath.MAX_TOTAL_BARS * st.safeBeatsPerBar.toDouble()
            val clampedStart = if (autoExpandTimeline) {
                val maxStart = (maxAllowedBeats - existing.durationBeats).coerceAtLeast(0.0)
                snapped.coerceIn(0.0, maxStart)
            } else {
                ArrangementTimelineMath.clampClipStartBeat(
                    rawStartBeat = snapped,
                    clipDurationBeats = existing.durationBeats,
                    totalBeats = st.totalBeats
                )
            }
            val updatedBars = if (autoExpandTimeline) {
                requiredBarsForEndBeat(
                    endBeat = clampedStart + existing.durationBeats,
                    currentBars = st.totalBars,
                    beatsPerBar = st.safeBeatsPerBar,
                    tailBars = 4
                )
            } else {
                st.totalBars
            }
            if (existing.trackId == resolvedTrackId &&
                existing.startBeat == clampedStart &&
                updatedBars == st.totalBars
            ) {
                return@update st
            }
            st.copy(
                totalBars = updatedBars,
                clips = st.clips.map { clip ->
                    if (clip.id == clipId) {
                        clip.copy(trackId = resolvedTrackId, startBeat = clampedStart)
                    } else {
                        clip
                    }
                },
                selectedClipId = clipId,
                selectedTrackId = resolvedTrackId
            )
        }
    }

    fun nudgeSelectedClip(deltaBeats: Double) {
        val st = _state.value
        val clip = st.clips.firstOrNull { it.id == st.selectedClipId } ?: return
        moveClip(
            clipId = clip.id,
            targetTrackId = clip.trackId,
            rawStartBeat = clip.startBeat + deltaBeats,
            applySnap = st.snapMode != ArrangementSnapMode.NONE
        )
    }

    fun deleteSelectedClip(): Boolean {
        val id = _state.value.selectedClipId ?: return false
        return deleteClip(id)
    }

    fun deleteClip(clipId: String): Boolean {
        if (_state.value.clips.none { it.id == clipId }) return false
        _state.update { st ->
            val remainingClips = st.clips.filterNot { it.id == clipId }
            val activeUris = remainingClips.mapNotNull { it.sourceUri }.toSet()
            st.copy(
                clips = remainingClips,
                selectedClipId = if (st.selectedClipId == clipId) null else st.selectedClipId,
                waveformsByUri = st.waveformsByUri.filterKeys { it in activeUris }
            )
        }
        return true
    }

    fun setPlayheadBeat(rawBeat: Double, applySnap: Boolean = true) {
        _state.update { st ->
            val target = if (applySnap) {
                ArrangementTimelineMath.snapBeat(rawBeat, st.snapMode)
            } else {
                rawBeat
            }
            st.copy(playheadBeat = target.coerceIn(0.0, st.totalBeats))
        }
    }

    fun setSnapMode(mode: ArrangementSnapMode) {
        _state.update { it.copy(snapMode = mode) }
    }

    fun setTotalBars(bars: Int) {
        val requestedBars = bars.coerceIn(8, ArrangementTimelineMath.MAX_TOTAL_BARS)
        _state.update { st ->
            val bpb = st.safeBeatsPerBar.toDouble()
            // Never truncate real imported audio clips when the user switches bar length presets
            val minBarsForAudioClips = st.clips
                .filter { it.sourceUri != null && it.durationMs > 0L }
                .maxOfOrNull { ceil(it.durationBeats / bpb).toInt() }
                ?: 8
            val normalizedBars = maxOf(requestedBars, minBarsForAudioClips)
                .coerceAtMost(ArrangementTimelineMath.MAX_TOTAL_BARS)
            val newTotalBeats = normalizedBars * bpb
            st.copy(
                totalBars = normalizedBars,
                playheadBeat = st.playheadBeat.coerceIn(0.0, newTotalBeats),
                clips = st.clips.map { clip ->
                    val preservedDur = if (clip.sourceUri != null && clip.durationMs > 0L) {
                        clip.durationBeats
                    } else {
                        clip.durationBeats.coerceAtMost(newTotalBeats)
                    }
                    val clampedStart = ArrangementTimelineMath.clampClipStartBeat(
                        rawStartBeat = clip.startBeat,
                        clipDurationBeats = preservedDur,
                        totalBeats = newTotalBeats
                    )
                    clip.copy(startBeat = clampedStart, durationBeats = preservedDur)
                }
            )
        }
    }

    fun setBpm(bpm: Int) {
        val clamped = bpm.coerceIn(40, 240)
        _state.update { st ->
            if (st.bpm == clamped) return@update st
            // Keep real imported WAV clips visually locked to their exact audio duration in seconds
            // (e.g., 182s WAV = 45.5 bars at 60 BPM and 91.0 bars at 120 BPM) without truncation.
            val updatedClips = st.clips.map { clip ->
                if (clip.sourceUri != null && clip.durationMs > 0L) {
                    clip.copy(durationBeats = ArrangementTimelineMath.durationMsToBeats(clip.durationMs, clamped))
                } else {
                    clip.copy(durationMs = ArrangementTimelineMath.beatsToDurationMs(clip.durationBeats, clamped))
                }
            }
            val maxEndBeat = updatedClips.maxOfOrNull { it.endBeat } ?: 0.0
            val updatedBars = requiredBarsForEndBeat(
                endBeat = maxEndBeat,
                currentBars = st.totalBars,
                beatsPerBar = st.safeBeatsPerBar,
                tailBars = 4
            )
            st.copy(
                bpm = clamped,
                totalBars = updatedBars,
                clips = updatedClips
            )
        }
    }

    private fun requiredBarsForEndBeat(
        endBeat: Double,
        currentBars: Int,
        beatsPerBar: Int = 4,
        tailBars: Int = 4
    ): Int {
        val bpb = beatsPerBar.coerceIn(2, 12).toDouble()
        val neededBars = ceil(endBeat.coerceAtLeast(0.0) / bpb).toInt()
        if (neededBars <= currentBars) return currentBars
        val withTail = neededBars + tailBars
        val aligned = ((withTail + 3) / 4) * 4
        return aligned.coerceIn(currentBars, ArrangementTimelineMath.MAX_TOTAL_BARS)
    }

    fun updateViewport(transform: (ArrangementViewport) -> ArrangementViewport) {
        _state.update { st -> st.copy(viewport = transform(st.viewport)) }
    }

    /**
     * Atomically replaces the active arrangement workspace with a persisted project restored
     * from Room. Always resets the playhead to 0.0 (safe stopped transport).
     */
    fun loadProjectState(restoredState: ArrangementState) {
        _state.value = restoredState.copy(
            playheadBeat = 0.0,
            isImportingWavs = false,
            importFeedback = null
        )
    }

    fun setProjectIdentity(
        projectId: String,
        projectName: String,
        createdAtMs: Long,
        lastModifiedAtMs: Long
    ) {
        val cleanName = projectName.trim().ifEmpty { "Untitled Arrangement" }
        _state.update { st ->
            st.copy(
                projectId = projectId,
                projectName = cleanName,
                createdAtMs = if (createdAtMs > 0L) createdAtMs else st.createdAtMs,
                lastModifiedAtMs = lastModifiedAtMs
            )
        }
    }

    fun setTimeSignature(beatsPerBar: Int, beatUnit: Int) {
        val safeBpb = beatsPerBar.coerceIn(2, 12)
        val safeUnit = beatUnit.takeIf { it in setOf(2, 4, 8, 16) } ?: 4
        _state.update { st ->
            if (st.beatsPerBar == safeBpb && st.beatUnit == safeUnit) return@update st
            val maxEndBeat = st.clips.maxOfOrNull { it.endBeat } ?: 0.0
            val updatedBars = requiredBarsForEndBeat(
                endBeat = maxEndBeat,
                currentBars = st.totalBars,
                beatsPerBar = safeBpb,
                tailBars = 4
            )
            st.copy(
                beatsPerBar = safeBpb,
                beatUnit = safeUnit,
                totalBars = updatedBars
            )
        }
    }

    /**
     * Relinks a missing or inaccessible audio clip (and any duplicate clip instances sharing
     * the exact same missing [ArrangementClip.sourceUri]) to a newly selected validated SAF WAV.
     * Preserves timeline start positions, track assignments, and clip IDs.
     */
    fun relinkClipSource(
        clipId: String,
        spec: ArrangementClipImportSpec
    ): Int {
        var relinkedCount = 0
        _state.update { st ->
            val target = st.clips.firstOrNull { it.id == clipId } ?: return@update st
            val oldUri = target.sourceUri
            val newDurBeats = ArrangementTimelineMath.durationMsToBeats(spec.durationMs, st.bpm)
                .coerceAtLeast(ArrangementTimelineMath.MIN_CLIP_DURATION_BEATS)

            val updatedClips = st.clips.map { clip ->
                val matchesTarget = clip.id == clipId ||
                    (oldUri != null && clip.sourceUri == oldUri && !clip.isSourceAccessible)
                if (matchesTarget) {
                    relinkedCount++
                    clip.copy(
                        name = spec.name.trim().ifEmpty { clip.name },
                        sourceUri = spec.sourceUri,
                        durationBeats = newDurBeats,
                        durationMs = spec.durationMs,
                        sampleRate = spec.sampleRate,
                        channels = spec.channels,
                        bitDepth = spec.bitDepth,
                        hasPersistablePermission = spec.hasPersistablePermission,
                        isSourceAccessible = true,
                        sourceStatusNote = null,
                        hasWaveformData = false
                    )
                } else {
                    clip
                }
            }

            if (relinkedCount == 0) return@update st

            val maxEndBeat = updatedClips.maxOfOrNull { it.endBeat } ?: 0.0
            val expandedBars = requiredBarsForEndBeat(
                endBeat = maxEndBeat,
                currentBars = st.totalBars,
                beatsPerBar = st.safeBeatsPerBar,
                tailBars = 4
            )
            val cleanedWaveforms = st.waveformsByUri.toMutableMap().apply {
                if (oldUri != null && updatedClips.none { it.sourceUri == oldUri }) {
                    remove(oldUri)
                }
                remove(spec.sourceUri)
            }

            st.copy(
                totalBars = expandedBars,
                clips = updatedClips,
                waveformsByUri = cleanedWaveforms
            )
        }
        return relinkedCount
    }

    companion object {
        private fun createInitialState(initialBpm: Int, seedStarterLayout: Boolean): ArrangementState {
            val tracks = listOf(
                ArrangementTrack(
                    id = "trk_drums",
                    number = 1,
                    name = "Drums",
                    color = ArrangementTrackColor.ELECTRIC_BLUE
                ),
                ArrangementTrack(
                    id = "trk_bass",
                    number = 2,
                    name = "Bass",
                    color = ArrangementTrackColor.VIVID_VIOLET
                ),
                ArrangementTrack(
                    id = "trk_keys",
                    number = 3,
                    name = "Keys / Synth",
                    color = ArrangementTrackColor.CYAN
                ),
                ArrangementTrack(
                    id = "trk_audio",
                    number = 4,
                    name = "Audio 4",
                    color = ArrangementTrackColor.EMERALD
                )
            )
            val starterClips = if (seedStarterLayout) {
                listOf(
                    ArrangementClip(
                        id = "clip_starter_1",
                        trackId = "trk_drums",
                        name = "Kick & Groove Loop",
                        sourceUri = null,
                        startBeat = 0.0,
                        durationBeats = 8.0,
                        durationMs = ArrangementTimelineMath.beatsToDurationMs(8.0, initialBpm),
                        hasWaveformData = false
                    ),
                    ArrangementClip(
                        id = "clip_starter_2",
                        trackId = "trk_keys",
                        name = "Rhodes Chord Progression",
                        sourceUri = null,
                        startBeat = 4.0,
                        durationBeats = 8.0,
                        durationMs = ArrangementTimelineMath.beatsToDurationMs(8.0, initialBpm),
                        hasWaveformData = false
                    )
                )
            } else {
                emptyList()
            }

            return ArrangementState(
                projectName = "DXR Arrangement",
                bpm = initialBpm.coerceIn(40, 240),
                totalBars = 16,
                tracks = tracks,
                clips = starterClips,
                selectedTrackId = tracks.first().id,
                selectedClipId = starterClips.firstOrNull()?.id,
                playheadBeat = 0.0,
                snapMode = ArrangementSnapMode.BEAT
            )
        }
    }
}
