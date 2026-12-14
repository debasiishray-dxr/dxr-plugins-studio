package studio.dxr.pluginstudio.arrangement

import studio.dxr.pluginstudio.audio.AudioMixerConfig
import studio.dxr.pluginstudio.audio.MixerAuxSend
import studio.dxr.pluginstudio.audio.MixerBusConfig
import studio.dxr.pluginstudio.audio.MixerRoutingGraph
import studio.dxr.pluginstudio.audio.MixerRoutingState
import studio.dxr.pluginstudio.audio.MixerSourceType
import studio.dxr.pluginstudio.audio.PcmAudioSource
import studio.dxr.pluginstudio.audio.UnifiedAudioMixer
import studio.dxr.pluginstudio.audio.UnifiedMixerChannel
import studio.dxr.pluginstudio.audio.UnifiedMixerSnapshot
import studio.dxr.pluginstudio.audio.decoder.DxrAudioDecoderOpener
import studio.dxr.pluginstudio.audio.decoder.DxrStreamingPcmResampler
import studio.dxr.pluginstudio.audio.encoder.DxrAudioStreamEncoderFactory
import studio.dxr.pluginstudio.audio.encoder.DxrExportAudioFormat
import studio.dxr.pluginstudio.audio.encoder.DxrExportChannelLayout
import studio.dxr.pluginstudio.audio.encoder.DxrExportEncoderSpec
import studio.dxr.pluginstudio.model.ArrangementClip
import studio.dxr.pluginstudio.model.ArrangementState
import studio.dxr.pluginstudio.model.ArrangementTimelineMath
import studio.dxr.pluginstudio.model.ArrangementTrack
import studio.dxr.pluginstudio.model.ArrangementTrackColor
import java.io.Closeable
import java.io.File
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min

/**
 * Export timeline range mode for Selected Arrangement Tracks Export.
 */
enum class ArrangementExportRangeMode(
    val label: String,
    val description: String
) {
    SELECTED_CLIPS(
        label = "Selected Clips Range",
        description = "From earliest clip start to latest clip end across selected tracks"
    ),
    ENTIRE_ARRANGEMENT(
        label = "Entire Arrangement Range",
        description = "From bar 1 (0:00) through arrangement end, preserving leading/trailing silence"
    )
}

/**
 * UI and planning metadata for one eligible Arrangement audio track available for export.
 */
data class ArrangementExportTrackOption(
    val trackId: String,
    val trackNumber: Int,
    val trackName: String,
    val color: ArrangementTrackColor,
    val clipCount: Int,
    val accessibleClipCount: Int,
    val inaccessibleClipCount: Int,
    val formatSummary: String,
    val channelSummary: String,
    val isMuted: Boolean,
    val isSoloed: Boolean,
    val outputBusId: String,
    val outputBusName: String,
    val isAudibleInExport: Boolean,
    val audibilityWarning: String? = null,
    val sourceUris: Set<String> = emptySet()
)

/**
 * Exact beat- and sample-accurate timeline span computed for an export operation.
 */
data class ArrangementExportRange(
    val mode: ArrangementExportRangeMode,
    val startBeat: Double,
    val endBeat: Double,
    val startFrame: Long,
    val endFrame: Long,
    val totalFrames: Long,
    val durationMs: Long,
    val beatsPerBar: Int
) {
    val durationSeconds: Double get() = durationMs / 1000.0

    fun summaryLabel(): String {
        val startStr = ArrangementTimelineMath.formatBarBeat(startBeat, beatsPerBar)
        val endStr = ArrangementTimelineMath.formatBarBeat(endBeat, beatsPerBar)
        val durStr = ArrangementTimelineMath.formatTimeSeconds(durationSeconds, showTenths = true)
        return "$startStr → $endStr ($durStr)"
    }
}

/**
 * User-configurable settings for Selected Arrangement Tracks Export.
 */
data class ArrangementExportSettings(
    val fileName: String = "DXR_Project_SelectedTracks_Export",
    val format: DxrExportAudioFormat = DxrExportAudioFormat.WAV,
    val sampleRate: Int = DxrExportAudioFormat.WAV.defaultSampleRate,
    val bitDepth: Int = DxrExportAudioFormat.WAV.defaultBitDepth,
    val bitrateKbps: Int = DxrExportAudioFormat.WAV.defaultBitrateKbps,
    val channelLayout: DxrExportChannelLayout = DxrExportChannelLayout.STEREO,
    val rangeMode: ArrangementExportRangeMode = ArrangementExportRangeMode.SELECTED_CLIPS
) {
    fun normalizedForFormat(newFormat: DxrExportAudioFormat): ArrangementExportSettings {
        return copy(
            format = newFormat,
            sampleRate = newFormat.coerceSampleRate(sampleRate),
            bitDepth = newFormat.coerceBitDepth(bitDepth),
            bitrateKbps = newFormat.coerceBitrateKbps(bitrateKbps)
        )
    }

    fun sanitizedBaseName(): String {
        val cleaned = fileName
            .trim()
            .replace(Regex("\\.(wav|flac|mp3)$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[^A-Za-z0-9._\\- ]+"), "_")
            .replace(Regex("\\s+"), "_")
            .replace(Regex("_+"), "_")
            .trim('_')
        return cleaned.ifBlank { "DXR_SelectedTracks_Export" }
    }

    fun fullFileName(): String = "${sanitizedBaseName()}.${format.extension}"

    fun toEncoderSpec(expectedTotalFrames: Long): DxrExportEncoderSpec {
        return DxrExportEncoderSpec(
            format = format,
            sampleRate = format.coerceSampleRate(sampleRate),
            channelLayout = channelLayout,
            bitDepth = format.coerceBitDepth(bitDepth),
            bitrateKbps = format.coerceBitrateKbps(bitrateKbps),
            expectedTotalFrames = expectedTotalFrames
        )
    }
}

