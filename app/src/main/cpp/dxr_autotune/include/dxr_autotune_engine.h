#pragma once

#include "dxr_autotune_types.h"
#include "dxr_pitch_detector.h"
#include "dxr_spsc_ring_buffer.h"

#include <cstddef>
#include <cstdint>
#include <vector>

namespace dxr::autotune {

/**
 * Stateful streaming pitch-analysis engine for DXR Custom AutoTune (Stage 1).
 *
 * Maintains a bounded circular sample history across arbitrary incoming block sizes and executes
 * pitch analysis on a deterministic hop cadence. Also provides a lock-free SPSC ring buffer
 * (`pushAudioBlock` / `drainRingBuffer`) for decoupled producer/consumer worker execution.
 *
 * Real-time guarantees after configure():
 * - ZERO heap allocations in processBlock(), pushAudioBlock(), and drainRingBuffer().
 * - ZERO blocking locks, file I/O, or OS calls in processing paths.
 */
class DxrAutoTuneEngine {
public:
    DxrAutoTuneEngine();

    void configure(const PitchEngineConfig& config);

    void reset() noexcept;

    /**
     * Direct synchronous streaming ingestion: appends `frame_count` mono PCM samples into the
     * bounded circular history and triggers hop-rate pitch analysis whenever enough new samples
     * have arrived. Preserves full analysis continuity across arbitrary block boundaries.
     */
    const PitchAnalysisResult& processBlock(const float* mono_samples, size_t frame_count) noexcept;

    /**
     * Lock-free real-time producer entry point: copies mono PCM samples into the bounded SPSC ring
     * buffer without running FFT/YIN on the caller thread. Returns frames accepted.
     */
    size_t pushAudioBlock(const float* mono_samples, size_t frame_count) noexcept;

    /**
     * Consumer/worker entry point: drains queued PCM samples from the lock-free SPSC ring buffer
     * through processBlock() using a pre-allocated drain chunk buffer.
     * Returns total frames drained.
     */
    size_t drainRingBuffer() noexcept;

    const PitchAnalysisResult& latestResult() const noexcept { return latest_result_; }

    const PitchEngineConfig& config() const noexcept { return detector_.config(); }

    size_t memoryFootprintBytes() const noexcept;

    uint64_t droppedRingBufferSamples() const noexcept { return ring_buffer_.droppedSamples(); }

    static void packResultToDoubleArray(const PitchAnalysisResult& result, double* out_array) noexcept;

private:
    void runHopAnalysis() noexcept;

    DxrPitchDetector detector_;
    SpscFloatRingBuffer ring_buffer_;

    // Bounded circular analysis history (length == analysis_window_size)
    std::vector<float> history_ring_;
    std::vector<float> contiguous_window_;
    std::vector<float> drain_scratch_;

    size_t history_write_pos_ = 0;
    size_t history_filled_ = 0;
    size_t samples_since_last_hop_ = 0;

    PitchAnalysisResult latest_result_{};
};

}  // namespace dxr::autotune
