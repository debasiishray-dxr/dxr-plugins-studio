#pragma once

#include <cstddef>
#include <cstdint>

namespace dxr::core {

struct AudioFormat final {
    std::uint32_t sample_rate = 48000;
    std::uint16_t channels = 2;
    std::uint16_t bits_per_sample = 32;
};

struct AudioDeviceInfo final {
    char id[256]{};
    char name[256]{};
    bool is_default = false;
};

class AudioBackend {
public:
    virtual ~AudioBackend() = default;
    virtual bool initialize(const AudioFormat& format) = 0;
    virtual bool start() = 0;
    virtual void stop() noexcept = 0;
    virtual void shutdown() noexcept = 0;
};

class AudioEngine {
public:
    virtual ~AudioEngine() = default;
    virtual void process(float* interleaved_output,
                         std::size_t frame_count,
                         std::uint16_t channels) noexcept = 0;
};

class MixerEngine {
public:
    virtual ~MixerEngine() = default;
    virtual void configure_output_format(std::uint32_t, std::uint16_t) noexcept {}
    virtual void process(float* interleaved_output,
                         std::size_t frame_count,
                         std::uint16_t channels) noexcept = 0;
};

}  // namespace dxr::core