/**
 * Complete validated export plan calculated purely from immutable Arrangement + Mixer snapshots.
 */
data class ArrangementExportPlan(
    val eligibleTracks: List<ArrangementExportTrackOption>,
    val selectedTrackIds: Set<String>,
    val excludedEmptyTrackCount: Int,
    val excludedInaccessibleClipCount: Int,
    val range: ArrangementExportRange?,
    val selectedClips: List<ScheduledExportClip>,
    val warnings: List<String>,
    val validationError: String? = null
) {
    val selectedTrackCount: Int get() = selectedTrackIds.size
    val canExport: Boolean
        get() = validationError == null &&
            selectedTrackIds.isNotEmpty() &&
            selectedClips.isNotEmpty() &&
            range != null &&
            range.totalFrames > 0L
}

/**
 * Frame-accurate scheduled clip bound to one selected Arrangement audio track.
 */
data class ScheduledExportClip(
    val clipId: String,
    val trackId: String,
    val name: String,
    val sourceUri: String,
    val startOutputFrame: Long,
    val durationOutputFrames: Long
) {
    val endOutputFrame: Long get() = startOutputFrame + durationOutputFrames
}

/**
 * Real-time progress snapshot published from the background export worker.
 */
data class ArrangementExportProgress(
    val framesRendered: Long,
    val totalFrames: Long,
    val elapsedMs: Long,
    val estimatedRemainingMs: Long?,
    val phaseLabel: String
) {
    val fraction: Float
        get() = if (totalFrames > 0L) {
            (framesRendered.toDouble() / totalFrames.toDouble()).toFloat().coerceIn(0f, 1f)
        } else 0f

    val percent: Int get() = (fraction * 100f).toInt().coerceIn(0, 100)
}

/**
 * Final verified metrics returned only after encoder finalization and disk flush succeed.
 */
data class ArrangementExportResult(
    val outputTarget: String,
    val displayFileName: String,
    val format: DxrExportAudioFormat,
    val sampleRate: Int,
    val channels: Int,
    val bitDepth: Int,
    val bitrateKbps: Int,
    val framesRendered: Long,
    val durationMs: Long,
    val bytesWritten: Long,
    val peakLinear: Float,
    val peakDb: Float,
    val hadClipping: Boolean,
    val elapsedMs: Long,
    val peakNativeHeapBytes: Long,
    val selectedTrackCount: Int,
    val includedClipCount: Int,
    val rangeMode: ArrangementExportRangeMode
)

/**
 * Pure JVM-testable planner for Selected Arrangement Tracks Export.
 *
 * Guarantees:
 * - Strictly enumerates Arrangement audio tracks with at least one accessible audio clip.
 * - Never includes MIDI instrument tracks, Sampler voices, metronome, or live microphone input.
 * - Never mutates [ArrangementState], [AudioMixerConfig], or [MixerRoutingState].
 * - Computes exact sample-accurate range spans honoring project BPM and time signature.
 * - Surfaces clear audibility warnings when muted/solo-silenced tracks or muted buses are selected.
 */
object ArrangementExportPlanner {

    fun defaultFileName(projectName: String): String {
        val cleanProject = projectName
            .trim()
            .replace(Regex("[^A-Za-z0-9._\\- ]+"), "_")
            .replace(Regex("\\s+"), "_")
            .replace(Regex("_+"), "_")
            .trim('_')
            .ifBlank { "DXR_Project" }
        return "${cleanProject}_SelectedTracks_Export"
    }

