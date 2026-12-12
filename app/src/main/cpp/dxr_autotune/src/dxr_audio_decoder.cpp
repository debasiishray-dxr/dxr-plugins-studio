#include "dxr_audio_decoder.h"

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <new>
#include <string>
#include <unistd.h>

// Suppress compiler warnings strictly inside third-party single-header decoders
#if defined(__clang__)
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wunused-function"
#pragma clang diagnostic ignored "-Wunused-parameter"
#pragma clang diagnostic ignored "-Wsign-compare"
#pragma clang diagnostic ignored "-Wmissing-field-initializers"
#pragma clang diagnostic ignored "-Wimplicit-fallthrough"
#elif defined(__GNUC__)
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wunused-function"
#pragma GCC diagnostic ignored "-Wunused-parameter"
#pragma GCC diagnostic ignored "-Wsign-compare"
#pragma GCC diagnostic ignored "-Wmissing-field-initializers"
#pragma GCC diagnostic ignored "-Wimplicit-fallthrough"
#endif

#define DR_MP3_IMPLEMENTATION
#define DR_MP3_NO_STDIO
#include "../third_party/dr_libs/dr_mp3.h"

#define DR_FLAC_IMPLEMENTATION
#define DR_FLAC_NO_STDIO
#define DR_FLAC_NO_OGG
#include "../third_party/dr_libs/dr_flac.h"

#if defined(__clang__)
#pragma clang diagnostic pop
#elif defined(__GNUC__)
#pragma GCC diagnostic pop
#endif

namespace dxr {
namespace autotune {

namespace {

constexpr size_t kAllocHeaderBytes = 16;  // Maintains 16-byte alignment for NEON/SSE

struct AllocationTracker {
    std::atomic<int64_t> current_bytes{0};
    std::atomic<int64_t> peak_bytes{0};

    void recordDelta(int64_t delta) noexcept {
        int64_t now = current_bytes.fetch_add(delta, std::memory_order_relaxed) + delta;
        if (now < 0) {
            current_bytes.store(0, std::memory_order_relaxed);
            now = 0;
        }
        int64_t prev_peak = peak_bytes.load(std::memory_order_relaxed);
        while (now > prev_peak &&
               !peak_bytes.compare_exchange_weak(prev_peak, now, std::memory_order_relaxed)) {
        }
    }
};

void* trackedMalloc(size_t sz, void* user_data) {
    if (sz == 0) sz = 1;
    void* raw = std::malloc(sz + kAllocHeaderBytes);
    if (raw == nullptr) return nullptr;
    auto* header = reinterpret_cast<size_t*>(raw);
    header[0] = sz;
    if (user_data != nullptr) {
        static_cast<AllocationTracker*>(user_data)->recordDelta(static_cast<int64_t>(sz));
    }
    return reinterpret_cast<uint8_t*>(raw) + kAllocHeaderBytes;
}

void* trackedRealloc(void* ptr, size_t sz, void* user_data) {
    if (ptr == nullptr) {
        return trackedMalloc(sz, user_data);
    }
    if (sz == 0) {
        void* raw = reinterpret_cast<uint8_t*>(ptr) - kAllocHeaderBytes;
        const size_t old_sz = reinterpret_cast<size_t*>(raw)[0];
        std::free(raw);
        if (user_data != nullptr) {
            static_cast<AllocationTracker*>(user_data)->recordDelta(-static_cast<int64_t>(old_sz));
        }
        return nullptr;
    }
    void* old_raw = reinterpret_cast<uint8_t*>(ptr) - kAllocHeaderBytes;
    const size_t old_sz = reinterpret_cast<size_t*>(old_raw)[0];
    void* new_raw = std::realloc(old_raw, sz + kAllocHeaderBytes);
    if (new_raw == nullptr) {
        return nullptr;
    }
    reinterpret_cast<size_t*>(new_raw)[0] = sz;
    if (user_data != nullptr) {
        static_cast<AllocationTracker*>(user_data)->recordDelta(
            static_cast<int64_t>(sz) - static_cast<int64_t>(old_sz)
        );
    }
    return reinterpret_cast<uint8_t*>(new_raw) + kAllocHeaderBytes;
}

void trackedFree(void* ptr, void* user_data) {
    if (ptr == nullptr) return;
    void* raw = reinterpret_cast<uint8_t*>(ptr) - kAllocHeaderBytes;
    const size_t old_sz = reinterpret_cast<size_t*>(raw)[0];
    std::free(raw);
    if (user_data != nullptr) {
        static_cast<AllocationTracker*>(user_data)->recordDelta(-static_cast<int64_t>(old_sz));
    }
}

/**
 * Bounded 16 KB buffered reader over a read-only POSIX file descriptor.
 * Avoids per-header syscall overhead while strictly bounding memory usage.
 */
struct BufferedFdSource {
    int fd = -1;
    bool owns_fd = false;
    int64_t file_size = -1;
    int64_t logical_pos = 0;
    int64_t buf_file_offset = 0;
    size_t buf_valid = 0;
    uint8_t buffer[DxrAudioDecoder::kIoBufferBytes];

