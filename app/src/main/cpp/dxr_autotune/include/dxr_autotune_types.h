#pragma once

#include <cstddef>
#include <cstdint>

namespace dxr::autotune {

/**
 * Supported musical scales for the DXR Custom AutoTune Stage 2 Note-Quantization Engine.
 * Independently authored DXR DSP definitions.
 */
enum ScaleType : int32_t {
    SCALE_CHROMATIC = 0,
    SCALE_MAJOR = 1,
    SCALE_NATURAL_MINOR = 2,
    SCALE_HARMONIC_MINOR = 3,
    SCALE_MELODIC_MINOR = 4,
    SCALE_MAJOR_PENTATONIC = 5,
    SCALE_MINOR_PENTATONIC = 6,
    SCALE_BLUES = 7,
    SCALE_DORIAN = 8,
    SCALE_MIXOLYDIAN = 9,
    SCALE_CUSTOM = 10
};

/**
 * Configuration parameters for the DXR Custom AutoTune Stage 1 Pitch Analysis Engine.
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
 * Configuration parameters for the DXR Custom AutoTune Stage 2 Note-Target Quantizer.
 */
struct QuantizerConfig {
    int32_t root_note = 0;                  // 0=C, 1=C#, ..., 11=B
    ScaleType scale_type = SCALE_CHROMATIC; // Selected scale preset or SCALE_CUSTOM
    uint16_t custom_scale_mask = 0x0FFF;    // 12-bit relative interval mask (bit 0 = root)
    float a4_reference_hz = 440.0f;         // Tuning reference (default A4 = 440 Hz)
    int32_t min_octave = 1;                 // Lowest allowed target octave (inclusive)
    int32_t max_octave = 6;                 // Highest allowed target octave (inclusive)
    float min_confidence = 0.72f;           // Minimum voicing confidence to emit a valid target
    float hysteresis_cents = 18.0f;         // Boundary hysteresis dead-band in cents
    int32_t stability_hold_hops = 2;        // Consecutive hops required to confirm small boundary switch
};

/**
 * Immutable snapshot of Stage 1 pitch detection + Stage 2 note-target quantization telemetry
 * produced by the native C++17 engine.
 *
 * Original detected pitch fields and quantized target pitch fields are strictly separated.
 * No pitch shifting or audio modification is performed in Stage 2.
 */
struct PitchAnalysisResult {
    // ---- Stage 1: Original Pitch Detection & Level Telemetry ----
    float frequency_hz = 0.0f;
    int32_t midi_note = -1;             // 0..127 when voiced, -1 when unvoiced
    int32_t note_class = -1;            // 0=C, 1=C#, ..., 11=B, -1 when unvoiced
    int32_t octave = -1;                // Scientific pitch octave (A4 -> 4), -1 when unvoiced
    float cents_deviation = 0.0f;       // -50.0 .. +50.0 cents from nearest chromatic semitone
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

    // ---- Stage 2: Musical Key/Scale Note-Target Quantization ----
    int32_t target_midi_note = -1;      // 0..127 nearest valid scale MIDI note, -1 when invalid
    int32_t target_note_class = -1;     // 0=C .. 11=B, -1 when invalid
    int32_t target_octave = -1;         // Target scientific octave, -1 when invalid
    float target_frequency_hz = 0.0f;   // Exact target frequency in Hz for active A4 reference
    float correction_cents = 0.0f;      // Signed required shift in cents (+ = up, - = down)
    bool target_valid = false;          // True only when voiced & confidence >= min_confidence
    bool target_transition = false;     // True on the hop where a new target note locks in
    float natural_tune_weight = 0.0f;   // 0.0..1.0 readiness weight prepared for Stage 3+ Natural Tune
    bool hard_tune_ready = false;       // Readiness flag prepared for Stage 3+ Hard Tune
};

/**
 * Fixed numeric layout used when marshalling PitchAnalysisResult across JNI into a double[25]
 * buffer without allocating Java objects per audio frame.
 * Indices 0..15 remain strictly backward-compatible with Stage 1.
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

    // Stage 2 Quantization fields
    FIELD_TARGET_MIDI_NOTE = 16,
    FIELD_TARGET_NOTE_CLASS = 17,
    FIELD_TARGET_OCTAVE = 18,
    FIELD_TARGET_FREQUENCY_HZ = 19,
    FIELD_CORRECTION_CENTS = 20,
    FIELD_TARGET_VALID = 21,
    FIELD_TARGET_TRANSITION = 22,
    FIELD_NATURAL_TUNE_WEIGHT = 23,
    FIELD_HARD_TUNE_READY = 24,

    PITCH_RESULT_FIELD_COUNT = 25
};

/**
 * Packed layout for batch contour quantization in Audio File mode (13 doubles per point).
 * Preserves recalculated original note/octave/cents for the selected A4 reference alongside
 * all Stage 2 target quantization fields.
 */
enum QuantizedPointFieldIndex : int32_t {
    QPOINT_ORIG_MIDI_NOTE = 0,
    QPOINT_ORIG_NOTE_CLASS = 1,
    QPOINT_ORIG_OCTAVE = 2,
    QPOINT_ORIG_CENTS_DEV = 3,
    QPOINT_TARGET_MIDI_NOTE = 4,
    QPOINT_TARGET_NOTE_CLASS = 5,
    QPOINT_TARGET_OCTAVE = 6,
    QPOINT_TARGET_FREQUENCY_HZ = 7,
    QPOINT_CORRECTION_CENTS = 8,
    QPOINT_TARGET_VALID = 9,
    QPOINT_TARGET_TRANSITION = 10,
    QPOINT_NATURAL_TUNE_WEIGHT = 11,
    QPOINT_HARD_TUNE_READY = 12,
    QUANTIZED_POINT_FIELD_COUNT = 13
};

}  // namespace dxr::autotune
