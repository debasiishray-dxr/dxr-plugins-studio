#include "dxr_pitch_shifter.h"

#include <algorithm>
#include <cmath>
#include <new>

namespace dxr::autotune {

namespace {

constexpr double kPi = 3.1415926535897932384626433832795;

size_t nextPowerOfTwo(size_t value) noexcept {
    size_t p = 256;
    while (p < value && p < (static_cast<size_t>(1) << 20)) {
        p <<= 1;
    }
    return p;
}

double onePoleAlpha(double time_constant_sec, double sample_rate) noexcept {
    if (time_constant_sec <= 0.0 || sample_rate <= 0.0) return 1.0;
    return 1.0 - std::exp(-1.0 / (time_constant_sec * sample_rate));
}

}  // namespace

DxrPitchShifter::DxrPitchShifter() = default;

double DxrPitchShifter::centsToRatio(double cents_difference) noexcept {
    if (!std::isfinite(cents_difference)) return 1.0;
    const double clamped = std::clamp(cents_difference, -1200.0, 1200.0);
    return std::pow(2.0, clamped / 1200.0);
}

bool DxrPitchShifter::configure(const PitchShifterConfig& config) noexcept {
    if (config.sample_rate < 8000 || config.sample_rate > 192000) {
        configured_ = false;
        return false;
    }
    if (config.channels < 1 || config.channels > 2) {
        configured_ = false;
        return false;
    }

    PitchShifterConfig clean = config;
    clean.min_frequency_hz = std::clamp(clean.min_frequency_hz, 40.0f, 300.0f);
    clean.max_frequency_hz = std::clamp(clean.max_frequency_hz, clean.min_frequency_hz + 60.0f, 2400.0f);
    clean.min_confidence = std::clamp(clean.min_confidence, 0.20f, 0.98f);
    clean.max_shift_cents = std::clamp(clean.max_shift_cents, 50.0f, 1200.0f);
    config_ = clean;

    const double sr = static_cast<double>(config_.sample_rate);
    max_period_samples_ = std::ceil(sr / static_cast<double>(config_.min_frequency_hz));
    min_period_samples_ = std::max(8.0, std::floor(sr / static_cast<double>(config_.max_frequency_hz)));
    // Keep crossfade half-span >= 3.2 ms so even high vocal notes crossfade cleanly without sidebands
    min_grain_samples_ = std::max(32.0, std::ceil(sr * 0.0032));

    // Fixed dry/wet center alignment latency: 2 * max_period + 64 samples (~32 ms @ 48 kHz)
    latency_frames_ = static_cast<int32_t>(std::ceil(2.0 * max_period_samples_)) + 64;

    // Bounded power-of-two ring capacity: 4 * max_period + 256 (4096 @ 48 kHz = 16 KB/ch)
    const size_t required = static_cast<size_t>(std::ceil(4.0 * max_period_samples_)) + 256;
    ring_capacity_ = nextPowerOfTwo(required);
    ring_mask_ = ring_capacity_ - 1;

    min_safe_delay_ = 16.0;
    max_safe_delay_ = static_cast<double>(ring_capacity_) - 16.0;

    // Pre-allocate bounded circular buffers once during configure()
    ring_l_.assign(ring_capacity_, 0.0f);
    if (config_.channels == 2) {
        ring_r_.assign(ring_capacity_, 0.0f);
    } else {
        ring_r_.clear();
        ring_r_.shrink_to_fit();
    }

    // Time-constant smoothing coefficients
    alpha_period_ = onePoleAlpha(0.008, sr);          // 8 ms smooth period tracking
    alpha_cents_fast_ = onePoleAlpha(0.012, sr);      // 12 ms prompt onset/transition lock
    alpha_cents_hold_ = onePoleAlpha(0.045, sr);      // 45 ms sustained hold (preserves 5-7 Hz vibrato)
    alpha_wet_attack_ = static_cast<float>(onePoleAlpha(0.008, sr));   // 8 ms click-free engage
    alpha_wet_release_ = static_cast<float>(onePoleAlpha(0.012, sr));  // 12 ms smooth bypass release

    onset_window_samples_ = static_cast<int32_t>(std::ceil(sr * 0.065));      // 65 ms onset lock window
    octave_confirm_threshold_ = static_cast<int32_t>(std::ceil(sr * 0.030));  // 30 ms octave-jump guard

    configured_ = true;
    reset();
    return true;
}

void DxrPitchShifter::reset() noexcept {
    std::fill(ring_l_.begin(), ring_l_.end(), 0.0f);
    if (!ring_r_.empty()) {
        std::fill(ring_r_.begin(), ring_r_.end(), 0.0f);
    }
    write_pos_ = 0;

    const double default_period = std::clamp(
        static_cast<double>(config_.sample_rate) / 220.0,
        min_period_samples_,
        max_period_samples_
    );
    tracked_period_ = default_period;
    has_tracked_period_ = false;
    pending_octave_period_ = 0.0;
    octave_confirm_samples_ = 0;

    latched_half_span_ = computeHalfSpan(default_period);
    phase_0_ = 0.5;
    phase_1_ = 0.0;
    delay_0_ = static_cast<double>(latency_frames_);
    delay_1_ = recenterDelayToPeriodGrid(delay_0_ - latched_half_span_, default_period);

    smoothed_cents_ = 0.0;
    wet_mix_ = 0.0f;
    last_target_freq_hz_ = 0.0f;
    voiced_hold_samples_ = 0;
    contour_cursor_ = 0;

    stats_ = PitchShifterStats{};
    stats_.latency_frames = latency_frames_;
    stats_.memory_bytes = static_cast<uint64_t>(memoryFootprintBytes());
}

bool DxrPitchShifter::setContour(const PitchContourPoint* points, size_t count) noexcept {
    contour_.clear();
    contour_cursor_ = 0;
    if (points == nullptr || count == 0) {
        stats_.memory_bytes = static_cast<uint64_t>(memoryFootprintBytes());
        return true;
    }
    // Cap contour capacity at a reasonable bounded upper limit to prevent unbounded allocations
    constexpr size_t kMaxContourPoints = 262144;
    const size_t safe_count = std::min(count, kMaxContourPoints);
    contour_.reserve(safe_count);
    for (size_t i = 0; i < safe_count; ++i) {
        contour_.push_back(points[i]);
    }
    stats_.memory_bytes = static_cast<uint64_t>(memoryFootprintBytes());
    return true;
}

void DxrPitchShifter::clearContour() noexcept {
    contour_.clear();
    contour_cursor_ = 0;
    stats_.memory_bytes = static_cast<uint64_t>(memoryFootprintBytes());
}

size_t DxrPitchShifter::memoryFootprintBytes() const noexcept {
    size_t bytes = sizeof(*this);
    bytes += ring_l_.capacity() * sizeof(float);
    bytes += ring_r_.capacity() * sizeof(float);
    bytes += contour_.capacity() * sizeof(PitchContourPoint);
    return bytes;
}

double DxrPitchShifter::computeHalfSpan(double period_samples) const noexcept {
    const double safe_p = std::clamp(period_samples, min_period_samples_, max_period_samples_);
    // Integer multiple M >= 1 of exact fundamental period T0 so overlapping heads remain 0-deg in phase
    int32_t mult = 1;
    while (static_cast<double>(mult) * safe_p < min_grain_samples_ && mult < 16) {
        ++mult;
    }
    const double max_allowed_half = std::max(safe_p, max_period_samples_);
    while (mult > 1 && static_cast<double>(mult) * safe_p > max_allowed_half) {
        --mult;
    }
    return static_cast<double>(mult) * safe_p;
}

double DxrPitchShifter::recenterDelayToPeriodGrid(double raw_delay, double period_samples) const noexcept {
    const double safe_p = std::clamp(period_samples, min_period_samples_, max_period_samples_);
    const double center = static_cast<double>(latency_frames_);
    double d = raw_delay;

    // If delay drifted more than 1.25 periods from alignment center, step by integer multiples of T0
    const double max_drift = std::max(1.25 * safe_p, 1.05 * latched_half_span_);
    if (d < center - max_drift) {
        const double steps = std::ceil((center - max_drift - d) / safe_p);
        d += steps * safe_p;
    } else if (d > center + max_drift) {
        const double steps = std::ceil((d - (center + max_drift)) / safe_p);
        d -= steps * safe_p;
    }

    // Absolute safety bounds inside the circular ring buffer
    while (d < min_safe_delay_ && (d + safe_p) < max_safe_delay_) {
        d += safe_p;
    }
    while (d > max_safe_delay_ && (d - safe_p) > min_safe_delay_) {
        d -= safe_p;
    }
    return std::clamp(d, min_safe_delay_, max_safe_delay_);
}

float DxrPitchShifter::readCubicDelay(const std::vector<float>& ring, double delay_samples) const noexcept {
    const double safe_d = std::clamp(delay_samples, 2.0, static_cast<double>(ring_capacity_ - 3));
    const double int_part = std::floor(safe_d);
    const double frac = safe_d - int_part;
    const size_t base_delay = static_cast<size_t>(int_part);

    // 4-point Catmull-Rom Cubic Hermite interpolation along increasing delay direction
    const size_t idx_m1 = (write_pos_ - base_delay + 1) & ring_mask_;
    const size_t idx_0 = (write_pos_ - base_delay) & ring_mask_;
    const size_t idx_p1 = (write_pos_ - base_delay - 1) & ring_mask_;
    const size_t idx_p2 = (write_pos_ - base_delay - 2) & ring_mask_;

    const float ym1 = ring[idx_m1];
    const float y0 = ring[idx_0];
    const float yp1 = ring[idx_p1];
    const float yp2 = ring[idx_p2];

    const float t = static_cast<float>(frac);
    const float c0 = y0;
    const float c1 = 0.5f * (yp1 - ym1);
    const float c2 = ym1 - 2.5f * y0 + 2.0f * yp1 - 0.5f * yp2;
    const float c3 = 0.5f * (yp2 - ym1) + 1.5f * (y0 - yp1);
    return ((c3 * t + c2) * t + c1) * t + c0;
}

float DxrPitchShifter::softLimitSample(float x, uint64_t& clipped_counter) noexcept {
    if (!std::isfinite(x)) {
        ++clipped_counter;
        return 0.0f;
    }
    constexpr float kKnee = 0.985f;
    const float ax = std::fabs(x);
    if (ax <= kKnee) {
        return x;
    }
    if (ax >= 1.0f) {
        ++clipped_counter;
    }
    const float excess = (ax - kKnee) / (1.0f - kKnee);
    const float limited = kKnee + (1.0f - kKnee) * std::tanh(excess);
    return (x >= 0.0f) ? std::min(limited, 0.9999f) : -std::min(limited, 0.9999f);
}

PitchControlFrame DxrPitchShifter::queryContourAtFrame(int64_t timeline_frame) noexcept {
    PitchControlFrame empty{};
    if (contour_.empty() || timeline_frame < 0) {
        return empty;
    }

    const size_t n = contour_.size();
    // Keep cursor monotonically synchronized (supports both forward streaming and reset/rewind)
    if (contour_cursor_ >= n || contour_[contour_cursor_].frame_index > timeline_frame) {
        contour_cursor_ = 0;
    }
    while (contour_cursor_ + 1 < n && contour_[contour_cursor_ + 1].frame_index <= timeline_frame) {
        ++contour_cursor_;
    }

    const PitchContourPoint& p0 = contour_[contour_cursor_];
    if (contour_cursor_ + 1 >= n) {
        // After last contour point: allow a short hold window (~80 ms), then safely treat as unvoiced
        const int64_t max_tail = static_cast<int64_t>(config_.sample_rate) / 12;
        if (timeline_frame - p0.frame_index <= max_tail) {
            return p0.control;
        }
        return empty;
    }

    const PitchContourPoint& p1 = contour_[contour_cursor_ + 1];
    // Before first contour point: allow short lead-in hold (~80 ms)
    if (timeline_frame < p0.frame_index) {
        const int64_t max_lead = static_cast<int64_t>(config_.sample_rate) / 12;
        if (p0.frame_index - timeline_frame <= max_lead) {
            return p0.control;
        }
        return empty;
    }

    const int64_t span = p1.frame_index - p0.frame_index;
    if (span <= 0) {
        return p0.control;
    }

    // If there is a huge gap between contour points (> 250 ms), do not interpolate across silence
    const int64_t max_interp_gap = static_cast<int64_t>(config_.sample_rate) / 4;
    if (span > max_interp_gap) {
        return (timeline_frame - p0.frame_index <= max_interp_gap / 2) ? p0.control : empty;
    }

    const double frac = static_cast<double>(timeline_frame - p0.frame_index) / static_cast<double>(span);

    // If either side is unvoiced/invalid, use nearest point without interpolating invalid frequencies
    const bool v0 = p0.control.voiced && p0.control.target_valid;
    const bool v1 = p1.control.voiced && p1.control.target_valid;
    if (!v0 || !v1) {
        return (frac < 0.5) ? p0.control : p1.control;
    }

    // If target note changed between p0 and p1, switch cleanly at midpoint and mark target_transition
    const bool target_changed =
        (p0.control.target_freq_hz > 0.0f && p1.control.target_freq_hz > 0.0f) &&
        (std::fabs(p1.control.target_freq_hz - p0.control.target_freq_hz) / p0.control.target_freq_hz > 0.02f);
    if (target_changed) {
        PitchControlFrame chosen = (frac < 0.5) ? p0.control : p1.control;
        if (frac >= 0.5) {
            chosen.target_transition = true;
        }
        return chosen;
    }

    // Both voiced with same target note: interpolate source frequency, cents, and confidence smoothly
    PitchControlFrame interp = p0.control;
    interp.source_freq_hz = static_cast<float>(
        static_cast<double>(p0.control.source_freq_hz) * (1.0 - frac) +
        static_cast<double>(p1.control.source_freq_hz) * frac
    );
    interp.correction_cents = static_cast<float>(
        static_cast<double>(p0.control.correction_cents) * (1.0 - frac) +
        static_cast<double>(p1.control.correction_cents) * frac
    );
    interp.confidence = static_cast<float>(
        static_cast<double>(p0.control.confidence) * (1.0 - frac) +
        static_cast<double>(p1.control.confidence) * frac
    );
    interp.target_transition = p0.control.target_transition || p1.control.target_transition;
    return interp;
}

void DxrPitchShifter::processSingleSample(
    float in_l,
    float in_r,
    const PitchControlFrame& control,
    float& out_l,
    float& out_r
) noexcept {
    const float safe_l = std::isfinite(in_l) ? in_l : 0.0f;
    const float safe_r = std::isfinite(in_r) ? in_r : 0.0f;

    // 1. Write incoming sample into bounded circular ring buffer(s)
    ring_l_[write_pos_] = safe_l;
    if (config_.channels == 2) {
        ring_r_[write_pos_] = safe_r;
    }

    // 2. Time-aligned dry reference sample at exact constant latency_frames_
    const size_t dry_idx = (write_pos_ - static_cast<size_t>(latency_frames_)) & ring_mask_;
    const float dry_l = ring_l_[dry_idx];
    const float dry_r = (config_.channels == 2) ? ring_r_[dry_idx] : dry_l;

    // 3. Validate pitch target & confidence (never shift unvoiced, breath, silence, or low confidence)
    const bool valid_source =
        control.voiced &&
        control.target_valid &&
        std::isfinite(control.source_freq_hz) &&
        control.source_freq_hz >= config_.min_frequency_hz &&
        control.source_freq_hz <= config_.max_frequency_hz &&
        std::isfinite(control.confidence) &&
        control.confidence >= config_.min_confidence;

    double target_cents = 0.0;
    if (valid_source) {
        if (std::isfinite(control.correction_cents)) {
            target_cents = static_cast<double>(control.correction_cents);
        } else if (std::isfinite(control.target_freq_hz) && control.target_freq_hz > 0.0f) {
            target_cents = 1200.0 * std::log2(
                static_cast<double>(control.target_freq_hz) / static_cast<double>(control.source_freq_hz)
            );
        }
        target_cents = std::clamp(
            target_cents,
            -static_cast<double>(config_.max_shift_cents),
            static_cast<double>(config_.max_shift_cents)
        );
    }

    // 4. Update period tracker (with octave-jump guard) and adaptive cents/wet smoothing
    const float target_wet = valid_source ? 1.0f : 0.0f;
    if (valid_source) {
        const double raw_period = std::clamp(
            static_cast<double>(config_.sample_rate) / static_cast<double>(control.source_freq_hz),
            min_period_samples_,
            max_period_samples_
        );

        const bool fresh_voiced_onset = (wet_mix_ < 0.02f) || !has_tracked_period_;
        if (fresh_voiced_onset) {
            // Re-anchor cleanly at voiced onset so the start of each syllable has zero scoop/click
            tracked_period_ = raw_period;
            has_tracked_period_ = true;
            pending_octave_period_ = 0.0;
            octave_confirm_samples_ = 0;

            smoothed_cents_ = target_cents;
            voiced_hold_samples_ = 0;
            last_target_freq_hz_ = control.target_freq_hz;

            latched_half_span_ = computeHalfSpan(tracked_period_);
            phase_0_ = 0.5;
            phase_1_ = 0.0;
            delay_0_ = static_cast<double>(latency_frames_);
            const double init_ratio = centsToRatio(smoothed_cents_);
            const double dir_sign = (init_ratio <= 1.0) ? -1.0 : 1.0;
            delay_1_ = recenterDelayToPeriodGrid(delay_0_ + dir_sign * latched_half_span_, tracked_period_);
        } else {
            // Guard against transient 1-2 hop octave glitches from subharmonics
            const double oct_diff = std::fabs(std::log2(raw_period / tracked_period_));
            if (oct_diff > 0.75) {
                if (pending_octave_period_ > 0.0 &&
                    std::fabs(std::log2(raw_period / pending_octave_period_)) < 0.25) {
                    ++octave_confirm_samples_;
                    if (octave_confirm_samples_ >= octave_confirm_threshold_) {
                        tracked_period_ = raw_period;
                        pending_octave_period_ = 0.0;
                        octave_confirm_samples_ = 0;
                    }
                } else {
                    pending_octave_period_ = raw_period;
                    octave_confirm_samples_ = 1;
                }
            } else {
                pending_octave_period_ = 0.0;
                octave_confirm_samples_ = 0;
                tracked_period_ += alpha_period_ * (raw_period - tracked_period_);
            }

            // Detect target-note transitions so new notes lock promptly while sustained notes preserve vibrato
            const bool target_note_switched =
                control.target_transition ||
                (last_target_freq_hz_ > 0.0f && control.target_freq_hz > 0.0f &&
                 std::fabs(control.target_freq_hz - last_target_freq_hz_) / last_target_freq_hz_ > 0.025f);
            if (target_note_switched) {
                voiced_hold_samples_ = 0;
                last_target_freq_hz_ = control.target_freq_hz;
            } else if (voiced_hold_samples_ < onset_window_samples_) {
                ++voiced_hold_samples_;
            }

            const double alpha_cents = (voiced_hold_samples_ < onset_window_samples_)
                ? alpha_cents_fast_
                : alpha_cents_hold_;
            smoothed_cents_ += alpha_cents * (target_cents - smoothed_cents_);
        }

        wet_mix_ += alpha_wet_attack_ * (target_wet - wet_mix_);
    } else {
        // Smoothly crossfade back to dry bypass for unvoiced consonants, breaths, and silence
        wet_mix_ += alpha_wet_release_ * (target_wet - wet_mix_);
        smoothed_cents_ += alpha_cents_hold_ * (0.0 - smoothed_cents_);
        voiced_hold_samples_ = 0;
        if (wet_mix_ < 1e-4f) {
            wet_mix_ = 0.0f;
            has_tracked_period_ = false;
        }
    }

    // 5. Pitch-synchronous dual-tap synthesis when wet_mix_ is active; exact dry bypass otherwise
    float final_l = dry_l;
    float final_r = dry_r;
    double applied_ratio = 1.0;

    if (wet_mix_ > 1e-5f) {
        applied_ratio = centsToRatio(smoothed_cents_);
        const double delta_delay = 1.0 - applied_ratio;
        const double full_span = std::max(2.0 * latched_half_span_, 32.0);
        const double delta_phase = delta_delay / full_span;

        // Advance both delay taps identically (zero Doppler error from period updates!)
        delay_0_ += delta_delay;
        delay_1_ += delta_delay;
        phase_0_ += delta_phase;
        phase_1_ += delta_phase;

        // Wrap tap 0 ONLY when its Hann weight passes through 0.0 (click-free exact-period splice)
        if (phase_0_ >= 1.0) {
            phase_0_ -= 1.0;
            phase_1_ = (phase_0_ + 0.5 >= 1.0) ? (phase_0_ - 0.5) : (phase_0_ + 0.5);
            latched_half_span_ = computeHalfSpan(tracked_period_);
            delay_0_ = recenterDelayToPeriodGrid(delay_1_ - latched_half_span_, tracked_period_);
        } else if (phase_0_ < 0.0) {
            phase_0_ += 1.0;
            phase_1_ = (phase_0_ + 0.5 >= 1.0) ? (phase_0_ - 0.5) : (phase_0_ + 0.5);
            latched_half_span_ = computeHalfSpan(tracked_period_);
            delay_0_ = recenterDelayToPeriodGrid(delay_1_ + latched_half_span_, tracked_period_);
        }

        // Wrap tap 1 ONLY when its Hann weight passes through 0.0
        if (phase_1_ >= 1.0) {
            phase_1_ -= 1.0;
            phase_0_ = (phase_1_ + 0.5 >= 1.0) ? (phase_1_ - 0.5) : (phase_1_ + 0.5);
            latched_half_span_ = computeHalfSpan(tracked_period_);
            delay_1_ = recenterDelayToPeriodGrid(delay_0_ - latched_half_span_, tracked_period_);
        } else if (phase_1_ < 0.0) {
            phase_1_ += 1.0;
            phase_0_ = (phase_1_ + 0.5 >= 1.0) ? (phase_1_ - 0.5) : (phase_1_ + 0.5);
            latched_half_span_ = computeHalfSpan(tracked_period_);
            delay_1_ = recenterDelayToPeriodGrid(delay_0_ + latched_half_span_, tracked_period_);
        }

        // Constant-amplitude COLA Hann crossfade: sin^2(pi*phi0) + cos^2(pi*phi0) === 1.0
        const double s0 = std::sin(kPi * phase_0_);
        const float w0 = static_cast<float>(s0 * s0);
        const float w1 = 1.0f - w0;

        const float wet_l = w0 * readCubicDelay(ring_l_, delay_0_) +
                            w1 * readCubicDelay(ring_l_, delay_1_);
        final_l = dry_l + wet_mix_ * (wet_l - dry_l);

        if (config_.channels == 2) {
            // Stereo phase-locked: Right channel uses the EXACT SAME delay_0_, delay_1_, w0, w1
            const float wet_r = w0 * readCubicDelay(ring_r_, delay_0_) +
                                w1 * readCubicDelay(ring_r_, delay_1_);
            final_r = dry_r + wet_mix_ * (wet_r - dry_r);
        } else {
            final_r = final_l;
        }
        ++stats_.voiced_frames_shifted;
    } else {
        ++stats_.bypassed_frames;
    }

    // 6. Soft ceiling safety & peak/clip telemetry
    out_l = softLimitSample(final_l, stats_.clipped_samples);
    const float abs_l = std::fabs(out_l);
    if (abs_l > stats_.peak_abs) stats_.peak_abs = abs_l;

    if (config_.channels == 2) {
        out_r = softLimitSample(final_r, stats_.clipped_samples);
        const float abs_r = std::fabs(out_r);
        if (abs_r > stats_.peak_abs) stats_.peak_abs = abs_r;
    } else {
        out_r = out_l;
    }

    stats_.last_applied_ratio = static_cast<float>(applied_ratio);
    stats_.last_wet_mix = wet_mix_;
    ++stats_.frames_processed;

    write_pos_ = (write_pos_ + 1) & ring_mask_;
}

size_t DxrPitchShifter::processBlock(
    const float* interleaved_in,
    float* interleaved_out,
    size_t frame_count,
    const PitchControlFrame& control
) noexcept {
    if (!configured_ || interleaved_in == nullptr || interleaved_out == nullptr || frame_count == 0) {
        return 0;
    }

    if (config_.channels == 1) {
        for (size_t i = 0; i < frame_count; ++i) {
            float ol = 0.0f;
            float or_unused = 0.0f;
            processSingleSample(interleaved_in[i], interleaved_in[i], control, ol, or_unused);
            interleaved_out[i] = ol;
        }
    } else {
        for (size_t i = 0; i < frame_count; ++i) {
            const size_t idx = i * 2;
            float ol = 0.0f;
            float or_val = 0.0f;
            processSingleSample(interleaved_in[idx], interleaved_in[idx + 1], control, ol, or_val);
            interleaved_out[idx] = ol;
            interleaved_out[idx + 1] = or_val;
        }
    }
    return frame_count;
}

size_t DxrPitchShifter::processBlockWithContour(
    const float* interleaved_in,
    float* interleaved_out,
    size_t frame_count,
    int64_t first_input_frame_index
) noexcept {
    if (!configured_ || interleaved_in == nullptr || interleaved_out == nullptr || frame_count == 0) {
        return 0;
    }

    const int64_t latency = static_cast<int64_t>(latency_frames_);
    if (config_.channels == 1) {
        for (size_t i = 0; i < frame_count; ++i) {
            const int64_t timeline_frame = (first_input_frame_index + static_cast<int64_t>(i)) - latency;
            const PitchControlFrame ctrl = queryContourAtFrame(timeline_frame);
            float ol = 0.0f;
            float or_unused = 0.0f;
            processSingleSample(interleaved_in[i], interleaved_in[i], ctrl, ol, or_unused);
            interleaved_out[i] = ol;
        }
    } else {
        for (size_t i = 0; i < frame_count; ++i) {
            const int64_t timeline_frame = (first_input_frame_index + static_cast<int64_t>(i)) - latency;
            const PitchControlFrame ctrl = queryContourAtFrame(timeline_frame);
            const size_t idx = i * 2;
            float ol = 0.0f;
            float or_val = 0.0f;
            processSingleSample(interleaved_in[idx], interleaved_in[idx + 1], ctrl, ol, or_val);
            interleaved_out[idx] = ol;
            interleaved_out[idx + 1] = or_val;
        }
    }
    return frame_count;
}

}  // namespace dxr::autotune
