#include "dxr_autotune_engine.h"
#include "dxr_audio_decoder.h"
#include "dxr_audio_encoder.h"
#include "dxr_pitch_shifter.h"

#include <cassert>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <iomanip>
#include <iostream>
#include <random>
#include <string>
#include <vector>

using dxr::autotune::AudioCodecFormat;
using dxr::autotune::DxrAudioDecoder;
using dxr::autotune::DxrAutoTuneEngine;
using dxr::autotune::DxrPitchShifter;
using dxr::autotune::PitchAnalysisResult;
using dxr::autotune::PitchControlFrame;
using dxr::autotune::PitchEngineConfig;
using dxr::autotune::PitchShifterConfig;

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

    // 6. Stage 3 Native C++17 DxrPitchShifter — Upward & Downward Pitch Accuracy, Latency Alignment & Speed
    {
        assert(std::abs(DxrPitchShifter::centsToRatio(0.0) - 1.0) < 1e-9);
        assert(std::abs(DxrPitchShifter::centsToRatio(1200.0) - 2.0) < 1e-9);
        assert(std::abs(DxrPitchShifter::centsToRatio(-1200.0) - 0.5) < 1e-9);
        assert(std::abs(DxrPitchShifter::centsToRatio(100.0) - std::pow(2.0, 1.0 / 12.0)) < 1e-9);

        constexpr int kSampleRate = 48000;
        constexpr int kFrames = 48000;  // 1.0 second

        DxrPitchShifter shifter;
        PitchShifterConfig s_cfg{};
        s_cfg.sample_rate = kSampleRate;
        s_cfg.channels = 1;
        assert(shifter.configure(s_cfg));
        const int32_t lat = shifter.latencyFrames();
        assert(lat > 0 && lat < 4096);

        DxrAutoTuneEngine analyzer;
        PitchEngineConfig a_cfg{};
        a_cfg.sample_rate = kSampleRate;
        analyzer.configure(a_cfg);

        auto runShiftCase = [&](double src_hz, double target_hz, double& out_err_cents, double& out_rt_factor) {
            shifter.reset();
            analyzer.reset();
            const double cents = 1200.0 * std::log2(target_hz / src_hz);
            auto input = makeHarmonicDominant(src_hz, kSampleRate, kFrames);
            std::vector<float> output;
            output.reserve(kFrames);

            PitchControlFrame ctrl{};
            ctrl.source_freq_hz = static_cast<float>(src_hz);
            ctrl.target_freq_hz = static_cast<float>(target_hz);
            ctrl.correction_cents = static_cast<float>(cents);
            ctrl.confidence = 0.98f;
            ctrl.voiced = true;
            ctrl.target_valid = true;

            const auto t0 = std::chrono::steady_clock::now();
            std::vector<float> block_out(2048);
            int64_t raw_emitted = 0;
            auto emit = [&](const float* buf, size_t n) {
                for (size_t i = 0; i < n; ++i) {
                    if (raw_emitted >= lat && output.size() < static_cast<size_t>(kFrames)) {
                        output.push_back(buf[i]);
                    }
                    ++raw_emitted;
                }
            };
            for (size_t pos = 0; pos < input.size(); pos += 2048) {
                const size_t n = std::min<size_t>(2048, input.size() - pos);
                shifter.processBlock(input.data() + pos, block_out.data(), n, ctrl);
                emit(block_out.data(), n);
            }
            std::vector<float> zeros(static_cast<size_t>(lat), 0.0f);
            for (size_t pos = 0; pos < zeros.size(); pos += 2048) {
                const size_t n = std::min<size_t>(2048, zeros.size() - pos);
                shifter.processBlock(zeros.data() + pos, block_out.data(), n, ctrl);
                emit(block_out.data(), n);
            }
            const auto t1 = std::chrono::steady_clock::now();
            const double elapsed_s = std::chrono::duration<double>(t1 - t0).count();
            out_rt_factor = (static_cast<double>(kFrames) / kSampleRate) / std::max(elapsed_s, 1e-6);

            // Exact 1:1 frame preservation
            assert(output.size() == static_cast<size_t>(kFrames));

            // Analyze steady-state center region (0.35 s .. 0.85 s) with Stage 1 YIN
            const size_t start = 16800;
            const size_t count = 24000;
            double max_jump = 0.0;
            float peak = 0.0f;
            for (size_t i = start; i < start + count; ++i) {
                peak = std::max(peak, std::abs(output[i]));
                if (i > start) {
                    max_jump = std::max(max_jump, static_cast<double>(std::abs(output[i] - output[i - 1])));
                }
            }
            assert(peak <= 1.0f);
            assert(shifter.stats().clipped_samples == 0);
            assert(max_jump < 0.35);

            const auto& r = analyzer.processBlock(output.data() + start, count);
            assert(r.voiced);
            out_err_cents = std::abs(centsError(r.frequency_hz, target_hz));
            if (out_err_cents >= 10.0) {
                std::cerr << "Stage 3 shift error src=" << src_hz << " target=" << target_hz
                          << " got=" << r.frequency_hz << " err=" << out_err_cents << " cents\n";
                std::exit(1);
            }
        };

        double err_up = 0.0, rt_up = 0.0;
        double err_dn = 0.0, rt_dn = 0.0;
        runShiftCase(415.3047, 440.0, err_up, rt_up);  // G#4 -> A4 (+100 cents)
        runShiftCase(466.1638, 440.0, err_dn, rt_dn);  // A#4 -> A4 (-100 cents)

        const size_t mem_bytes = shifter.memoryFootprintBytes();
        assert(mem_bytes > 0 && mem_bytes < 65536);

        std::cout << std::fixed << std::setprecision(2)
                  << "[BENCH] Stage 3 Native PSOLA Up (+100c) Err: " << err_up << " cents (" << rt_up << "x RT)\n"
                  << "[BENCH] Stage 3 Native PSOLA Down (-100c) Err: " << err_dn << " cents (" << rt_dn << "x RT)\n"
                  << "[BENCH] Stage 3 Shifter Latency: " << lat << " frames ("
                  << (lat * 1000.0 / kSampleRate) << " ms) | Bounded Memory: " << mem_bytes << " bytes\n";
        ++passed;
    }

    // 7. Stage 3 Native C++17 DxrPitchShifter — Silence, Unvoiced Bypass, Stereo Phase-Lock & Vibrato Preservation
    {
        constexpr int kSampleRate = 48000;
        DxrPitchShifter mono_shifter;
        PitchShifterConfig cfg{};
        cfg.sample_rate = kSampleRate;
        cfg.channels = 1;
        assert(mono_shifter.configure(cfg));

        // 7a. Digital silence stays exact digital silence
        std::vector<float> sil_in(4096, 0.0f);
        std::vector<float> sil_out(4096, 1.0f);
        PitchControlFrame unvoiced_ctrl{};
        unvoiced_ctrl.voiced = false;
        unvoiced_ctrl.target_valid = false;
        mono_shifter.processBlock(sil_in.data(), sil_out.data(), sil_in.size(), unvoiced_ctrl);
        for (float s : sil_out) {
            assert(s == 0.0f);
        }

        // 7b. Unvoiced fricative noise bypasses dry with exact sample fidelity after latency
        mono_shifter.reset();
        const int32_t lat = mono_shifter.latencyFrames();
        std::mt19937 rng(1337);
        std::uniform_real_distribution<float> dist(-0.35f, 0.35f);
        std::vector<float> fric_in(8192);
        for (float& s : fric_in) s = dist(rng);
        std::vector<float> fric_out(8192);
        mono_shifter.processBlock(fric_in.data(), fric_out.data(), fric_in.size(), unvoiced_ctrl);
        double max_bypass_diff = 0.0;
        for (size_t i = static_cast<size_t>(lat) + 256; i < fric_in.size(); ++i) {
            max_bypass_diff = std::max(max_bypass_diff, static_cast<double>(std::abs(fric_out[i] - fric_in[i - lat])));
        }
        assert(max_bypass_diff < 1e-4);

        // 7c. Stereo phase-locked shifting preserves L/R gain balance
        DxrPitchShifter stereo_shifter;
        PitchShifterConfig scfg{};
        scfg.sample_rate = kSampleRate;
        scfg.channels = 2;
        assert(stereo_shifter.configure(scfg));
        constexpr int kStereoFrames = 24000;
        auto base_tone = makeHarmonicDominant(261.6256, kSampleRate, kStereoFrames);  // C4
        std::vector<float> st_in(static_cast<size_t>(kStereoFrames * 2));
        std::vector<float> st_out(static_cast<size_t>(kStereoFrames * 2));
        for (int i = 0; i < kStereoFrames; ++i) {
            st_in[static_cast<size_t>(i * 2)] = base_tone[static_cast<size_t>(i)] * 0.8f;      // L
            st_in[static_cast<size_t>(i * 2 + 1)] = base_tone[static_cast<size_t>(i)] * 0.4f;  // R = 0.5 * L
        }
        PitchControlFrame st_ctrl{};
        st_ctrl.source_freq_hz = 261.6256f;
        st_ctrl.target_freq_hz = 293.6648f;  // D4 (+200 cents)
        st_ctrl.correction_cents = 200.0f;
        st_ctrl.confidence = 0.96f;
        st_ctrl.voiced = true;
        st_ctrl.target_valid = true;
        stereo_shifter.processBlock(st_in.data(), st_out.data(), kStereoFrames, st_ctrl);
        double max_ratio_err = 0.0;
        for (int i = stereo_shifter.latencyFrames() + 2048; i < kStereoFrames; ++i) {
            const double l = st_out[static_cast<size_t>(i * 2)];
            const double r = st_out[static_cast<size_t>(i * 2 + 1)];
            max_ratio_err = std::max(max_ratio_err, std::abs(l - 2.0 * r));
        }
        assert(max_ratio_err < 1e-4);

        // 7d. Vibrato preservation: 430 Hz +/- 30 cents @ 5.5 Hz shifted onto 440 Hz retains modulation
        mono_shifter.reset();
        constexpr int kVibFrames = 96000;  // 2.0 seconds
        std::vector<float> vib_in(kVibFrames);
        double phase = 0.0;
        for (int i = 0; i < kVibFrames; ++i) {
            const double t = static_cast<double>(i) / kSampleRate;
            const double inst_cents = 30.0 * std::sin(kTwoPi * 5.5 * t);
            const double inst_hz = 430.0 * std::pow(2.0, inst_cents / 1200.0);
            phase += kTwoPi * inst_hz / kSampleRate;
            vib_in[static_cast<size_t>(i)] = static_cast<float>(
                0.45 * std::sin(phase) + 0.25 * std::sin(2.0 * phase) + 0.12 * std::sin(3.0 * phase)
            );
        }
        // Apply constant correction of +39.8 cents (430 Hz -> 440 Hz center)
        const double center_corr_cents = 1200.0 * std::log2(440.0 / 430.0);
        PitchControlFrame vib_ctrl{};
        vib_ctrl.source_freq_hz = 430.0f;
        vib_ctrl.target_freq_hz = 440.0f;
        vib_ctrl.correction_cents = static_cast<float>(center_corr_cents);
        vib_ctrl.confidence = 0.97f;
        vib_ctrl.voiced = true;
        vib_ctrl.target_valid = true;

        std::vector<float> vib_out(kVibFrames);
        mono_shifter.processBlock(vib_in.data(), vib_out.data(), kVibFrames, vib_ctrl);

        DxrAutoTuneEngine vib_analyzer;
        PitchEngineConfig va_cfg{};
        va_cfg.sample_rate = kSampleRate;
        va_cfg.hop_size = 512;
        vib_analyzer.configure(va_cfg);

        double min_hz = 1e9, max_hz = 0.0, sum_hz = 0.0;
        int n_pts = 0;
        for (int pos = 16000; pos + 512 < kVibFrames - 4000; pos += 512) {
            const auto& r = vib_analyzer.processBlock(vib_out.data() + pos, 512);
            if (r.voiced && r.frequency_hz > 380.0f && r.frequency_hz < 500.0f) {
                min_hz = std::min(min_hz, static_cast<double>(r.frequency_hz));
                max_hz = std::max(max_hz, static_cast<double>(r.frequency_hz));
                sum_hz += r.frequency_hz;
                ++n_pts;
            }
        }
        assert(n_pts > 40);
        const double mean_hz = sum_hz / n_pts;
        const double vib_span_cents = 1200.0 * std::log2(max_hz / min_hz);
        assert(std::abs(centsError(mean_hz, 440.0)) < 12.0);
        assert(vib_span_cents > 28.0 && vib_span_cents < 80.0);

        std::cout << std::fixed << std::setprecision(2)
                  << "[BENCH] Stage 3 Stereo Phase-Lock Max L-2R Error: " << max_ratio_err
                  << " | Vibrato Center: " << mean_hz << " Hz, Span: " << vib_span_cents << " cents\n";
        ++passed;
    }

    // 8. Native DXR FLAC Encoder: 16-bit & 24-bit, Mono & Stereo lossless round-trip through dr_flac
    {
        struct MemSink {
            std::vector<uint8_t> bytes;
            static bool write(void* ud, const uint8_t* data, size_t size) {
                auto* s = static_cast<MemSink*>(ud);
                s->bytes.insert(s->bytes.end(), data, data + size);
                return true;
            }
            static bool patch(void* ud, int64_t offset, const uint8_t* data, size_t size) {
                auto* s = static_cast<MemSink*>(ud);
                if (offset < 0 || static_cast<size_t>(offset) + size > s->bytes.size()) return false;
                std::memcpy(s->bytes.data() + offset, data, size);
                return true;
            }
        };
        struct MemSource {
            const std::vector<uint8_t>* bytes = nullptr;
            size_t pos = 0;
            static size_t read(void* ud, void* dst, size_t n) {
                auto* s = static_cast<MemSource*>(ud);
                const size_t avail = s->bytes->size() - s->pos;
                const size_t take = std::min(avail, n);
                if (take > 0) {
                    std::memcpy(dst, s->bytes->data() + s->pos, take);
                    s->pos += take;
                }
                return take;
            }
            static bool seek(void* ud, int64_t offset, dxr::autotune::SeekOrigin origin) {
                auto* s = static_cast<MemSource*>(ud);
                int64_t next = 0;
                if (origin == dxr::autotune::SeekOrigin::SET) next = offset;
                else if (origin == dxr::autotune::SeekOrigin::CUR) next = static_cast<int64_t>(s->pos) + offset;
                else next = static_cast<int64_t>(s->bytes->size()) + offset;
                if (next < 0 || next > static_cast<int64_t>(s->bytes->size())) return false;
                s->pos = static_cast<size_t>(next);
                return true;
            }
            static bool tell(void* ud, int64_t* out) {
                auto* s = static_cast<MemSource*>(ud);
                *out = static_cast<int64_t>(s->pos);
                return true;
            }
        };

        const int configs[][3] = {
            {44100, 2, 16},
            {48000, 2, 24},
            {44100, 1, 16},
            {96000, 2, 24}
        };
        for (const auto& c : configs) {
            const int sr = c[0];
            const int ch = c[1];
            const int bps = c[2];
            const int frames = 10000;  // spans multiple 4096-frame FLAC blocks + partial final block
            std::vector<float> pcm(static_cast<size_t>(frames * ch));
            for (int i = 0; i < frames; ++i) {
                const double t = static_cast<double>(i) / sr;
                const float l = static_cast<float>(0.55 * std::sin(kTwoPi * 440.0 * t) + 0.15 * std::sin(kTwoPi * 880.0 * t));
                const float r = static_cast<float>(0.45 * std::sin(kTwoPi * 660.0 * t));
                pcm[static_cast<size_t>(i * ch)] = l;
                if (ch == 2) pcm[static_cast<size_t>(i * ch + 1)] = r;
            }

            MemSink sink;
            dxr::encoder::DxrFlacEncoder enc;
            dxr::encoder::AudioEncoderConfig cfg{};
            cfg.format = dxr::encoder::OutputCodecFormat::FLAC;
            cfg.sample_rate = sr;
            cfg.channels = ch;
            cfg.bits_per_sample = bps;
            assert(enc.open(cfg, &MemSink::write, &MemSink::patch, &sink));
            for (int pos = 0; pos < frames; pos += 1024) {
                const int blk = std::min(1024, frames - pos);
                assert(enc.encodeInterleavedFloat(pcm.data() + static_cast<size_t>(pos * ch), blk));
            }
            assert(enc.finish());
            assert(sink.bytes.size() > 42);
            assert(sink.bytes[0] == 'f' && sink.bytes[1] == 'L' && sink.bytes[2] == 'a' && sink.bytes[3] == 'C');

            // Decode back with dr_flac via DxrAudioDecoder
            MemSource src{&sink.bytes, 0};
            DxrAudioDecoder dec;
            assert(dec.openFromCallbacks(AudioCodecFormat::FLAC, &MemSource::read, &MemSource::seek, &MemSource::tell, nullptr, &src, true));
            const auto info = dec.info();
            assert(info.format == AudioCodecFormat::FLAC);
            assert(info.sample_rate == sr);
            assert(info.channels == ch);
            assert(info.bits_per_sample == bps);
            assert(info.total_pcm_frames == frames);

            std::vector<float> decoded(static_cast<size_t>(frames * ch));
            int64_t got = 0;
            while (got < frames) {
                const int64_t r = dec.readInterleavedFloat(decoded.data() + static_cast<size_t>(got * ch), 1024);
                if (r <= 0) break;
                got += r;
            }
            assert(got == frames);

            double max_err = 0.0;
            for (size_t i = 0; i < pcm.size(); ++i) {
                max_err = std::max(max_err, static_cast<double>(std::abs(decoded[i] - pcm[i])));
            }
            const double tol = (bps == 16) ? (1.5 / 32768.0) : (2.0 / 8388608.0);
            assert(max_err <= tol);
        }
        std::cout << "[BENCH] Native DXR FLAC Encoder: 16/24-bit Mono/Stereo lossless round-trip verified via dr_flac\n";
        ++passed;
    }

    // 9. Native DXR MP3 Encoder: 128/192/256/320 kbps & 32/44.1/48 kHz Mono/Stereo round-trip via dr_mp3
    {
        struct MemSink {
            std::vector<uint8_t> bytes;
            static bool write(void* ud, const uint8_t* data, size_t size) {
                auto* s = static_cast<MemSink*>(ud);
                s->bytes.insert(s->bytes.end(), data, data + size);
                return true;
            }
            static bool patch(void* ud, int64_t offset, const uint8_t* data, size_t size) {
                auto* s = static_cast<MemSink*>(ud);
                if (offset < 0 || static_cast<size_t>(offset) + size > s->bytes.size()) return false;
                std::memcpy(s->bytes.data() + offset, data, size);
                return true;
            }
        };
        struct MemSource {
            const std::vector<uint8_t>* bytes = nullptr;
            size_t pos = 0;
            static size_t read(void* ud, void* dst, size_t n) {
                auto* s = static_cast<MemSource*>(ud);
                const size_t avail = s->bytes->size() - s->pos;
                const size_t take = std::min(avail, n);
                if (take > 0) {
                    std::memcpy(dst, s->bytes->data() + s->pos, take);
                    s->pos += take;
                }
                return take;
            }
            static bool seek(void* ud, int64_t offset, dxr::autotune::SeekOrigin origin) {
                auto* s = static_cast<MemSource*>(ud);
                int64_t next = 0;
                if (origin == dxr::autotune::SeekOrigin::SET) next = offset;
                else if (origin == dxr::autotune::SeekOrigin::CUR) next = static_cast<int64_t>(s->pos) + offset;
                else next = static_cast<int64_t>(s->bytes->size()) + offset;
                if (next < 0 || next > static_cast<int64_t>(s->bytes->size())) return false;
                s->pos = static_cast<size_t>(next);
                return true;
            }
            static bool tell(void* ud, int64_t* out) {
                auto* s = static_cast<MemSource*>(ud);
                *out = static_cast<int64_t>(s->pos);
                return true;
            }
        };

        const int configs[][3] = {
            {44100, 2, 192},
            {48000, 2, 320},
            {44100, 1, 128},
            {32000, 2, 256}
        };
        for (const auto& c : configs) {
            const int sr = c[0];
            const int ch = c[1];
            const int kbps = c[2];
            const int frames = sr;  // 1.0 second
            std::vector<float> pcm(static_cast<size_t>(frames * ch));
            for (int i = 0; i < frames; ++i) {
                const double t = static_cast<double>(i) / sr;
                const float l = static_cast<float>(0.50 * std::sin(kTwoPi * 440.0 * t));
                const float r = static_cast<float>(0.40 * std::sin(kTwoPi * 660.0 * t));
                pcm[static_cast<size_t>(i * ch)] = l;
                if (ch == 2) pcm[static_cast<size_t>(i * ch + 1)] = r;
            }

            MemSink sink;
            dxr::encoder::DxrMp3Encoder enc;
            dxr::encoder::AudioEncoderConfig cfg{};
            cfg.format = dxr::encoder::OutputCodecFormat::MP3;
            cfg.sample_rate = sr;
            cfg.channels = ch;
            cfg.bitrate_kbps = kbps;
            assert(enc.open(cfg, &MemSink::write, &MemSink::patch, &sink));
            for (int pos = 0; pos < frames; pos += 1024) {
                const int blk = std::min(1024, frames - pos);
                assert(enc.encodeInterleavedFloat(pcm.data() + static_cast<size_t>(pos * ch), blk));
            }
            assert(enc.finish());
            assert(sink.bytes.size() > 1024);
            assert(sink.bytes[0] == 0xFFu && (sink.bytes[1] & 0xE0u) == 0xE0u);

            // Decode back with dr_mp3 via DxrAudioDecoder
            MemSource src{&sink.bytes, 0};
            DxrAudioDecoder dec;
            assert(dec.openFromCallbacks(AudioCodecFormat::MP3, &MemSource::read, &MemSource::seek, &MemSource::tell, nullptr, &src, true));
            const auto info = dec.info();
            assert(info.format == AudioCodecFormat::MP3);
            assert(info.sample_rate == sr);
            assert(info.channels == ch);

            std::vector<float> decoded;
            std::vector<float> blk(static_cast<size_t>(1024 * ch));
            while (true) {
                const int64_t r = dec.readInterleavedFloat(blk.data(), 1024);
                if (r <= 0) break;
                decoded.insert(decoded.end(), blk.begin(), blk.begin() + static_cast<size_t>(r * ch));
            }
            const int64_t decoded_frames = static_cast<int64_t>(decoded.size()) / ch;
            // Verify frame count exactness via Info/LAME gapless trimming
            assert(std::abs(decoded_frames - frames) <= 64);

            // Measure decoded channel 0 RMS and dominant frequency via Goertzel/YIN
            std::vector<float> mono_l(static_cast<size_t>(decoded_frames));
            double sum_sq = 0.0;
            for (int64_t i = 0; i < decoded_frames; ++i) {
                const float v = decoded[static_cast<size_t>(i * ch)];
                mono_l[static_cast<size_t>(i)] = v;
                if (i >= sr / 4 && i < (sr * 3) / 4) {
                    sum_sq += static_cast<double>(v) * static_cast<double>(v);
                }
            }
            const double rms_l = std::sqrt(sum_sq / (sr / 2.0));
            const double expected_rms = 0.50 / std::sqrt(2.0);
            const double gain_ratio = rms_l / expected_rms;

            // Measure pitch with DXR YIN detector
            DxrAutoTuneEngine pitch_chk;
            PitchEngineConfig pcfg{};
            pcfg.sample_rate = sr;
            pcfg.hop_size = 512;
            pitch_chk.configure(pcfg);
            double freq_sum = 0.0;
            int freq_cnt = 0;
            for (int64_t pos = sr / 4; pos + 512 < (sr * 3) / 4; pos += 512) {
                const auto& r = pitch_chk.processBlock(mono_l.data() + pos, 512);
                if (r.voiced) {
                    freq_sum += r.frequency_hz;
                    ++freq_cnt;
                }
            }
            assert(freq_cnt > 10);
            const double mean_hz = freq_sum / freq_cnt;
            std::cout << std::fixed << std::setprecision(2)
                      << "[BENCH] Native DXR MP3 (" << sr << "Hz " << ch << "ch " << kbps
                      << "kbps): frames=" << decoded_frames << "/" << frames
                      << " bytes=" << sink.bytes.size()
                      << " gain_ratio=" << gain_ratio
                      << " freq=" << mean_hz << "Hz\n";
            assert(std::abs(mean_hz - 440.0) < 2.0);
            assert(gain_ratio > 0.85 && gain_ratio < 1.15);
        }
        ++passed;
    }

    std::cout << "[PASS] Native C++ DXR AutoTune checks passed: " << passed << "/9\n";
    return 0;
}
