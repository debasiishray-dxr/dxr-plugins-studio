#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

namespace dxr::autotune {

/**
 * Configuration for the independently authored DXR Custom AutoTune Stage 3
 * Time-Domain Pitch-Synchronous Overlap-Add (DXR-PSOLA) vocal pitch-shifting engine.
 */
struct PitchShifterConfig {
    int32_t sample_rate = 48000;       // Supported: 8000 .. 192000 Hz
    int32_t channels = 1;              // Supported: 1 (mono) or 2 (phase-locked stereo)
    float min_frequency_hz = 65.0f;    // Lowest tracked fundamental (~C2)
    float max_frequency_hz = 1200.0f;  // Highest tracked fundamental (~D6)
    float min_confidence = 0.65f;      // Minimum voicing confidence to engage pitch correction
    float max_shift_cents = 1200.0f;   // Maximum safe correction magnitude (+/- 1 octave)
};

/**
 * Per-block or per-contour-point pitch control target derived from Stage 1 YIN detection
 * and Stage 2 musical note-target quantization.
 */
struct PitchControlFrame {
    float source_freq_hz = 0.0f;       // Original detected fundamental frequency (Hz)
    float target_freq_hz = 0.0f;       // Stage 2 quantized target frequency (Hz)
    float correction_cents = 0.0f;     // Signed cents difference (+ = shift up, - = shift down)
    float confidence = 0.0f;           // 0.0 .. 1.0 voicing confidence
    bool voiced = false;               // True only for voiced vocal frames
    bool target_valid = false;         // True only when Stage 2 emitted a valid quantized target
    bool target_transition = false;    // True when Stage 2 transitioned to a new target note
};

/**
 * One timestamped Stage 1 + Stage 2 pitch contour entry aligned to the original audio timeline.
 */
struct PitchContourPoint {
    int64_t frame_index = 0;           // Exact sample frame index in the original input stream
    PitchControlFrame control{};
};

/**
 * Bounded telemetry & diagnostic snapshot returned by DxrPitchShifter.
 */
struct PitchShifterStats {
    uint64_t frames_processed = 0;
    uint64_t voiced_frames_shifted = 0;
    uint64_t bypassed_frames = 0;
    float peak_abs = 0.0f;
    uint64_t clipped_samples = 0;
    uint64_t memory_bytes = 0;
    int32_t latency_frames = 0;
    float last_applied_ratio = 1.0f;
    float last_wet_mix = 0.0f;
};

/**
 * Independently authored C++17 Monophonic Vocal Pitch-Shifting Engine (DXR-PSOLA).
 *
 * Algorithm:
 * - Pitch-Synchronous Dual-Tap Fractional Delay-Line Modulation (streaming TD-PSOLA).
 * - Maintains a fixed, bounded circular history buffer per channel with constant dry/wet
 *   center alignment latency `latencyFrames()`.
 * - Uses two phase-staggered Hann-windowed (sin^2 / cos^2 COLA) cubic-Hermite fractional
 *   delay taps separated by an exact integer multiple of the detected fundamental period T0,
 *   ensuring 0-degree harmonic phase coherence across overlaps with zero comb cancellation.
 * - Derives pitch-shift ratio strictly from `ratio = 2^(cents_difference / 1200)`.
 * - Preserves unvoiced consonants, breaths, silence, and low-confidence segments via smooth
 *   time-aligned dry bypass crossfading.
 * - Uses adaptive pitch-ratio smoothing: fast lock (~12 ms) on voiced onsets and target-note
 *   transitions, and natural sustained tracking (~45 ms) to preserve natural vocal vibrato.
 * - Stereo policy: both Left and Right channels share the exact same mono-derived pitch
 *   period, delay trajectories, and Hann crossfade phase for phase-locked stereo imaging.
 *
 * Performance & Reliability:
 * - ZERO heap allocations in processBlock(), processBlockWithContour(), and reset().
 * - Designed for both non-destructive offline processing and future real-time streaming.
 * - Strictly Stage 3 scope: no Natural/Hard Tune modes, retune speed knobs, humanize,
 *   formant shifting, or artificial vibrato effects.
 */
class DxrPitchShifter {
public:
    DxrPitchShifter();

    /**
     * Allocates bounded circular delay buffers and precomputes smoothing coefficients.
     * Must be called before processBlock(). Returns false if configuration is invalid.
     */
    bool configure(const PitchShifterConfig& config) noexcept;

