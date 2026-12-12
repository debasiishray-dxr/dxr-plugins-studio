#pragma once

#include "dxr_autotune_types.h"

#include <array>
#include <cstddef>
#include <cstdint>

namespace dxr::autotune {

/**
 * Independently authored C++17 Musical Key, Scale & Note-Target Quantizer
 * for DXR Custom AutoTune (Stage 2).
 *
 * Responsibilities:
 * - Maps detected vocal pitches (frequency Hz, confidence, voicing) onto the nearest valid
 *   note belonging to the configured musical root note, scale, and octave range.
 * - Uses accurate equal-temperament math parameterized by A4 reference frequency (default 440 Hz).
 * - Applies confidence gating, silence/unvoiced rejection, boundary hysteresis, and multi-hop
 *   vibrato/transition stabilization so targets do not chatter across scale boundaries.
 * - Prepares Stage 3+ Natural Tune & Hard Tune transition metadata WITHOUT performing any
 *   pitch shifting or audio modification.
 *
 * Real-time guarantees:
 * - Fixed-capacity stack/member arrays: ZERO heap allocations during configure() or quantize().
 * - Strictly lock-free and noexcept on audio/worker analysis paths.
 */
class DxrNoteQuantizer {
public:
    DxrNoteQuantizer();

    void configure(const QuantizerConfig& config) noexcept;

    void reset() noexcept;

    /**
     * Quantizes the Stage 1 detected pitch in `in_out` and populates ONLY the Stage 2 target fields,
     * preserving original detected frequency, note, octave, and cents deviation untouched.
     */
    void quantizeInPlace(PitchAnalysisResult& in_out) noexcept;

    /**
     * Stateless-input / stateful-continuity helper that recomputes original chromatic note info
     * for the active A4 reference AND computes the Stage 2 quantized target into `out_packed`
     * (size >= QUANTIZED_POINT_FIELD_COUNT). Used for instant native re-quantization of audio-file
     * pitch contours when key, scale, octave bounds, or A4 tuning changes.
     */
    void quantizePointToArray(
        float frequency_hz,
        float confidence,
        bool voiced,
        double* out_packed
    ) noexcept;

    const QuantizerConfig& config() const noexcept { return config_; }

    uint16_t activeRelativeMask() const noexcept { return active_relative_mask_; }

    size_t validNoteCount() const noexcept { return valid_note_count_; }

    size_t memoryFootprintBytes() const noexcept { return sizeof(*this); }

    /**
     * Returns the 12-bit relative interval mask (bit 0 = root) for any built-in ScaleType
     * or sanitized custom mask for SCALE_CUSTOM.
     */
    static uint16_t scaleBitmaskFor(ScaleType scale_type, uint16_t custom_mask) noexcept;

    /**
     * Checks whether a given MIDI note (0..127) belongs to the active root + relative interval mask.
     */
    static bool isMidiNoteInScale(int32_t midi_note, int32_t root_note, uint16_t relative_mask) noexcept;

    /**
     * Converts a MIDI note number to exact equal-temperament frequency in Hz for `a4_reference_hz`.
     */
    static float midiToFrequencyHz(int32_t midi_note, float a4_reference_hz) noexcept;

    /**
     * Converts a positive frequency in Hz to continuous floating-point MIDI pitch for `a4_reference_hz`.
     */
    static double frequencyToContinuousMidi(float frequency_hz, float a4_reference_hz) noexcept;

private:
    void rebuildValidNoteTable() noexcept;

    int32_t findNearestValidMidi(double continuous_midi) const noexcept;

    bool isMidiInValidTable(int32_t midi_note) const noexcept;

    QuantizerConfig config_{};
    uint16_t active_relative_mask_ = 0x0FFF;

    // Precomputed sorted list of valid MIDI notes in [min_octave..max_octave] belonging to the scale
    std::array<int32_t, 128> valid_midi_notes_{};
    size_t valid_note_count_ = 0;

    // Temporal continuity / hysteresis / vibrato stability state
    int32_t locked_target_midi_ = -1;
    int32_t pending_target_midi_ = -1;
    int32_t pending_target_hops_ = 0;
    int32_t unvoiced_hangover_hops_ = 0;
    int32_t locked_stable_hops_ = 0;
};

}  // namespace dxr::autotune
