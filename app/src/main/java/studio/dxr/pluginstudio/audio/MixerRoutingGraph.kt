package studio.dxr.pluginstudio.audio

import java.util.UUID

/**
 * Classifies user-created routing buses inside DXR Plugin Studio's unified mixer graph.
 */
enum class MixerBusType(val badgeLabel: String) {
    SUB_BUS("SUB"),
    AUX_BUS("AUX")
}

/**
 * Tap point for an Auxiliary Send on a source mixer channel.
 *
 * - [PRE_FADER]: Taps the channel signal AFTER input/trim gain (`gainDb`) and pan, BEFORE the
 *   channel volume fader. Pulling the channel fader to 0% keeps the auxiliary send active.
 * - [POST_FADER]: Taps the channel signal AFTER the channel volume fader, trim gain, and pan.
 *   Lowering the channel fader proportionally lowers the auxiliary send level.
 */
enum class SendTapMode(val label: String) {
    PRE_FADER("PRE"),
    POST_FADER("POST")
}

/**
 * Immutable configuration for a Sub-Bus (group bus) or Auxiliary Return Bus.
 */
data class MixerBusConfig(
    val id: String,
    val name: String,
    val type: MixerBusType,
    val volume: Float = 1.0f,       // 0.0 .. 1.0 fader
    val gainDb: Float = 0f,         // -24 .. +12 dB trim
    val pan: Float = 0f,            // -1.0 (L) .. 0.0 (C) .. +1.0 (R)
    val muted: Boolean = false,
    val soloed: Boolean = false,
    val outputBusId: String = MixerRoutingGraph.MASTER_BUS_ID,
    val sortOrder: Int = 0
)

/**
 * Immutable configuration for a single Auxiliary Send from a source channel to an Auxiliary Bus.
 * Sends duplicate (tap) signal into [targetAuxBusId] without removing the channel's dry path.
 */
data class MixerAuxSend(
    val id: String,
    val sourceChannelId: String,
    val targetAuxBusId: String,
    val level: Float = 0.5f,        // 0.0 .. 1.0 send amount
    val tapMode: SendTapMode = SendTapMode.POST_FADER,
    val enabled: Boolean = true
)

/**
 * Complete project-scoped routing state (all Sub-Buses, Auxiliary Return Buses, and Aux Sends).
 */
data class MixerRoutingState(
    val buses: List<MixerBusConfig> = emptyList(),
    val auxSends: List<MixerAuxSend> = emptyList()
) {
    val subBuses: List<MixerBusConfig>
        get() = buses.filter { it.type == MixerBusType.SUB_BUS }.sortedBy { it.sortOrder }

    val auxBuses: List<MixerBusConfig>
        get() = buses.filter { it.type == MixerBusType.AUX_BUS }.sortedBy { it.sortOrder }
}

/**
 * Result of validating a routing mutation (destination assignment, send creation, or bus deletion).
 */
data class RoutingValidationResult(
    val isValid: Boolean,
    val reason: String? = null
)

/**
 * Precomputed, lock-free, topologically sorted DSP execution plan consumed by [UnifiedAudioMixer]
 * inside `mixBlock` with ZERO heap allocations and ZERO graph traversals on the audio thread.
 */
data class CompiledRoutingPlan(
    val masterIndex: Int = MASTER_TARGET_INDEX,
    val orderedBuses: List<CompiledBusNode> = emptyList(),
    val busIndexById: Map<String, Int> = emptyMap(),
    val channelRoutes: Map<String, CompiledChannelRoute> = emptyMap(),
    val anySoloActive: Boolean = false,
    val busInputCounts: Map<String, Int> = emptyMap()
) {
    companion object {
        const val MASTER_TARGET_INDEX = -1
    }
}

data class CompiledSendNode(
    val sendId: String,
    val targetAuxBusId: String,
    val targetBusIndex: Int,
    val level: Float,
    val tapMode: SendTapMode,
    val audible: Boolean
)

data class CompiledChannelRoute(
    val channelId: String,
    val outputBusId: String,
    val outputTargetIndex: Int, // MASTER_TARGET_INDEX (-1) or 0..orderedBuses.lastIndex
    val dryAudible: Boolean,
    val sends: List<CompiledSendNode>
)

data class CompiledBusNode(
    val bus: MixerBusConfig,
    val poolIndex: Int,
    val outputBusId: String,
    val outputTargetIndex: Int, // MASTER_TARGET_INDEX (-1) or strictly greater poolIndex
    val audible: Boolean,
    val directInputCount: Int
)

