#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
namespace dxr::windows {
inline int quantize_recording_start_beat(std::uint64_t elapsed_ms,double bpm) noexcept {
    if(!std::isfinite(bpm)||bpm<1.0)return 0;
    const double beats=static_cast<double>(elapsed_ms)*bpm/60000.0;
    return (std::max)(0,(std::min)(63,static_cast<int>(std::floor(beats+0.5))));
}
inline int quantize_recording_length_beats(std::uint64_t duration_ms,double bpm) noexcept {
    if(!std::isfinite(bpm)||bpm<1.0)return 1;
    const double beats=static_cast<double>(duration_ms)*bpm/60000.0;
    return (std::max)(1,(std::min)(64,static_cast<int>(std::floor(beats+0.5))));
}
inline bool count_in_complete(double playhead_beats,int count_in_beats=4) noexcept {
    return std::isfinite(playhead_beats)&&playhead_beats>=static_cast<double>((std::max)(1,count_in_beats));
}
inline int quantize_playhead_recording_beat(double playhead_beats,double origin_beat) noexcept {
    if(!std::isfinite(playhead_beats)||!std::isfinite(origin_beat))return 0;
    const double relative=(std::max)(0.0,playhead_beats-origin_beat);
    return (std::max)(0,(std::min)(63,static_cast<int>(std::floor(relative+0.5))));
}
} // namespace dxr::windows
