package studio.dxr.pluginstudio.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import studio.dxr.pluginstudio.audio.AudioMixerConfig
import studio.dxr.pluginstudio.audio.BiquadFilterType
import studio.dxr.pluginstudio.audio.EqBandConfig
import studio.dxr.pluginstudio.audio.MixerAuxSend
import studio.dxr.pluginstudio.audio.MixerBusConfig
import studio.dxr.pluginstudio.audio.MixerBusType
import studio.dxr.pluginstudio.audio.MixerChannelConfig
import studio.dxr.pluginstudio.audio.MixerRoutingGraph
import studio.dxr.pluginstudio.audio.MixerRoutingState
import studio.dxr.pluginstudio.audio.ParametricEqConfig
import studio.dxr.pluginstudio.audio.SendTapMode
import studio.dxr.pluginstudio.autotune.AutoTuneQuantizerConfig
import studio.dxr.pluginstudio.autotune.AutoTuneScaleType
import studio.dxr.pluginstudio.model.ArrangementClip
import studio.dxr.pluginstudio.model.ArrangementSnapMode
import studio.dxr.pluginstudio.model.ArrangementState
import studio.dxr.pluginstudio.model.ArrangementTimelineMath
import studio.dxr.pluginstudio.model.ArrangementTrack
import studio.dxr.pluginstudio.model.ArrangementTrackColor
import studio.dxr.pluginstudio.model.ArrangementViewport
import studio.dxr.pluginstudio.playback.GlobalTransportMath
import java.util.UUID
import kotlin.math.ceil

data class LoadedProjectBundle(
    val arrangementState: ArrangementState,
    val mixerConfig: AudioMixerConfig?,
    val routingState: MixerRoutingState = MixerRoutingState(),
    val autoTuneConfig: AutoTuneQuantizerConfig = AutoTuneQuantizerConfig()
)

enum class ProjectSaveStatus {
    IDLE,
    UNSAVED_CHANGES,
    SAVING,
    SAVED,
    ERROR
}

data class ProjectSaveUiState(
    val status: ProjectSaveStatus = ProjectSaveStatus.IDLE,
    val lastSavedAtMs: Long? = null,
    val errorMessage: String? = null
)

/**
 * Pure, JVM-testable mapper between in-memory [ArrangementState], [AudioMixerConfig],
 * [MixerRoutingState], and Room persistence entities.
 *
 * Guarantees:
 * - Preserves exact track order, mute/solo/color/outputBusId settings, clip IDs, clip-to-track
 *   assignments, exact beat positions, clip durations, WAV format metadata, and persistable URI flags.
 * - Preserves Sub-Buses, Auxiliary Return Buses, Auxiliary Sends (levels, Pre/Post mode, enabled),
 *   and channel-to-bus routing assignments with cycle & orphan safety.
 * - Stores only lightweight waveform cache key hints — NEVER stores PCM audio or peak buffers.
 * - Restores opened projects to a safe stopped state (`playheadBeat = 0.0`).
 */
object ProjectPersistenceMapper {

    fun buildWaveformCacheHint(clip: ArrangementClip): String? {
        val uri = clip.sourceUri?.takeIf { it.isNotBlank() } ?: return null
        return "$uri|${clip.durationMs}|${clip.sampleRate ?: 0}|${clip.channels ?: 0}|${clip.bitDepth ?: 0}"
    }

    fun toMixerSettingsEntity(
        projectId: String,
        config: AudioMixerConfig,
        validSubBusIds: Set<String>? = null
    ): ProjectMixerSettingsEntity {
        val midiOut = config.instrumentChannel.outputBusId.let { target ->
            if (target == MixerRoutingGraph.MASTER_BUS_ID || validSubBusIds == null || target in validSubBusIds) {
                target
            } else {
                MixerRoutingGraph.MASTER_BUS_ID
            }
        }
        val metroOut = config.metronomeChannel.outputBusId.let { target ->
            if (target == MixerRoutingGraph.MASTER_BUS_ID || validSubBusIds == null || target in validSubBusIds) {
                target
            } else {
                MixerRoutingGraph.MASTER_BUS_ID
            }
        }
        return ProjectMixerSettingsEntity(
            projectId = projectId,
            midiVolume = config.instrumentChannel.volume.coerceIn(0f, 1f),
            midiGainDb = config.instrumentChannel.gainDb.coerceIn(-24f, 12f),
            midiPan = config.instrumentChannel.balance.coerceIn(-1f, 1f),
            midiMuted = config.instrumentChannel.muted,
            midiSoloed = config.instrumentChannel.soloed,
            midiOutputBusId = midiOut,
            metronomeVolume = config.metronomeChannel.volume.coerceIn(0f, 1f),
            metronomeGainDb = config.metronomeChannel.gainDb.coerceIn(-24f, 12f),
            metronomePan = config.metronomeChannel.balance.coerceIn(-1f, 1f),
            metronomeMuted = config.metronomeChannel.muted,
            metronomeSoloed = config.metronomeChannel.soloed,
            metronomeOutputBusId = metroOut,
            masterVolume = config.masterVolume.coerceIn(0f, 1f),
            masterGainDb = config.masterGainDb.coerceIn(-18f, 18f),
            masterPan = config.masterBalance.coerceIn(-1f, 1f),
            masterMuted = config.masterMuted,
            eqEnabled = config.eq.enabled,
            eqLowFreq = config.eq.lowBand.frequencyHz.coerceIn(30f, 400f),
            eqLowGainDb = config.eq.lowBand.gainDb.coerceIn(-15f, 15f),
            eqMidFreq = config.eq.midBand.frequencyHz.coerceIn(250f, 6000f),
            eqMidGainDb = config.eq.midBand.gainDb.coerceIn(-15f, 15f),
            eqMidQ = config.eq.midBand.q.coerceIn(0.4f, 5.0f),
            eqHighFreq = config.eq.highBand.frequencyHz.coerceIn(2000f, 16000f),
            eqHighGainDb = config.eq.highBand.gainDb.coerceIn(-15f, 15f)
        )
    }

