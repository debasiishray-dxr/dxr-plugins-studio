# DXR Plugin Studio — Windows foundation

This directory is the isolated native Windows application. It does not participate in the
Android Gradle/NDK build.

## Target

- Windows 7 SP1 compatibility target, x86 (32-bit)
- Win32 desktop entry point
- C++17
- CMake + Visual Studio generator
- MSVC static runtime for the initial foundation build

The CI runner's ability to compile the project is not proof of Windows 7 runtime compatibility.
The executable must still be tested on a real Windows 7 SP1 x86 installation. Do not introduce
Windows 8/10-only APIs into the Windows platform layer.

## Build locally (Developer Command Prompt)

```bat
cmake -S windows -B build\windows-x86 -G "Visual Studio 17 2022" -A Win32 -T v143
cmake --build build\windows-x86 --config Release --parallel
ctest --test-dir build\windows-x86\shared-native --build-config Release --output-on-failure
```

The CI workflow uses the same generator, architecture and toolset.

## Phase 1 scope

Phase 1 establishes the independent Windows executable, portable native-core target,
initial engine contracts, a small contract test, and automated x86 build artifact generation.
It does **not** yet provide audio playback, recording, plugin loading, or a feature-complete DAW.

## Native port map

Existing reusable C++ candidates remain in `app/src/main/cpp/dxr_autotune`: FFT, pitch
detection, note quantization, pitch shifting, AutoTune, and the MP3/FLAC encoder implementations.
They are not copied into this tree in Phase 1. Their Android JNI translation units must be excluded
from Windows. The decoder's POSIX file-descriptor path also needs a Windows-compatible file layer.

The following existing Android/Kotlin subsystems require native C++ implementations or carefully
validated ports in later phases: unified mixer, mixer routing graph, DSP engine, arrangement
playback and rendering, MIDI workspace/file codec, transport, project persistence, and plugin
discovery/hosting.

## Preservation rule

Do not edit `app/`, Android Gradle files, Android resources, or the existing Android workflow as
part of Windows work. Keep Windows-specific dependencies and build configuration under
`windows/`, `shared-native/`, `tests/`, and the Windows workflow.
