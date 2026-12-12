#pragma once

#include "dxr_autotune_types.h"
#include "dxr_fft.h"

#include <cstddef>
#include <cstdint>
#include <vector>

namespace dxr::autotune {

/**
 * Independently authored FFT-accelerated YIN monophonic pitch detector for DXR Custom AutoTune.
 *
 * All working buffers (FFT scratch arrays, cumulative energy prefix table, CMNDF buffer, and
 * analysis frame buffer) are allocated once in configure() so analyzeWindow() performs ZERO heap
 * allocations during real-time processing.
 */
class DxrPitchDetector {
public:
    DxrPitchDetector() = default;

    void configure(const PitchEngineConfig& config);

    void reset() noexcept;

    /**
     * Analyzes a contiguous mono PCM window of length config_.analysis_window_size.
     * Writes frequency, musical note, octave, cents deviation, confidence, and voicing into `out`.
     * Performs ZERO heap allocations and ZERO blocking operations.
     */
    void analyzeWindow(const float* window_samples, size_t window_length, PitchAnalysisResult& out) noexcept;

    void setA4ReferenceHz(float a4_hz) noexcept {
        if (a4_hz >= 400.0f && a4_hz <= 480.0f) {
            config_.a4_reference_hz = a4_hz;
        }
    }

    const PitchEngineConfig& config() const noexcept { return config_; }

    size_t memoryFootprintBytes() const noexcept;

    /**
     * Maps a positive frequency in Hz to nearest MIDI note, note class (0..11), octave, and cents
     * deviation (-50..+50) relative to `a4_reference_hz`.
     */
    static void frequencyToMusicalNote(
        float frequency_hz,
        float a4_reference_hz,
        int32_t& out_midi_note,
        int32_t& out_note_class,
        int32_t& out_octave,
        float& out_cents
    ) noexcept;

private:
    int32_t findHarmonicSafeBestLag(int32_t tau_min, int32_t tau_max, float& out_cmndf_value) const noexcept;
    float refineLagParabolic(int32_t tau, int32_t tau_min, int32_t tau_max) const noexcept;

    PitchEngineConfig config_{};
    int32_t integration_window_ = 1024;
    int32_t tau_min_ = 40;
    int32_t tau_max_ = 738;
    float silence_rms_linear_ = 0.00251189f;  // 10^(-52 / 20)

    Radix2Fft fft_;
    std::vector<float> work_frame_;
    std::vector<float> fft_a_real_;
    std::vector<float> fft_a_imag_;
    std::vector<float> fft_b_real_;
    std::vector<float> fft_b_imag_;
    std::vector<double> prefix_sq_energy_;
    std::vector<float> cmndf_;

    // Lightweight voiced-state continuity tracking (bounded scalar state, zero allocations)
    float prev_voiced_freq_hz_ = 0.0f;
    int32_t unvoiced_hangover_hops_ = 0;
};

}  // namespace dxr::autotune