    fun toMixerConfig(
        entity: ProjectMixerSettingsEntity?,
        validSubBusIds: Set<String>? = null
    ): AudioMixerConfig {
        if (entity == null) return AudioMixerConfig()
        val midiOut = entity.midiOutputBusId.takeIf {
            it == MixerRoutingGraph.MASTER_BUS_ID || validSubBusIds == null || it in validSubBusIds
        } ?: MixerRoutingGraph.MASTER_BUS_ID
        val metroOut = entity.metronomeOutputBusId.takeIf {
            it == MixerRoutingGraph.MASTER_BUS_ID || validSubBusIds == null || it in validSubBusIds
        } ?: MixerRoutingGraph.MASTER_BUS_ID
        return AudioMixerConfig(
            instrumentChannel = MixerChannelConfig(
                id = "inst_bus",
                name = "Instrument",
                volume = entity.midiVolume.coerceIn(0f, 1f),
                gainDb = entity.midiGainDb.coerceIn(-24f, 12f),
                balance = entity.midiPan.coerceIn(-1f, 1f),
                muted = entity.midiMuted,
                soloed = entity.midiSoloed,
                isConnectedToDsp = true,
                outputBusId = midiOut
            ),
            metronomeChannel = MixerChannelConfig(
                id = "metro_bus",
                name = "Metronome",
                volume = entity.metronomeVolume.coerceIn(0f, 1f),
                gainDb = entity.metronomeGainDb.coerceIn(-24f, 12f),
                balance = entity.metronomePan.coerceIn(-1f, 1f),
                muted = entity.metronomeMuted,
                soloed = entity.metronomeSoloed,
                isConnectedToDsp = true,
                outputBusId = metroOut
            ),
            masterVolume = entity.masterVolume.coerceIn(0f, 1f),
            masterGainDb = entity.masterGainDb.coerceIn(-18f, 18f),
            masterBalance = entity.masterPan.coerceIn(-1f, 1f),
            masterMuted = entity.masterMuted,
            eq = ParametricEqConfig(
                enabled = entity.eqEnabled,
                lowBand = EqBandConfig(
                    type = BiquadFilterType.LOW_SHELF,
                    frequencyHz = entity.eqLowFreq.coerceIn(30f, 400f),
                    gainDb = entity.eqLowGainDb.coerceIn(-15f, 15f),
                    q = 0.707f
                ),
                midBand = EqBandConfig(
                    type = BiquadFilterType.PEAKING,
                    frequencyHz = entity.eqMidFreq.coerceIn(250f, 6000f),
                    gainDb = entity.eqMidGainDb.coerceIn(-15f, 15f),
                    q = entity.eqMidQ.coerceIn(0.4f, 5.0f)
                ),
                highBand = EqBandConfig(
                    type = BiquadFilterType.HIGH_SHELF,
                    frequencyHz = entity.eqHighFreq.coerceIn(2000f, 16000f),
                    gainDb = entity.eqHighGainDb.coerceIn(-15f, 15f),
                    q = 0.707f
                )
            )
        )
    }

    fun toBusEntities(
        projectId: String,
        routingState: MixerRoutingState
    ): List<MixerBusEntity> {
        val sanitized = MixerRoutingGraph.sanitizeBuses(routingState.buses)
        return sanitized.mapIndexed { index, bus ->
            MixerBusEntity(
                id = bus.id,
                projectId = projectId,
                name = bus.name.trim().ifEmpty {
                    if (bus.type == MixerBusType.SUB_BUS) "Sub-Bus ${index + 1}" else "Aux ${index + 1}"
                },
                busType = bus.type.name,
                volume = bus.volume.coerceIn(0f, 1.5f),
                gainDb = bus.gainDb.coerceIn(-24f, 12f),
                pan = bus.pan.coerceIn(-1f, 1f),
                isMuted = bus.muted,
                isSoloed = bus.soloed,
                outputBusId = bus.outputBusId,
                sortOrder = index
            )
        }
    }