    void closeFd() noexcept {
        if (owns_fd && fd >= 0) {
            ::close(fd);
        }
        fd = -1;
        owns_fd = false;
        buf_valid = 0;
    }

    size_t read(void* out, size_t bytes_to_read) noexcept {
        if (fd < 0 || out == nullptr || bytes_to_read == 0) return 0;
        auto* dst = static_cast<uint8_t*>(out);
        size_t total_copied = 0;

        while (total_copied < bytes_to_read) {
            // Serve from bounded cache buffer when possible
            if (logical_pos >= buf_file_offset &&
                logical_pos < buf_file_offset + static_cast<int64_t>(buf_valid)) {
                const size_t cache_idx = static_cast<size_t>(logical_pos - buf_file_offset);
                const size_t avail = buf_valid - cache_idx;
                const size_t to_copy = std::min(avail, bytes_to_read - total_copied);
                std::memcpy(dst + total_copied, buffer + cache_idx, to_copy);
                logical_pos += static_cast<int64_t>(to_copy);
                total_copied += to_copy;
                continue;
            }

            // Refill bounded 16 KB buffer using pread (thread-safe & does not disturb shared fd cursor)
            buf_file_offset = logical_pos;
            buf_valid = 0;
            ssize_t n = 0;
            do {
                n = ::pread(fd, buffer, sizeof(buffer), static_cast<off_t>(logical_pos));
            } while (n < 0 && errno == EINTR);

            if (n <= 0) {
                break;  // EOF or read error
            }
            buf_valid = static_cast<size_t>(n);
        }
        return total_copied;
    }

    bool seek(int64_t offset, SeekOrigin origin) noexcept {
        if (fd < 0) return false;
        int64_t target = 0;
        switch (origin) {
            case SeekOrigin::SET:
                target = offset;
                break;
            case SeekOrigin::CUR:
                target = logical_pos + offset;
                break;
            case SeekOrigin::END:
                if (file_size < 0) {
                    const off_t end_off = ::lseek(fd, 0, SEEK_END);
                    if (end_off < 0) return false;
                    file_size = static_cast<int64_t>(end_off);
                }
                target = file_size + offset;
                break;
        }
        if (target < 0) return false;
        if (file_size >= 0 && target > file_size) {
            return false;
        }
        logical_pos = target;
        return true;
    }

    bool tell(int64_t* out_cursor) const noexcept {
        if (out_cursor == nullptr || fd < 0) return false;
        *out_cursor = logical_pos;
        return true;
    }
};

size_t fdReadTrampoline(void* user_data, void* out_buf, size_t bytes_to_read) {
    return static_cast<BufferedFdSource*>(user_data)->read(out_buf, bytes_to_read);
}

bool fdSeekTrampoline(void* user_data, int64_t offset, SeekOrigin origin) {
    return static_cast<BufferedFdSource*>(user_data)->seek(offset, origin);
}

bool fdTellTrampoline(void* user_data, int64_t* out_cursor) {
    return static_cast<BufferedFdSource*>(user_data)->tell(out_cursor);
}

void fdCloseTrampoline(void* user_data) {
    auto* src = static_cast<BufferedFdSource*>(user_data);
    if (src != nullptr) {
        src->closeFd();
        delete src;
    }
}

}  // namespace

struct DxrAudioDecoder::Impl {
    AudioCodecFormat format = AudioCodecFormat::UNKNOWN;
    bool open = false;
    bool seekable = false;
    int32_t sample_rate = 0;
    int32_t channels = 0;
    int32_t bits_per_sample = 16;
    int64_t total_pcm_frames = 0;
    int64_t current_pcm_frame = 0;
    std::string last_error;

