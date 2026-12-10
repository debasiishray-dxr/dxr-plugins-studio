package studio.dxr.pluginstudio.audio

import studio.dxr.pluginstudio.arrangement.ArrangementMixKernel
import java.util.Arrays
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Classifies the audio origin routed into a [UnifiedMixerChannel].
 */
enum class MixerSourceType(val badgeLabel: String) {
    MIDI_INSTRUMENT("MIDI"),
    AUDIO_TRACK("AUDIO"),
    METRONOME("CLICK")
}

/**
 * Legacy output destination enum retained for backwards compatibility with Phase 4.1 callers.
 * Primary routing destination is controlled by [UnifiedMixerChannel.outputBusId].
 */
enum class MixerOutputBus {
    MASTER
}

/**
 * Immutable configuration of a single channel inside [UnifiedAudioMixer].
 */
data class UnifiedMixerChannel(
    val id: String,
    val name: String,
    val sourceType: MixerSourceType,
    val volume: Float = 1.0f,       // Linear fader 0..1
    val gainDb: Float = 0f,         // Trim gain -24..+12 dB
    val pan: Float = 0f,            // Stereo pan -1.0 (Hard Left) .. 0.0 (Center) .. +1.0 (Hard Right)
    val muted: Boolean = false,
    val soloed: Boolean = false,
    val outputBus: MixerOutputBus = MixerOutputBus.MASTER,
    val isConnectedToDsp: Boolean = true,
    val outputBusId: String = MixerRoutingGraph.MASTER_BUS_ID
)

/**
 * Immutable master bus configuration snapshot for [UnifiedAudioMixer].
 */
data class UnifiedMasterConfig(
    val volume: Float = 0.85f,
    val gainDb: Float = 0f,
    val pan: Float = 0f,
    val muted: Boolean = false,
    val eq: ParametricEqConfig = ParametricEqConfig()
)

/**
 * Complete atomic configuration snapshot consumed lock-free by the real-time audio thread.
 * Includes regular source channels, Sub-Buses, Auxiliary Return Buses, Auxiliary Sends, and Master Bus.
 */
data class UnifiedMixerSnapshot(
    val channels: List<UnifiedMixerChannel> = listOf(
        UnifiedMixerChannel(
            id = CHANNEL_ID_MIDI,
            name = "MIDI Instrument",
            sourceType = MixerSourceType.MIDI_INSTRUMENT,
            volume = 0.90f
        ),
        UnifiedMixerChannel(
            id = CHANNEL_ID_METRONOME,
            name = "Metronome",
            sourceType = MixerSourceType.METRONOME,
            volume = 0.70f
        )
    ),
    val master: UnifiedMasterConfig = UnifiedMasterConfig(),
    val buses: List<MixerBusConfig> = emptyList(),
    val auxSends: List<MixerAuxSend> = emptyList()
) {
    val anySoloActive: Boolean = channels.any { it.soloed } || buses.any { it.soloed }

    fun isChannelAudible(channel: UnifiedMixerChannel): Boolean {
        if (!channel.isConnectedToDsp) return false
        if (channel.muted) return false
        return !anySoloActive || channel.soloed
    }

    companion object {
        const val CHANNEL_ID_MIDI = "inst_bus"
        const val CHANNEL_ID_METRONOME = "metro_bus"

        fun fromLegacyAndTracks(
            legacy: AudioMixerConfig,
            audioTracks: List<UnifiedMixerChannel>,
            routing: MixerRoutingState = MixerRoutingState()
        ): UnifiedMixerSnapshot {
            val midiCh = UnifiedMixerChannel(
                id = CHANNEL_ID_MIDI,
                name = legacy.instrumentChannel.name,
                sourceType = MixerSourceType.MIDI_INSTRUMENT,
                volume = legacy.instrumentChannel.volume.coerceIn(0f, 1f),
                gainDb = legacy.instrumentChannel.gainDb.coerceIn(-24f, 12f),
                pan = legacy.instrumentChannel.balance.coerceIn(-1f, 1f),
                muted = legacy.instrumentChannel.muted,
                soloed = legacy.instrumentChannel.soloed,
                outputBus = MixerOutputBus.MASTER,
                isConnectedToDsp = legacy.instrumentChannel.isConnectedToDsp,
                outputBusId = legacy.instrumentChannel.outputBusId
            )
            val metroCh = UnifiedMixerChannel(
                id = CHANNEL_ID_METRONOME,
                name = legacy.metronomeChannel.name,
                sourceType = MixerSourceType.METRONOME,
                volume = legacy.metronomeChannel.volume.coerceIn(0f, 1f),
                gainDb = legacy.metronomeChannel.gainDb.coerceIn(-24f, 12f),
                pan = legacy.metronomeChannel.balance.coerceIn(-1f, 1f),
                muted = legacy.metronomeChannel.muted,
                soloed = legacy.metronomeChannel.soloed,
                outputBus = MixerOutputBus.MASTER,
                isConnectedToDsp = legacy.metronomeChannel.isConnectedToDsp,
                outputBusId = legacy.metronomeChannel.outputBusId
            )
            val master = UnifiedMasterConfig(
                volume = legacy.masterVolume.coerceIn(0f, 1f),
                gainDb = legacy.masterGainDb.coerceIn(-18f, 18f),
                pan = legacy.masterBalance.coerceIn(-1f, 1f),
                muted = legacy.masterMuted,
                eq = legacy.eq
            )
            return UnifiedMixerSnapshot(
                channels = buildList(2 + audioTracks.size) {
                    add(midiCh)
                    add(metroCh)
                    addAll(audioTracks)
                },
                master = master,
                buses = routing.buses,
                auxSends = routing.auxSends
            )
        }
    }
}