    fun buildPlan(
        arrangement: ArrangementState,
        mixerConfig: AudioMixerConfig,
        routingState: MixerRoutingState,
        selectedTrackIds: Set<String>,
        settings: ArrangementExportSettings
    ): ArrangementExportPlan {
        val sampleRate = settings.format.coerceSampleRate(settings.sampleRate)
        val busById = routingState.buses.associateBy { it.id }

        var excludedEmptyTracks = 0
        var excludedInaccessibleClips = 0

        val eligiblePairs = mutableListOf<Pair<ArrangementTrack, List<ArrangementClip>>>()
        for (track in arrangement.tracks.sortedBy { it.number }) {
            val trackClips = arrangement.clips.filter { it.trackId == track.id }
            val accessible = trackClips.filter { !it.sourceUri.isNullOrBlank() && it.isSourceAccessible }
            val inaccessible = trackClips.size - accessible.size
            excludedInaccessibleClips += inaccessible
            if (accessible.isEmpty()) {
                excludedEmptyTracks++
                continue
            }
            eligiblePairs.add(track to accessible)
        }

        val eligibleIds = eligiblePairs.map { it.first.id }.toSet()
        val effectiveSelectedIds = selectedTrackIds.intersect(eligibleIds)

        // Build filtered export mixer snapshot for the currently selected tracks so UI audibility
        // indicators match the exact UnifiedAudioMixer DSP routing plan 100%.
        val selectedSnapshot = buildExportMixerSnapshot(
            arrangement = arrangement,
            mixerConfig = mixerConfig,
            routingState = routingState,
            selectedTrackIds = effectiveSelectedIds
        )
        val compiledPlan = MixerRoutingGraph.compileRoutingPlan(
            channels = selectedSnapshot.channels,
            buses = selectedSnapshot.buses,
            auxSends = selectedSnapshot.auxSends
        )

        val anyProjectSolo = arrangement.tracks.any { it.isSoloed } || routingState.buses.any { it.soloed }
        val anySelectedSolo = eligiblePairs.any { (t, _) -> t.id in effectiveSelectedIds && t.isSoloed } ||
            routingState.buses.any { it.soloed }

        val options = eligiblePairs.map { (track, accessibleClips) ->
            val allTrackClips = arrangement.clips.filter { it.trackId == track.id }
            val formats = accessibleClips.map { inferFormatBadge(it) }.distinct()
            val formatSummary = formats.joinToString(" + ")

            val chLabels = accessibleClips.mapNotNull { clip ->
                when (clip.channels) {
                    1 -> "Mono"
                    2 -> "Stereo"
                    null -> null
                    else -> "${clip.channels}ch"
                }
            }.distinct()
            val channelSummary = when {
                chLabels.isEmpty() -> "Audio"
                chLabels.size == 1 -> chLabels.first()
                else -> chLabels.joinToString(" / ")
            }

            val route = compiledPlan.channelRoutes[track.id]
            val targetBus = busById[track.outputBusId]
            val busName = targetBus?.name ?: MixerRoutingGraph.MASTER_BUS_LABEL
            val targetBusMuted = isBusChainMuted(track.outputBusId, busById)
            val isSelected = track.id in effectiveSelectedIds

            val isAudible = if (isSelected && route != null) {
                val dryAudible = route.dryAudible && !targetBusMuted && !mixerConfig.masterMuted
                val anySendAudible = route.sends.any { send ->
                    send.audible && !isBusChainMuted(send.targetAuxBusId, busById) && !mixerConfig.masterMuted
                }
                dryAudible || anySendAudible
            } else {
                !track.isMuted && !targetBusMuted && !mixerConfig.masterMuted &&
                    (!anyProjectSolo || track.isSoloed)
            }

            val warning = when {
                mixerConfig.masterMuted -> "Master bus is muted — export will be silent"
                track.isMuted -> "Track is muted (contributes silence)"
                targetBusMuted -> "Routed Sub-Bus \"$busName\" is muted"
                isSelected && anySelectedSolo && !track.isSoloed -> "Silenced by active Solo on another selected track"
                !isSelected && anyProjectSolo && !track.isSoloed -> "Not soloed while project Solo is active"
                else -> null
            }

            ArrangementExportTrackOption(
                trackId = track.id,
                trackNumber = track.number,
                trackName = track.name,
                color = track.color,
                clipCount = allTrackClips.size,
                accessibleClipCount = accessibleClips.size,
                inaccessibleClipCount = allTrackClips.size - accessibleClips.size,
                formatSummary = formatSummary,
                channelSummary = channelSummary,
                isMuted = track.isMuted,
                isSoloed = track.isSoloed,
                outputBusId = track.outputBusId,
                outputBusName = busName,
                isAudibleInExport = isAudible,
                audibilityWarning = warning,
                sourceUris = accessibleClips.mapNotNull { it.sourceUri }.toSet()
            )
        }

        // Schedule clips belonging strictly to selected tracks
        val scheduledSelectedClips = eligiblePairs
            .filter { (track, _) -> track.id in effectiveSelectedIds }
            .flatMap { (track, clips) ->
                clips.map { clip ->
                    val startFrame = ArrangementTimelineScheduler.beatsToOutputFrames(
                        beats = clip.startBeat,
                        bpm = arrangement.bpm,
                        outputSampleRate = sampleRate
                    )
                    val durationFrames = if (clip.durationMs > 0L) {
                        ArrangementTimelineScheduler.msToOutputFrames(clip.durationMs, sampleRate)
                    } else {
                        ArrangementTimelineScheduler.beatsToOutputFrames(clip.durationBeats, arrangement.bpm, sampleRate)
                    }.coerceAtLeast(1L)
                    ScheduledExportClip(
                        clipId = clip.id,
                        trackId = track.id,
                        name = clip.name,
                        sourceUri = clip.sourceUri!!,
                        startOutputFrame = startFrame,
                        durationOutputFrames = durationFrames
                    )
                }
            }
            .sortedWith(compareBy<ScheduledExportClip> { it.startOutputFrame }.thenBy { it.clipId })

        val range = if (scheduledSelectedClips.isNotEmpty()) {
            computeRange(
                arrangement = arrangement,
                selectedClips = scheduledSelectedClips,
                mode = settings.rangeMode,
                sampleRate = sampleRate
            )
        } else {
            null
        }

        val warnings = buildList {
            if (mixerConfig.masterMuted) {
                add("Master bus is muted — exported file will be silent unless Master is unmuted.")
            }
            val selectedOptions = options.filter { it.trackId in effectiveSelectedIds }
            val silentSelected = selectedOptions.filter { !it.isAudibleInExport }
            if (selectedOptions.isNotEmpty() && silentSelected.size == selectedOptions.size && !mixerConfig.masterMuted) {
                add("All selected tracks are currently muted or silenced by Solo — export will render silence.")
            } else if (silentSelected.isNotEmpty() && !mixerConfig.masterMuted) {
                add(
                    "${silentSelected.size} selected track(s) are muted or silenced by Solo: " +
                        silentSelected.joinToString(", ") { it.trackName }
                )
            }
            val inaccessibleInSelected = selectedOptions.sumOf { it.inaccessibleClipCount }
            if (inaccessibleInSelected > 0) {
                add("$inaccessibleInSelected inaccessible clip(s) on selected tracks will be skipped.")
            }
        }

        val validationError = when {
            options.isEmpty() -> "No arrangement audio tracks with playable WAV, MP3, or FLAC clips are available to export."
            effectiveSelectedIds.isEmpty() -> "Select at least one audio track to export."
            scheduledSelectedClips.isEmpty() -> "Selected tracks contain no accessible audio clips."
            else -> null
        }

        return ArrangementExportPlan(
            eligibleTracks = options,
            selectedTrackIds = effectiveSelectedIds,
            excludedEmptyTrackCount = excludedEmptyTracks,
            excludedInaccessibleClipCount = excludedInaccessibleClips,
            range = range,
            selectedClips = scheduledSelectedClips,
            warnings = warnings,
            validationError = validationError
        )
    }