/**
 * Pure-Kotlin, JVM-testable Bus Routing & Auxiliary Send/Return Graph Validator and Compiler.
 *
 * Guarantees:
 * - Prevents direct self-loops (`Bus A -> Bus A`) and indirect cycles (`Bus A -> Bus B -> Bus A`).
 * - Rejects invalid or deleted destinations and safely falls back to [MASTER_BUS_ID] so audio
 *   is NEVER silently discarded.
 * - Prevents duplicate sends between the same `(sourceChannelId, targetAuxBusId)` pair.
 * - Computes a strict topological order for all buses so every bus is summed completely before it
 *   is processed and routed downstream into another Sub-Bus or the Master Bus.
 * - Resolves unified Solo-in-Place (SIP) & Mute rules across regular channels, Sub-Buses, and
 *   Auxiliary Return Buses cleanly outside the audio thread.
 */
object MixerRoutingGraph {

    const val MASTER_BUS_ID = "master_bus"
    const val MASTER_BUS_LABEL = "Master Bus"
    const val MAX_BUS_COUNT = 32

    val PRESET_SUB_BUS_NAMES: List<String> = listOf(
        "Drums",
        "Vocals",
        "Instruments",
        "Synths",
        "Bass",
        "FX Group"
    )

    val PRESET_AUX_BUS_NAMES: List<String> = listOf(
        "Aux 1",
        "Aux 2",
        "Parallel Bus",
        "Room Send"
    )

    fun newBusId(type: MixerBusType): String {
        val prefix = if (type == MixerBusType.SUB_BUS) "sub" else "aux"
        return "${prefix}_${UUID.randomUUID()}"
    }

    fun newSendId(): String = "send_${UUID.randomUUID()}"

    /**
     * Checks whether routing [sourceBusId] -> [candidateTargetBusId] would create a direct or
     * indirect cycle, or target a missing / non-sub-bus destination.
     */
    fun wouldCreateCycle(
        buses: List<MixerBusConfig>,
        sourceBusId: String,
        candidateTargetBusId: String
    ): Boolean {
        if (candidateTargetBusId == MASTER_BUS_ID) return false
        if (candidateTargetBusId == sourceBusId) return true

        val busById = buses.associateBy { it.id }
        val visited = HashSet<String>(buses.size + 1)
        visited.add(sourceBusId)

        var cursor: String? = candidateTargetBusId
        while (cursor != null && cursor != MASTER_BUS_ID) {
            if (!visited.add(cursor)) {
                return true
            }
            val nextBus = busById[cursor] ?: return false
            cursor = nextBus.outputBusId
        }
        return false
    }

    /**
     * Validates assigning a regular mixer channel's primary output route.
     * Source channels may route to [MASTER_BUS_ID] or any existing [MixerBusType.SUB_BUS].
     */
    fun validateChannelOutputRoute(
        buses: List<MixerBusConfig>,
        targetBusId: String
    ): RoutingValidationResult {
        if (targetBusId == MASTER_BUS_ID) return RoutingValidationResult(true)
        val target = buses.firstOrNull { it.id == targetBusId }
            ?: return RoutingValidationResult(false, "Selected destination bus no longer exists.")
        if (target.type != MixerBusType.SUB_BUS) {
            return RoutingValidationResult(
                false,
                "Channels route primary output to Master or a Sub-Bus. Use Sends to feed Auxiliary Buses."
            )
        }
        return RoutingValidationResult(true)
    }

    /**
     * Validates assigning a bus's output destination (for either a Sub-Bus or an Aux Return Bus).
     * Buses may route to [MASTER_BUS_ID] or another existing [MixerBusType.SUB_BUS] without cycles.
     */
    fun validateBusOutputRoute(
        buses: List<MixerBusConfig>,
        sourceBusId: String,
        candidateTargetBusId: String
    ): RoutingValidationResult {
        if (candidateTargetBusId == MASTER_BUS_ID) return RoutingValidationResult(true)
        if (candidateTargetBusId == sourceBusId) {
            return RoutingValidationResult(false, "A bus cannot route into itself.")
        }
        val target = buses.firstOrNull { it.id == candidateTargetBusId }
            ?: return RoutingValidationResult(false, "Selected destination bus no longer exists.")
        if (target.type != MixerBusType.SUB_BUS) {
            return RoutingValidationResult(false, "Bus outputs can only route to Master or a Sub-Bus.")
        }
        if (wouldCreateCycle(buses, sourceBusId, candidateTargetBusId)) {
            return RoutingValidationResult(false, "Routing rejected: creates a feedback loop between buses.")
        }
        return RoutingValidationResult(true)
    }

