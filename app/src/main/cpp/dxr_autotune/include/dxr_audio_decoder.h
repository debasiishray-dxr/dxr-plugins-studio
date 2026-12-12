#pragma once

#include <cstddef>
#include <cstdint>

namespace dxr {
namespace autotune {

/**
 * Audio container/codec format identifier shared across C++17 native code and Kotlin JNI.
 */
enum class AudioCodecFormat : int32_t {
    UNKNOWN = 0,
    WAV = 1,
    MP3 = 2,
    FLAC = 3
};

enum class SeekOrigin : int32_t {
    SET = 0,
    CUR = 1,
    END = 2
};

struct DecodedAudioInfo {
    AudioCodecFormat format = AudioCodecFormat::UNKNOWN;
    int32_t sample_rate = 0;
    int32_t channels = 0;
    int32_t bits_per_sample = 0;
    int64_t total_pcm_frames = 0;
    int64_t duration_ms = 0;
    int32_t is_seekable = 0;
    int64_t current_heap_bytes = 0;
    int64_t peak_heap_bytes = 0;
    int64_t io_buffer_bytes = 0;
};

using ByteReadCallback = size_t (*)(void* user_data, void* out_buffer, size_t bytes_to_read);
using ByteSeekCallback = bool (*)(void* user_data, int64_t offset, SeekOrigin origin);
using ByteTellCallback = bool (*)(void* user_data, int64_t* out_cursor);
using ByteCloseCallback = void (*)(void* user_data);

/**
 * Unified, bounded-memory, streaming native C++17 audio decoder for MP3 (dr_mp3, MIT-0/Public Domain)
 * and FLAC (dr_flac, MIT-0/Public Domain).
 *
 * Design guarantees:
 * - Never loads entire audio files into RAM; streams incrementally through a bounded 16 KB I/O buffer.
 * - Tracks live and peak native heap allocations via custom 16-byte-aligned allocation callbacks.
 * - Supports mono and stereo streams across 8 kHz - 192 kHz, sample-accurate seeking, and clean EOF.
 * - Rejects invalid, corrupt, truncated, or unsupported streams with descriptive diagnostics.
 */
class DxrAudioDecoder {
public:
    static constexpr int32_t kMinSupportedSampleRate = 8000;
    static constexpr int32_t kMaxSupportedSampleRate = 192000;
    static constexpr int32_t kMaxSupportedChannels = 2;
    static constexpr size_t kIoBufferBytes = 16384;

    DxrAudioDecoder();
    ~DxrAudioDecoder();

    DxrAudioDecoder(const DxrAudioDecoder&) = delete;
    DxrAudioDecoder& operator=(const DxrAudioDecoder&) = delete;

    /**
     * Opens an MP3 or FLAC stream from a POSIX file descriptor (read-only).
     * If `take_ownership` is true, the descriptor will be closed when `close()` or destructor runs.
     */
    bool openFromFd(
        int fd,
        AudioCodecFormat format,
        int64_t file_size_bytes = -1,
        bool take_ownership = true
    );

    /**
     * Opens an MP3 or FLAC stream from a local filesystem path (read-only).
     */
    bool openFromFilePath(const char* path, AudioCodecFormat format);

    /**
     * Opens an MP3 or FLAC stream from custom byte-stream callbacks (used for non-FD streams).
     */
    bool openFromCallbacks(
        AudioCodecFormat format,
        ByteReadCallback on_read,
        ByteSeekCallback on_seek,
        ByteTellCallback on_tell,
        ByteCloseCallback on_close,
        void* user_data,
        bool seekable
    );

    /**
     * Decodes up to `max_frames` interleaved 32-bit float PCM frames in [-1.0, 1.0].
     * Returns number of PCM frames decoded (0 on EOF or error).
     */
    int64_t readInterleavedFloat(float* out_interleaved, int64_t max_frames);

    /**
     * Decodes up to `max_frames` interleaved signed 16-bit PCM frames.
     * Returns number of PCM frames decoded (0 on EOF or error).
     */
    int64_t readInterleavedPcm16(int16_t* out_interleaved, int64_t max_frames);

    /**
     * Seeks to an absolute PCM frame index (sample-accurate for FLAC and MP3).
     */
    bool seekToFrame(int64_t pcm_frame_index);

    void close();

    bool isOpen() const noexcept;
    int64_t currentFrame() const noexcept;
    DecodedAudioInfo info() const noexcept;
    const char* lastError() const noexcept;

private:
    struct Impl;
    Impl* impl_;
};

}  // namespace autotune
}  // namespace dxr