    fun toAuxSendEntities(
        projectId: String,
        routingState: MixerRoutingState,
        validAuxBusIds: Set<String>
    ): List<MixerAuxSendEntity> {
        val seenPairs = HashSet<String>(routingState.auxSends.size)
        return routingState.auxSends.mapNotNull { send ->
            if (send.targetAuxBusId !in validAuxBusIds) return@mapNotNull null
            val key = "${send.sourceChannelId}|${send.targetAuxBusId}"
            if (!seenPairs.add(key)) return@mapNotNull null
            MixerAuxSendEntity(
                id = send.id.takeIf { it.isNotBlank() } ?: MixerRoutingGraph.newSendId(),
                projectId = projectId,
                sourceChannelId = send.sourceChannelId,
                targetAuxBusId = send.targetAuxBusId,
                sendLevel = send.level.coerceIn(0f, 1.5f),
                tapMode = send.tapMode.name,
                isEnabled = send.enabled
            )
        }
    }

    fun toRoutingState(
        busEntities: List<MixerBusEntity>,
        sendEntities: List<MixerAuxSendEntity>
    ): MixerRoutingState {
        val rawBuses = busEntities
            .sortedBy { it.sortOrder }
            .mapIndexed { idx, entity ->
                val busType = MixerBusType.entries.firstOrNull { it.name == entity.busType }
                    ?: MixerBusType.SUB_BUS
                MixerBusConfig(
                    id = entity.id,
                    name = entity.name,
                    type = busType,
                    volume = entity.volume.coerceIn(0f, 1.5f),
                    gainDb = entity.gainDb.coerceIn(-24f, 12f),
                    pan = entity.pan.coerceIn(-1f, 1f),
                    muted = entity.isMuted,
                    soloed = entity.isSoloed,
                    outputBusId = entity.outputBusId,
                    sortOrder = idx
                )
            }
        val safeBuses = MixerRoutingGraph.sanitizeBuses(rawBuses)
        val validAuxIds = safeBuses.filter { it.type == MixerBusType.AUX_BUS }.map { it.id }.toSet()

        val seenPairs = HashSet<String>(sendEntities.size)
        val safeSends = sendEntities.mapNotNull { entity ->
            if (entity.targetAuxBusId !in validAuxIds) return@mapNotNull null
            val key = "${entity.sourceChannelId}|${entity.targetAuxBusId}"
            if (!seenPairs.add(key)) return@mapNotNull null
            val tapMode = SendTapMode.entries.firstOrNull { it.name == entity.tapMode }
                ?: SendTapMode.POST_FADER
            MixerAuxSend(
                id = entity.id,
                sourceChannelId = entity.sourceChannelId,
                targetAuxBusId = entity.targetAuxBusId,
                level = entity.sendLevel.coerceIn(0f, 1.5f),
                tapMode = tapMode,
                enabled = entity.isEnabled
            )
        }

        return MixerRoutingState(
            buses = safeBuses,
            auxSends = safeSends
        )
    }

    fun toAutoTuneSettingsEntity(
        projectId: String,
        config: AutoTuneQuantizerConfig
    ): ProjectAutoTuneSettingsEntity {
        val clean = config.sanitized()
        return ProjectAutoTuneSettingsEntity(
            projectId = projectId,
            rootNote = clean.rootNote,
            scaleTypeName = clean.scaleType.name,
            customScaleMask = clean.customScaleMask,
            a4ReferenceHz = clean.a4ReferenceHz,
            minOctave = clean.minOctave,
            maxOctave = clean.maxOctave,
            minConfidence = clean.minConfidence,
            hysteresisCents = clean.hysteresisCents,
            stabilityHoldHops = clean.stabilityHoldHops
        )
    }

    fun toAutoTuneQuantizerConfig(
        entity: ProjectAutoTuneSettingsEntity?
    ): AutoTuneQuantizerConfig {
        if (entity == null) return AutoTuneQuantizerConfig()
        return AutoTuneQuantizerConfig(
            rootNote = entity.rootNote,
            scaleType = AutoTuneScaleType.fromNameOrDefault(entity.scaleTypeName),
            customScaleMask = entity.customScaleMask,
            a4ReferenceHz = entity.a4ReferenceHz,
            minOctave = entity.minOctave,
            maxOctave = entity.maxOctave,
            minConfidence = entity.minConfidence,
            hysteresisCents = entity.hysteresisCents,
            stabilityHoldHops = entity.stabilityHoldHops
        ).sanitized()
    }