    /**
     * Returns every valid destination ID + label that [sourceBusId] can safely route to without
     * forming a direct or indirect routing cycle.
     */
    fun validDestinationsForBus(
        buses: List<MixerBusConfig>,
        sourceBusId: String
    ): List<Pair<String, String>> {
        val result = ArrayList<Pair<String, String>>(buses.size + 1)
        result.add(MASTER_BUS_ID to MASTER_BUS_LABEL)
        buses
            .filter { it.type == MixerBusType.SUB_BUS && it.id != sourceBusId }
            .sortedBy { it.sortOrder }
            .forEach { candidate ->
                if (!wouldCreateCycle(buses, sourceBusId, candidate.id)) {
                    result.add(candidate.id to candidate.name)
                }
            }
        return result
    }

    /**
     * Returns every valid destination ID + label for a regular mixer channel (Master + all Sub-Buses).
     */
    fun validDestinationsForChannel(buses: List<MixerBusConfig>): List<Pair<String, String>> {
        val result = ArrayList<Pair<String, String>>(buses.size + 1)
        result.add(MASTER_BUS_ID to MASTER_BUS_LABEL)
        buses
            .filter { it.type == MixerBusType.SUB_BUS }
            .sortedBy { it.sortOrder }
            .forEach { sub -> result.add(sub.id to sub.name) }
        return result
    }

    /**
     * Validates creating a new Auxiliary Send from [sourceChannelId] to [targetAuxBusId].
     * Rejects non-existent/non-aux targets and duplicate `(sourceChannelId, targetAuxBusId)` pairs.
     */
    fun validateNewAuxSend(
        routing: MixerRoutingState,
        sourceChannelId: String,
        targetAuxBusId: String
    ): RoutingValidationResult {
        val target = routing.buses.firstOrNull { it.id == targetAuxBusId }
            ?: return RoutingValidationResult(false, "Target auxiliary bus does not exist.")
        if (target.type != MixerBusType.AUX_BUS) {
            return RoutingValidationResult(false, "Sends must target an Auxiliary Bus.")
        }
        val duplicate = routing.auxSends.any {
            it.sourceChannelId == sourceChannelId && it.targetAuxBusId == targetAuxBusId
        }
        if (duplicate) {
            return RoutingValidationResult(false, "Channel already has a send to \"${target.name}\".")
        }
        return RoutingValidationResult(true)
    }

    /**
     * Returns safe reroute destinations when deleting [busIdToDelete] (Master + surviving Sub-Buses).
     */
    fun validRerouteDestinationsOnDelete(
        buses: List<MixerBusConfig>,
        busIdToDelete: String
    ): List<Pair<String, String>> {
        val remaining = buses.filter { it.id != busIdToDelete }
        val result = ArrayList<Pair<String, String>>(remaining.size + 1)
        result.add(MASTER_BUS_ID to MASTER_BUS_LABEL)
        remaining
            .filter { it.type == MixerBusType.SUB_BUS }
            .sortedBy { it.sortOrder }
            .forEach { sub -> result.add(sub.id to sub.name) }
        return result
    }

    /**
     * Safely deletes [busIdToDelete] and reroutes all dependent channels and surviving buses to
     * [requestedRerouteBusId] (automatically falling back to [MASTER_BUS_ID] if invalid or cyclic),
     * while removing any aux sends targeting a deleted Aux Bus.
     *
     * Returns the updated [MixerRoutingState] plus a map of channelId -> newOutputBusId for every
     * channel whose route was reassigned.
     */
    data class BusDeletionOutcome(
        val updatedRouting: MixerRoutingState,
        val resolvedFallbackBusId: String,
        val reroutedChannelIds: Set<String>,
        val reroutedBusCount: Int,
        val removedSendCount: Int
    )

