#pragma once

#include <cstddef>
#include <cstdint>

namespace dxr::autotune {

/**
 * Configuration parameters for the DXR Custom AutoTune Stage 1 Pitch Analysis Engine.
 * Independently authored DXR DSP definitions.
 */
struct PitchEngineConfig {
    int32_t sample_rate = 48000;
    int32_t analysis_window_size = 0;   // 0 = auto-select bounded power-of-two by sample rate
    int32_t hop_size = 0;               // 0 = auto-select bounded hop size by sample rate
    float min_frequency_hz = 65.0f;     // ~C2 (low vocal range)
    float max_frequency_hz = 1200.0f;   // ~D6 (high vocal/soprano range)
    float yin_threshold = 0.15f;        // CMNDF dip acceptance threshold
    float silence_threshold_db = -52.0f;// RMS gate below which input is treated as silence
    float a4_reference_hz = 440.0f;     // Concert pitch tuning reference
};

/**
 * Immutable snapshot of pitch detection and level telemetry produced by the native engine.
 */
struct PitchAnalysisResult {
    float frequency_hz = 0.0f;
    int32_t midi_note = -1;             // 0..127 when voiced, -1 when unvoiced
    int32_t note_class = -1;            // 0=C, 1=C#, ..., 11=B, -1 when unvoiced
    int32_t octave = -1;                // Scientific pitch octave (A4 -> 4), -1 when unvoiced
    float cents_deviation = 0.0f;       // -50.0 .. +50.0 cents from nearest semitone
    float confidence = 0.0f;            // 0.0 .. 1.0 periodicity / voicing confidence
    float rms_level = 0.0f;             // Linear RMS level (0.0 .. 1.0)
    float peak_level = 0.0f;            // Linear peak magnitude (0.0 .. 1.0)
    float level_db = -96.0f;            // dBFS level (-96.0 .. 0.0)
    bool voiced = false;

    int32_t sample_rate = 48000;
    int32_t analysis_window_size = 2048;
    int32_t hop_size = 256;
    int32_t algorithmic_latency_samples = 2048;
    float algorithmic_latency_ms = 42.6667f;
    double last_analysis_time_us = 0.0;
    uint64_t total_frames_processed = 0;
    uint64_t analysis_hops_completed = 0;
    uint64_t engine_memory_bytes = 0;
};

/**
 * Fixed numeric layout used when marshalling PitchAnalysisResult across JNI into a double[16]
 * buffer without allocating Java objects per audio frame.
 */
enum PitchResultFieldIndex : int32_t {
    FIELD_FREQUENCY_HZ = 0,
    FIELD_MIDI_NOTE = 1,
    FIELD_NOTE_CLASS = 2,
    FIELD_OCTAVE = 3,
    FIELD_CENTS_DEVIATION = 4,
    FIELD_CONFIDENCE = 5,
    FIELD_RMS_LEVEL = 6,
    FIELD_PEAK_LEVEL = 7,
    FIELD_LEVEL_DB = 8,
    FIELD_VOICED = 9,
    FIELD_LATENCY_SAMPLES = 10,
    FIELD_LATENCY_MS = 11,
    FIELD_ANALYSIS_TIME_US = 12,
    FIELD_TOTAL_FRAMES = 13,
    FIELD_HOPS_COMPLETED = 14,
    FIELD_MEMORY_BYTES = 15,
    PITCH_RESULT_FIELD_COUNT = 16
};

}  // namespace dxr::autotune