    fun toEntities(
        state: ArrangementState,
        sampleRate: Int = 44_100,
        nowMs: Long = System.currentTimeMillis(),
        mixerConfig: AudioMixerConfig? = null,
        routingState: MixerRoutingState = MixerRoutingState(),
        autoTuneConfig: AutoTuneQuantizerConfig? = null
    ): ProjectWithArrangement {
        val resolvedProjectId = state.projectId?.takeIf { it.isNotBlank() }
            ?: "proj_${UUID.randomUUID()}"
        val resolvedCreatedAt = if (state.createdAtMs > 0L) state.createdAtMs else nowMs
        val cleanName = state.projectName.trim().ifEmpty { "Untitled Arrangement" }
        val safeBpm = state.bpm.coerceIn(40, 240)
        val safeBeatsPerBar = state.safeBeatsPerBar
        val safeBeatUnit = state.beatUnit.takeIf { it in setOf(2, 4, 8, 16) } ?: 4

        val durationMs = GlobalTransportMath.computeArrangementTotalDurationMs(
            clips = state.clips,
            totalBars = state.totalBars,
            bpm = safeBpm,
            beatsPerBar = safeBeatsPerBar
        )

        val busEntities = toBusEntities(resolvedProjectId, routingState)
        val validSubBusIds = busEntities
            .filter { it.busType == MixerBusType.SUB_BUS.name }
            .map { it.id }
            .toSet()
        val validAuxBusIds = busEntities
            .filter { it.busType == MixerBusType.AUX_BUS.name }
            .map { it.id }
            .toSet()

        val tracks = state.tracks.ifEmpty {
            listOf(
                ArrangementTrack(
                    id = "trk_${UUID.randomUUID()}",
                    number = 1,
                    name = "Audio 1",
                    color = ArrangementTrackColor.ELECTRIC_BLUE
                )
            )
        }
        val validTrackIds = tracks.map { it.id }.toSet()

        val trackEntities = tracks.mapIndexed { index, track ->
            val safeOutBus = if (track.outputBusId in validSubBusIds) {
                track.outputBusId
            } else {
                MixerRoutingGraph.MASTER_BUS_ID
            }
            AudioTrackEntity(
                id = track.id,
                projectId = resolvedProjectId,
                name = track.name.trim().ifEmpty { "Audio ${index + 1}" },
                trackOrder = index,
                isMuted = track.isMuted,
                isSoloed = track.isSoloed,
                volume = track.volume.coerceIn(0f, 1f),
                gainDb = track.gainDb.coerceIn(-24f, 12f),
                pan = track.pan.coerceIn(-1f, 1f),
                colorName = track.color.name,
                outputBusId = safeOutBus
            )
        }

        // Only persist clips with valid parent track references; fallback to first track if needed
        val fallbackTrackId = trackEntities.first().id
        val clipEntities = state.clips.mapIndexed { index, clip ->
            val parentTrackId = if (clip.trackId in validTrackIds) clip.trackId else fallbackTrackId
            AudioClipEntity(
                id = clip.id,
                projectId = resolvedProjectId,
                trackId = parentTrackId,
                sourceUri = clip.sourceUri.orEmpty(),
                fileName = clip.name.trim().ifEmpty { "Audio Clip" },
                startBeat = clip.startBeat.coerceAtLeast(0.0),
                durationBeats = clip.durationBeats.coerceAtLeast(ArrangementTimelineMath.MIN_CLIP_DURATION_BEATS),
                durationMs = clip.durationMs.coerceAtLeast(0L),
                sampleRate = clip.sampleRate,
                channelCount = clip.channels,
                bitDepth = clip.bitDepth,
                hasPersistablePermission = clip.hasPersistablePermission,
                waveformCacheKey = buildWaveformCacheHint(clip),
                clipOrder = index
            )
        }

        val projectEntity = ProjectEntity(
            id = resolvedProjectId,
            name = cleanName,
            createdAt = resolvedCreatedAt,
            lastModifiedAt = nowMs,
            bpm = safeBpm,
            beatsPerBar = safeBeatsPerBar,
            beatUnit = safeBeatUnit,
            totalBars = state.totalBars.coerceIn(8, ArrangementTimelineMath.MAX_TOTAL_BARS),
            sampleRate = sampleRate.coerceIn(8_000, 192_000),
            arrangementDurationMs = durationMs,
            snapModeName = state.snapMode.name,
            viewportZoomX = state.viewport.zoomX.coerceIn(
                ArrangementTimelineMath.MIN_ZOOM_X,
                ArrangementTimelineMath.MAX_ZOOM_X
            ),
            viewportScrollX = state.viewport.scrollX.coerceAtLeast(0f),
            schemaVersion = ProjectEntity.CURRENT_PROJECT_SCHEMA_VERSION
        )

        val mixerSettingsEntity = mixerConfig?.let {
            toMixerSettingsEntity(resolvedProjectId, it, validSubBusIds = validSubBusIds)
        }
        val auxSendEntities = toAuxSendEntities(resolvedProjectId, routingState, validAuxBusIds)
        val autoTuneSettingsEntity = autoTuneConfig?.let {
            toAutoTuneSettingsEntity(resolvedProjectId, it)
        }

        return ProjectWithArrangement(
            project = projectEntity,
            tracks = trackEntities,
            clips = clipEntities,
            mixerSettings = mixerSettingsEntity,
            buses = busEntities,
            auxSends = auxSendEntities,
            autoTuneSettings = autoTuneSettingsEntity
        )
    }