    fun deleteBusSafely(
        routing: MixerRoutingState,
        channelOutputAssignments: Map<String, String>,
        busIdToDelete: String,
        requestedRerouteBusId: String = MASTER_BUS_ID
    ): BusDeletionOutcome {
        val remainingRaw = routing.buses.filterNot { it.id == busIdToDelete }
        val safeFallback = if (
            requestedRerouteBusId == MASTER_BUS_ID ||
            remainingRaw.any { it.id == requestedRerouteBusId && it.type == MixerBusType.SUB_BUS }
        ) {
            requestedRerouteBusId
        } else {
            MASTER_BUS_ID
        }

        // Reroute any surviving bus that pointed to the deleted bus (breaking any accidental cycle)
        var reroutedBusCount = 0
        val reroutedBuses = remainingRaw.mapIndexed { idx, bus ->
            if (bus.outputBusId == busIdToDelete) {
                reroutedBusCount++
                val candidate = if (safeFallback == bus.id) MASTER_BUS_ID else safeFallback
                bus.copy(outputBusId = candidate, sortOrder = idx)
            } else {
                bus.copy(sortOrder = idx)
            }
        }

        // Sanitize bus destinations so zero cycles can exist after rerouting
        val sanitizedBuses = sanitizeBuses(reroutedBuses)

        val reroutedChannels = channelOutputAssignments
            .filterValues { it == busIdToDelete }
            .keys

        val survivingAuxIds = sanitizedBuses
            .filter { it.type == MixerBusType.AUX_BUS }
            .map { it.id }
            .toSet()
        val keptSends = routing.auxSends.filter { it.targetAuxBusId in survivingAuxIds }
        val removedSendCount = routing.auxSends.size - keptSends.size

        return BusDeletionOutcome(
            updatedRouting = MixerRoutingState(
                buses = sanitizedBuses,
                auxSends = keptSends
            ),
            resolvedFallbackBusId = safeFallback,
            reroutedChannelIds = reroutedChannels,
            reroutedBusCount = reroutedBusCount,
            removedSendCount = removedSendCount
        )
    }

    /**
     * Sanitizes a list of buses so every bus has:
     * - Unique ID (bounded to [MAX_BUS_COUNT])
     * - Valid [outputBusId] pointing to [MASTER_BUS_ID] or another existing [MixerBusType.SUB_BUS]
     * - Guaranteed acyclic path to [MASTER_BUS_ID]
     */
    fun sanitizeBuses(buses: List<MixerBusConfig>): List<MixerBusConfig> {
        if (buses.isEmpty()) return emptyList()

        // Deduplicate by ID and cap to MAX_BUS_COUNT
        val seenIds = LinkedHashSet<String>(buses.size)
        val unique = ArrayList<MixerBusConfig>(buses.size.coerceAtMost(MAX_BUS_COUNT))
        for (bus in buses) {
            if (bus.id.isBlank() || bus.id == MASTER_BUS_ID) continue
            if (!seenIds.add(bus.id)) continue
            unique.add(
                bus.copy(
                    name = bus.name.trim().ifEmpty {
                        if (bus.type == MixerBusType.SUB_BUS) "Sub-Bus" else "Aux Bus"
                    },
                    volume = bus.volume.coerceIn(0f, 1.5f),
                    gainDb = bus.gainDb.coerceIn(-24f, 12f),
                    pan = bus.pan.coerceIn(-1f, 1f)
                )
            )
            if (unique.size >= MAX_BUS_COUNT) break
        }

        val subBusIds = unique.filter { it.type == MixerBusType.SUB_BUS }.map { it.id }.toSet()

        // Step 1: Resolve missing/non-sub-bus/self-loop targets to MASTER_BUS_ID
        val resolved = unique.map { bus ->
            val target = bus.outputBusId
            val validTarget = when {
                target == MASTER_BUS_ID -> MASTER_BUS_ID
                target == bus.id -> MASTER_BUS_ID
                target in subBusIds -> target
                else -> MASTER_BUS_ID
            }
            if (validTarget == bus.outputBusId) bus else bus.copy(outputBusId = validTarget)
        }.toMutableList()

        // Step 2: Break any remaining indirect cycles deterministically by redirecting the closing edge to MASTER
        val indexById = HashMap<String, Int>(resolved.size)
        resolved.forEachIndexed { i, b -> indexById[b.id] = i }

        for (i in resolved.indices) {
            val visited = HashSet<String>()
            var curIdx = i
            while (true) {
                val cur = resolved[curIdx]
                visited.add(cur.id)
                val nextId = cur.outputBusId
                if (nextId == MASTER_BUS_ID) break
                val nextIdx = indexById[nextId]
                if (nextIdx == null) {
                    resolved[curIdx] = cur.copy(outputBusId = MASTER_BUS_ID)
                    break
                }
                if (nextId in visited) {
                    // Cycle detected: safely break this edge to Master Bus
                    resolved[curIdx] = cur.copy(outputBusId = MASTER_BUS_ID)
                    break
                }
                curIdx = nextIdx
            }
        }

        return resolved
    }