    /**
     * Builds a dedicated, isolated [UnifiedMixerSnapshot] containing ONLY the selected
     * arrangement audio tracks, the project's Sub-Buses / Aux Return Buses, ONLY Aux Sends
     * sourced from selected tracks, and the Master Bus config.
     *
     * Unselected tracks, MIDI instrument channel, Sampler voices, and Metronome channel are
     * completely omitted so they are structurally guaranteed to contribute 0.0f.
     */
    fun buildExportMixerSnapshot(
        arrangement: ArrangementState,
        mixerConfig: AudioMixerConfig,
        routingState: MixerRoutingState,
        selectedTrackIds: Set<String>
    ): UnifiedMixerSnapshot {
        val selectedTrackChannels = arrangement.tracks
            .filter { it.id in selectedTrackIds }
            .sortedBy { it.number }
            .map { track ->
                UnifiedMixerChannel(
                    id = track.id,
                    name = track.name,
                    sourceType = MixerSourceType.AUDIO_TRACK,
                    volume = track.volume.coerceIn(0f, 1f),
                    gainDb = track.gainDb.coerceIn(-24f, 12f),
                    pan = track.pan.coerceIn(-1f, 1f),
                    muted = track.isMuted,
                    soloed = track.isSoloed,
                    isConnectedToDsp = true,
                    outputBusId = track.outputBusId
                )
            }

        val filteredSends: List<MixerAuxSend> = routingState.auxSends.filter { send ->
            send.sourceChannelId in selectedTrackIds
        }

        val master = UnifiedMixerSnapshot.fromLegacyAndTracks(
            legacy = mixerConfig,
            audioTracks = emptyList(),
            routing = MixerRoutingState()
        ).master

        return UnifiedMixerSnapshot(
            channels = selectedTrackChannels,
            master = master,
            buses = routingState.buses,
            auxSends = filteredSends
        )
    }