    /**
     * Clears delay lines, smoothing state, and stats without reallocating memory.
     */
    void reset() noexcept;

    /**
     * Stores a timestamped Stage 1 + Stage 2 pitch contour for sample-aligned offline processing.
     * Points must be ordered by ascending `frame_index`.
     */
    bool setContour(const PitchContourPoint* points, size_t count) noexcept;

    /**
     * Clears any stored contour timeline.
     */
    void clearContour() noexcept;

    /**
     * Streaming block processor (zero allocations).
     * Processes `frame_count` interleaved samples (`frame_count * channels` floats) in-place or
     * out-of-place using the supplied `control` frame.
     */
    size_t processBlock(
        const float* interleaved_in,
        float* interleaved_out,
        size_t frame_count,
        const PitchControlFrame& control
    ) noexcept;

    /**
     * Sample-aligned offline contour processor (zero allocations).
     * For each local sample `i`, queries the timestamped Stage 2 contour at exact original timeline
     * index `(first_input_frame_index + i) - latencyFrames()`, ensuring 1:1 timing alignment
     * after pre-roll discard and tail flush.
     */
    size_t processBlockWithContour(
        const float* interleaved_in,
        float* interleaved_out,
        size_t frame_count,
        int64_t first_input_frame_index
    ) noexcept;

    int32_t latencyFrames() const noexcept { return latency_frames_; }
    int32_t sampleRate() const noexcept { return config_.sample_rate; }
    int32_t channels() const noexcept { return config_.channels; }
    bool isConfigured() const noexcept { return configured_; }
    size_t memoryFootprintBytes() const noexcept;
    const PitchShifterStats& stats() const noexcept { return stats_; }

    /**
     * Exact pitch-shift frequency ratio derived from signed cents difference:
     * `ratio = 2^(cents_difference / 1200)`.
     */
    static double centsToRatio(double cents_difference) noexcept;

private:
    void processSingleSample(
        float in_l,
        float in_r,
        const PitchControlFrame& control,
        float& out_l,
        float& out_r
    ) noexcept;

    PitchControlFrame queryContourAtFrame(int64_t timeline_frame) noexcept;

    float readCubicDelay(const std::vector<float>& ring, double delay_samples) const noexcept;
    double computeHalfSpan(double period_samples) const noexcept;
    double recenterDelayToPeriodGrid(double raw_delay, double period_samples) const noexcept;
    static float softLimitSample(float x, uint64_t& clipped_counter) noexcept;

    PitchShifterConfig config_{};
    bool configured_ = false;

    // Bounded power-of-two circular history buffers (L always allocated; R allocated if stereo)
    std::vector<float> ring_l_;
    std::vector<float> ring_r_;
    size_t ring_capacity_ = 0;
    size_t ring_mask_ = 0;
    size_t write_pos_ = 0;

    // Constant alignment latency and safe delay bounds
    int32_t latency_frames_ = 0;
    double max_period_samples_ = 740.0;
    double min_period_samples_ = 40.0;
    double min_grain_samples_ = 144.0;
    double min_safe_delay_ = 16.0;
    double max_safe_delay_ = 2000.0;

    // Dual-tap pitch-synchronous overlap-add state (shared across L & R for stereo lock)
    double phase_0_ = 0.5;
    double phase_1_ = 0.0;
    double delay_0_ = 0.0;
    double delay_1_ = 0.0;
    double latched_half_span_ = 240.0;

    // Smooth ratio, period, octave-guard, and dry/wet crossfade state
    double tracked_period_ = 240.0;
    bool has_tracked_period_ = false;
    double pending_octave_period_ = 0.0;
    int32_t octave_confirm_samples_ = 0;
    int32_t octave_confirm_threshold_ = 1200;

    double smoothed_cents_ = 0.0;
    float wet_mix_ = 0.0f;
    float last_target_freq_hz_ = 0.0f;
    int32_t voiced_hold_samples_ = 0;
    int32_t onset_window_samples_ = 3000;

    // Precomputed per-sample one-pole smoothing coefficients
    double alpha_period_ = 0.002;
    double alpha_cents_fast_ = 0.002;
    double alpha_cents_hold_ = 0.0005;
    float alpha_wet_attack_ = 0.003f;
    float alpha_wet_release_ = 0.002f;

    // Optional offline Stage 2 contour storage & streaming cursor
    std::vector<PitchContourPoint> contour_;
    size_t contour_cursor_ = 0;

    PitchShifterStats stats_{};
};

}  // namespace dxr::autotune
