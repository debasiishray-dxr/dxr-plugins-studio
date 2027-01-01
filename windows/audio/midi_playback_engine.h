#pragma once

#include "dxr/core/audio_contracts.h"

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>

namespace dxr::windows {

struct PlaybackNote final { int beat = 0; int key = 60; int length = 1; int velocity = 100; };

class MidiPlaybackEngine final : public dxr::core::MixerEngine {
public:
    void note_on(int note, int velocity = 100) noexcept;
    void note_off(int note) noexcept;
    void set_sequence(const PlaybackNote* notes, std::size_t count, double bpm) noexcept;
    void set_tempo(double bpm) noexcept;
    void set_metronome_enabled(bool enabled) noexcept;
    bool metronome_enabled() const noexcept;
    double tempo() const noexcept;
    void start_transport() noexcept;
    void pause_transport() noexcept;
    void resume_transport() noexcept;
    void stop_transport() noexcept;
    bool is_playing() const noexcept;
    std::uint64_t position_frames() const noexcept;
    double position_beats() const noexcept;
    double position_seconds() const noexcept;

    void configure_output_format(std::uint32_t rate, std::uint16_t channels) noexcept override;
    void process(float* output, std::size_t frames, std::uint16_t channels) noexcept override;

private:
    struct Event { int note; int velocity; bool on; };
    struct Voice { int note=-1; float phase=0.0f, step=0.0f, gain=0.0f; bool active=false, releasing=false; };
    struct AtomicNote { std::atomic<int> beat{0}, key{60}, length{1}, velocity{100}; };
    void consume_live_events() noexcept;
    void trigger_note(int note, int velocity = 100) noexcept;
    void release_note(int note) noexcept;

    std::array<Event,256> events_{};
    std::array<Voice,16> voices_{};
    std::array<AtomicNote,128> sequence_{};
    std::atomic<std::size_t> sequence_count_{0};
    std::atomic<unsigned> write_{0}, read_{0};
    std::atomic<std::uint32_t> sample_rate_{48000};
    std::atomic<bool> transport_playing_{false};
    std::atomic<std::uint64_t> position_frames_{0};
    std::atomic<std::uint64_t> transport_generation_{0};
    std::atomic<std::uint32_t> bpm_milli_{120000};
    std::atomic<bool> metronome_enabled_{false};
    float metronome_phase_=0.0f, metronome_step_=0.0f;
    std::uint32_t metronome_remaining_=0, metronome_total_=0;
};

} // namespace dxr::windows