/**
 * Per-channel or per-bus stereo peak telemetry published from the audio render thread at throttled UI cadence.
 */
data class UnifiedChannelMeter(
    val channelId: String,
    val peakLeft: Float = 0f,
    val peakRight: Float = 0f,
    val peakDb: Float = -60f,
    val isAudible: Boolean = true
) {
    val peakMax: Float get() = max(peakLeft, peakRight)
}

/**
 * Combined telemetry snapshot for Master Bus, all dynamic mixer channels, and all Sub-Buses / Aux Returns.
 */
data class UnifiedMixerMeterSnapshot(
    val masterMeters: MixerMeterSnapshot = MixerMeterSnapshot(),
    val channelMeters: Map<String, UnifiedChannelMeter> = emptyMap(),
    val busMeters: Map<String, UnifiedChannelMeter> = emptyMap(),
    val busInputCounts: Map<String, Int> = emptyMap()
)

/**
 * Shared real-time PCM audio source contract for [UnifiedAudioMixer].
 */
interface PcmAudioSource {
    val channelId: String
    val sourceType: MixerSourceType

    /**
     * Renders [frameCount] stereo float PCM frames into `outLeft[0 until frameCount]` and
     * `outRight[0 until frameCount]`.
     *
     * Returns the count of active sub-sources rendered (e.g., active synth voices or WAV clips).
     */
    fun renderPcmBlock(
        outLeft: FloatArray,
        outRight: FloatArray,
        frameCount: Int,
        sampleRate: Int,
        transportFrame: Long,
        isTransportPlaying: Boolean
    ): Int
}

/**
 * Returned per-block summary from [UnifiedAudioMixer.mixBlock].
 */
data class UnifiedMixBlockSummary(
    val framesRendered: Int,
    val activeSourceCount: Int,
    val masterPeakLeft: Float,
    val masterPeakRight: Float,
    val clipped: Boolean
)

/**
 * Phase 4.1 + 4.2 Real-Time Multi-Channel PCM Audio Mixer with Bus Routing & Auxiliary Send/Return
 * (Pure Kotlin, JVM-testable, zero heap allocations inside [mixBlock]).
 *
 * Signal flow per audio block:
 * 1. Clear Master bus buffer (`busSumLeft/Right`) and active Sub-Bus / Aux-Bus pool buffers.
 * 2. For each attached [PcmAudioSource]:
 *    - Render real stereo float PCM ONCE into pre-allocated scratch buffers.
 *    - Compute click-free exponentially smoothed Pre-Fader (`trim * pan`), Post-Fader
 *      (`volume * trim * pan`), and Dry Gate (`dryAudible`) signals.
 *    - Accumulate the channel's dry signal ONCE into its validated destination (Master Bus or Sub-Bus).
 *    - Tap each enabled Auxiliary Send (Pre-Fader OR Post-Fader) through its smoothed send gain and
 *      accumulate into the target Auxiliary Bus WITHOUT removing or altering the original dry signal.
 * 3. Process all Sub-Buses and Auxiliary Return Buses in strict topological order (upstream before
 *    downstream, guaranteed acyclic by [MixerRoutingGraph.compileRoutingPlan]):
 *    - Apply click-free smoothed bus `(volume * dbToLinear(gainDb) * pan * audible)` gain.
 *    - Record stereo L/R bus peaks and accumulate ONCE into the bus's destination (downstream Sub-Bus
 *      or Master Bus).
 * 4. Process the Master Bus:
 *    - Pre-FX Input Metering -> Master Digital Gain -> 3-Band RBJ Parametric EQ -> Smoothed Master
 *      Volume/Pan/Mute/Ducking -> Clip Latch Detection -> Headroom Soft Limiting -> Output Metering
 *      & interleaved PCM16 output.
 */
