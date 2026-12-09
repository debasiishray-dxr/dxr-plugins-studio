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

        val safeDurBeats = durationBeats
            .coerceIn(ArrangementTimelineMath.MIN_CLIP_DURATION_BEATS, st.totalBeats)
        val snappedStart = ArrangementTimelineMath.snapBeat(startBeat, st.snapMode)
        val clampedStart = ArrangementTimelineMath.clampClipStartBeat(snappedStart, safeDurBeats, st.totalBeats)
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
            val snappedStart = ArrangementTimelineMath.snapBeat(rawStart, st.snapMode)

            // Auto-expand project bars up to 64 bars if an imported WAV needs more timeline room
            val maxNeededEndBeat = specs.maxOf { spec ->
                snappedStart + ArrangementTimelineMath.durationMsToBeats(spec.durationMs, st.bpm)
            }
            val expandedBars = when {
                maxNeededEndBeat <= st.totalBars * ArrangementTimelineMath.BEATS_PER_BAR -> st.totalBars
                maxNeededEndBeat <= 16 * ArrangementTimelineMath.BEATS_PER_BAR -> 16
                maxNeededEndBeat <= 32 * ArrangementTimelineMath.BEATS_PER_BAR -> 32
                else -> 64
            }.coerceAtLeast(st.totalBars)
            val effectiveTotalBeats = expandedBars * ArrangementTimelineMath.BEATS_PER_BAR

            specs.forEachIndexed { idx, spec ->
                val targetTrack = tracksMutable[anchorTrackIdx + idx]
                val durBeats = ArrangementTimelineMath.durationMsToBeats(spec.durationMs, st.bpm)
                    .coerceIn(ArrangementTimelineMath.MIN_CLIP_DURATION_BEATS, effectiveTotalBeats)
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
     * Moves a clip to [targetTrackId] and [rawStartBeat] while honoring snap-to-grid and
     * clamping strictly inside valid timeline bounds `[0.0 .. totalBeats - durationBeats]`.
     */
    fun moveClip(
        clipId: String,
        targetTrackId: String? = null,
        rawStartBeat: Double,
        applySnap: Boolean = true
    ) {
        _state.update { st ->
            val existing = st.clips.firstOrNull { it.id == clipId } ?: return@update st
            val resolvedTrackId = if (targetTrackId != null && st.tracks.any { it.id == targetTrackId }) {
                targetTrackId
            } else {
                existing.trackId
            }
            val snapped = if (applySnap) {
                ArrangementTimelineMath.snapBeat(rawStartBeat, st.snapMode)
            } else {
                rawStartBeat
            }
            val clampedStart = ArrangementTimelineMath.clampClipStartBeat(
                rawStartBeat = snapped,
                clipDurationBeats = existing.durationBeats,
                totalBeats = st.totalBeats
            )
            if (existing.trackId == resolvedTrackId && existing.startBeat == clampedStart) {
                return@update st
            }
            st.copy(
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
        val normalizedBars = when {
            bars >= 64 -> 64
            bars >= 32 -> 32
            bars >= 16 -> 16
            else -> 8
        }
        _state.update { st ->
            val newTotalBeats = normalizedBars * ArrangementTimelineMath.BEATS_PER_BAR
            st.copy(
                totalBars = normalizedBars,
                playheadBeat = st.playheadBeat.coerceIn(0.0, newTotalBeats),
                clips = st.clips.map { clip ->
                    val clampedDur = clip.durationBeats.coerceAtMost(newTotalBeats)
                    val clampedStart = ArrangementTimelineMath.clampClipStartBeat(
                        rawStartBeat = clip.startBeat,
                        clipDurationBeats = clampedDur,
                        totalBeats = newTotalBeats
                    )
                    clip.copy(startBeat = clampedStart, durationBeats = clampedDur)
                }
            )
        }
    }

    fun setBpm(bpm: Int) {
        val clamped = bpm.coerceIn(40, 240)
        _state.update { st ->
            if (st.bpm == clamped) st else st.copy(bpm = clamped)
        }
    }

    fun updateViewport(transform: (ArrangementViewport) -> ArrangementViewport) {
        _state.update { st -> st.copy(viewport = transform(st.viewport)) }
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
