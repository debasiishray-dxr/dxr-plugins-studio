#include "dxr_autotune_engine.h"
#include "dxr_audio_decoder.h"

#include <cassert>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <iomanip>
#include <iostream>
#include <random>
#include <string>
#include <vector>

using dxr::autotune::AudioCodecFormat;
using dxr::autotune::DxrAudioDecoder;
using dxr::autotune::DxrAutoTuneEngine;
using dxr::autotune::PitchAnalysisResult;
using dxr::autotune::PitchEngineConfig;

namespace {

constexpr double kTwoPi = 6.283185307179586476925286766559;

double centsError(double detected_hz, double expected_hz) {
    return 1200.0 * std::log2(detected_hz / expected_hz);
}

std::vector<float> makeSine(double freq_hz, int sample_rate, int frames, float amp = 0.5f) {
    std::vector<float> out(static_cast<size_t>(frames));
    for (int i = 0; i < frames; ++i) {
        out[static_cast<size_t>(i)] = static_cast<float>(amp * std::sin(kTwoPi * freq_hz * i / sample_rate));
    }
    return out;
}

std::vector<float> makeHarmonicDominant(double f0_hz, int sample_rate, int frames) {
    // Deliberately make 2nd and 3rd harmonics STRONGER than fundamental (typical vocal/brass spectrum)
    std::vector<float> out(static_cast<size_t>(frames));
    for (int i = 0; i < frames; ++i) {
        const double t = static_cast<double>(i) / sample_rate;
        const double s =
            0.22 * std::sin(kTwoPi * f0_hz * t) +
            0.48 * std::sin(kTwoPi * (2.0 * f0_hz) * t + 0.4) +
            0.35 * std::sin(kTwoPi * (3.0 * f0_hz) * t + 1.1) +
            0.15 * std::sin(kTwoPi * (4.0 * f0_hz) * t + 0.2);
        out[static_cast<size_t>(i)] = static_cast<float>(s * 0.65);
    }
    return out;
}

}  // namespace