    fun toArrangementState(bundle: ProjectWithArrangement): ArrangementState {
        val project = bundle.project
        val safeBpm = project.bpm.coerceIn(40, 240)
        val safeBeatsPerBar = project.beatsPerBar.coerceIn(2, 12)
        val safeBeatUnit = project.beatUnit.takeIf { it in setOf(2, 4, 8, 16) } ?: 4

        val validSubBusIds = bundle.buses
            .filter { it.busType == MixerBusType.SUB_BUS.name }
            .map { it.id }
            .toSet()

        val orderedTracks = bundle.tracks
            .sortedBy { it.trackOrder }
            .mapIndexed { idx, entity ->
                val color = ArrangementTrackColor.entries.firstOrNull { it.name == entity.colorName }
                    ?: ArrangementTrackColor.entries[idx % ArrangementTrackColor.entries.size]
                val safeOutBus = if (entity.outputBusId in validSubBusIds) {
                    entity.outputBusId
                } else {
                    MixerRoutingGraph.MASTER_BUS_ID
                }
                ArrangementTrack(
                    id = entity.id,
                    number = idx + 1,
                    name = entity.name,
                    isMuted = entity.isMuted,
                    isSoloed = entity.isSoloed,
                    volume = entity.volume.coerceIn(0f, 1f),
                    gainDb = entity.gainDb.coerceIn(-24f, 12f),
                    pan = entity.pan.coerceIn(-1f, 1f),
                    color = color,
                    outputBusId = safeOutBus
                )
            }
            .ifEmpty {
                listOf(
                    ArrangementTrack(
                        id = "trk_${UUID.randomUUID()}",
                        number = 1,
                        name = "Audio 1",
                        color = ArrangementTrackColor.ELECTRIC_BLUE
                    )
                )
            }

        val validTrackIds = orderedTracks.map { it.id }.toSet()
        val fallbackTrackId = orderedTracks.first().id

        val orderedClips = bundle.clips
            .sortedWith(compareBy<AudioClipEntity> { it.clipOrder }.thenBy { it.startBeat })
            .map { entity ->
                val uri = entity.sourceUri.takeIf { it.isNotBlank() }
                val durBeats = if (uri != null && entity.durationMs > 0L) {
                    ArrangementTimelineMath.durationMsToBeats(entity.durationMs, safeBpm)
                        .coerceAtLeast(ArrangementTimelineMath.MIN_CLIP_DURATION_BEATS)
                } else {
                    entity.durationBeats.coerceAtLeast(ArrangementTimelineMath.MIN_CLIP_DURATION_BEATS)
                }
                ArrangementClip(
                    id = entity.id,
                    trackId = if (entity.trackId in validTrackIds) entity.trackId else fallbackTrackId,
                    name = entity.fileName,
                    sourceUri = uri,
                    startBeat = entity.startBeat.coerceAtLeast(0.0),
                    durationBeats = durBeats,
                    durationMs = entity.durationMs.coerceAtLeast(0L),
                    sampleRate = entity.sampleRate,
                    channels = entity.channelCount,
                    bitDepth = entity.bitDepth,
                    hasPersistablePermission = entity.hasPersistablePermission,
                    isSourceAccessible = true,
                    sourceStatusNote = null,
                    hasWaveformData = false
                )
            }

        val maxEndBeat = orderedClips.maxOfOrNull { it.endBeat } ?: 0.0
        val minBarsForClips = ceil(maxEndBeat / safeBeatsPerBar.toDouble()).toInt()
        val resolvedTotalBars = maxOf(project.totalBars, minBarsForClips, 8)
            .coerceAtMost(ArrangementTimelineMath.MAX_TOTAL_BARS)

        val snapMode = ArrangementSnapMode.entries.firstOrNull { it.name == project.snapModeName }
            ?: ArrangementSnapMode.BEAT

        return ArrangementState(
            projectId = project.id,
            projectName = project.name,
            createdAtMs = project.createdAt,
            lastModifiedAtMs = project.lastModifiedAt,
            bpm = safeBpm,
            beatsPerBar = safeBeatsPerBar,
            beatUnit = safeBeatUnit,
            totalBars = resolvedTotalBars,
            tracks = orderedTracks,
            clips = orderedClips,
            selectedTrackId = orderedTracks.firstOrNull()?.id,
            selectedClipId = null,
            playheadBeat = 0.0, // Always restore transport to a safe stopped state
            snapMode = snapMode,
            viewport = ArrangementViewport(
                zoomX = project.viewportZoomX.coerceIn(
                    ArrangementTimelineMath.MIN_ZOOM_X,
                    ArrangementTimelineMath.MAX_ZOOM_X
                ),
                scrollX = project.viewportScrollX.coerceAtLeast(0f)
            ),
            isImportingWavs = false,
            importFeedback = null,
            waveformsByUri = emptyMap()
        )
    }

