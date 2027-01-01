#pragma once
#include "project_file.h"
#include <cstdint>
#include <vector>
namespace dxr::windows {
bool render_project_wav(const ProjectData& project,std::vector<std::uint8_t>& wav_bytes);
} // namespace dxr::windows
