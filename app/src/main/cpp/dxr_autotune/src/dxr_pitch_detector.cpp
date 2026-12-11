#include "dxr_pitch_detector.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace dxr::autotune {

namespace {
constexpr float kMinPositive = 1e-12f;
constexpr float kFallbackThreshold = 0.28f;
constexpr float kHarmonicSuperiorityRatio = 0.45f;
constexpr float kHarmonicMinAbsoluteDrop = 0.025f;
constexpr int32_t kMaxWindowSize = 8192;
constexpr int32_t kMinWindowSize = 512;

int32_t selectAutoWindowSize(int32_t sample_rate) noexcept {
    if (sample_rate <= 12000) return 512;
    if (sample_rate <= 24000) return 1024;
    if (sample_rate <= 50000) return 2048;
    if (sample_rate <= 100000) return 4096;
    return 8192;
}

int32_t roundUpPowerOfTwo(int32_t value, int32_t min_pow2, int32_t max_pow2) noexcept {
    int32_t p = min_pow2;
    while (p < value && p < max_pow2) {
        p <<= 1;
    }
    return std::clamp(p, min_pow2, max_pow2);
}
}  // namespace

void DxrPitchDetector::configure(const PitchEngineConfig& requested) {
    config_ = requested;
    config_.sample_rate = std::clamp(requested.sample_rate, 8000, 192000);
    config_.min_frequency_hz = std::clamp(requested.min_frequency_hz, 40.0f, 400.0f);
    config_.max_frequency_hz = std::clamp(requested.max_frequency_hz, config_.min_frequency_hz + 50.0f, 3000.0f);
    config_.yin_threshold = std::clamp(requested.yin_threshold, 0.05f, 0.40f);
    config_.silence_threshold_db = std::clamp(requested.silence_threshold_db, -90.0f, -12.0f);
    config_.a4_reference_hz = std::clamp(requested.a4_reference_hz, 400.0f, 480.0f);

    const int32_t target_window = (requested.analysis_window_size > 0)
        ? roundUpPowerOfTwo(requested.analysis_window_size, kMinWindowSize, kMaxWindowSize)
        : selectAutoWindowSize(config_.sample_rate);
    config_.analysis_window_size = target_window;

    if (requested.hop_size > 0) {
        config_.hop_size = std::clamp(requested.hop_size, 32, target_window / 2);
    } else {
        config_.hop_size = std::clamp(target_window / 8, 64, 1024);
    }

    integration_window_ = config_.analysis_window_size / 2;
    tau_min_ = std::max(
        2,
        static_cast<int32_t>(std::floor(static_cast<float>(config_.sample_rate) / config_.max_frequency_hz))
    );
    tau_max_ = std::min(
        integration_window_ - 2,
        static_cast<int32_t>(std::ceil(static_cast<float>(config_.sample_rate) / config_.min_frequency_hz))
    );
    if (tau_max_ <= tau_min_ + 2) {
        tau_max_ = std::min(integration_window_ - 2, tau_min_ + 4);
    }

    silence_rms_linear_ = std::pow(10.0f, config_.silence_threshold_db / 20.0f);

    const size_t n_win = static_cast<size_t>(config_.analysis_window_size);
    fft_.configure(n_win);

    work_frame_.assign(n_win, 0.0f);
    fft_a_real_.assign(n_win, 0.0f);
    fft_a_imag_.assign(n_win, 0.0f);
    fft_b_real_.assign(n_win, 0.0f);
    fft_b_imag_.assign(n_win, 0.0f);
    prefix_sq_energy_.assign(n_win + 1, 0.0);
    cmndf_.assign(static_cast<size_t>(integration_window_), 1.0f);

    reset();
}

void DxrPitchDetector::reset() noexcept {
    prev_voiced_freq_hz_ = 0.0f;
    unvoiced_hangover_hops_ = 0;
}

size_t DxrPitchDetector::memoryFootprintBytes() const noexcept {
    return sizeof(*this) +
           fft_.memoryFootprintBytes() +
           work_frame_.capacity() * sizeof(float) +
           fft_a_real_.capacity() * sizeof(float) +
           fft_a_imag_.capacity() * sizeof(float) +
           fft_b_real_.capacity() * sizeof(float) +
           fft_b_imag_.capacity() * sizeof(float) +
           prefix_sq_energy_.capacity() * sizeof(double) +
           cmndf_.capacity() * sizeof(float);
}