    fun computeRange(
        arrangement: ArrangementState,
        selectedClips: List<ScheduledExportClip>,
        mode: ArrangementExportRangeMode,
        sampleRate: Int
    ): ArrangementExportRange {
        val safeRate = sampleRate.coerceIn(8_000, 192_000)
        val bpb = arrangement.safeBeatsPerBar
        return when (mode) {
            ArrangementExportRangeMode.SELECTED_CLIPS -> {
                val startFrame = selectedClips.minOf { it.startOutputFrame }.coerceAtLeast(0L)
                val endFrame = selectedClips.maxOf { it.endOutputFrame }.coerceAtLeast(startFrame + 1L)
                val totalFrames = (endFrame - startFrame).coerceAtLeast(1L)
                ArrangementExportRange(
                    mode = mode,
                    startBeat = ArrangementTimelineScheduler.outputFramesToBeats(startFrame, arrangement.bpm, safeRate),
                    endBeat = ArrangementTimelineScheduler.outputFramesToBeats(endFrame, arrangement.bpm, safeRate),
                    startFrame = startFrame,
                    endFrame = endFrame,
                    totalFrames = totalFrames,
                    durationMs = ArrangementTimelineScheduler.outputFramesToMs(totalFrames, safeRate),
                    beatsPerBar = bpb
                )
            }
            ArrangementExportRangeMode.ENTIRE_ARRANGEMENT -> {
                val barTotalFrames = ArrangementTimelineScheduler.beatsToOutputFrames(
                    beats = arrangement.totalBars.coerceAtLeast(4) * bpb.toDouble(),
                    bpm = arrangement.bpm,
                    outputSampleRate = safeRate
                )
                val maxSelectedEnd = selectedClips.maxOfOrNull { it.endOutputFrame } ?: 0L
                val maxAnyClipEnd = arrangement.clips
                    .filter { !it.sourceUri.isNullOrBlank() && it.isSourceAccessible }
                    .maxOfOrNull { clip ->
                        val s = ArrangementTimelineScheduler.beatsToOutputFrames(clip.startBeat, arrangement.bpm, safeRate)
                        val d = if (clip.durationMs > 0L) {
                            ArrangementTimelineScheduler.msToOutputFrames(clip.durationMs, safeRate)
                        } else {
                            ArrangementTimelineScheduler.beatsToOutputFrames(clip.durationBeats, arrangement.bpm, safeRate)
                        }
                        s + d
                    } ?: 0L
                val endFrame = max(barTotalFrames, max(maxSelectedEnd, maxAnyClipEnd)).coerceAtLeast(1L)
                ArrangementExportRange(
                    mode = mode,
                    startBeat = 0.0,
                    endBeat = ArrangementTimelineScheduler.outputFramesToBeats(endFrame, arrangement.bpm, safeRate),
                    startFrame = 0L,
                    endFrame = endFrame,
                    totalFrames = endFrame,
                    durationMs = ArrangementTimelineScheduler.outputFramesToMs(endFrame, safeRate),
                    beatsPerBar = bpb
                )
            }
        }
    }

    private fun isBusChainMuted(startBusId: String, busById: Map<String, MixerBusConfig>): Boolean {
        var cursor = startBusId
        val visited = HashSet<String>()
        while (cursor != MixerRoutingGraph.MASTER_BUS_ID && visited.add(cursor)) {
            val bus = busById[cursor] ?: return false
            if (bus.muted) return true
            cursor = bus.outputBusId
        }
        return false
    }

    private fun inferFormatBadge(clip: ArrangementClip): String {
        val text = "${clip.name} ${clip.sourceUri.orEmpty()}".lowercase(Locale.US)
        return when {
            text.contains(".flac") -> "FLAC"
            text.contains(".mp3") -> "MP3"
            text.contains(".wav") || text.contains(".wave") -> "WAV"
            else -> "AUDIO"
        }
    }
}

/**
 * Bounded, lazy-opening offline [PcmAudioSource] for a single selected Arrangement audio track.
 *
 * - Reuses the shared studio [DxrAudioDecoderOpener] + [DxrStreamingPcmResampler] (WAV, MP3, FLAC).
 * - Opens each clip's decoder lazily when the offline render cursor enters the clip and closes it
 *   immediately upon leaving the clip so memory stays strictly bounded regardless of track length.
 * - Supports multiple sequential or overlapping clips on the same track with 32-frame boundary
 *   click-free micro-fades.
 */
