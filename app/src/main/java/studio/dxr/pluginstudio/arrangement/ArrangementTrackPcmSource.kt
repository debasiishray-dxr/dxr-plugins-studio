package studio.dxr.pluginstudio.arrangement

import studio.dxr.pluginstudio.audio.MixerSourceType
import studio.dxr.pluginstudio.audio.PcmAudioSource

/**
 * Pure-Kotlin, JVM-testable [PcmAudioSource] adapter for a single Arrangement audio track.
 *
 * Bridges [ArrangementMixKernel.renderTrackPcm] (backed by off-thread streamed lock-free ring
 * buffers) directly into [studio.dxr.pluginstudio.audio.UnifiedAudioMixer] as an independent
 * mixer channel with its own volume, gain, stereo pan, mute, solo, and live peak meter.
 */
class ArrangementTrackPcmSource(
    override val channelId: String,
    private val kernelProvider: () -> ArrangementMixKernel,
    private val snapshotProvider: () -> ArrangementPlaybackSnapshot,
    private val seekEpochProvider: () -> Long
) : PcmAudioSource {

    override val sourceType: MixerSourceType = MixerSourceType.AUDIO_TRACK

    override fun renderPcmBlock(
        outLeft: FloatArray,
        outRight: FloatArray,
        frameCount: Int,
        sampleRate: Int,
        transportFrame: Long,
        isTransportPlaying: Boolean
    ): Int {
        if (!isTransportPlaying || frameCount <= 0) return 0
        val snapshot = snapshotProvider()
        if (snapshot.clips.isEmpty()) return 0
        return kernelProvider().renderTrackPcm(
            trackId = channelId,
            transportFrame = transportFrame,
            frameCount = frameCount,
            snapshot = snapshot,
            seekEpoch = seekEpochProvider(),
            outLeft = outLeft,
            outRight = outRight
        )
    }
}

/**
 * Lock-free bridge connecting the unified project transport & off-thread WAV I/O feeder
 * ([ArrangementPlaybackEngine]) directly to the single shared `AudioTrack` render thread inside
 * [studio.dxr.pluginstudio.audio.DspAudioEngine].
 */
interface UnifiedTransportBridge {
    val isTransportPlaying: Boolean
    val currentTransportFrame: Long
    val currentSeekEpoch: Long
    val totalDurationFrames: Long

    fun getTrackPcmSources(): List<PcmAudioSource>

    fun onAudioBlockRendered(
        renderedStartFrame: Long,
        framesRendered: Int,
        renderedEpoch: Long,
        activeAudioClips: Int,
        masterPeakLevel: Float
    )

    fun onAudioOutputSampleRateChanged(sampleRate: Int)
}