class UnifiedAudioMixer(
    val maxBlockSizeFrames: Int = DEFAULT_MAX_BLOCK_FRAMES,
    smoothingTimeMs: Float = DEFAULT_SMOOTHING_MS
) {
    private class ChannelDspState(
        var curPreGainL: Float = 1f,
        var curPreGainR: Float = 1f,
        var curPostGainL: Float = 0f,
        var curPostGainR: Float = 0f,
        var curDryGate: Float = 1f,
        var initialized: Boolean = false,
        var accPeakL: Float = 0f,
        var accPeakR: Float = 0f,
        var lastAudible: Boolean = true
    )

    private class BusDspState(
        var curGainL: Float = 1f,
        var curGainR: Float = 1f,
        var initialized: Boolean = false,
        var accPeakL: Float = 0f,
        var accPeakR: Float = 0f,
        var lastAudible: Boolean = true
    )

    private class SendDspState(
        var curLevel: Float = 0f,
        var initialized: Boolean = false
    )

    @Volatile
    private var snapshot: UnifiedMixerSnapshot = UnifiedMixerSnapshot()

    @Volatile
    private var configuredSampleRate: Int = 44_100

    @Volatile
    private var smoothingTimeMsValue: Float = smoothingTimeMs.coerceIn(0f, 50f)

    // Pre-allocated real-time render buffers (ZERO allocations inside mixBlock)
    private val sourceScratchLeft = FloatArray(maxBlockSizeFrames)
    private val sourceScratchRight = FloatArray(maxBlockSizeFrames)
    private val chPreLeft = FloatArray(maxBlockSizeFrames)
    private val chPreRight = FloatArray(maxBlockSizeFrames)
    private val chPostLeft = FloatArray(maxBlockSizeFrames)
    private val chPostRight = FloatArray(maxBlockSizeFrames)
    private val busSumLeft = FloatArray(maxBlockSizeFrames)
    private val busSumRight = FloatArray(maxBlockSizeFrames)
    private val busPoolLeft = Array(MixerRoutingGraph.MAX_BUS_COUNT) { FloatArray(maxBlockSizeFrames) }
    private val busPoolRight = Array(MixerRoutingGraph.MAX_BUS_COUNT) { FloatArray(maxBlockSizeFrames) }

    // Per-channel, per-bus, and per-send smoothers & peak accumulators (audio thread owned)
    private val channelStates = HashMap<String, ChannelDspState>(16)
    private val busStates = HashMap<String, BusDspState>(MixerRoutingGraph.MAX_BUS_COUNT)
    private val sendStates = HashMap<String, SendDspState>(32)
    private val eq = ThreeBandParametricEq()

    // Master bus smoothers
    private var masterGainL: Float = 0.85f
    private var masterGainR: Float = 0.85f
    private var masterInitialized: Boolean = false

    // Meter accumulators (reset on drainMeterSnapshot)
    private val meterLock = Any()
    private var accInputPeakL = 0f
    private var accInputPeakR = 0f
    private var accOutputPeakL = 0f
    private var accOutputPeakR = 0f
    private var maxHeldPeakL = 0f
    private var maxHeldPeakR = 0f
    private var clipLatchedL = false
    private var clipLatchedR = false
    private var clipEventCount = 0

    // Lock-free precompiled routing plan & channel map swapped atomically on updateSnapshot()
    @Volatile
    private var channelConfigMap: Map<String, UnifiedMixerChannel> = buildChannelMap(snapshot)

    @Volatile
    private var compiledPlan: CompiledRoutingPlan = MixerRoutingGraph.compileRoutingPlan(
        channels = snapshot.channels,
        buses = snapshot.buses,
        auxSends = snapshot.auxSends
    )

    @Volatile
    private var lastEqConfig: ParametricEqConfig? = null

    @Volatile
    private var lastEqSampleRate: Int = 0

    fun setSmoothingTimeMs(ms: Float) {
        smoothingTimeMsValue = ms.coerceIn(0f, 50f)
    }

    fun currentSnapshot(): UnifiedMixerSnapshot = snapshot

    fun currentCompiledRoutingPlan(): CompiledRoutingPlan = compiledPlan

    /**
     * Publishes a new immutable [UnifiedMixerSnapshot] atomically from UI/Control threads.
     * Compiles the validated acyclic topological routing plan OFF the audio thread so the
     * real-time audio loop performs zero graph validation or allocation.
     */
    fun updateSnapshot(newSnapshot: UnifiedMixerSnapshot, sampleRate: Int = configuredSampleRate) {
        configuredSampleRate = sampleRate.coerceIn(8_000, 192_000)
        val nextMap = buildChannelMap(newSnapshot)
        val nextPlan = MixerRoutingGraph.compileRoutingPlan(
            channels = newSnapshot.channels,
            buses = newSnapshot.buses,
            auxSends = newSnapshot.auxSends
        )
        channelConfigMap = nextMap
        compiledPlan = nextPlan
        snapshot = newSnapshot
    }

    fun resetClipIndicators() {
        synchronized(meterLock) {
            clipLatchedL = false
            clipLatchedR = false
            clipEventCount = 0
            maxHeldPeakL = 0f
            maxHeldPeakR = 0f
        }
    }

    fun resetSmoothers() {
        channelStates.values.forEach { it.initialized = false }
        busStates.values.forEach { it.initialized = false }
        sendStates.values.forEach { it.initialized = false }
        masterInitialized = false
        eq.reset()
    }

    /**
     * Real-time audio block mixing entry point.
     */
    fun mixBlock(
        sources: List<PcmAudioSource>,
        frameCount: Int,
        sampleRate: Int,
        transportFrame: Long,
        isTransportPlaying: Boolean,
        duckFactor: Float = 1f,
        outLeft: FloatArray? = null,
        outRight: FloatArray? = null,
        outPcm16Interleaved: ShortArray? = null
    ): UnifiedMixBlockSummary {
        val maxPcmFrames = outPcm16Interleaved?.let { it.size / 2 } ?: maxBlockSizeFrames
        val maxFloatFrames = min(outLeft?.size ?: maxBlockSizeFrames, outRight?.size ?: maxBlockSizeFrames)
        val frames = frameCount.coerceIn(0, min(maxBlockSizeFrames, min(maxPcmFrames, maxFloatFrames)))
        if (frames == 0) return UnifiedMixBlockSummary(0, 0, 0f, 0f, false)

        val sr = sampleRate.coerceIn(8_000, 192_000)
        val snap = snapshot
        val configById = channelConfigMap
        val plan = compiledPlan
        val orderedBuses = plan.orderedBuses
        val activeBusCount = min(orderedBuses.size, MixerRoutingGraph.MAX_BUS_COUNT)

        // Update RBJ Biquad EQ coefficients only when EQ parameters or sample rate changed
        val masterCfg = snap.master
        if (lastEqConfig != masterCfg.eq || lastEqSampleRate != sr) {
            eq.update(masterCfg.eq, sr)
            lastEqConfig = masterCfg.eq
            lastEqSampleRate = sr
        }

        val smoothAlpha = computeSmoothingAlpha(smoothingTimeMsValue, sr)

        // 1. Clear Master Bus & all active Sub-Bus / Aux-Bus pool buffers
        Arrays.fill(busSumLeft, 0, frames, 0f)
        Arrays.fill(busSumRight, 0, frames, 0f)
        for (bIdx in 0 until activeBusCount) {
            Arrays.fill(busPoolLeft[bIdx], 0, frames, 0f)
            Arrays.fill(busPoolRight[bIdx], 0, frames, 0f)
        }

        var totalActiveSubSources = 0

        // 2. Render each source channel ONCE, accumulate dry signal into its destination bus,
        //    and tap active Pre-Fader / Post-Fader Auxiliary Sends into target Aux Buses.
        for (sIdx in sources.indices) {
            val source = sources[sIdx]
            Arrays.fill(sourceScratchLeft, 0, frames, 0f)
            Arrays.fill(sourceScratchRight, 0, frames, 0f)

            val subCount = source.renderPcmBlock(
                outLeft = sourceScratchLeft,
                outRight = sourceScratchRight,
                frameCount = frames,
                sampleRate = sr,
                transportFrame = transportFrame,
                isTransportPlaying = isTransportPlaying
            )

            val chCfg = configById[source.channelId] ?: UnifiedMixerChannel(
                id = source.channelId,
                name = source.channelId,
                sourceType = source.sourceType
            )
            val route = plan.channelRoutes[source.channelId]
            val dryAudible = route?.dryAudible
                ?: (chCfg.isConnectedToDsp && !chCfg.muted && (!plan.anySoloActive || chCfg.soloed))
            val sends = route?.sends.orEmpty()
            val anySendAudible = sends.any { it.audible }

            if ((dryAudible || anySendAudible) && subCount > 0) {
                totalActiveSubSources += subCount
            }

            val trimGain = AudioMixerProcessor.dbToLinear(chCfg.gainDb.coerceIn(-24f, 12f))
            val faderVol = chCfg.volume.coerceIn(0f, 1.5f)
            val panL = computePanLeftGain(chCfg.pan)
            val panR = computePanRightGain(chCfg.pan)

            val targetPreL = trimGain * panL
            val targetPreR = trimGain * panR
            val targetPostL = faderVol * targetPreL
            val targetPostR = faderVol * targetPreR
            val targetDryGate = if (dryAudible) 1f else 0f

            val state = channelStates.getOrPut(source.channelId) { ChannelDspState() }
            if (!state.initialized) {
                state.curPreGainL = targetPreL
                state.curPreGainR = targetPreR
                state.curPostGainL = targetPostL
                state.curPostGainR = targetPostR
                state.curDryGate = targetDryGate
                state.initialized = true
            }
            state.lastAudible = dryAudible || anySendAudible

            var pGL = state.curPreGainL
            var pGR = state.curPreGainR
            var fGL = state.curPostGainL
            var fGR = state.curPostGainR
            var dGate = state.curDryGate

            val outTargetIdx = route?.outputTargetIndex ?: CompiledRoutingPlan.MASTER_TARGET_INDEX
            val destLeft = if (outTargetIdx in 0 until activeBusCount) busPoolLeft[outTargetIdx] else busSumLeft
            val destRight = if (outTargetIdx in 0 until activeBusCount) busPoolRight[outTargetIdx] else busSumRight

            var chPeakL = 0f
            var chPeakR = 0f
            val hasSends = sends.isNotEmpty()

            for (i in 0 until frames) {
                pGL += (targetPreL - pGL) * smoothAlpha
                pGR += (targetPreR - pGR) * smoothAlpha
                fGL += (targetPostL - fGL) * smoothAlpha
                fGR += (targetPostR - fGR) * smoothAlpha
                dGate += (targetDryGate - dGate) * smoothAlpha

                val rawL = sourceScratchLeft[i]
                val rawR = sourceScratchRight[i]

                val postL = rawL * fGL
                val postR = rawR * fGR

                val dryOutL = postL * dGate
                val dryOutR = postR * dGate

                val aL = abs(dryOutL)
                val aR = abs(dryOutR)
                if (aL > chPeakL) chPeakL = aL
                if (aR > chPeakR) chPeakR = aR

                destLeft[i] += dryOutL
                destRight[i] += dryOutR

                if (hasSends) {
                    chPreLeft[i] = rawL * pGL
                    chPreRight[i] = rawR * pGR
                    chPostLeft[i] = postL
                    chPostRight[i] = postR
                }
            }

            state.curPreGainL = snapSmooth(pGL, targetPreL)
            state.curPreGainR = snapSmooth(pGR, targetPreR)
            state.curPostGainL = snapSmooth(fGL, targetPostL)
            state.curPostGainR = snapSmooth(fGR, targetPostR)
            state.curDryGate = snapSmooth(dGate, targetDryGate)

            // Accumulate channel Auxiliary Sends (Pre-Fader or Post-Fader) into target Aux Buses
            // without modifying or removing the channel's dry signal.
            for (sendIdx in sends.indices) {
                val send = sends[sendIdx]
                val targetBusIdx = send.targetBusIndex
                if (targetBusIdx !in 0 until activeBusCount) continue

                val sendTargetGain = if (send.audible) send.level.coerceIn(0f, 1.5f) else 0f
                val sendState = sendStates.getOrPut(send.sendId) { SendDspState() }
                if (!sendState.initialized) {
                    sendState.curLevel = sendTargetGain
                    sendState.initialized = true
                }

                var sGain = sendState.curLevel
                if (sGain == 0f && sendTargetGain == 0f) continue

                val auxL = busPoolLeft[targetBusIdx]
                val auxR = busPoolRight[targetBusIdx]
                val tapL = if (send.tapMode == SendTapMode.PRE_FADER) chPreLeft else chPostLeft
                val tapR = if (send.tapMode == SendTapMode.PRE_FADER) chPreRight else chPostRight

                for (i in 0 until frames) {
                    sGain += (sendTargetGain - sGain) * smoothAlpha
                    auxL[i] += tapL[i] * sGain
                    auxR[i] += tapR[i] * sGain
                }
                sendState.curLevel = snapSmooth(sGain, sendTargetGain)
            }

            synchronized(meterLock) {
                if (chPeakL > state.accPeakL) state.accPeakL = chPeakL
                if (chPeakR > state.accPeakR) state.accPeakR = chPeakR
            }
        }

        // 3. Process all Auxiliary Return Buses & Sub-Buses in strict topological order
        //    (upstream buses are guaranteed completely summed before they feed downstream buses or Master).
        for (bIdx in 0 until activeBusCount) {
            val node = orderedBuses[bIdx]
            val bus = node.bus
            val inL = busPoolLeft[bIdx]
            val inR = busPoolRight[bIdx]

            val busBaseGain = if (node.audible) {
                bus.volume.coerceIn(0f, 1.5f) * AudioMixerProcessor.dbToLinear(bus.gainDb.coerceIn(-24f, 12f))
            } else {
                0f
            }
            val targetBusL = busBaseGain * computePanLeftGain(bus.pan)
            val targetBusR = busBaseGain * computePanRightGain(bus.pan)

            val bState = busStates.getOrPut(bus.id) { BusDspState() }
            if (!bState.initialized) {
                bState.curGainL = targetBusL
                bState.curGainR = targetBusR
                bState.initialized = true
            }
            bState.lastAudible = node.audible

            var bGL = bState.curGainL
            var bGR = bState.curGainR

            val destIdx = node.outputTargetIndex
            val outBusL = if (destIdx in (bIdx + 1) until activeBusCount) busPoolLeft[destIdx] else busSumLeft
            val outBusR = if (destIdx in (bIdx + 1) until activeBusCount) busPoolRight[destIdx] else busSumRight

            var bPeakL = 0f
            var bPeakR = 0f

            for (i in 0 until frames) {
                bGL += (targetBusL - bGL) * smoothAlpha
                bGR += (targetBusR - bGR) * smoothAlpha

                val processedL = inL[i] * bGL
                val processedR = inR[i] * bGR

                val aL = abs(processedL)
                val aR = abs(processedR)
                if (aL > bPeakL) bPeakL = aL
                if (aR > bPeakR) bPeakR = aR

                outBusL[i] += processedL
                outBusR[i] += processedR
            }

            bState.curGainL = snapSmooth(bGL, targetBusL)
            bState.curGainR = snapSmooth(bGR, targetBusR)

            synchronized(meterLock) {
                if (bPeakL > bState.accPeakL) bState.accPeakL = bPeakL
                if (bPeakR > bState.accPeakR) bState.accPeakR = bPeakR
            }
        }

        // 4. Master Bus processing (Input Metering -> Master Gain -> 3-Band EQ -> Balance/Vol/Mute -> Clip -> Soft Limit)
        val masterDigitalGain = AudioMixerProcessor.dbToLinear(masterCfg.gainDb.coerceIn(-18f, 18f))
        val masterBase = if (masterCfg.muted) {
            0f
        } else {
            masterCfg.volume.coerceIn(0f, 1.25f) * duckFactor.coerceIn(0f, 1f)
        }
        val targetMasterL = masterBase * computePanLeftGain(masterCfg.pan)
        val targetMasterR = masterBase * computePanRightGain(masterCfg.pan)

        if (!masterInitialized) {
            masterGainL = targetMasterL
            masterGainR = targetMasterR
            masterInitialized = true
        }

        var mGL = masterGainL
        var mGR = masterGainR
        var blockInPeakL = 0f
        var blockInPeakR = 0f
        var blockOutPeakL = 0f
        var blockOutPeakR = 0f
        var blockClippedL = false
        var blockClippedR = false
        var outIdx = 0

        for (i in 0 until frames) {
            val inL = busSumLeft[i]
            val inR = busSumRight[i]

            val absInL = abs(inL)
            val absInR = abs(inR)
            if (absInL > blockInPeakL) blockInPeakL = absInL
            if (absInR > blockInPeakR) blockInPeakR = absInR

            mGL += (targetMasterL - mGL) * smoothAlpha
            mGR += (targetMasterR - mGR) * smoothAlpha

            val gainedL = inL * masterDigitalGain
            val gainedR = inR * masterDigitalGain

            val eqL = eq.processLeft(gainedL.toDouble()).toFloat()
            val eqR = eq.processRight(gainedR.toDouble()).toFloat()

            val preLimitL = eqL * mGL
            val preLimitR = eqR * mGR

            val absPreL = abs(preLimitL)
            val absPreR = abs(preLimitR)
            if (absPreL >= 0.999f) blockClippedL = true
            if (absPreR >= 0.999f) blockClippedR = true

            // Headroom-preserving soft limiter (linear in [-0.85, +0.85], smooth tanh above 0.85)
            val finalL = ArrangementMixKernel.softLimit(preLimitL)
            val finalR = ArrangementMixKernel.softLimit(preLimitR)

            val absOutL = abs(finalL)
            val absOutR = abs(finalR)
            if (absOutL > blockOutPeakL) blockOutPeakL = absOutL
            if (absOutR > blockOutPeakR) blockOutPeakR = absOutR

            if (outLeft != null && outRight != null) {
                outLeft[i] = finalL
                outRight[i] = finalR
            }
            if (outPcm16Interleaved != null) {
                outPcm16Interleaved[outIdx++] = (finalL * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                outPcm16Interleaved[outIdx++] = (finalR * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
            }
        }

        masterGainL = snapSmooth(mGL, targetMasterL)
        masterGainR = snapSmooth(mGR, targetMasterR)

        synchronized(meterLock) {
            if (blockInPeakL > accInputPeakL) accInputPeakL = blockInPeakL
            if (blockInPeakR > accInputPeakR) accInputPeakR = blockInPeakR
            if (blockOutPeakL > accOutputPeakL) accOutputPeakL = blockOutPeakL
            if (blockOutPeakR > accOutputPeakR) accOutputPeakR = blockOutPeakR
            if (blockOutPeakL > maxHeldPeakL) maxHeldPeakL = blockOutPeakL
            if (blockOutPeakR > maxHeldPeakR) maxHeldPeakR = blockOutPeakR
            if (blockClippedL) {
                clipLatchedL = true
                clipEventCount++
            }
            if (blockClippedR) {
                clipLatchedR = true
                clipEventCount++
            }
        }

        return UnifiedMixBlockSummary(
            framesRendered = frames,
            activeSourceCount = totalActiveSubSources,
            masterPeakLeft = blockOutPeakL,
            masterPeakRight = blockOutPeakR,
            clipped = blockClippedL || blockClippedR
        )
    }

    /**
     * Drains accumulated per-channel, per-bus (Sub-Bus & Aux Return), and Master peak meters
     * for throttled UI publishing (~25–30 Hz).
     */
    fun drainMeterSnapshot(): UnifiedMixerMeterSnapshot {
        val snap = snapshot
        val plan = compiledPlan

        return synchronized(meterLock) {
            val inL = accInputPeakL
            val inR = accInputPeakR
            val outL = accOutputPeakL
            val outR = accOutputPeakR
            accInputPeakL = 0f
            accInputPeakR = 0f
            accOutputPeakL = 0f
            accOutputPeakR = 0f

            val channelMap = LinkedHashMap<String, UnifiedChannelMeter>(snap.channels.size)
            for (ch in snap.channels) {
                val st = channelStates[ch.id]
                val pL = st?.accPeakL ?: 0f
                val pR = st?.accPeakR ?: 0f
                if (st != null) {
                    st.accPeakL = 0f
                    st.accPeakR = 0f
                }
                val pMax = max(pL, pR)
                val route = plan.channelRoutes[ch.id]
                val audible = route?.let { it.dryAudible || it.sends.any { s -> s.audible } }
                    ?: snap.isChannelAudible(ch)
                channelMap[ch.id] = UnifiedChannelMeter(
                    channelId = ch.id,
                    peakLeft = pL.coerceIn(0f, 1f),
                    peakRight = pR.coerceIn(0f, 1f),
                    peakDb = AudioMixerProcessor.linearToDb(pMax),
                    isAudible = audible
                )
            }

            val busMap = LinkedHashMap<String, UnifiedChannelMeter>(plan.orderedBuses.size)
            for (node in plan.orderedBuses) {
                val busId = node.bus.id
                val st = busStates[busId]
                val pL = st?.accPeakL ?: 0f
                val pR = st?.accPeakR ?: 0f
                if (st != null) {
                    st.accPeakL = 0f
                    st.accPeakR = 0f
                }
                val pMax = max(pL, pR)
                busMap[busId] = UnifiedChannelMeter(
                    channelId = busId,
                    peakLeft = pL.coerceIn(0f, 1f),
                    peakRight = pR.coerceIn(0f, 1f),
                    peakDb = AudioMixerProcessor.linearToDb(pMax),
                    isAudible = node.audible
                )
            }

            val midiPeak = channelMap[UnifiedMixerSnapshot.CHANNEL_ID_MIDI]?.peakMax ?: 0f
            val metroPeak = channelMap[UnifiedMixerSnapshot.CHANNEL_ID_METRONOME]?.peakMax ?: 0f

            UnifiedMixerMeterSnapshot(
                masterMeters = MixerMeterSnapshot(
                    inputPeakLeft = inL.coerceIn(0f, 1f),
                    inputPeakRight = inR.coerceIn(0f, 1f),
                    outputPeakLeft = outL.coerceIn(0f, 1f),
                    outputPeakRight = outR.coerceIn(0f, 1f),
                    inputDbLeft = AudioMixerProcessor.linearToDb(inL),
                    inputDbRight = AudioMixerProcessor.linearToDb(inR),
                    outputDbLeft = AudioMixerProcessor.linearToDb(outL),
                    outputDbRight = AudioMixerProcessor.linearToDb(outR),
                    instrumentPeak = midiPeak.coerceIn(0f, 1f),
                    metronomePeak = metroPeak.coerceIn(0f, 1f),
                    clipLatchedLeft = clipLatchedL,
                    clipLatchedRight = clipLatchedR,
                    clipCount = clipEventCount,
                    maxHeldDbLeft = AudioMixerProcessor.linearToDb(maxHeldPeakL),
                    maxHeldDbRight = AudioMixerProcessor.linearToDb(maxHeldPeakR)
                ),
                channelMeters = channelMap,
                busMeters = busMap,
                busInputCounts = plan.busInputCounts
            )
        }
    }

    private fun snapSmooth(current: Float, target: Float): Float {
        return if (abs(target - current) < 1e-6f) target else current
    }

    private fun buildChannelMap(snap: UnifiedMixerSnapshot): Map<String, UnifiedMixerChannel> {
        val map = HashMap<String, UnifiedMixerChannel>(snap.channels.size)
        for (ch in snap.channels) {
            map[ch.id] = ch
        }
        return map
    }

    companion object {
        const val DEFAULT_MAX_BLOCK_FRAMES = 2048
        const val DEFAULT_SMOOTHING_MS = 6f

        /**
         * Stereo pan / balance gain for Left channel (`pan` in `-1f..+1f`):
         * - Center (`0f`): `1.0f`
         * - Hard Left (`-1f`): `1.0f`
         * - Hard Right (`+1f`): `0.0f`
         */
        fun computePanLeftGain(pan: Float): Float {
            val p = pan.coerceIn(-1f, 1f)
            return if (p > 0f) 1f - p else 1f
        }

        /**
         * Stereo pan / balance gain for Right channel (`pan` in `-1f..+1f`):
         * - Center (`0f`): `1.0f`
         * - Hard Left (`-1f`): `0.0f`
         * - Hard Right (`+1f`): `1.0f`
         */
        fun computePanRightGain(pan: Float): Float {
            val p = pan.coerceIn(-1f, 1f)
            return if (p < 0f) 1f + p else 1f
        }

        /**
         * Computes one-pole per-sample exponential smoothing alpha for click-free parameter ramping.
         */
        fun computeSmoothingAlpha(timeMs: Float, sampleRate: Int): Float {
            if (timeMs <= 0.05f) return 1f
            val tauSamples = (timeMs / 1000.0) * sampleRate.coerceAtLeast(8_000).toDouble()
            return (1.0 - exp(-1.0 / tauSamples)).toFloat().coerceIn(0.0001f, 1f)
        }
    }
}
