cmake_minimum_required(VERSION 3.22)
project(dxr_core LANGUAGES CXX)

add_library(dxr_core STATIC
    src/core_version.cpp
)

target_include_directories(dxr_core
    PUBLIC
        ${CMAKE_CURRENT_SOURCE_DIR}/include
)

target_compile_features(dxr_core PUBLIC cxx_std_17)

if(MSVC)
    target_compile_options(dxr_core PRIVATE /W4 /permissive-)
else()
    target_compile_options(dxr_core PRIVATE -Wall -Wextra -Wpedantic)
endif()

include(CTest)
if(BUILD_TESTING)
    add_executable(dxr_core_contract_tests
        ../tests/native/core_contract_tests.cpp
    )
    target_link_libraries(dxr_core_contract_tests PRIVATE dxr_core)
    add_test(NAME dxr_core_contract_tests COMMAND dxr_core_contract_tests)
endif()