    /**
     * Compiles the complete mixer snapshot (channels + sub-buses + aux buses + aux sends) into a
     * verified, cycle-free, topologically ordered [CompiledRoutingPlan] ready for zero-allocation
     * real-time DSP execution inside [UnifiedAudioMixer.mixBlock].
     */
    fun compileRoutingPlan(
        channels: List<UnifiedMixerChannel>,
        buses: List<MixerBusConfig>,
        auxSends: List<MixerAuxSend>
    ): CompiledRoutingPlan {
        val safeBuses = sanitizeBuses(buses)
        val busById = safeBuses.associateBy { it.id }
        val subBusIds = safeBuses.filter { it.type == MixerBusType.SUB_BUS }.map { it.id }.toSet()
        val auxBusIds = safeBuses.filter { it.type == MixerBusType.AUX_BUS }.map { it.id }.toSet()

        // Topological sort of buses (upstream buses strictly BEFORE downstream buses)
        // Edge direction for processing order: bus -> bus.outputBusId (if another bus).
        val inDegree = HashMap<String, Int>(safeBuses.size)
        for (b in safeBuses) inDegree[b.id] = 0
        for (b in safeBuses) {
            val dest = b.outputBusId
            if (dest != MASTER_BUS_ID && dest in inDegree) {
                inDegree[dest] = (inDegree[dest] ?: 0) + 1
            }
        }

        val queue = ArrayDeque<MixerBusConfig>()
        // Process AUX buses and leaf SUB buses first in deterministic sortOrder
        safeBuses
            .sortedWith(compareBy<MixerBusConfig> { if (it.type == MixerBusType.AUX_BUS) 0 else 1 }.thenBy { it.sortOrder })
            .forEach { b ->
                if ((inDegree[b.id] ?: 0) == 0) {
                    queue.addLast(b)
                }
            }

        val topoOrder = ArrayList<MixerBusConfig>(safeBuses.size)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            topoOrder.add(cur)
            val destId = cur.outputBusId
            if (destId != MASTER_BUS_ID && destId in inDegree) {
                val nextDeg = (inDegree[destId] ?: 1) - 1
                inDegree[destId] = nextDeg
                if (nextDeg == 0) {
                    busById[destId]?.let { queue.addLast(it) }
                }
            }
        }

        // Safety net: append any bus not visited (cannot happen after sanitizeBuses, but guarantees totality)
        if (topoOrder.size < safeBuses.size) {
            val placed = topoOrder.map { it.id }.toSet()
            safeBuses.filter { it.id !in placed }.forEach { topoOrder.add(it.copy(outputBusId = MASTER_BUS_ID)) }
        }

        val busIndexById = HashMap<String, Int>(topoOrder.size)
        topoOrder.forEachIndexed { idx, bus -> busIndexById[bus.id] = idx }

        // Deduplicate & sanitize sends: unique per (sourceChannelId, targetAuxBusId), valid AUX target only
        val seenSendPairs = HashSet<String>(auxSends.size)
        val sendsByChannel = HashMap<String, MutableList<MixerAuxSend>>()
        for (send in auxSends) {
            if (send.targetAuxBusId !in auxBusIds) continue
            val pairKey = "${send.sourceChannelId}|${send.targetAuxBusId}"
            if (!seenSendPairs.add(pairKey)) continue
            sendsByChannel.getOrPut(send.sourceChannelId) { mutableListOf() }.add(
                send.copy(level = send.level.coerceIn(0f, 1.5f))
            )
        }

        // Unified Solo-in-Place (SIP) across channels + sub-buses + aux-buses
        val anySolo = channels.any { it.soloed } || topoOrder.any { it.soloed }

        // Helper: checks if busId or any downstream bus on its chain to Master is soloed & not muted
        fun isBusOrDownstreamSoloed(startBusId: String): Boolean {
            var cur: String? = startBusId
            val seen = HashSet<String>()
            while (cur != null && cur != MASTER_BUS_ID && seen.add(cur)) {
                val b = busById[cur] ?: break
                if (b.soloed && !b.muted) return true
                cur = b.outputBusId
            }
            return false
        }

        // Count direct inputs per bus + track whether any audible upstream channel feeds each bus
        val inputCountByBus = HashMap<String, Int>(topoOrder.size)
        val busHasAudibleUpstream = HashMap<String, Boolean>(topoOrder.size)
        for (b in topoOrder) {
            inputCountByBus[b.id] = 0
            busHasAudibleUpstream[b.id] = false
        }

