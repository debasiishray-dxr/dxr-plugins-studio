#include "dxr_autotune_engine.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>

namespace dxr::autotune {

namespace {
constexpr size_t kDrainChunkSize = 512;
constexpr size_t kDefaultRingCapacity = 16384;  // ~341 ms @ 48 kHz
}

DxrAutoTuneEngine::DxrAutoTuneEngine() {
    configure(PitchEngineConfig{});
}

void DxrAutoTuneEngine::configure(const PitchEngineConfig& config) {
    detector_.configure(config);
    const PitchEngineConfig& cfg = detector_.config();

    QuantizerConfig qcfg = quantizer_.config();
    qcfg.a4_reference_hz = cfg.a4_reference_hz;
    quantizer_.configure(qcfg);

    const size_t win_size = static_cast<size_t>(cfg.analysis_window_size);
    history_ring_.assign(win_size, 0.0f);
    contiguous_window_.assign(win_size, 0.0f);
    drain_scratch_.assign(kDrainChunkSize, 0.0f);
    ring_buffer_.configure(std::max(kDefaultRingCapacity, win_size * 4));

    reset();
}

void DxrAutoTuneEngine::configureQuantizer(const QuantizerConfig& config) noexcept {
    quantizer_.configure(config);
    detector_.setA4ReferenceHz(quantizer_.config().a4_reference_hz);

    // If a voiced snapshot already exists, refresh its original A4-based note & target immediately
    if (latest_result_.voiced && latest_result_.frequency_hz > 0.0f) {
        DxrPitchDetector::frequencyToMusicalNote(
            latest_result_.frequency_hz,
            quantizer_.config().a4_reference_hz,
            latest_result_.midi_note,
            latest_result_.note_class,
            latest_result_.octave,
            latest_result_.cents_deviation
        );
        quantizer_.quantizeInPlace(latest_result_);
    }
}

void DxrAutoTuneEngine::reset() noexcept {
    std::fill(history_ring_.begin(), history_ring_.end(), 0.0f);
    std::fill(contiguous_window_.begin(), contiguous_window_.end(), 0.0f);
    ring_buffer_.reset();
    detector_.reset();
    quantizer_.reset();

    history_write_pos_ = 0;
    history_filled_ = 0;
    samples_since_last_hop_ = 0;

    const PitchEngineConfig& cfg = detector_.config();
    latest_result_ = PitchAnalysisResult{};
    latest_result_.sample_rate = cfg.sample_rate;
    latest_result_.analysis_window_size = cfg.analysis_window_size;
    latest_result_.hop_size = cfg.hop_size;
    latest_result_.algorithmic_latency_samples = cfg.analysis_window_size;
    latest_result_.algorithmic_latency_ms =
        (static_cast<float>(cfg.analysis_window_size) * 1000.0f) / static_cast<float>(cfg.sample_rate);
    latest_result_.engine_memory_bytes = static_cast<uint64_t>(memoryFootprintBytes());
}

size_t DxrAutoTuneEngine::memoryFootprintBytes() const noexcept {
    return sizeof(*this) +
           detector_.memoryFootprintBytes() +
           ring_buffer_.memoryFootprintBytes() +
           history_ring_.capacity() * sizeof(float) +
           contiguous_window_.capacity() * sizeof(float) +
           drain_scratch_.capacity() * sizeof(float);
}

const PitchAnalysisResult& DxrAutoTuneEngine::processBlock(
    const float* mono_samples,
    size_t frame_count
) noexcept {
    if (mono_samples == nullptr || frame_count == 0 || history_ring_.empty()) {
        return latest_result_;
    }

    const size_t win_size = history_ring_.size();
    const size_t hop = static_cast<size_t>(detector_.config().hop_size);

    // Track instantaneous input block level even before first full analysis window completes
    double block_sq_sum = 0.0;
    float block_peak = 0.0f;

    size_t offset = 0;
    while (offset < frame_count) {
        const size_t samples_until_hop = (history_filled_ < win_size)
            ? (win_size - history_filled_)
            : (samples_since_last_hop_ < hop ? (hop - samples_since_last_hop_) : 1);

        const size_t step = std::min(frame_count - offset, samples_until_hop);

        // Copy `step` samples into the circular history ring (at most 2 memcpy calls)
        const size_t first_part = std::min(step, win_size - history_write_pos_);
        for (size_t i = 0; i < first_part; ++i) {
            const float raw = mono_samples[offset + i];
            const float s = std::isfinite(raw) ? raw : 0.0f;
            history_ring_[history_write_pos_ + i] = s;
            block_sq_sum += static_cast<double>(s) * static_cast<double>(s);
            const float a = std::abs(s);
            if (a > block_peak) block_peak = a;
        }
        const size_t second_part = step - first_part;
        if (second_part > 0) {
            for (size_t i = 0; i < second_part; ++i) {
                const float raw = mono_samples[offset + first_part + i];
                const float s = std::isfinite(raw) ? raw : 0.0f;
                history_ring_[i] = s;
                block_sq_sum += static_cast<double>(s) * static_cast<double>(s);
                const float a = std::abs(s);
                if (a > block_peak) block_peak = a;
            }
        }

        history_write_pos_ = (history_write_pos_ + step) % win_size;
        offset += step;
        latest_result_.total_frames_processed += static_cast<uint64_t>(step);

        if (history_filled_ < win_size) {
            history_filled_ = std::min(win_size, history_filled_ + step);
            if (history_filled_ == win_size) {
                samples_since_last_hop_ = 0;
                runHopAnalysis();
            }
        } else {
            samples_since_last_hop_ += step;
            if (samples_since_last_hop_ >= hop) {
                samples_since_last_hop_ -= hop;
                runHopAnalysis();
            }
        }
    }

    // If not enough samples yet for the very first hop, still expose honest input level metering
    if (latest_result_.analysis_hops_completed == 0) {
        const float rms = static_cast<float>(std::sqrt(block_sq_sum / static_cast<double>(frame_count)));
        latest_result_.rms_level = std::clamp(rms, 0.0f, 1.0f);
        latest_result_.peak_level = std::clamp(block_peak, 0.0f, 1.0f);
        latest_result_.level_db = (rms > 1e-6f) ? std::max(-96.0f, 20.0f * std::log10(rms)) : -96.0f;
    }

    latest_result_.engine_memory_bytes = static_cast<uint64_t>(memoryFootprintBytes());
    return latest_result_;
}

void DxrAutoTuneEngine::runHopAnalysis() noexcept {
    const size_t win_size = history_ring_.size();

    // Linearize circular history so contiguous_window_[0] is the oldest sample and [win_size - 1] is newest
    const size_t tail_count = win_size - history_write_pos_;
    std::memcpy(contiguous_window_.data(), history_ring_.data() + history_write_pos_, tail_count * sizeof(float));
    if (history_write_pos_ > 0) {
        std::memcpy(contiguous_window_.data() + tail_count, history_ring_.data(), history_write_pos_ * sizeof(float));
    }

    const auto t0 = std::chrono::steady_clock::now();
    detector_.analyzeWindow(contiguous_window_.data(), win_size, latest_result_);
    quantizer_.quantizeInPlace(latest_result_);
    const auto t1 = std::chrono::steady_clock::now();

    const double elapsed_us =
        std::chrono::duration_cast<std::chrono::nanoseconds>(t1 - t0).count() / 1000.0;
    latest_result_.last_analysis_time_us = elapsed_us;
    ++latest_result_.analysis_hops_completed;
}

size_t DxrAutoTuneEngine::pushAudioBlock(const float* mono_samples, size_t frame_count) noexcept {
    return ring_buffer_.write(mono_samples, frame_count);
}

size_t DxrAutoTuneEngine::drainRingBuffer() noexcept {
    size_t total_drained = 0;
    while (true) {
        const size_t read_count = ring_buffer_.read(drain_scratch_.data(), drain_scratch_.size());
        if (read_count == 0) break;
        processBlock(drain_scratch_.data(), read_count);
        total_drained += read_count;
    }
    return total_drained;
}

void DxrAutoTuneEngine::packResultToDoubleArray(const PitchAnalysisResult& r, double* out_array) noexcept {
    if (out_array == nullptr) return;
    out_array[FIELD_FREQUENCY_HZ] = static_cast<double>(r.frequency_hz);
    out_array[FIELD_MIDI_NOTE] = static_cast<double>(r.midi_note);
    out_array[FIELD_NOTE_CLASS] = static_cast<double>(r.note_class);
    out_array[FIELD_OCTAVE] = static_cast<double>(r.octave);
    out_array[FIELD_CENTS_DEVIATION] = static_cast<double>(r.cents_deviation);
    out_array[FIELD_CONFIDENCE] = static_cast<double>(r.confidence);
    out_array[FIELD_RMS_LEVEL] = static_cast<double>(r.rms_level);
    out_array[FIELD_PEAK_LEVEL] = static_cast<double>(r.peak_level);
    out_array[FIELD_LEVEL_DB] = static_cast<double>(r.level_db);
    out_array[FIELD_VOICED] = r.voiced ? 1.0 : 0.0;
    out_array[FIELD_LATENCY_SAMPLES] = static_cast<double>(r.algorithmic_latency_samples);
    out_array[FIELD_LATENCY_MS] = static_cast<double>(r.algorithmic_latency_ms);
    out_array[FIELD_ANALYSIS_TIME_US] = r.last_analysis_time_us;
    out_array[FIELD_TOTAL_FRAMES] = static_cast<double>(r.total_frames_processed);
    out_array[FIELD_HOPS_COMPLETED] = static_cast<double>(r.analysis_hops_completed);
    out_array[FIELD_MEMORY_BYTES] = static_cast<double>(r.engine_memory_bytes);

    out_array[FIELD_TARGET_MIDI_NOTE] = static_cast<double>(r.target_midi_note);
    out_array[FIELD_TARGET_NOTE_CLASS] = static_cast<double>(r.target_note_class);
    out_array[FIELD_TARGET_OCTAVE] = static_cast<double>(r.target_octave);
    out_array[FIELD_TARGET_FREQUENCY_HZ] = static_cast<double>(r.target_frequency_hz);
    out_array[FIELD_CORRECTION_CENTS] = static_cast<double>(r.correction_cents);
    out_array[FIELD_TARGET_VALID] = r.target_valid ? 1.0 : 0.0;
    out_array[FIELD_TARGET_TRANSITION] = r.target_transition ? 1.0 : 0.0;
    out_array[FIELD_NATURAL_TUNE_WEIGHT] = static_cast<double>(r.natural_tune_weight);
    out_array[FIELD_HARD_TUNE_READY] = r.hard_tune_ready ? 1.0 : 0.0;
}

}  // namespace dxr::autotune
