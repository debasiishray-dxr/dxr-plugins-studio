#pragma once

#include <cstddef>
#include <cstdint>

namespace dxr::core {

using TrackId = std::uint64_t;
using BusId = std::uint64_t;
using PluginId = std::uint64_t;

struct TransportPosition final {
    std::int64_t sample_position = 0;
    double tempo_bpm = 120.0;
    std::uint32_t time_signature_numerator = 4;
    std::uint32_t time_signature_denominator = 4;
    bool playing = false;
};

class RoutingGraph {
public:
    virtual ~RoutingGraph() = default;
    virtual bool validate() const noexcept = 0;
};

class Transport {
public:
    virtual ~Transport() = default;
    virtual TransportPosition position() const noexcept = 0;
    virtual void play() noexcept = 0;
    virtual void pause() noexcept = 0;
    virtual void stop() noexcept = 0;
};

class MidiEngine {
public:
    virtual ~MidiEngine() = default;
    virtual bool load(const std::uint8_t* bytes, std::size_t size) = 0;
    virtual void reset() noexcept = 0;
};

class ArrangementEngine {
public:
    virtual ~ArrangementEngine() = default;
    virtual void render(float* interleaved_output,
                        std::size_t frame_count,
                        std::uint16_t channels) noexcept = 0;
};

class ProjectStore {
public:
    virtual ~ProjectStore() = default;
    virtual bool load(const char* path) = 0;
    virtual bool save(const char* path) const = 0;
};

}  // namespace dxr::core