internal class OfflineTrackClipPcmSource(
    override val channelId: String,
    clips: List<ScheduledExportClip>,
    private val outputSampleRate: Int,
    private val decoderOpener: DxrAudioDecoderOpener,
    private val maxBlockSizeFrames: Int,
    private val isCancelled: () -> Boolean
) : PcmAudioSource, Closeable {

    override val sourceType: MixerSourceType = MixerSourceType.AUDIO_TRACK

    private class ActiveClipCursor(
        val clip: ScheduledExportClip,
        val decoder: studio.dxr.pluginstudio.autotune.decoder.DxrPcmAudioDecoder,
        val resampler: DxrStreamingPcmResampler,
        var nextExpectedOutputFrame: Long
    )

    private val sortedClips: List<ScheduledExportClip> = clips.sortedBy { it.startOutputFrame }
    private val activeCursors = LinkedHashMap<String, ActiveClipCursor>()
    private val scratchLeft = FloatArray(maxBlockSizeFrames)
    private val scratchRight = FloatArray(maxBlockSizeFrames)
    private var maxObservedNativeHeapBytes = 0L

    val peakNativeHeapBytes: Long get() = maxObservedNativeHeapBytes

    override fun renderPcmBlock(
        outLeft: FloatArray,
        outRight: FloatArray,
        frameCount: Int,
        sampleRate: Int,
        transportFrame: Long,
        isTransportPlaying: Boolean
    ): Int {
        if (!isTransportPlaying || frameCount <= 0) return 0
        val frames = min(frameCount, min(maxBlockSizeFrames, min(outLeft.size, outRight.size)))
        val blockEnd = transportFrame + frames.toLong()
        var activeClipCount = 0

        // Close any active clip whose window has finished
        val iter = activeCursors.entries.iterator()
        while (iter.hasNext()) {
            val cursor = iter.next().value
            if (cursor.clip.endOutputFrame <= transportFrame) {
                maxObservedNativeHeapBytes = max(maxObservedNativeHeapBytes, cursor.decoder.peakNativeHeapBytes())
                runCatching { cursor.resampler.close() }
                iter.remove()
            }
        }

        for (i in sortedClips.indices) {
            if (isCancelled()) break
            val clip = sortedClips[i]
            if (clip.startOutputFrame >= blockEnd) break
            if (clip.endOutputFrame <= transportFrame) continue

            val overlapStart = max(transportFrame, clip.startOutputFrame)
            val overlapEnd = min(blockEnd, clip.endOutputFrame)
            val overlapFrames = (overlapEnd - overlapStart).toInt()
            if (overlapFrames <= 0) continue

            val cursor = activeCursors[clip.clipId] ?: openClipCursor(clip, overlapStart) ?: continue
            if (cursor.nextExpectedOutputFrame != overlapStart) {
                val relOut = (overlapStart - clip.startOutputFrame).coerceAtLeast(0L)
                cursor.resampler.seekToSourcePosition(relOut.toDouble() * cursor.resampler.stepRatio)
                cursor.nextExpectedOutputFrame = overlapStart
            }

            val got = cursor.resampler.readStereoResampled(
                outLeft = scratchLeft,
                outRight = scratchRight,
                maxOutputFrames = overlapFrames,
                isCancelled = isCancelled
            )
            cursor.nextExpectedOutputFrame += got.toLong()
            maxObservedNativeHeapBytes = max(maxObservedNativeHeapBytes, cursor.decoder.peakNativeHeapBytes())
            if (got <= 0) continue

            val destOffset = (overlapStart - transportFrame).toInt()
            val fadeFrames = min(BOUNDARY_FADE_FRAMES, (clip.durationOutputFrames / 2L).toInt())
            for (k in 0 until got) {
                val clipFrame = (overlapStart - clip.startOutputFrame) + k.toLong()
                var env = 1f
                if (fadeFrames > 0) {
                    if (clipFrame < fadeFrames) {
                        env = (clipFrame + 1L).toFloat() / fadeFrames.toFloat()
                    } else {
                        val rem = clip.durationOutputFrames - 1L - clipFrame
                        if (rem < fadeFrames) {
                            env = (rem + 1L).coerceAtLeast(0L).toFloat() / fadeFrames.toFloat()
                        }
                    }
                }
                outLeft[destOffset + k] += scratchLeft[k] * env
                outRight[destOffset + k] += scratchRight[k] * env
            }
            activeClipCount++

            if (overlapEnd >= clip.endOutputFrame) {
                maxObservedNativeHeapBytes = max(maxObservedNativeHeapBytes, cursor.decoder.peakNativeHeapBytes())
                runCatching { cursor.resampler.close() }
                activeCursors.remove(clip.clipId)
            }
        }

        return activeClipCount
    }

    private fun openClipCursor(clip: ScheduledExportClip, startFrame: Long): ActiveClipCursor? {
        val decoderResult = decoderOpener.open(clip.sourceUri)
        val decoder = decoderResult.getOrElse { return null }
        maxObservedNativeHeapBytes = max(maxObservedNativeHeapBytes, decoder.peakNativeHeapBytes())
        val resampler = DxrStreamingPcmResampler(
            decoder = decoder,
            outputSampleRate = outputSampleRate,
            sourceChunkFrames = 2048
        )
        val relOut = (startFrame - clip.startOutputFrame).coerceAtLeast(0L)
        if (relOut > 0L) {
            resampler.seekToSourcePosition(relOut.toDouble() * resampler.stepRatio)
        }
        val cursor = ActiveClipCursor(
            clip = clip,
            decoder = decoder,
            resampler = resampler,
            nextExpectedOutputFrame = startFrame
        )
        activeCursors[clip.clipId] = cursor
        return cursor
    }

    override fun close() {
        activeCursors.values.forEach { cursor ->
            runCatching {
                maxObservedNativeHeapBytes = max(maxObservedNativeHeapBytes, cursor.decoder.peakNativeHeapBytes())
            }
            runCatching { cursor.resampler.close() }
        }
        activeCursors.clear()
    }

    companion object {
        private const val BOUNDARY_FADE_FRAMES = 32
    }
}

