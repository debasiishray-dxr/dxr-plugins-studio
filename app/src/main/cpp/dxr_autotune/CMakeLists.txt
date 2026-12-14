cmake_minimum_required(VERSION 3.22.1)
project(dxr_autotune LANGUAGES CXX)

add_library(
    dxr_autotune
    SHARED
    src/dxr_fft.cpp
    src/dxr_pitch_detector.cpp
    src/dxr_note_quantizer.cpp
    src/dxr_autotune_engine.cpp
    src/dxr_autotune_jni.cpp
    src/dxr_audio_decoder.cpp
    src/dxr_audio_decoder_jni.cpp
    src/dxr_pitch_shifter.cpp
    src/dxr_pitch_shifter_jni.cpp
    src/dxr_flac_encoder.cpp
    src/dxr_mp3_encoder.cpp
    src/dxr_audio_encoder_jni.cpp
)

target_include_directories(
    dxr_autotune
    PUBLIC
    ${CMAKE_CURRENT_SOURCE_DIR}/include
)

target_compile_features(dxr_autotune PRIVATE cxx_std_17)

target_compile_options(
    dxr_autotune
    PRIVATE
    -O3
    -Wall
    -Wextra
    -fvisibility=hidden
    -fno-exceptions
    -fno-rtti
)

if(ANDROID)
    find_library(log-lib log)
    target_link_libraries(dxr_autotune PRIVATE ${log-lib})
endif()