    /**
     * Deep-copies a persisted project into an independent project bundle with brand-new IDs
     * for the project, every track, every clip, every bus, and every aux send while remapping
     * all routing connections accurately.
     */
    fun duplicateProjectBundle(
        source: ProjectWithArrangement,
        newName: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): ProjectWithArrangement {
        val newProjectId = "proj_${UUID.randomUUID()}"
        val resolvedName = newName?.trim()?.takeIf { it.isNotEmpty() }
            ?: "${source.project.name} (Copy)"

        // 1. Remap Bus IDs first so tracks, mixer settings, nested buses, and aux sends point to new IDs
        val busIdMap = mutableMapOf<String, String>()
        source.buses.sortedBy { it.sortOrder }.forEach { bus ->
            val type = MixerBusType.entries.firstOrNull { it.name == bus.busType } ?: MixerBusType.SUB_BUS
            busIdMap[bus.id] = MixerRoutingGraph.newBusId(type)
        }
        val duplicatedBuses = source.buses
            .sortedBy { it.sortOrder }
            .mapIndexed { idx, bus ->
                val newBusId = busIdMap[bus.id] ?: MixerRoutingGraph.newBusId(MixerBusType.SUB_BUS)
                val mappedOutput = if (bus.outputBusId == MixerRoutingGraph.MASTER_BUS_ID) {
                    MixerRoutingGraph.MASTER_BUS_ID
                } else {
                    busIdMap[bus.outputBusId] ?: MixerRoutingGraph.MASTER_BUS_ID
                }
                bus.copy(
                    id = newBusId,
                    projectId = newProjectId,
                    outputBusId = mappedOutput,
                    sortOrder = idx
                )
            }

        // 2. Remap Track IDs and their outputBusId
        val trackIdMap = mutableMapOf<String, String>()
        val duplicatedTracks = source.tracks
            .sortedBy { it.trackOrder }
            .mapIndexed { idx, trk ->
                val newTrackId = "trk_${UUID.randomUUID()}"
                trackIdMap[trk.id] = newTrackId
                val mappedOutput = if (trk.outputBusId == MixerRoutingGraph.MASTER_BUS_ID) {
                    MixerRoutingGraph.MASTER_BUS_ID
                } else {
                    busIdMap[trk.outputBusId] ?: MixerRoutingGraph.MASTER_BUS_ID
                }
                trk.copy(
                    id = newTrackId,
                    projectId = newProjectId,
                    trackOrder = idx,
                    outputBusId = mappedOutput
                )
            }

        val fallbackTrackId = duplicatedTracks.firstOrNull()?.id
        val duplicatedClips = source.clips
            .sortedWith(compareBy<AudioClipEntity> { it.clipOrder }.thenBy { it.startBeat })
            .mapIndexedNotNull { idx, clip ->
                val mappedTrackId = trackIdMap[clip.trackId] ?: fallbackTrackId ?: return@mapIndexedNotNull null
                clip.copy(
                    id = "clip_${UUID.randomUUID()}",
                    projectId = newProjectId,
                    trackId = mappedTrackId,
                    clipOrder = idx
                )
            }

        val duplicatedMixerSettings = source.mixerSettings?.let { ms ->
            ms.copy(
                projectId = newProjectId,
                midiOutputBusId = if (ms.midiOutputBusId == MixerRoutingGraph.MASTER_BUS_ID) {
                    MixerRoutingGraph.MASTER_BUS_ID
                } else {
                    busIdMap[ms.midiOutputBusId] ?: MixerRoutingGraph.MASTER_BUS_ID
                },
                metronomeOutputBusId = if (ms.metronomeOutputBusId == MixerRoutingGraph.MASTER_BUS_ID) {
                    MixerRoutingGraph.MASTER_BUS_ID
                } else {
                    busIdMap[ms.metronomeOutputBusId] ?: MixerRoutingGraph.MASTER_BUS_ID
                }
            )
        }

        val duplicatedSends = source.auxSends.mapNotNull { send ->
            val mappedAuxId = busIdMap[send.targetAuxBusId] ?: return@mapNotNull null
            val mappedSourceId = trackIdMap[send.sourceChannelId] ?: send.sourceChannelId
            send.copy(
                id = MixerRoutingGraph.newSendId(),
                projectId = newProjectId,
                sourceChannelId = mappedSourceId,
                targetAuxBusId = mappedAuxId
            )
        }

        val duplicatedProject = source.project.copy(
            id = newProjectId,
            name = resolvedName,
            createdAt = nowMs,
            lastModifiedAt = nowMs
        )
        val duplicatedAutoTune = source.autoTuneSettings?.copy(projectId = newProjectId)

        return ProjectWithArrangement(
            project = duplicatedProject,
            tracks = duplicatedTracks,
            clips = duplicatedClips,
            mixerSettings = duplicatedMixerSettings,
            buses = duplicatedBuses,
            auxSends = duplicatedSends,
            autoTuneSettings = duplicatedAutoTune
        )
    }