/**
 * Real-time-independent offline renderer for Selected Arrangement Tracks Export.
 *
 * Architecture:
 * - Reuses a dedicated offline [UnifiedAudioMixer] instance (`smoothingTimeMs = 0f`) populated with
 *   a filtered [UnifiedMixerSnapshot] containing ONLY selected arrangement audio tracks, active
 *   Sub-Buses, Aux Sends sourced from selected tracks, and the Master Bus (EQ + gain + pan + volume
 *   + headroom soft limiter).
 * - Never touches live playback state, live `AudioTrack`, live mixer controls, or project state.
 * - Renders bounded 2048-frame blocks (`~46 ms` at 44.1 kHz) straight into [DxrAudioStreamEncoder]
 *   (WAV 16/24-bit, FLAC 16/24-bit, or MP3 128–320 kbps).
 * - Checks cancellation on every block, closes all decoders and encoder unconditionally, and deletes
 *   any partial output file on cancellation or failure.
 */
class ArrangementTrackExporter(
    private val decoderOpener: DxrAudioDecoderOpener,
    private val blockSizeFrames: Int = DEFAULT_RENDER_BLOCK_FRAMES
) {
    fun exportToFile(
        arrangement: ArrangementState,
        mixerConfig: AudioMixerConfig,
        routingState: MixerRoutingState,
        selectedTrackIds: Set<String>,
        settings: ArrangementExportSettings,
        outputFile: File,
        cancelFlag: AtomicBoolean = AtomicBoolean(false),
        onProgress: (ArrangementExportProgress) -> Unit = {}
    ): Result<ArrangementExportResult> {
        val plan = ArrangementExportPlanner.buildPlan(
            arrangement = arrangement,
            mixerConfig = mixerConfig,
            routingState = routingState,
            selectedTrackIds = selectedTrackIds,
            settings = settings
        )
        if (!plan.canExport) {
            return Result.failure(
                IllegalArgumentException(plan.validationError ?: "Export selection is invalid.")
            )
        }
        val range = plan.range!!
        val encoderSpec = settings.toEncoderSpec(range.totalFrames)
        encoderSpec.validate().onFailure { return Result.failure(it) }

        // Prevent overwriting any source audio clip file
        val destCanonical = runCatching { outputFile.canonicalPath }.getOrDefault(outputFile.absolutePath)
        val sourcePaths = plan.eligibleTracks
            .filter { it.trackId in plan.selectedTrackIds }
            .flatMap { it.sourceUris }
            .mapNotNull { uri ->
                val raw = when {
                    uri.startsWith("file://") -> uri.removePrefix("file://")
                    uri.startsWith("/") -> uri
                    else -> null
                }
                raw?.let { path -> runCatching { File(path).canonicalPath }.getOrDefault(path) }
            }
            .toSet()
        if (destCanonical in sourcePaths) {
            return Result.failure(
                IllegalArgumentException("Export destination cannot overwrite a source audio clip file.")
            )
        }

        val startTimeNs = System.nanoTime()
        val isCancelled = { cancelFlag.get() || Thread.currentThread().isInterrupted }

        val exportSnapshot = ArrangementExportPlanner.buildExportMixerSnapshot(
            arrangement = arrangement,
            mixerConfig = mixerConfig,
            routingState = routingState,
            selectedTrackIds = plan.selectedTrackIds
        )

        val offlineMixer = UnifiedAudioMixer(
            maxBlockSizeFrames = blockSizeFrames,
            smoothingTimeMs = 0f
        )
        offlineMixer.updateSnapshot(exportSnapshot, encoderSpec.sampleRate)
        offlineMixer.resetSmoothers()
        offlineMixer.resetClipIndicators()

        val clipsByTrack = plan.selectedClips.groupBy { it.trackId }
        val trackSources = plan.selectedTrackIds
            .mapNotNull { trackId ->
                val trackClips = clipsByTrack[trackId].orEmpty()
                if (trackClips.isEmpty()) null else OfflineTrackClipPcmSource(
                    channelId = trackId,
                    clips = trackClips,
                    outputSampleRate = encoderSpec.sampleRate,
                    decoderOpener = decoderOpener,
                    maxBlockSizeFrames = blockSizeFrames,
                    isCancelled = isCancelled
                )
            }

        val mixLeft = FloatArray(blockSizeFrames)
        val mixRight = FloatArray(blockSizeFrames)
        val interleavedOut = FloatArray(blockSizeFrames * encoderSpec.channels)

        var encoder: studio.dxr.pluginstudio.audio.encoder.DxrAudioStreamEncoder? = null
        var succeeded = false

        return try {
            encoder = DxrAudioStreamEncoderFactory.open(outputFile, encoderSpec).getOrThrow()

            var renderedFrames = 0L
            var transportFrame = range.startFrame
            var peakLinear = 0f
            var hadClipping = false
            var lastProgressEmitNs = 0L

            onProgress(
                ArrangementExportProgress(
                    framesRendered = 0L,
                    totalFrames = range.totalFrames,
                    elapsedMs = 0L,
                    estimatedRemainingMs = null,
                    phaseLabel = "Rendering ${plan.selectedTrackCount} track(s)..."
                )
            )

            while (renderedFrames < range.totalFrames) {
                if (isCancelled()) {
                    throw CancellationException("Export cancelled by user.")
                }

                val remaining = range.totalFrames - renderedFrames
                val framesThisBlock = min(blockSizeFrames.toLong(), remaining).toInt()

                val blockSummary = offlineMixer.mixBlock(
                    sources = trackSources,
                    frameCount = framesThisBlock,
                    sampleRate = encoderSpec.sampleRate,
                    transportFrame = transportFrame,
                    isTransportPlaying = true,
                    duckFactor = 1f,
                    outLeft = mixLeft,
                    outRight = mixRight,
                    outPcm16Interleaved = null
                )

                if (blockSummary.clipped) {
                    hadClipping = true
                }

                if (encoderSpec.channels == 2) {
                    var dst = 0
                    for (i in 0 until framesThisBlock) {
                        val l = mixLeft[i].coerceIn(-1f, 1f)
                        val r = mixRight[i].coerceIn(-1f, 1f)
                        peakLinear = max(peakLinear, max(abs(l), abs(r)))
                        interleavedOut[dst++] = l
                        interleavedOut[dst++] = r
                    }
                } else {
                    for (i in 0 until framesThisBlock) {
                        val mono = ((mixLeft[i] + mixRight[i]) * 0.5f).coerceIn(-1f, 1f)
                        peakLinear = max(peakLinear, abs(mono))
                        interleavedOut[i] = mono
                    }
                }

                encoder.writeInterleavedFloat(interleavedOut, framesThisBlock)

                renderedFrames += framesThisBlock.toLong()
                transportFrame += framesThisBlock.toLong()

                val nowNs = System.nanoTime()
                if (nowNs - lastProgressEmitNs >= PROGRESS_INTERVAL_NS || renderedFrames == range.totalFrames) {
                    lastProgressEmitNs = nowNs
                    val elapsedMs = (nowNs - startTimeNs) / 1_000_000L
                    val etaMs = if (renderedFrames > 0L && elapsedMs > 50L) {
                        val totalEstMs = (elapsedMs.toDouble() * range.totalFrames.toDouble()) / renderedFrames.toDouble()
                        (totalEstMs - elapsedMs).toLong().coerceAtLeast(0L)
                    } else null
                    onProgress(
                        ArrangementExportProgress(
                            framesRendered = renderedFrames,
                            totalFrames = range.totalFrames,
                            elapsedMs = elapsedMs,
                            estimatedRemainingMs = etaMs,
                            phaseLabel = "Encoding ${encoderSpec.format.displayName}..."
                        )
                    )
                }
            }

            if (isCancelled()) {
                throw CancellationException("Export cancelled before finalization.")
            }

            onProgress(
                ArrangementExportProgress(
                    framesRendered = range.totalFrames,
                    totalFrames = range.totalFrames,
                    elapsedMs = (System.nanoTime() - startTimeNs) / 1_000_000L,
                    estimatedRemainingMs = 0L,
                    phaseLabel = "Finalizing ${encoderSpec.format.displayName} file..."
                )
            )

            val encStats = encoder.finish()
            val totalElapsedMs = ((System.nanoTime() - startTimeNs) / 1_000_000L).coerceAtLeast(1L)
            val decoderPeakHeap = trackSources.maxOfOrNull { it.peakNativeHeapBytes } ?: 0L
            val peakDb = if (peakLinear > 1e-6f) {
                (20.0 * log10(peakLinear.toDouble())).toFloat()
            } else {
                -96f
            }

            succeeded = true
            Result.success(
                ArrangementExportResult(
                    outputTarget = outputFile.absolutePath,
                    displayFileName = settings.fullFileName(),
                    format = encoderSpec.format,
                    sampleRate = encoderSpec.sampleRate,
                    channels = encoderSpec.channels,
                    bitDepth = encoderSpec.bitDepth,
                    bitrateKbps = encoderSpec.bitrateKbps,
                    framesRendered = renderedFrames,
                    durationMs = ArrangementTimelineScheduler.outputFramesToMs(renderedFrames, encoderSpec.sampleRate),
                    bytesWritten = encStats.bytesWritten,
                    peakLinear = peakLinear,
                    peakDb = peakDb,
                    hadClipping = hadClipping,
                    elapsedMs = totalElapsedMs,
                    peakNativeHeapBytes = encStats.peakNativeHeapBytes + decoderPeakHeap,
                    selectedTrackCount = plan.selectedTrackCount,
                    includedClipCount = plan.selectedClips.size,
                    rangeMode = range.mode
                )
            )
        } catch (ce: CancellationException) {
            Result.failure(ce)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            runCatching { encoder?.close() }
            trackSources.forEach { src -> runCatching { src.close() } }
            if (!succeeded) {
                runCatching {
                    if (outputFile.exists()) {
                        outputFile.delete()
                    }
                }
            }
        }
    }

    companion object {
        const val DEFAULT_RENDER_BLOCK_FRAMES = 2048
        private const val PROGRESS_INTERVAL_NS = 50_000_000L // 50 ms UI cadence
    }
}