int main() {
    int passed = 0;

    // 1. Known sine frequencies across vocal range + accuracy & CPU timing benchmark
    {
        const double test_freqs[] = {82.4069, 110.0, 146.832, 220.0, 261.6256, 329.6276, 440.0, 659.255, 880.0, 1046.502};
        double max_abs_cents_err = 0.0;
        double sum_hop_us = 0.0;
        int hop_samples = 0;

        DxrAutoTuneEngine engine;
        PitchEngineConfig cfg{};
        cfg.sample_rate = 48000;
        engine.configure(cfg);

        for (double f : test_freqs) {
            engine.reset();
            auto buf = makeSine(f, 48000, 6144, 0.5f);
            const PitchAnalysisResult& r = engine.processBlock(buf.data(), buf.size());
            assert(r.voiced);
            const double err_c = std::abs(centsError(r.frequency_hz, f));
            if (err_c > max_abs_cents_err) max_abs_cents_err = err_c;
            assert(err_c < 2.0);
            assert(r.confidence > 0.95f);
            sum_hop_us += r.last_analysis_time_us;
            ++hop_samples;
        }

        const auto& snap = engine.latestResult();
        std::cout << std::fixed << std::setprecision(2)
                  << "[BENCH] 48kHz Sine Accuracy Max Error: " << max_abs_cents_err << " cents\n"
                  << "[BENCH] Mean Hop Analysis Time: " << (sum_hop_us / hop_samples) << " us\n"
                  << "[BENCH] Algorithmic Latency: " << snap.algorithmic_latency_samples
                  << " samples (" << snap.algorithmic_latency_ms << " ms)\n"
                  << "[BENCH] Engine Bounded Memory: " << snap.engine_memory_bytes
                  << " bytes (" << (snap.engine_memory_bytes / 1024.0) << " KB)\n";
        ++passed;
    }

    // 2. Harmonic-dominant vocal signal (2nd & 3rd harmonics stronger than fundamental)
    {
        DxrAutoTuneEngine engine;
        PitchEngineConfig cfg{};
        cfg.sample_rate = 48000;
        engine.configure(cfg);

        const double vocal_f0s[] = {98.0, 146.832, 196.0, 293.665, 392.0};
        double max_harm_cents_err = 0.0;
        for (double f0 : vocal_f0s) {
            engine.reset();
            auto buf = makeHarmonicDominant(f0, 48000, 6144);
            const PitchAnalysisResult& r = engine.processBlock(buf.data(), buf.size());
            assert(r.voiced);
            const double err_c = std::abs(centsError(r.frequency_hz, f0));
            if (err_c > max_harm_cents_err) max_harm_cents_err = err_c;
            if (err_c >= 4.0) {
                std::cerr << "Harmonic error on f0=" << f0 << " got=" << r.frequency_hz << "\n";
                return 1;
            }
        }
        std::cout << "[BENCH] Harmonic-Dominant Max Error: " << max_harm_cents_err << " cents\n";
        ++passed;
    }

    // 3. Silence, white noise, and unvoiced fricative rejection
    {
        DxrAutoTuneEngine engine;
        PitchEngineConfig cfg{};
        cfg.sample_rate = 48000;
        engine.configure(cfg);

        std::vector<float> silence(4096, 0.0f);
        const auto& r_sil = engine.processBlock(silence.data(), silence.size());
        assert(!r_sil.voiced);
        assert(r_sil.confidence == 0.0f);

        engine.reset();
        std::mt19937 rng(42);
        std::uniform_real_distribution<float> dist(-0.35f, 0.35f);
        std::vector<float> noise(6144);
        for (float& s : noise) s = dist(rng);
        const auto& r_noise = engine.processBlock(noise.data(), noise.size());
        assert(!r_noise.voiced);
        assert(r_noise.confidence < 0.5f);

        // High-passed fricative (/s/) burst: simple 1st-order difference filter
        engine.reset();
        std::vector<float> fricative(6144);
        float prev = 0.0f;
        for (size_t i = 0; i < fricative.size(); ++i) {
            const float cur = dist(rng);
            fricative[i] = (cur - prev) * 0.7f;
            prev = cur;
        }
        const auto& r_fric = engine.processBlock(fricative.data(), fricative.size());
        assert(!r_fric.voiced);
        ++passed;
    }

    // 4. Lock-free SPSC Ring Buffer push + drain round-trip
    {
        DxrAutoTuneEngine engine;
        PitchEngineConfig cfg{};
        cfg.sample_rate = 44100;
        engine.configure(cfg);

        auto tone = makeSine(329.6276, 44100, 6144, 0.5f);  // E4
        size_t pushed = 0;
        for (size_t pos = 0; pos < tone.size(); pos += 333) {
            const size_t n = std::min<size_t>(333, tone.size() - pos);
            pushed += engine.pushAudioBlock(tone.data() + pos, n);
        }
        assert(pushed == tone.size());
        const size_t drained = engine.drainRingBuffer();
        assert(drained == tone.size());
        const auto& r = engine.latestResult();
        assert(r.voiced);
        assert(r.midi_note == 64);  // E4
        assert(std::abs(centsError(r.frequency_hz, 329.6276)) < 2.0);
        ++passed;
    }

    // 5. Stage 2.5 Native C++ Streaming MP3 & FLAC Decoder (real files + corrupt rejection + bounded RAM)
    {
        DxrAudioDecoder decoder;
        // Missing & invalid paths must fail cleanly without crashing
        assert(!decoder.openFromFilePath("/nonexistent/dxr_missing.mp3", AudioCodecFormat::MP3));
        assert(!decoder.isOpen());

        auto findFixture = [](const std::string& name) -> std::string {
            const char* prefixes[] = {
                "app/src/test/resources/autotune_fixtures/",
                "src/test/resources/autotune_fixtures/"
            };
            for (const char* prefix : prefixes) {
                std::string p = std::string(prefix) + name;
                if (FILE* f = std::fopen(p.c_str(), "rb")) {
                    std::fclose(f);
                    return p;
                }
            }
            return {};
        };

        const std::string mp3_path = findFixture("tone_a4_44100_mono.mp3");
        const std::string flac_path = findFixture("tone_a4_44100_mono.flac");
        assert(!mp3_path.empty());
        assert(!flac_path.empty());

        // Real MP3 streaming decode + seek + bounded heap check
        assert(decoder.openFromFilePath(mp3_path.c_str(), AudioCodecFormat::MP3));
        const auto mp3_info = decoder.info();
        assert(mp3_info.sample_rate == 44100);
        assert(mp3_info.channels == 1);
        assert(mp3_info.is_seekable == 1);
        assert(mp3_info.total_pcm_frames > 60000);

        std::vector<float> chunk(4096);
        int64_t mp3_frames = 0;
        while (true) {
            const int64_t n = decoder.readInterleavedFloat(chunk.data(), 4096);
            if (n <= 0) break;
            mp3_frames += n;
        }
        assert(mp3_frames > 60000);
        assert(decoder.seekToFrame(22050));
        assert(decoder.readInterleavedFloat(chunk.data(), 1024) == 1024);
        const auto mp3_after = decoder.info();
        assert(mp3_after.peak_heap_bytes > 0 && mp3_after.peak_heap_bytes < 524288);
        decoder.close();
        assert(!decoder.isOpen());

        // Real FLAC streaming decode + exact frame count + seek + bounded heap check
        assert(decoder.openFromFilePath(flac_path.c_str(), AudioCodecFormat::FLAC));
        const auto flac_info = decoder.info();
        assert(flac_info.sample_rate == 44100);
        assert(flac_info.channels == 1);
        assert(flac_info.bits_per_sample == 16);
        assert(flac_info.total_pcm_frames == 66150);

        int64_t flac_frames = 0;
        while (true) {
            const int64_t n = decoder.readInterleavedFloat(chunk.data(), 4096);
            if (n <= 0) break;
            flac_frames += n;
        }
        assert(flac_frames == 66150);
        assert(decoder.seekToFrame(33075));
        assert(decoder.readInterleavedFloat(chunk.data(), 1024) == 1024);
        const auto flac_after = decoder.info();
        assert(flac_after.peak_heap_bytes > 0 && flac_after.peak_heap_bytes < 524288);
        decoder.close();

        std::cout << "[BENCH] Native MP3 Peak Heap: " << mp3_after.peak_heap_bytes
                  << " B | Native FLAC Peak Heap: " << flac_after.peak_heap_bytes << " B\n";
        ++passed;
    }

    std::cout << "[PASS] Native C++ DXR AutoTune checks passed: " << passed << "/5\n";
    return 0;
}