void DxrPitchDetector::frequencyToMusicalNote(
    float frequency_hz,
    float a4_reference_hz,
    int32_t& out_midi_note,
    int32_t& out_note_class,
    int32_t& out_octave,
    float& out_cents
) noexcept {
    if (!std::isfinite(frequency_hz) || frequency_hz <= 0.0f || a4_reference_hz <= 0.0f) {
        out_midi_note = -1;
        out_note_class = -1;
        out_octave = -1;
        out_cents = 0.0f;
        return;
    }

    const double midi_float = 69.0 + 12.0 * std::log2(static_cast<double>(frequency_hz) / static_cast<double>(a4_reference_hz));
    const int32_t nearest_midi = static_cast<int32_t>(std::llround(midi_float));
    const double cents = (midi_float - static_cast<double>(nearest_midi)) * 100.0;

    out_midi_note = std::clamp(nearest_midi, 0, 127);
    out_note_class = ((out_midi_note % 12) + 12) % 12;
    out_octave = (out_midi_note / 12) - 1;
    out_cents = static_cast<float>(std::clamp(cents, -50.0, 50.0));
}

int32_t DxrPitchDetector::findHarmonicSafeBestLag(
    int32_t tau_min,
    int32_t tau_max,
    float& out_cmndf_value
) const noexcept {
    // Pass 1: Classic YIN first local minimum below primary threshold.
    int32_t candidate = -1;
    for (int32_t tau = tau_min; tau <= tau_max; ++tau) {
        if (cmndf_[static_cast<size_t>(tau)] < config_.yin_threshold) {
            int32_t best = tau;
            while (best + 1 <= tau_max &&
                   cmndf_[static_cast<size_t>(best + 1)] <= cmndf_[static_cast<size_t>(best)]) {
                ++best;
            }
            candidate = best;
            break;
        }
    }

    // Pass 2: Fallback global minimum below relaxed threshold for noisy/vibrato frames.
    if (candidate < 0) {
        float global_min = 1.0f;
        int32_t global_lag = -1;
        for (int32_t tau = tau_min; tau <= tau_max; ++tau) {
            const float v = cmndf_[static_cast<size_t>(tau)];
            if (v < global_min) {
                global_min = v;
                global_lag = tau;
            }
        }
        if (global_lag >= 0 && global_min <= kFallbackThreshold) {
            candidate = global_lag;
        } else {
            out_cmndf_value = global_min;
            return -1;
        }
    }

    // Pass 3: Harmonic-dominant vocal protection.
    // If strong 2nd/3rd harmonics caused a shallow dip at T0/2 or T0/3 just below threshold,
    // verify whether a dramatically deeper dip exists at 2*candidate or 3*candidate.
    // On pure sine waves, d'(T0) is already near 0 (~0.0005), so d'(2*T0) cannot beat
    // kHarmonicMinAbsoluteDrop and pure fundamentals are never shifted down an octave.
    float best_val = cmndf_[static_cast<size_t>(candidate)];
    int32_t refined_candidate = candidate;

    for (int32_t mult = 2; mult <= 3; ++mult) {
        const int32_t approx_lag = candidate * mult;
        if (approx_lag > tau_max) break;

        const int32_t search_lo = std::max(tau_min, approx_lag - 3);
        const int32_t search_hi = std::min(tau_max, approx_lag + 3);
        int32_t local_lag = approx_lag;
        float local_min = cmndf_[static_cast<size_t>(approx_lag)];
        for (int32_t t = search_lo; t <= search_hi; ++t) {
            if (cmndf_[static_cast<size_t>(t)] < local_min) {
                local_min = cmndf_[static_cast<size_t>(t)];
                local_lag = t;
            }
        }

        if (local_min < best_val * kHarmonicSuperiorityRatio &&
            (best_val - local_min) > kHarmonicMinAbsoluteDrop) {
            refined_candidate = local_lag;
            best_val = local_min;
        }
    }

    out_cmndf_value = best_val;
    return refined_candidate;
}

float DxrPitchDetector::refineLagParabolic(int32_t tau, int32_t tau_min, int32_t tau_max) const noexcept {
    if (tau <= tau_min || tau >= tau_max) {
        return static_cast<float>(tau);
    }
    const double s0 = static_cast<double>(cmndf_[static_cast<size_t>(tau - 1)]);
    const double s1 = static_cast<double>(cmndf_[static_cast<size_t>(tau)]);
    const double s2 = static_cast<double>(cmndf_[static_cast<size_t>(tau + 1)]);
    const double denom = 2.0 * (2.0 * s1 - s2 - s0);
    if (std::abs(denom) < 1e-12) {
        return static_cast<float>(tau);
    }
    const double delta = std::clamp((s2 - s0) / denom, -0.5, 0.5);
    return static_cast<float>(static_cast<double>(tau) + delta);
}

