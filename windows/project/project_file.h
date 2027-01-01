#pragma once
#include <array>
#include <cstddef>
#include <cstdint>
#include <vector>
namespace dxr::windows {
struct ProjectNote { std::int32_t beat=0, key=0, length=1, velocity=100; };
struct ProjectData {
    std::uint32_t bpm_milli=120000, note_count=0;
    std::array<ProjectNote,128> notes{};
};
bool encode_project(const ProjectData& project, std::vector<std::uint8_t>& output);
bool decode_project(const std::uint8_t* bytes, std::size_t size, ProjectData& output) noexcept;
} // namespace dxr::windows