    AllocationTracker alloc_tracker;

    ByteReadCallback on_read = nullptr;
    ByteSeekCallback on_seek = nullptr;
    ByteTellCallback on_tell = nullptr;
    ByteCloseCallback on_close = nullptr;
    void* user_data = nullptr;

    // Codec handles
    bool mp3_initialized = false;
    drmp3 mp3{};
    drflac* flac = nullptr;

    static size_t mp3OnRead(void* pUserData, void* pBufferOut, size_t bytesToRead) {
        auto* self = static_cast<Impl*>(pUserData);
        if (self == nullptr || self->on_read == nullptr) return 0;
        return self->on_read(self->user_data, pBufferOut, bytesToRead);
    }

    static drmp3_bool32 mp3OnSeek(void* pUserData, int offset, drmp3_seek_origin origin) {
        auto* self = static_cast<Impl*>(pUserData);
        if (self == nullptr || self->on_seek == nullptr) return DRMP3_FALSE;
        SeekOrigin mapped = SeekOrigin::SET;
        if (origin == DRMP3_SEEK_CUR) mapped = SeekOrigin::CUR;
        else if (origin == DRMP3_SEEK_END) mapped = SeekOrigin::END;
        return self->on_seek(self->user_data, static_cast<int64_t>(offset), mapped) ? DRMP3_TRUE : DRMP3_FALSE;
    }

    static drmp3_bool32 mp3OnTell(void* pUserData, drmp3_int64* pCursor) {
        auto* self = static_cast<Impl*>(pUserData);
        if (self == nullptr || self->on_tell == nullptr || pCursor == nullptr) return DRMP3_FALSE;
        int64_t pos = 0;
        if (!self->on_tell(self->user_data, &pos)) return DRMP3_FALSE;
        *pCursor = static_cast<drmp3_int64>(pos);
        return DRMP3_TRUE;
    }

    static size_t flacOnRead(void* pUserData, void* pBufferOut, size_t bytesToRead) {
        auto* self = static_cast<Impl*>(pUserData);
        if (self == nullptr || self->on_read == nullptr) return 0;
        return self->on_read(self->user_data, pBufferOut, bytesToRead);
    }

    static drflac_bool32 flacOnSeek(void* pUserData, int offset, drflac_seek_origin origin) {
        auto* self = static_cast<Impl*>(pUserData);
        if (self == nullptr || self->on_seek == nullptr) return DRFLAC_FALSE;
        SeekOrigin mapped = SeekOrigin::SET;
        if (origin == DRFLAC_SEEK_CUR) mapped = SeekOrigin::CUR;
        else if (origin == DRFLAC_SEEK_END) mapped = SeekOrigin::END;
        return self->on_seek(self->user_data, static_cast<int64_t>(offset), mapped) ? DRFLAC_TRUE : DRFLAC_FALSE;
    }

    static drflac_bool32 flacOnTell(void* pUserData, drflac_int64* pCursor) {
        auto* self = static_cast<Impl*>(pUserData);
        if (self == nullptr || self->on_tell == nullptr || pCursor == nullptr) return DRFLAC_FALSE;
        int64_t pos = 0;
        if (!self->on_tell(self->user_data, &pos)) return DRFLAC_FALSE;
        *pCursor = static_cast<drflac_int64>(pos);
        return DRFLAC_TRUE;
    }

    void closeInternal() {
        if (mp3_initialized) {
            drmp3_uninit(&mp3);
            mp3_initialized = false;
        }
        if (flac != nullptr) {
            drflac_close(flac);
            flac = nullptr;
        }
        if (on_close != nullptr && user_data != nullptr) {
            on_close(user_data);
        }
        on_read = nullptr;
        on_seek = nullptr;
        on_tell = nullptr;
        on_close = nullptr;
        user_data = nullptr;
        open = false;
        seekable = false;
        format = AudioCodecFormat::UNKNOWN;
        sample_rate = 0;
        channels = 0;
        bits_per_sample = 0;
        total_pcm_frames = 0;
        current_pcm_frame = 0;
    }