    fun createEmptyProjectBundle(
        name: String,
        bpm: Int = 120,
        beatsPerBar: Int = 4,
        beatUnit: Int = 4,
        sampleRate: Int = 44_100,
        nowMs: Long = System.currentTimeMillis()
    ): ProjectWithArrangement {
        val projectId = "proj_${UUID.randomUUID()}"
        val cleanName = name.trim().ifEmpty { "Untitled Arrangement" }
        val safeBpm = bpm.coerceIn(40, 240)
        val safeBpb = beatsPerBar.coerceIn(2, 12)
        val safeUnit = beatUnit.takeIf { it in setOf(2, 4, 8, 16) } ?: 4
        val totalBars = 16
        val durationMs = GlobalTransportMath.computeArrangementTotalDurationMs(
            clips = emptyList(),
            totalBars = totalBars,
            bpm = safeBpm,
            beatsPerBar = safeBpb
        )

        val tracks = listOf(
            AudioTrackEntity("trk_${UUID.randomUUID()}", projectId, "Drums", 0, colorName = ArrangementTrackColor.ELECTRIC_BLUE.name),
            AudioTrackEntity("trk_${UUID.randomUUID()}", projectId, "Bass", 1, colorName = ArrangementTrackColor.VIVID_VIOLET.name),
            AudioTrackEntity("trk_${UUID.randomUUID()}", projectId, "Keys / Synth", 2, colorName = ArrangementTrackColor.CYAN.name),
            AudioTrackEntity("trk_${UUID.randomUUID()}", projectId, "Audio 4", 3, colorName = ArrangementTrackColor.EMERALD.name)
        )

        val project = ProjectEntity(
            id = projectId,
            name = cleanName,
            createdAt = nowMs,
            lastModifiedAt = nowMs,
            bpm = safeBpm,
            beatsPerBar = safeBpb,
            beatUnit = safeUnit,
            totalBars = totalBars,
            sampleRate = sampleRate.coerceIn(8_000, 192_000),
            arrangementDurationMs = durationMs,
            snapModeName = ArrangementSnapMode.BEAT.name,
            viewportZoomX = 1f,
            viewportScrollX = 0f,
            schemaVersion = ProjectEntity.CURRENT_PROJECT_SCHEMA_VERSION
        )

        return ProjectWithArrangement(
            project = project,
            tracks = tracks,
            clips = emptyList()
        )
    }
}

/**
 * Repository coordinating all Room persistence operations for Arrangement projects, tracks,
 * audio clips, unified mixer settings, Sub-Buses, Auxiliary Return Buses, and Auxiliary Sends
 * through the single [StudioDatabase] instance.
 */
