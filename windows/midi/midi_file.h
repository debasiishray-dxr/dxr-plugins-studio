#pragma once
#include "project_file.h"
#include <cstddef>
#include <cstdint>
#include <vector>
namespace dxr::windows {
bool encode_standard_midi(const ProjectData& project,std::vector<std::uint8_t>& output);
bool decode_standard_midi(const std::uint8_t* bytes,std::size_t size,ProjectData& output) noexcept;
} // namespace dxr::windows
