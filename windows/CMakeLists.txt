cmake_minimum_required(VERSION 3.22)

if(POLICY CMP0091)
    cmake_policy(SET CMP0091 NEW)
endif()

project(DXRPluginStudioWindows
    VERSION 0.2.0
    LANGUAGES CXX
)

if(NOT WIN32)
    message(FATAL_ERROR "DXR Plugin Studio Windows must be configured on Windows.")
endif()

if(NOT CMAKE_SIZEOF_VOID_P EQUAL 4)
    message(FATAL_ERROR "DXR Plugin Studio Windows currently requires 32-bit x86 (Win32).")
endif()

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

if(MSVC)
    set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")
endif()

add_subdirectory("${CMAKE_CURRENT_LIST_DIR}/../shared-native"
                 "${CMAKE_CURRENT_BINARY_DIR}/shared-native")

add_library(dxr_project STATIC
    project/project_file.cpp
)
target_include_directories(dxr_project PUBLIC
    "${CMAKE_CURRENT_LIST_DIR}/project"
)
if(MSVC)
    target_compile_options(dxr_project PRIVATE /W4 /permissive-)
endif()

add_library(dxr_midi_file STATIC
    midi/midi_file.cpp
)
target_include_directories(dxr_midi_file PUBLIC
    "${CMAKE_CURRENT_LIST_DIR}/midi"
    "${CMAKE_CURRENT_LIST_DIR}/project"
)
target_link_libraries(dxr_midi_file PUBLIC dxr_project)
if(MSVC)
    target_compile_options(dxr_midi_file PRIVATE /W4 /permissive-)
endif()

add_library(dxr_wasapi STATIC
    audio/wasapi_audio_backend.cpp
    audio/midi_playback_engine.cpp
)
target_include_directories(dxr_wasapi PUBLIC
    "${CMAKE_CURRENT_LIST_DIR}/audio"
    "${CMAKE_CURRENT_LIST_DIR}/../shared-native/include"
)
target_compile_definitions(dxr_wasapi PRIVATE
    WINVER=0x0601
    _WIN32_WINNT=0x0601
    UNICODE
    _UNICODE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
)
target_link_libraries(dxr_wasapi PUBLIC dxr_core ole32 uuid avrt)
if(MSVC)
    target_compile_options(dxr_wasapi PRIVATE /W4 /permissive-)
endif()

add_library(dxr_wav_export STATIC
    audio/wav_export.cpp
)
target_include_directories(dxr_wav_export PUBLIC
    "${CMAKE_CURRENT_LIST_DIR}/audio"
    "${CMAKE_CURRENT_LIST_DIR}/project"
)
target_link_libraries(dxr_wav_export PUBLIC dxr_wasapi dxr_project)
if(MSVC)
    target_compile_options(dxr_wav_export PRIVATE /W4 /permissive-)
endif()

add_executable(DXRPluginStudio WIN32
    src/main.cpp
)
target_include_directories(DXRPluginStudio PRIVATE
    "${CMAKE_CURRENT_LIST_DIR}/include"
    "${CMAKE_CURRENT_LIST_DIR}/editor"
)
target_compile_definitions(DXRPluginStudio PRIVATE
    WINVER=0x0601
    _WIN32_WINNT=0x0601
    UNICODE
    _UNICODE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
)
target_compile_features(DXRPluginStudio PRIVATE cxx_std_17)
target_link_libraries(DXRPluginStudio PRIVATE dxr_core dxr_wasapi dxr_project dxr_midi_file dxr_wav_export user32 gdi32 comdlg32)
if(MSVC)
    target_compile_options(DXRPluginStudio PRIVATE /W4 /permissive-)
endif()

enable_testing()
add_executable(dxr_wasapi_backend_tests audio/wasapi_audio_backend_tests.cpp)
target_link_libraries(dxr_wasapi_backend_tests PRIVATE dxr_wasapi)
add_test(NAME dxr_wasapi_backend_tests COMMAND dxr_wasapi_backend_tests)
add_executable(dxr_midi_playback_tests audio/midi_playback_engine_tests.cpp)
target_link_libraries(dxr_midi_playback_tests PRIVATE dxr_wasapi)
add_test(NAME dxr_midi_playback_tests COMMAND dxr_midi_playback_tests)
add_executable(dxr_project_file_tests project/project_file_tests.cpp)
target_link_libraries(dxr_project_file_tests PRIVATE dxr_project)
add_test(NAME dxr_project_file_tests COMMAND dxr_project_file_tests)
add_executable(dxr_midi_file_tests midi/midi_file_tests.cpp)
target_link_libraries(dxr_midi_file_tests PRIVATE dxr_midi_file)
add_test(NAME dxr_midi_file_tests COMMAND dxr_midi_file_tests)
add_executable(dxr_wav_export_tests audio/wav_export_tests.cpp)
target_link_libraries(dxr_wav_export_tests PRIVATE dxr_wav_export)
add_test(NAME dxr_wav_export_tests COMMAND dxr_wav_export_tests)
add_executable(dxr_recording_timing_tests editor/recording_timing_tests.cpp)
target_include_directories(dxr_recording_timing_tests PRIVATE "${CMAKE_CURRENT_LIST_DIR}/editor")
add_test(NAME dxr_recording_timing_tests COMMAND dxr_recording_timing_tests)