    bool validateStreamParams(int32_t sr, int32_t ch, int32_t bps, const char* codec_name) {
        if (sr < kMinSupportedSampleRate || sr > kMaxSupportedSampleRate) {
            char msg[160];
            std::snprintf(
                msg,
                sizeof(msg),
                "Unsupported %s sample rate (%d Hz). Supported range: 8 kHz - 192 kHz.",
                codec_name,
                sr
            );
            last_error = msg;
            return false;
        }
        if (ch < 1 || ch > kMaxSupportedChannels) {
            char msg[160];
            std::snprintf(
                msg,
                sizeof(msg),
                "Unsupported %s channel count (%d channels). Mono and stereo are supported.",
                codec_name,
                ch
            );
            last_error = msg;
            return false;
        }
        if (bps <= 0 || bps > 32) {
            char msg[160];
            std::snprintf(msg, sizeof(msg), "Unsupported %s bit depth (%d-bit).", codec_name, bps);
            last_error = msg;
            return false;
        }
        return true;
    }
};

DxrAudioDecoder::DxrAudioDecoder() : impl_(new (std::nothrow) Impl()) {}

DxrAudioDecoder::~DxrAudioDecoder() {
    close();
    delete impl_;
    impl_ = nullptr;
}

bool DxrAudioDecoder::openFromFd(
    int fd,
    AudioCodecFormat format,
    int64_t file_size_bytes,
    bool take_ownership
) {
    close();
    if (impl_ == nullptr) return false;
    if (fd < 0) {
        impl_->last_error = "Invalid file descriptor.";
        return false;
    }

    int64_t resolved_size = file_size_bytes;
    if (resolved_size < 0) {
        const off_t end_off = ::lseek(fd, 0, SEEK_END);
        if (end_off >= 0) {
            resolved_size = static_cast<int64_t>(end_off);
            ::lseek(fd, 0, SEEK_SET);
        }
    }
    if (resolved_size == 0) {
        if (take_ownership) ::close(fd);
        impl_->last_error = "Audio file is empty (0 bytes).";
        return false;
    }

    auto* src = new (std::nothrow) BufferedFdSource();
    if (src == nullptr) {
        if (take_ownership) ::close(fd);
        impl_->last_error = "Out of memory allocating buffered file reader.";
        return false;
    }
    src->fd = fd;
    src->owns_fd = take_ownership;
    src->file_size = resolved_size;

    return openFromCallbacks(
        format,
        &fdReadTrampoline,
        &fdSeekTrampoline,
        &fdTellTrampoline,
        &fdCloseTrampoline,
        src,
        true
    );
}

bool DxrAudioDecoder::openFromFilePath(const char* path, AudioCodecFormat format) {
    close();
    if (impl_ == nullptr) return false;
    if (path == nullptr || path[0] == '\0') {
        impl_->last_error = "Audio file path is empty.";
        return false;
    }
    const int fd = ::open(path, O_RDONLY);
    if (fd < 0) {
        impl_->last_error = "Unable to open audio file for read-only decoding.";
        return false;
    }
    return openFromFd(fd, format, -1, true);
}

bool DxrAudioDecoder::openFromCallbacks(
    AudioCodecFormat format,
    ByteReadCallback on_read,
    ByteSeekCallback on_seek,
    ByteTellCallback on_tell,
    ByteCloseCallback on_close,
    void* user_data,
    bool seekable
) {
    close();
    if (impl_ == nullptr) return false;

    impl_->last_error.clear();
    impl_->alloc_tracker.current_bytes.store(0, std::memory_order_relaxed);
    impl_->alloc_tracker.peak_bytes.store(0, std::memory_order_relaxed);

    if (on_read == nullptr) {
        if (on_close != nullptr && user_data != nullptr) on_close(user_data);
        impl_->last_error = "Missing read callback for streaming audio decoder.";
        return false;
    }

    impl_->on_read = on_read;
    impl_->on_seek = on_seek;
    impl_->on_tell = on_tell;
    impl_->on_close = on_close;
    impl_->user_data = user_data;
    impl_->seekable = seekable && (on_seek != nullptr);

    if (format == AudioCodecFormat::MP3) {
        drmp3_allocation_callbacks alloc_cb{};
        alloc_cb.pUserData = &impl_->alloc_tracker;
        alloc_cb.onMalloc = &trackedMalloc;
        alloc_cb.onRealloc = &trackedRealloc;
        alloc_cb.onFree = &trackedFree;

        const drmp3_bool32 ok = drmp3_init(
            &impl_->mp3,
            &Impl::mp3OnRead,
            (on_seek != nullptr) ? &Impl::mp3OnSeek : nullptr,
            (on_tell != nullptr) ? &Impl::mp3OnTell : nullptr,
            nullptr,
            impl_,
            &alloc_cb
        );
        if (!ok) {
            impl_->closeInternal();
            impl_->last_error = "Invalid or corrupted MP3 stream (failed to locate valid MPEG Layer III audio frames).";
            return false;
        }
        impl_->mp3_initialized = true;

        const int32_t sr = static_cast<int32_t>(impl_->mp3.sampleRate);
        const int32_t ch = static_cast<int32_t>(impl_->mp3.channels);
        if (!impl_->validateStreamParams(sr, ch, 16, "MP3")) {
            impl_->closeInternal();
            return false;
        }

        int64_t total_frames = 0;
        if (impl_->seekable) {
            total_frames = static_cast<int64_t>(drmp3_get_pcm_frame_count(&impl_->mp3));
            if (total_frames <= 0) {
                impl_->closeInternal();
                impl_->last_error = "MP3 file contains no decodable audio frames or is corrupted.";
                return false;
            }
            // Ensure cursor sits cleanly at frame 0 after header frame scan
            drmp3_seek_to_pcm_frame(&impl_->mp3, 0);
        }

        impl_->format = AudioCodecFormat::MP3;
        impl_->sample_rate = sr;
        impl_->channels = ch;
        impl_->bits_per_sample = 16;
        impl_->total_pcm_frames = total_frames;
        impl_->current_pcm_frame = 0;
        impl_->open = true;
        return true;
    }

    if (format == AudioCodecFormat::FLAC) {
        drflac_allocation_callbacks alloc_cb{};
        alloc_cb.pUserData = &impl_->alloc_tracker;
        alloc_cb.onMalloc = &trackedMalloc;
        alloc_cb.onRealloc = &trackedRealloc;
        alloc_cb.onFree = &trackedFree;

        drflac* flac = drflac_open(
            &Impl::flacOnRead,
            (on_seek != nullptr) ? &Impl::flacOnSeek : nullptr,
            (on_tell != nullptr) ? &Impl::flacOnTell : nullptr,
            impl_,
            &alloc_cb
        );
        if (flac == nullptr) {
            impl_->closeInternal();
            impl_->last_error = "Invalid or corrupted FLAC stream (missing fLaC marker or damaged STREAMINFO metadata).";
            return false;
        }
        impl_->flac = flac;

        const int32_t sr = static_cast<int32_t>(flac->sampleRate);
        const int32_t ch = static_cast<int32_t>(flac->channels);
        const int32_t bps = static_cast<int32_t>(flac->bitsPerSample);
        if (!impl_->validateStreamParams(sr, ch, bps, "FLAC")) {
            impl_->closeInternal();
            return false;
        }

        impl_->format = AudioCodecFormat::FLAC;
        impl_->sample_rate = sr;
        impl_->channels = ch;
        impl_->bits_per_sample = bps;
        impl_->total_pcm_frames = static_cast<int64_t>(flac->totalPCMFrameCount);
        impl_->current_pcm_frame = 0;
        impl_->open = true;
        return true;
    }

    impl_->closeInternal();
    impl_->last_error = "Unsupported native decoder format (expected MP3 or FLAC).";
    return false;
}

int64_t DxrAudioDecoder::readInterleavedFloat(float* out_interleaved, int64_t max_frames) {
    if (impl_ == nullptr || !impl_->open || out_interleaved == nullptr || max_frames <= 0) {
        return 0;
    }
    int64_t frames_read = 0;
    if (impl_->format == AudioCodecFormat::MP3 && impl_->mp3_initialized) {
        frames_read = static_cast<int64_t>(
            drmp3_read_pcm_frames_f32(&impl_->mp3, static_cast<drmp3_uint64>(max_frames), out_interleaved)
        );
    } else if (impl_->format == AudioCodecFormat::FLAC && impl_->flac != nullptr) {
        frames_read = static_cast<int64_t>(
            drflac_read_pcm_frames_f32(impl_->flac, static_cast<drflac_uint64>(max_frames), out_interleaved)
        );
    }
    if (frames_read > 0) {
        impl_->current_pcm_frame += frames_read;
    }
    return frames_read;
}

int64_t DxrAudioDecoder::readInterleavedPcm16(int16_t* out_interleaved, int64_t max_frames) {
    if (impl_ == nullptr || !impl_->open || out_interleaved == nullptr || max_frames <= 0) {
        return 0;
    }
    int64_t frames_read = 0;
    if (impl_->format == AudioCodecFormat::MP3 && impl_->mp3_initialized) {
        frames_read = static_cast<int64_t>(
            drmp3_read_pcm_frames_s16(&impl_->mp3, static_cast<drmp3_uint64>(max_frames), out_interleaved)
        );
    } else if (impl_->format == AudioCodecFormat::FLAC && impl_->flac != nullptr) {
        frames_read = static_cast<int64_t>(
            drflac_read_pcm_frames_s16(impl_->flac, static_cast<drflac_uint64>(max_frames), out_interleaved)
        );
    }
    if (frames_read > 0) {
        impl_->current_pcm_frame += frames_read;
    }
    return frames_read;
}

bool DxrAudioDecoder::seekToFrame(int64_t pcm_frame_index) {
    if (impl_ == nullptr || !impl_->open || !impl_->seekable) {
        return false;
    }
    int64_t target = std::max<int64_t>(0, pcm_frame_index);
    if (impl_->total_pcm_frames > 0 && target > impl_->total_pcm_frames) {
        target = impl_->total_pcm_frames;
    }

    bool ok = false;
    if (impl_->format == AudioCodecFormat::MP3 && impl_->mp3_initialized) {
        ok = drmp3_seek_to_pcm_frame(&impl_->mp3, static_cast<drmp3_uint64>(target)) == DRMP3_TRUE;
    } else if (impl_->format == AudioCodecFormat::FLAC && impl_->flac != nullptr) {
        ok = drflac_seek_to_pcm_frame(impl_->flac, static_cast<drflac_uint64>(target)) == DRFLAC_TRUE;
    }
    if (ok) {
        impl_->current_pcm_frame = target;
    }
    return ok;
}

void DxrAudioDecoder::close() {
    if (impl_ != nullptr) {
        impl_->closeInternal();
    }
}

bool DxrAudioDecoder::isOpen() const noexcept {
    return impl_ != nullptr && impl_->open;
}

int64_t DxrAudioDecoder::currentFrame() const noexcept {
    return impl_ != nullptr ? impl_->current_pcm_frame : 0;
}

DecodedAudioInfo DxrAudioDecoder::info() const noexcept {
    DecodedAudioInfo out{};
    if (impl_ == nullptr || !impl_->open) {
        return out;
    }
    out.format = impl_->format;
    out.sample_rate = impl_->sample_rate;
    out.channels = impl_->channels;
    out.bits_per_sample = impl_->bits_per_sample;
    out.total_pcm_frames = impl_->total_pcm_frames;
    out.duration_ms = (impl_->sample_rate > 0 && impl_->total_pcm_frames > 0)
        ? (impl_->total_pcm_frames * 1000LL) / static_cast<int64_t>(impl_->sample_rate)
        : 0;
    out.is_seekable = impl_->seekable ? 1 : 0;
    out.current_heap_bytes = impl_->alloc_tracker.current_bytes.load(std::memory_order_relaxed) +
        static_cast<int64_t>(sizeof(Impl));
    out.peak_heap_bytes = impl_->alloc_tracker.peak_bytes.load(std::memory_order_relaxed) +
        static_cast<int64_t>(sizeof(Impl));
    out.io_buffer_bytes = static_cast<int64_t>(kIoBufferBytes);
    return out;
}

const char* DxrAudioDecoder::lastError() const noexcept {
    return impl_ != nullptr ? impl_->last_error.c_str() : "Decoder uninitialized.";
}

}  // namespace autotune
}  // namespace dxr