        val channelRoutes = HashMap<String, CompiledChannelRoute>(channels.size)
        for (ch in channels) {
            val resolvedOutId = if (ch.outputBusId in subBusIds) ch.outputBusId else MASTER_BUS_ID
            val outIdx = if (resolvedOutId == MASTER_BUS_ID) {
                CompiledRoutingPlan.MASTER_TARGET_INDEX
            } else {
                busIndexById[resolvedOutId] ?: CompiledRoutingPlan.MASTER_TARGET_INDEX
            }

            if (resolvedOutId != MASTER_BUS_ID) {
                inputCountByBus[resolvedOutId] = (inputCountByBus[resolvedOutId] ?: 0) + 1
            }

            val chDryAudible = ch.isConnectedToDsp && !ch.muted && (
                !anySolo ||
                    ch.soloed ||
                    (resolvedOutId != MASTER_BUS_ID && isBusOrDownstreamSoloed(resolvedOutId))
                )

            if (chDryAudible && resolvedOutId != MASTER_BUS_ID) {
                busHasAudibleUpstream[resolvedOutId] = true
            }

            val chSends = sendsByChannel[ch.id].orEmpty().mapNotNull { send ->
                val targetIdx = busIndexById[send.targetAuxBusId] ?: return@mapNotNull null
                if (send.enabled) {
                    inputCountByBus[send.targetAuxBusId] = (inputCountByBus[send.targetAuxBusId] ?: 0) + 1
                }
                val sendAudible = send.enabled && ch.isConnectedToDsp && !ch.muted && (
                    !anySolo ||
                        ch.soloed ||
                        isBusOrDownstreamSoloed(send.targetAuxBusId)
                    )
                if (sendAudible) {
                    busHasAudibleUpstream[send.targetAuxBusId] = true
                }
                CompiledSendNode(
                    sendId = send.id,
                    targetAuxBusId = send.targetAuxBusId,
                    targetBusIndex = targetIdx,
                    level = send.level.coerceIn(0f, 1.5f),
                    tapMode = send.tapMode,
                    audible = sendAudible
                )
            }

            channelRoutes[ch.id] = CompiledChannelRoute(
                channelId = ch.id,
                outputBusId = resolvedOutId,
                outputTargetIndex = outIdx,
                dryAudible = chDryAudible,
                sends = chSends
            )
        }

        // Propagate bus->bus input counts and upstream audibility forward in topological order
        val compiledBuses = ArrayList<CompiledBusNode>(topoOrder.size)
        for (idx in topoOrder.indices) {
            val bus = topoOrder[idx]
            val resolvedDestId = if (bus.outputBusId in busIndexById && (busIndexById[bus.outputBusId] ?: -1) > idx) {
                bus.outputBusId
            } else {
                MASTER_BUS_ID
            }
            val destIdx = if (resolvedDestId == MASTER_BUS_ID) {
                CompiledRoutingPlan.MASTER_TARGET_INDEX
            } else {
                busIndexById[resolvedDestId] ?: CompiledRoutingPlan.MASTER_TARGET_INDEX
            }

            if (resolvedDestId != MASTER_BUS_ID) {
                inputCountByBus[resolvedDestId] = (inputCountByBus[resolvedDestId] ?: 0) + 1
            }

            val hasAudibleUp = busHasAudibleUpstream[bus.id] == true
            val downstreamSoloed = resolvedDestId != MASTER_BUS_ID && isBusOrDownstreamSoloed(resolvedDestId)
            val busAudible = !bus.muted && (!anySolo || bus.soloed || hasAudibleUp || downstreamSoloed)

            if (busAudible && resolvedDestId != MASTER_BUS_ID) {
                busHasAudibleUpstream[resolvedDestId] = true
            }

            compiledBuses.add(
                CompiledBusNode(
                    bus = bus,
                    poolIndex = idx,
                    outputBusId = resolvedDestId,
                    outputTargetIndex = destIdx,
                    audible = busAudible,
                    directInputCount = inputCountByBus[bus.id] ?: 0
                )
            )
        }

        return CompiledRoutingPlan(
            masterIndex = CompiledRoutingPlan.MASTER_TARGET_INDEX,
            orderedBuses = compiledBuses,
            busIndexById = busIndexById,
            channelRoutes = channelRoutes,
            anySoloActive = anySolo,
            busInputCounts = inputCountByBus
        )
    }
}