void DxrPitchDetector::analyzeWindow(
    const float* window_samples,
    size_t window_length,
    PitchAnalysisResult& out
) noexcept {
    const size_t n_win = static_cast<size_t>(config_.analysis_window_size);
    if (window_samples == nullptr || window_length < n_win || n_win < static_cast<size_t>(kMinWindowSize)) {
        out.frequency_hz = 0.0f;
        out.midi_note = -1;
        out.note_class = -1;
        out.octave = -1;
        out.cents_deviation = 0.0f;
        out.confidence = 0.0f;
        out.voiced = false;
        return;
    }

    // 1. Compute mean (DC removal), RMS, peak, and zero-crossing rate in a single pass.
    double mean_acc = 0.0;
    double sq_sum_raw = 0.0;
    float peak = 0.0f;
    for (size_t i = 0; i < n_win; ++i) {
        const float s = std::isfinite(window_samples[i]) ? window_samples[i] : 0.0f;
        mean_acc += static_cast<double>(s);
        sq_sum_raw += static_cast<double>(s) * static_cast<double>(s);
        const float a = std::abs(s);
        if (a > peak) peak = a;
    }
    const float dc_mean = static_cast<float>(mean_acc / static_cast<double>(n_win));
    const float rms = static_cast<float>(std::sqrt(sq_sum_raw / static_cast<double>(n_win)));
    const float level_db = (rms > 1e-6f) ? std::max(-96.0f, 20.0f * std::log10(rms)) : -96.0f;

    out.rms_level = std::clamp(rms, 0.0f, 1.0f);
    out.peak_level = std::clamp(peak, 0.0f, 1.0f);
    out.level_db = level_db;

    // 2. Silence gate
    if (rms < silence_rms_linear_) {
        out.frequency_hz = 0.0f;
        out.midi_note = -1;
        out.note_class = -1;
        out.octave = -1;
        out.cents_deviation = 0.0f;
        out.confidence = 0.0f;
        out.voiced = false;
        prev_voiced_freq_hz_ = 0.0f;
        unvoiced_hangover_hops_ = 0;
        return;
    }

    // 3. Remove DC mean, build cumulative squared-energy table, and measure zero crossings.
    prefix_sq_energy_[0] = 0.0;
    size_t zero_crossings = 0;
    float prev_s = 0.0f;
    for (size_t i = 0; i < n_win; ++i) {
        const float s = (std::isfinite(window_samples[i]) ? window_samples[i] : 0.0f) - dc_mean;
        work_frame_[i] = s;
        prefix_sq_energy_[i + 1] = prefix_sq_energy_[i] + static_cast<double>(s) * static_cast<double>(s);
        if (i > 0 && ((prev_s <= 0.0f && s > 0.0f) || (prev_s >= 0.0f && s < 0.0f))) {
            ++zero_crossings;
        }
        prev_s = s;
    }

    const size_t W = static_cast<size_t>(integration_window_);
    const double e0 = prefix_sq_energy_[W] - prefix_sq_energy_[0];
    if (e0 < 1e-10) {
        out.frequency_hz = 0.0f;
        out.midi_note = -1;
        out.note_class = -1;
        out.octave = -1;
        out.cents_deviation = 0.0f;
        out.confidence = 0.0f;
        out.voiced = false;
        return;
    }

    // 4. FFT-accelerated linear cross-correlation:
    //    corr(tau) = sum_{j=0}^{W-1} x[j] * x[j + tau] for tau in [0, W-1]
    //    Because len(A) = W zero-padded to N=2W and len(B) = N=2W, circular index (j + tau) mod N
    //    never wraps around for 0 <= j < W and 0 <= tau <= W-1.
    std::memcpy(fft_a_real_.data(), work_frame_.data(), W * sizeof(float));
    std::memset(fft_a_real_.data() + W, 0, (n_win - W) * sizeof(float));
    std::memset(fft_a_imag_.data(), 0, n_win * sizeof(float));

    std::memcpy(fft_b_real_.data(), work_frame_.data(), n_win * sizeof(float));
    std::memset(fft_b_imag_.data(), 0, n_win * sizeof(float));

    fft_.transform(fft_a_real_.data(), fft_a_imag_.data(), false);
    fft_.transform(fft_b_real_.data(), fft_b_imag_.data(), false);

    // conj(A) * B -> stored in fft_a_{real,imag}
    for (size_t k = 0; k < n_win; ++k) {
        const float ar = fft_a_real_[k];
        const float ai = fft_a_imag_[k];
        const float br = fft_b_real_[k];
        const float bi = fft_b_imag_[k];
        fft_a_real_[k] = ar * br + ai * bi;
        fft_a_imag_[k] = ar * bi - ai * br;
    }

    fft_.transform(fft_a_real_.data(), fft_a_imag_.data(), true);

    // 5. Difference function & Cumulative Mean Normalized Difference Function (CMNDF)
    cmndf_[0] = 1.0f;
    double running_diff_sum = 0.0;
    for (int32_t tau = 1; tau <= tau_max_; ++tau) {
        const size_t t = static_cast<size_t>(tau);
        const double e_tau = prefix_sq_energy_[t + W] - prefix_sq_energy_[t];
        const double corr = static_cast<double>(fft_a_real_[t]);
        const double diff = std::max(0.0, e0 + e_tau - 2.0 * corr);
        running_diff_sum += diff;
        if (running_diff_sum > 1e-12) {
            cmndf_[t] = static_cast<float>(diff * static_cast<double>(tau) / running_diff_sum);
        } else {
            cmndf_[t] = 1.0f;
        }
    }

    // 6. Harmonic-safe lag selection + parabolic sub-sample interpolation
    float min_cmndf = 1.0f;
    const int32_t best_lag = findHarmonicSafeBestLag(tau_min_, tau_max_, min_cmndf);

    const float zcr_hz = (static_cast<float>(zero_crossings) * 0.5f * static_cast<float>(config_.sample_rate)) /
                         static_cast<float>(n_win);

    // Unvoiced fricative / broadband noise rejection:
    // High zero-crossing rate (> max_frequency_hz * 2.2) combined with mediocre periodicity indicates
    // sibilance/unvoiced consonant rather than a pitched vocal fundamental.
    const bool likely_unvoiced_fricative =
        (zcr_hz > config_.max_frequency_hz * 2.2f) && (min_cmndf > 0.12f);

    const float raw_confidence = std::clamp(1.0f - min_cmndf, 0.0f, 1.0f);

    if (best_lag < 0 || likely_unvoiced_fricative || raw_confidence < 0.65f) {
        out.frequency_hz = 0.0f;
        out.midi_note = -1;
        out.note_class = -1;
        out.octave = -1;
        out.cents_deviation = 0.0f;
        out.confidence = likely_unvoiced_fricative ? std::min(raw_confidence, 0.25f) : raw_confidence * 0.5f;
        out.voiced = false;
        ++unvoiced_hangover_hops_;
        if (unvoiced_hangover_hops_ > 3) {
            prev_voiced_freq_hz_ = 0.0f;
        }
        return;
    }

    const float refined_lag = refineLagParabolic(best_lag, tau_min_, tau_max_);
    if (refined_lag <= kMinPositive) {
        out.voiced = false;
        out.confidence = 0.0f;
        return;
    }

    const float detected_freq = static_cast<float>(config_.sample_rate) / refined_lag;
    if (detected_freq < config_.min_frequency_hz * 0.96f ||
        detected_freq > config_.max_frequency_hz * 1.04f) {
        out.frequency_hz = 0.0f;
        out.midi_note = -1;
        out.note_class = -1;
        out.octave = -1;
        out.cents_deviation = 0.0f;
        out.confidence = 0.0f;
        out.voiced = false;
        return;
    }

    prev_voiced_freq_hz_ = detected_freq;
    unvoiced_hangover_hops_ = 0;

    int32_t midi_note = -1;
    int32_t note_class = -1;
    int32_t octave = -1;
    float cents = 0.0f;
    frequencyToMusicalNote(
        detected_freq,
        config_.a4_reference_hz,
        midi_note,
        note_class,
        octave,
        cents
    );

    out.frequency_hz = detected_freq;
    out.midi_note = midi_note;
    out.note_class = note_class;
    out.octave = octave;
    out.cents_deviation = cents;
    out.confidence = raw_confidence;
    out.voiced = true;
}

}  // namespace dxr::autotune