class ProjectRepository(
    private val database: StudioDatabase
) {
    private val projectDao: ProjectDao = database.projectDao()
    private val trackDao: AudioTrackDao = database.audioTrackDao()
    private val clipDao: AudioClipDao = database.audioClipDao()
    private val mixerSettingsDao: ProjectMixerSettingsDao = database.projectMixerSettingsDao()
    private val busDao: MixerBusDao = database.mixerBusDao()
    private val auxSendDao: MixerAuxSendDao = database.mixerAuxSendDao()
    private val autoTuneSettingsDao: ProjectAutoTuneSettingsDao = database.projectAutoTuneSettingsDao()

    val projectSummaries: Flow<List<ProjectSummaryRow>> = projectDao.observeProjectSummaries()

    suspend fun countProjects(): Int = withContext(Dispatchers.IO) {
        projectDao.countProjects()
    }

    suspend fun createNewProject(
        name: String,
        bpm: Int = 120,
        beatsPerBar: Int = 4,
        beatUnit: Int = 4,
        sampleRate: Int = 44_100
    ): Result<ArrangementState> = withContext(Dispatchers.IO) {
        runCatching {
            val bundle = ProjectPersistenceMapper.createEmptyProjectBundle(
                name = name,
                bpm = bpm,
                beatsPerBar = beatsPerBar,
                beatUnit = beatUnit,
                sampleRate = sampleRate
            )
            projectDao.saveFullProjectTransaction(
                project = bundle.project,
                tracks = bundle.tracks,
                clips = bundle.clips,
                mixerSettings = ProjectPersistenceMapper.toMixerSettingsEntity(
                    bundle.project.id,
                    AudioMixerConfig()
                ),
                buses = emptyList(),
                auxSends = emptyList(),
                autoTuneSettings = ProjectPersistenceMapper.toAutoTuneSettingsEntity(
                    bundle.project.id,
                    AutoTuneQuantizerConfig()
                )
            )
            ProjectPersistenceMapper.toArrangementState(bundle)
        }
    }

    suspend fun saveArrangementProject(
        state: ArrangementState,
        sampleRate: Int = 44_100,
        mixerConfig: AudioMixerConfig? = null,
        routingState: MixerRoutingState = MixerRoutingState(),
        autoTuneConfig: AutoTuneQuantizerConfig? = null
    ): Result<ArrangementState> = withContext(Dispatchers.IO) {
        runCatching {
            val bundle = ProjectPersistenceMapper.toEntities(
                state = state,
                sampleRate = sampleRate,
                mixerConfig = mixerConfig,
                routingState = routingState,
                autoTuneConfig = autoTuneConfig
            )
            projectDao.saveFullProjectTransaction(
                project = bundle.project,
                tracks = bundle.tracks,
                clips = bundle.clips,
                mixerSettings = bundle.mixerSettings,
                buses = bundle.buses,
                auxSends = bundle.auxSends,
                autoTuneSettings = bundle.autoTuneSettings
            )
            state.copy(
                projectId = bundle.project.id,
                projectName = bundle.project.name,
                createdAtMs = bundle.project.createdAt,
                lastModifiedAtMs = bundle.project.lastModifiedAt
            )
        }
    }

    suspend fun loadProject(projectId: String): Result<ArrangementState> =
        loadProjectWithMixer(projectId).map { it.arrangementState }

    suspend fun loadProjectWithMixer(projectId: String): Result<LoadedProjectBundle> =
        withContext(Dispatchers.IO) {
            runCatching {
                val project = projectDao.getProjectById(projectId)
                    ?: throw IllegalStateException("Project not found in database.")
                val tracks = trackDao.getTracksForProject(projectId)
                val clips = clipDao.getClipsForProject(projectId)
                val mixerEntity = mixerSettingsDao.getForProject(projectId)
                val buses = busDao.getBusesForProject(projectId)
                val sends = auxSendDao.getSendsForProject(projectId)
                val autoTuneEntity = autoTuneSettingsDao.getForProject(projectId)
                val bundle = ProjectWithArrangement(
                    project = project,
                    tracks = tracks,
                    clips = clips,
                    mixerSettings = mixerEntity,
                    buses = buses,
                    auxSends = sends,
                    autoTuneSettings = autoTuneEntity
                )
                val routing = ProjectPersistenceMapper.toRoutingState(buses, sends)
                val validSubIds = routing.subBuses.map { it.id }.toSet()
                LoadedProjectBundle(
                    arrangementState = ProjectPersistenceMapper.toArrangementState(bundle),
                    mixerConfig = mixerEntity?.let {
                        ProjectPersistenceMapper.toMixerConfig(it, validSubBusIds = validSubIds)
                    },
                    routingState = routing,
                    autoTuneConfig = ProjectPersistenceMapper.toAutoTuneQuantizerConfig(autoTuneEntity)
                )
            }
        }

    suspend fun loadLastOrMostRecentProject(preferredProjectId: String?): Result<ArrangementState?> =
        loadLastOrMostRecentProjectWithMixer(preferredProjectId).map { it?.arrangementState }

    suspend fun loadLastOrMostRecentProjectWithMixer(
        preferredProjectId: String?
    ): Result<LoadedProjectBundle?> = withContext(Dispatchers.IO) {
        runCatching {
            val targetProject = preferredProjectId?.let { projectDao.getProjectById(it) }
                ?: projectDao.getMostRecentProject()
                ?: return@runCatching null
            val tracks = trackDao.getTracksForProject(targetProject.id)
            val clips = clipDao.getClipsForProject(targetProject.id)
            val mixerEntity = mixerSettingsDao.getForProject(targetProject.id)
            val buses = busDao.getBusesForProject(targetProject.id)
            val sends = auxSendDao.getSendsForProject(targetProject.id)
            val autoTuneEntity = autoTuneSettingsDao.getForProject(targetProject.id)
            val bundle = ProjectWithArrangement(
                project = targetProject,
                tracks = tracks,
                clips = clips,
                mixerSettings = mixerEntity,
                buses = buses,
                auxSends = sends,
                autoTuneSettings = autoTuneEntity
            )
            val routing = ProjectPersistenceMapper.toRoutingState(buses, sends)
            val validSubIds = routing.subBuses.map { it.id }.toSet()
            LoadedProjectBundle(
                arrangementState = ProjectPersistenceMapper.toArrangementState(bundle),
                mixerConfig = mixerEntity?.let {
                    ProjectPersistenceMapper.toMixerConfig(it, validSubBusIds = validSubIds)
                },
                routingState = routing,
                autoTuneConfig = ProjectPersistenceMapper.toAutoTuneQuantizerConfig(autoTuneEntity)
            )
        }
    }

    suspend fun renameProject(projectId: String, newName: String): Result<Long> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanName = newName.trim().ifEmpty {
                    throw IllegalArgumentException("Project name cannot be empty.")
                }
                val now = System.currentTimeMillis()
                projectDao.renameProject(projectId, cleanName, now)
                now
            }
        }

    suspend fun duplicateProject(
        sourceProjectId: String,
        customName: String? = null
    ): Result<ProjectEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val sourceProject = projectDao.getProjectById(sourceProjectId)
                ?: throw IllegalStateException("Source project not found.")
            val sourceTracks = trackDao.getTracksForProject(sourceProjectId)
            val sourceClips = clipDao.getClipsForProject(sourceProjectId)
            val sourceMixer = mixerSettingsDao.getForProject(sourceProjectId)
            val sourceBuses = busDao.getBusesForProject(sourceProjectId)
            val sourceSends = auxSendDao.getSendsForProject(sourceProjectId)
            val sourceAutoTune = autoTuneSettingsDao.getForProject(sourceProjectId)
            val copyBundle = ProjectPersistenceMapper.duplicateProjectBundle(
                source = ProjectWithArrangement(
                    project = sourceProject,
                    tracks = sourceTracks,
                    clips = sourceClips,
                    mixerSettings = sourceMixer,
                    buses = sourceBuses,
                    auxSends = sourceSends,
                    autoTuneSettings = sourceAutoTune
                ),
                newName = customName
            )
            projectDao.saveFullProjectTransaction(
                project = copyBundle.project,
                tracks = copyBundle.tracks,
                clips = copyBundle.clips,
                mixerSettings = copyBundle.mixerSettings,
                buses = copyBundle.buses,
                auxSends = copyBundle.auxSends,
                autoTuneSettings = copyBundle.autoTuneSettings
            )
            copyBundle.project
        }
    }

    /**
     * Deletes the project record from Room (cascading tracks, clips, mixer settings, buses, and sends).
     * Deliberately NEVER modifies or deletes the user's original audio files on storage.
     */
    suspend fun deleteProject(projectId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            projectDao.deleteProjectById(projectId)
        }
    }
}
