#include "dxr_note_quantizer.h"
#include "dxr_pitch_detector.h"

#include <algorithm>
#include <cmath>

namespace dxr::autotune {

namespace {

// 12-bit relative interval masks (bit 0 = root, bit 1 = minor 2nd, ..., bit 11 = major 7th)
constexpr uint16_t kMaskChromatic       = 0b111111111111; // 0,1,2,3,4,5,6,7,8,9,10,11
constexpr uint16_t kMaskMajor           = 0b101010110101; // 0,2,4,5,7,9,11
constexpr uint16_t kMaskNaturalMinor    = 0b010110101101; // 0,2,3,5,7,8,10
constexpr uint16_t kMaskHarmonicMinor   = 0b100110101101; // 0,2,3,5,7,8,11
constexpr uint16_t kMaskMelodicMinor    = 0b101010101101; // 0,2,3,5,7,9,11
constexpr uint16_t kMaskMajorPentatonic = 0b001010010101; // 0,2,4,7,9
constexpr uint16_t kMaskMinorPentatonic = 0b010010101001; // 0,3,5,7,10
constexpr uint16_t kMaskBlues           = 0b010011101001; // 0,3,5,6,7,10
constexpr uint16_t kMaskDorian          = 0b011010101101; // 0,2,3,5,7,9,10
constexpr uint16_t kMaskMixolydian      = 0b011010110101; // 0,2,4,5,7,9,10

constexpr int32_t kMaxUnvoicedHangoverHops = 3;
// Melodic leap threshold: an excursion >= 135 cents from the locked note onto a candidate
// at least 2 semitones away confirms immediately so intentional vocal jumps track cleanly
// without lag, while smaller vibrato/boundary excursions require multi-hop confirmation.
constexpr double kImmediateLeapDistanceCents = 135.0;

inline int32_t wrapPitchClass(int32_t value) noexcept {
    int32_t m = value % 12;
    return (m < 0) ? (m + 12) : m;
}

inline void clearTargetFields(PitchAnalysisResult& r) noexcept {
    r.target_midi_note = -1;
    r.target_note_class = -1;
    r.target_octave = -1;
    r.target_frequency_hz = 0.0f;
    r.correction_cents = 0.0f;
    r.target_valid = false;
    r.target_transition = false;
    r.natural_tune_weight = 0.0f;
    r.hard_tune_ready = false;
}

}  // namespace

DxrNoteQuantizer::DxrNoteQuantizer() {
    configure(QuantizerConfig{});
}

uint16_t DxrNoteQuantizer::scaleBitmaskFor(ScaleType scale_type, uint16_t custom_mask) noexcept {
    switch (scale_type) {
        case SCALE_CHROMATIC:        return kMaskChromatic;
        case SCALE_MAJOR:            return kMaskMajor;
        case SCALE_NATURAL_MINOR:    return kMaskNaturalMinor;
        case SCALE_HARMONIC_MINOR:   return kMaskHarmonicMinor;
        case SCALE_MELODIC_MINOR:    return kMaskMelodicMinor;
        case SCALE_MAJOR_PENTATONIC: return kMaskMajorPentatonic;
        case SCALE_MINOR_PENTATONIC: return kMaskMinorPentatonic;
        case SCALE_BLUES:            return kMaskBlues;
        case SCALE_DORIAN:           return kMaskDorian;
        case SCALE_MIXOLYDIAN:       return kMaskMixolydian;
        case SCALE_CUSTOM: {
            const uint16_t masked = static_cast<uint16_t>(custom_mask & 0x0FFFu);
            // Guarantee at least the root note (bit 0) is active so custom scale is never empty
            return (masked != 0u) ? masked : 0x0001u;
        }
        default:
            return kMaskChromatic;
    }
}

bool DxrNoteQuantizer::isMidiNoteInScale(
    int32_t midi_note,
    int32_t root_note,
    uint16_t relative_mask
) noexcept {
    if (midi_note < 0 || midi_note > 127) return false;
    const int32_t rel_interval = wrapPitchClass(midi_note - wrapPitchClass(root_note));
    return ((relative_mask >> rel_interval) & 1u) != 0u;
}

float DxrNoteQuantizer::midiToFrequencyHz(int32_t midi_note, float a4_reference_hz) noexcept {
    if (midi_note < 0 || midi_note > 127 || !std::isfinite(a4_reference_hz) || a4_reference_hz <= 0.0f) {
        return 0.0f;
    }
    const double semitones_from_a4 = static_cast<double>(midi_note - 69);
    return static_cast<float>(static_cast<double>(a4_reference_hz) * std::pow(2.0, semitones_from_a4 / 12.0));
}

double DxrNoteQuantizer::frequencyToContinuousMidi(float frequency_hz, float a4_reference_hz) noexcept {
    if (!std::isfinite(frequency_hz) || frequency_hz <= 0.0f ||
        !std::isfinite(a4_reference_hz) || a4_reference_hz <= 0.0f) {
        return -1.0;
    }
    return 69.0 + 12.0 * std::log2(static_cast<double>(frequency_hz) / static_cast<double>(a4_reference_hz));
}

void DxrNoteQuantizer::configure(const QuantizerConfig& requested) noexcept {
    const QuantizerConfig previous = config_;
    const uint16_t previous_mask = active_relative_mask_;

    config_ = requested;
    config_.root_note = wrapPitchClass(requested.root_note);
    if (requested.scale_type < SCALE_CHROMATIC || requested.scale_type > SCALE_CUSTOM) {
        config_.scale_type = SCALE_CHROMATIC;
    }
    config_.custom_scale_mask = static_cast<uint16_t>(requested.custom_scale_mask & 0x0FFFu);
    if (config_.custom_scale_mask == 0u) {
        config_.custom_scale_mask = 0x0001u;
    }
    config_.a4_reference_hz = std::isfinite(requested.a4_reference_hz)
        ? std::clamp(requested.a4_reference_hz, 400.0f, 480.0f)
        : 440.0f;
    config_.min_octave = std::clamp(requested.min_octave, 0, 7);
    config_.max_octave = std::clamp(requested.max_octave, config_.min_octave, 8);
    config_.min_confidence = std::isfinite(requested.min_confidence)
        ? std::clamp(requested.min_confidence, 0.40f, 0.98f)
        : 0.72f;
    config_.hysteresis_cents = std::isfinite(requested.hysteresis_cents)
        ? std::clamp(requested.hysteresis_cents, 0.0f, 45.0f)
        : 18.0f;
    config_.stability_hold_hops = std::clamp(requested.stability_hold_hops, 1, 8);

    active_relative_mask_ = scaleBitmaskFor(config_.scale_type, config_.custom_scale_mask);
    rebuildValidNoteTable();

    const bool musical_lattice_changed =
        (previous.root_note != config_.root_note) ||
        (previous.scale_type != config_.scale_type) ||
        (previous_mask != active_relative_mask_) ||
        (previous.min_octave != config_.min_octave) ||
        (previous.max_octave != config_.max_octave) ||
        (std::abs(previous.a4_reference_hz - config_.a4_reference_hz) > 1e-4f);

    // When the scale/key/octave/tuning lattice changes (or the locked note is no longer valid),
    // clear stale hysteresis lock so live key/scale switches snap immediately to the new scale.
    if (musical_lattice_changed || (locked_target_midi_ >= 0 && !isMidiInValidTable(locked_target_midi_))) {
        reset();
    } else {
        pending_target_midi_ = -1;
        pending_target_hops_ = 0;
    }
}

void DxrNoteQuantizer::reset() noexcept {
    locked_target_midi_ = -1;
    pending_target_midi_ = -1;
    pending_target_hops_ = 0;
    unvoiced_hangover_hops_ = 0;
    locked_stable_hops_ = 0;
}

void DxrNoteQuantizer::rebuildValidNoteTable() noexcept {
    valid_note_count_ = 0;
    const int32_t min_midi = std::clamp((config_.min_octave + 1) * 12, 0, 127);
    const int32_t max_midi = std::clamp(((config_.max_octave + 1) * 12) + 11, min_midi, 127);

    for (int32_t midi = min_midi; midi <= max_midi; ++midi) {
        if (isMidiNoteInScale(midi, config_.root_note, active_relative_mask_)) {
            valid_midi_notes_[valid_note_count_++] = midi;
        }
    }

    // Defensive fallback: if octave clamping somehow excluded every note, include nearest root
    if (valid_note_count_ == 0) {
        const int32_t fallback_midi = std::clamp(((config_.min_octave + 1) * 12) + config_.root_note, 0, 127);
        valid_midi_notes_[0] = fallback_midi;
        valid_note_count_ = 1;
    }
}

bool DxrNoteQuantizer::isMidiInValidTable(int32_t midi_note) const noexcept {
    if (midi_note < 0 || valid_note_count_ == 0) return false;
    auto begin = valid_midi_notes_.begin();
    auto end = begin + static_cast<std::ptrdiff_t>(valid_note_count_);
    return std::binary_search(begin, end, midi_note);
}

int32_t DxrNoteQuantizer::findNearestValidMidi(double continuous_midi) const noexcept {
    if (valid_note_count_ == 0) return -1;
    if (valid_note_count_ == 1) return valid_midi_notes_[0];

    // Binary search for the first valid MIDI note >= continuous_midi so octave boundaries
    // (e.g., B3=59 vs C4=60 in C Major) are compared directly in continuous semitone space.
    size_t lo = 0;
    size_t hi = valid_note_count_;
    while (lo < hi) {
        const size_t mid = lo + ((hi - lo) >> 1);
        if (static_cast<double>(valid_midi_notes_[mid]) < continuous_midi) {
            lo = mid + 1;
        } else {
            hi = mid;
        }
    }

    if (lo == 0) {
        return valid_midi_notes_[0];
    }
    if (lo >= valid_note_count_) {
        return valid_midi_notes_[valid_note_count_ - 1];
    }

    const int32_t upper_midi = valid_midi_notes_[lo];
    const int32_t lower_midi = valid_midi_notes_[lo - 1];
    const double dist_upper = std::abs(static_cast<double>(upper_midi) - continuous_midi);
    const double dist_lower = std::abs(continuous_midi - static_cast<double>(lower_midi));

    // Deterministic tie-breaking: prefer the note strictly closer; on exact midpoint tie,
    // prefer the upper scale degree consistently (avoids ambiguous rounding jitter).
    constexpr double kTieEps = 1e-6;
    if (dist_lower + kTieEps < dist_upper) {
        return lower_midi;
    }
    return upper_midi;
}

void DxrNoteQuantizer::quantizeInPlace(PitchAnalysisResult& in_out) noexcept {
    const bool valid_input =
        in_out.voiced &&
        std::isfinite(in_out.frequency_hz) &&
        in_out.frequency_hz > 0.0f &&
        std::isfinite(in_out.confidence) &&
        in_out.confidence >= config_.min_confidence &&
        valid_note_count_ > 0;

    if (!valid_input) {
        clearTargetFields(in_out);
        ++unvoiced_hangover_hops_;
        pending_target_midi_ = -1;
        pending_target_hops_ = 0;
        if (unvoiced_hangover_hops_ > kMaxUnvoicedHangoverHops) {
            locked_target_midi_ = -1;
            locked_stable_hops_ = 0;
        }
        return;
    }

    unvoiced_hangover_hops_ = 0;

    const double continuous_midi = frequencyToContinuousMidi(in_out.frequency_hz, config_.a4_reference_hz);
    if (!std::isfinite(continuous_midi)) {
        clearTargetFields(in_out);
        return;
    }

    const int32_t nearest_midi = findNearestValidMidi(continuous_midi);
    if (nearest_midi < 0) {
        clearTargetFields(in_out);
        return;
    }

    int32_t chosen_midi = nearest_midi;
    bool transitioned = false;

    if (locked_target_midi_ < 0 || !isMidiInValidTable(locked_target_midi_)) {
        // First valid pitch lock after silence or scale change
        locked_target_midi_ = nearest_midi;
        pending_target_midi_ = -1;
        pending_target_hops_ = 0;
        locked_stable_hops_ = 1;
        chosen_midi = nearest_midi;
        transitioned = true;
    } else if (nearest_midi == locked_target_midi_) {
        // Stable on current locked target
        pending_target_midi_ = -1;
        pending_target_hops_ = 0;
        if (locked_stable_hops_ < 1000) ++locked_stable_hops_;
        chosen_midi = locked_target_midi_;
    } else {
        // Candidate differs from currently locked target: evaluate boundary hysteresis & vibrato stability
        const double dist_locked_cents = std::abs(static_cast<double>(locked_target_midi_) - continuous_midi) * 100.0;
        const double dist_nearest_cents = std::abs(static_cast<double>(nearest_midi) - continuous_midi) * 100.0;
        const double advantage_cents = dist_locked_cents - dist_nearest_cents;

        if (advantage_cents <= static_cast<double>(config_.hysteresis_cents)) {
            // Still inside hysteresis dead-band around the scale boundary: hold locked target
            pending_target_midi_ = -1;
            pending_target_hops_ = 0;
            if (locked_stable_hops_ < 1000) ++locked_stable_hops_;
            chosen_midi = locked_target_midi_;
        } else {
            // Clear preference for new scale note. Distinguish deliberate leaps from narrow vibrato dips.
            const int32_t semitone_jump = std::abs(nearest_midi - locked_target_midi_);
            const bool is_deliberate_leap =
                (semitone_jump >= 2) && (dist_locked_cents >= kImmediateLeapDistanceCents);

            if (is_deliberate_leap || config_.stability_hold_hops <= 1) {
                locked_target_midi_ = nearest_midi;
                pending_target_midi_ = -1;
                pending_target_hops_ = 0;
                locked_stable_hops_ = 1;
                chosen_midi = nearest_midi;
                transitioned = true;
            } else {
                if (pending_target_midi_ == nearest_midi) {
                    ++pending_target_hops_;
                } else {
                    pending_target_midi_ = nearest_midi;
                    pending_target_hops_ = 1;
                }

                if (pending_target_hops_ >= config_.stability_hold_hops) {
                    locked_target_midi_ = nearest_midi;
                    pending_target_midi_ = -1;
                    pending_target_hops_ = 0;
                    locked_stable_hops_ = 1;
                    chosen_midi = nearest_midi;
                    transitioned = true;
                } else {
                    // Hold previous locked note while awaiting consecutive-hop confirmation
                    chosen_midi = locked_target_midi_;
                }
            }
        }
    }

    const float target_hz = midiToFrequencyHz(chosen_midi, config_.a4_reference_hz);
    const double correction_cents_d =
        (target_hz > 0.0f)
            ? (1200.0 * std::log2(static_cast<double>(target_hz) / static_cast<double>(in_out.frequency_hz)))
            : 0.0;

    // Stage 3+ Natural Tune & Hard Tune readiness metadata (NO pitch shifting performed here)
    const float conf_span = std::max(0.05f, 1.0f - config_.min_confidence);
    const float conf_norm = std::clamp((in_out.confidence - config_.min_confidence) / conf_span, 0.0f, 1.0f);
    const float stability_ramp = std::clamp(static_cast<float>(locked_stable_hops_) / 4.0f, 0.25f, 1.0f);
    const float natural_weight = std::clamp((0.35f + 0.65f * conf_norm) * stability_ramp, 0.0f, 1.0f);

    in_out.target_midi_note = chosen_midi;
    in_out.target_note_class = wrapPitchClass(chosen_midi);
    in_out.target_octave = (chosen_midi / 12) - 1;
    in_out.target_frequency_hz = target_hz;
    in_out.correction_cents = static_cast<float>(std::isfinite(correction_cents_d) ? correction_cents_d : 0.0);
    in_out.target_valid = true;
    in_out.target_transition = transitioned;
    in_out.natural_tune_weight = natural_weight;
    in_out.hard_tune_ready = true;
}

void DxrNoteQuantizer::quantizePointToArray(
    float frequency_hz,
    float confidence,
    bool voiced,
    double* out_packed
) noexcept {
    if (out_packed == nullptr) return;

    PitchAnalysisResult tmp{};
    tmp.frequency_hz = (voiced && std::isfinite(frequency_hz) && frequency_hz > 0.0f) ? frequency_hz : 0.0f;
    tmp.confidence = std::isfinite(confidence) ? std::clamp(confidence, 0.0f, 1.0f) : 0.0f;
    tmp.voiced = voiced && tmp.frequency_hz > 0.0f;

    if (tmp.voiced) {
        DxrPitchDetector::frequencyToMusicalNote(
            tmp.frequency_hz,
            config_.a4_reference_hz,
            tmp.midi_note,
            tmp.note_class,
            tmp.octave,
            tmp.cents_deviation
        );
    }

    quantizeInPlace(tmp);

    out_packed[QPOINT_ORIG_MIDI_NOTE] = static_cast<double>(tmp.midi_note);
    out_packed[QPOINT_ORIG_NOTE_CLASS] = static_cast<double>(tmp.note_class);
    out_packed[QPOINT_ORIG_OCTAVE] = static_cast<double>(tmp.octave);
    out_packed[QPOINT_ORIG_CENTS_DEV] = static_cast<double>(tmp.cents_deviation);
    out_packed[QPOINT_TARGET_MIDI_NOTE] = static_cast<double>(tmp.target_midi_note);
    out_packed[QPOINT_TARGET_NOTE_CLASS] = static_cast<double>(tmp.target_note_class);
    out_packed[QPOINT_TARGET_OCTAVE] = static_cast<double>(tmp.target_octave);
    out_packed[QPOINT_TARGET_FREQUENCY_HZ] = static_cast<double>(tmp.target_frequency_hz);
    out_packed[QPOINT_CORRECTION_CENTS] = static_cast<double>(tmp.correction_cents);
    out_packed[QPOINT_TARGET_VALID] = tmp.target_valid ? 1.0 : 0.0;
    out_packed[QPOINT_TARGET_TRANSITION] = tmp.target_transition ? 1.0 : 0.0;
    out_packed[QPOINT_NATURAL_TUNE_WEIGHT] = static_cast<double>(tmp.natural_tune_weight);
    out_packed[QPOINT_HARD_TUNE_READY] = tmp.hard_tune_ready ? 1.0 : 0.0;
}

}  // namespace dxr::autotune
