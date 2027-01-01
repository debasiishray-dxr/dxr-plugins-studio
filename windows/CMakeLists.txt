cmake_minimum_required(VERSION 3.22)

if(POLICY CMP0091)
    cmake_policy(SET CMP0091 NEW)
endif()

project(DXRPluginStudioWindows
    VERSION 0.1.0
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

add_executable(DXRPluginStudio WIN32
    src/main.cpp
)

target_include_directories(DXRPluginStudio PRIVATE
    "${CMAKE_CURRENT_LIST_DIR}/include"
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
target_link_libraries(DXRPluginStudio PRIVATE dxr_core user32 gdi32)

if(MSVC)
    target_compile_options(DXRPluginStudio PRIVATE /W4 /permissive-)
endif()
