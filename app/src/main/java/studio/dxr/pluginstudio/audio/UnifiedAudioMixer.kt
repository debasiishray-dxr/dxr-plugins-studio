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
 * Output destination bus for a mixer channel.
 * Phase 4.1 routes all channels into [MASTER]; extensible for future group/FX buses.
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
    val isConnectedToDsp: Boolean = true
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
    val master: UnifiedMasterConfig = UnifiedMasterConfig()
) {
    val anySoloActive: Boolean = channels.any { it.soloed }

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
            audioTracks: List<UnifiedMixerChannel>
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
                isConnectedToDsp = legacy.instrumentChannel.isConnectedToDsp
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
                isConnectedToDsp = legacy.metronomeChannel.isConnectedToDsp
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
                master = master
            )
        }
    }
}

/**
 * Per-channel peak telemetry published from the audio render thread at throttled UI cadence.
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
 * Combined telemetry snapshot for Master Bus + all dynamic mixer channels.
 */
data class UnifiedMixerMeterSnapshot(
    val masterMeters: MixerMeterSnapshot = MixerMeterSnapshot(),
    val channelMeters: Map<String, UnifiedChannelMeter> = emptyMap()
)

/**
 * Shared real-time PCM audio source contract for [UnifiedAudioMixer].
 *
 * Implementations (MIDI synthesizer, Metronome click engine, Arrangement WAV tracks) render
 * real stereo float PCM frames directly into caller-provided pre-allocated scratch buffers
 * without performing file I/O, allocating memory, or acquiring blocking locks on the audio thread.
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
 * Phase 4.1 Real-Time Multi-Channel PCM Audio Mixer (Pure Kotlin, JVM-testable).
 *
 * Signal flow per audio block (zero heap allocations inside [mixBlock]):
 * 1. Render each attached [PcmAudioSource] into pre-allocated scratch stereo float buffers.
 * 2. Evaluate unified Mute & Solo across ALL channels (MIDI, Metronome, Arrangement Audio Tracks):
 *    - A channel is audible iff `!muted && (!anySolo || soloed)`.
 *    - Mute always overrides Solo on the same channel; multiple simultaneous Solos are supported.
 * 3. Compute per-channel stereo gain `(leftGain, rightGain)` from `volume * dbToLinear(gainDb) * pan`
 *    and apply click-free per-sample exponential smoothing (de-zippering) so live fader/pan/mute/solo
 *    edits never click or pop.
 * 4. Sum all active channels into the shared stereo Master Bus, recording pre-FX Input Bus peaks.
 * 5. Apply Master Digital Gain, 3-Band RBJ Biquad Parametric EQ, Master Stereo Balance/Pan,
 *    smoothed Master Volume & Master Mute gate, and Android AudioFocus ducking.
 * 6. Latch true clipping indicators before applying headroom-preserving soft limiting
 *    ([ArrangementMixKernel.softLimit]) so overlapping MIDI + multi-clip WAV signals never digitally wrap.
 */
class UnifiedAudioMixer(
    val maxBlockSizeFrames: Int = DEFAULT_MAX_BLOCK_FRAMES,
    smoothingTimeMs: Float = DEFAULT_SMOOTHING_MS
) {
    private class ChannelDspState(
        var curGainL: Float = 0f,
        var curGainR: Float = 0f,
        var initialized: Boolean = false,
        var accPeakL: Float = 0f,
        var accPeakR: Float = 0f,
        var lastAudible: Boolean = true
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
    private val busSumLeft = FloatArray(maxBlockSizeFrames)
    private val busSumRight = FloatArray(maxBlockSizeFrames)

    // Per-channel smoothers & peak accumulators (only accessed by audio render thread;
    // meter drain uses a tiny lock-free volatile snapshot swap or lightweight synchronization)
    private val channelStates = HashMap<String, ChannelDspState>(16)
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

    // Published lock-free lookup table for fast O(1) channel config lookup on audio thread
    @Volatile
    private var channelConfigMap: Map<String, UnifiedMixerChannel> = buildChannelMap(snapshot)

    @Volatile
    private var lastEqConfig: ParametricEqConfig? = null

    @Volatile
    private var lastEqSampleRate: Int = 0

    fun setSmoothingTimeMs(ms: Float) {
        smoothingTimeMsValue = ms.coerceIn(0f, 50f)
    }

    fun currentSnapshot(): UnifiedMixerSnapshot = snapshot

    /**
     * Publishes a new immutable [UnifiedMixerSnapshot] atomically from UI/Control threads.
     * Safe to call live during active audio playback without locks or restarting streams.
     */
    fun updateSnapshot(newSnapshot: UnifiedMixerSnapshot, sampleRate: Int = configuredSampleRate) {
        configuredSampleRate = sampleRate.coerceIn(8_000, 192_000)
        channelConfigMap = buildChannelMap(newSnapshot)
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
        masterInitialized = false
        eq.reset()
    }

    /**
     * Real-time audio block mixing entry point.
     *
     * Accepts any combination of [PcmAudioSource] instances (e.g. MIDI synth, Metronome,
     * plus N Arrangement Audio Track sources), mixes them into [outLeft]/[outRight] (and
     * optionally interleaved 16-bit PCM [outPcm16Interleaved]), and updates channel/master meters.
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
        val anySolo = snap.anySoloActive

        // Update RBJ Biquad EQ coefficients only when EQ parameters or sample rate changed
        val masterCfg = snap.master
        if (lastEqConfig != masterCfg.eq || lastEqSampleRate != sr) {
            eq.update(masterCfg.eq, sr)
            lastEqConfig = masterCfg.eq
            lastEqSampleRate = sr
        }

        val smoothAlpha = computeSmoothingAlpha(smoothingTimeMsValue, sr)

        Arrays.fill(busSumLeft, 0, frames, 0f)
        Arrays.fill(busSumRight, 0, frames, 0f)

        var totalActiveSubSources = 0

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

            val audible = chCfg.isConnectedToDsp && !chCfg.muted && (!anySolo || chCfg.soloed)
            if (audible && subCount > 0) {
                totalActiveSubSources += subCount
            }

            val baseGain = if (audible) {
                chCfg.volume.coerceIn(0f, 1.5f) * AudioMixerProcessor.dbToLinear(chCfg.gainDb.coerceIn(-24f, 12f))
            } else {
                0f
            }
            val panL = computePanLeftGain(chCfg.pan)
            val panR = computePanRightGain(chCfg.pan)
            val targetGainL = baseGain * panL
            val targetGainR = baseGain * panR

            val state = channelStates.getOrPut(source.channelId) { ChannelDspState() }
            if (!state.initialized) {
                state.curGainL = targetGainL
                state.curGainR = targetGainR
                state.initialized = true
            }
            state.lastAudible = audible

            var gL = state.curGainL
            var gR = state.curGainR
            var chPeakL = 0f
            var chPeakR = 0f

            for (i in 0 until frames) {
                gL += (targetGainL - gL) * smoothAlpha
                gR += (targetGainR - gR) * smoothAlpha

                val sL = sourceScratchLeft[i] * gL
                val sR = sourceScratchRight[i] * gR

                val aL = abs(sL)
                val aR = abs(sR)
                if (aL > chPeakL) chPeakL = aL
                if (aR > chPeakR) chPeakR = aR

                busSumLeft[i] += sL
                busSumRight[i] += sR
            }

            // Snap tiny sub-epsilon decay tail to exact 0 to avoid denormals
            state.curGainL = if (abs(targetGainL - gL) < 1e-6f) targetGainL else gL
            state.curGainR = if (abs(targetGainR - gR) < 1e-6f) targetGainR else gR

            synchronized(meterLock) {
                if (chPeakL > state.accPeakL) state.accPeakL = chPeakL
                if (chPeakR > state.accPeakR) state.accPeakR = chPeakR
            }
        }

        // Master bus processing (Input Metering -> Master Gain -> 3-Band EQ -> Balance/Vol/Mute -> Clip -> Soft Limit)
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

        masterGainL = if (abs(targetMasterL - mGL) < 1e-6f) targetMasterL else mGL
        masterGainR = if (abs(targetMasterR - mGR) < 1e-6f) targetMasterR else mGR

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
     * Drains accumulated per-channel and master peak meters for throttled UI publishing (~25–30 Hz).
     */
    fun drainMeterSnapshot(): UnifiedMixerMeterSnapshot {
        val snap = snapshot
        val activeChannelIds = snap.channels.map { it.id }

        return synchronized(meterLock) {
            val inL = accInputPeakL
            val inR = accInputPeakR
            val outL = accOutputPeakL
            val outR = accOutputPeakR
            accInputPeakL = 0f
            accInputPeakR = 0f
            accOutputPeakL = 0f
            accOutputPeakR = 0f

            val channelMap = LinkedHashMap<String, UnifiedChannelMeter>(activeChannelIds.size)
            for (ch in snap.channels) {
                val st = channelStates[ch.id]
                val pL = st?.accPeakL ?: 0f
                val pR = st?.accPeakR ?: 0f
                if (st != null) {
                    st.accPeakL = 0f
                    st.accPeakR = 0f
                }
                val pMax = max(pL, pR)
                channelMap[ch.id] = UnifiedChannelMeter(
                    channelId = ch.id,
                    peakLeft = pL.coerceIn(0f, 1f),
                    peakRight = pR.coerceIn(0f, 1f),
                    peakDb = AudioMixerProcessor.linearToDb(pMax),
                    isAudible = snap.isChannelAudible(ch)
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
                channelMeters = channelMap
            )
        }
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
         * - Center (`0f`): `1.0f` (unity transparent for stereo & mono-upmixed signals)
         * - Hard Left (`-1f`): `1.0f`
         * - Hard Right (`+1f`): `0.0f`
         */
        fun computePanLeftGain(pan: Float): Float {
            val p = pan.coerceIn(-1f, 1f)
            return if (p > 0f) 1f - p else 1f
        }

        /**
         * Stereo pan / balance gain for Right channel (`pan` in `-1f..+1f`):
         * - Center (`0f`): `1.0f` (unity transparent for stereo & mono-upmixed signals)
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
