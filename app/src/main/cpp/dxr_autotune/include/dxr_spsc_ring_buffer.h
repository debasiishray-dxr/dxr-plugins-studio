#pragma once

#include <algorithm>
#include <atomic>
#include <cstddef>
#include <cstring>
#include <vector>

namespace dxr::autotune {

/**
 * Bounded, lock-free Single-Producer Single-Consumer (SPSC) ring buffer for real-time-safe
 * PCM sample transfer between an audio capture/render thread and a pitch-analysis worker.
 *
 * Properties:
 * - Zero heap allocations after construction/configure.
 * - Wait-free reads/writes using C++17 std::atomic acquire/release semantics.
 * - Power-of-two capacity for branchless wrap masking.
 * - Never blocks the producer: if full, drops oldest/excess frames deterministically and increments
 *   an atomic overrun counter.
 */
class SpscFloatRingBuffer {
public:
    explicit SpscFloatRingBuffer(size_t requested_capacity = 16384) {
        configure(requested_capacity);
    }

    void configure(size_t requested_capacity) {
        size_t cap = 256;
        while (cap < requested_capacity && cap < (size_t(1) << 20)) {
            cap <<= 1;
        }
        capacity_ = cap;
        mask_ = cap - 1;
        storage_.assign(cap, 0.0f);
        reset();
    }

    void reset() noexcept {
        read_index_.store(0, std::memory_order_relaxed);
        write_index_.store(0, std::memory_order_relaxed);
        dropped_samples_.store(0, std::memory_order_relaxed);
    }

    size_t capacity() const noexcept { return capacity_; }

    size_t memoryFootprintBytes() const noexcept {
        return sizeof(*this) + storage_.capacity() * sizeof(float);
    }

    size_t availableRead() const noexcept {
        const size_t w = write_index_.load(std::memory_order_acquire);
        const size_t r = read_index_.load(std::memory_order_relaxed);
        return w - r;
    }

    size_t availableWrite() const noexcept {
        const size_t w = write_index_.load(std::memory_order_relaxed);
        const size_t r = read_index_.load(std::memory_order_acquire);
        return capacity_ - (w - r);
    }

    uint64_t droppedSamples() const noexcept {
        return dropped_samples_.load(std::memory_order_relaxed);
    }

    /**
     * Producer-only write. Returns number of samples actually written (never blocks).
     */
    size_t write(const float* data, size_t count) noexcept {
        if (data == nullptr || count == 0 || capacity_ == 0) return 0;

        const size_t w = write_index_.load(std::memory_order_relaxed);
        const size_t r = read_index_.load(std::memory_order_acquire);
        const size_t free_space = capacity_ - (w - r);
        const size_t to_write = std::min(count, free_space);

        if (to_write < count) {
            dropped_samples_.fetch_add(static_cast<uint64_t>(count - to_write), std::memory_order_relaxed);
        }
        if (to_write == 0) return 0;

        const size_t start = w & mask_;
        const size_t first_chunk = std::min(to_write, capacity_ - start);
        std::memcpy(&storage_[start], data, first_chunk * sizeof(float));

        const size_t second_chunk = to_write - first_chunk;
        if (second_chunk > 0) {
            std::memcpy(&storage_[0], data + first_chunk, second_chunk * sizeof(float));
        }

        write_index_.store(w + to_write, std::memory_order_release);
        return to_write;
    }

    /**
     * Consumer-only read. Returns number of samples read (never blocks).
     */
    size_t read(float* out, size_t max_count) noexcept {
        if (out == nullptr || max_count == 0 || capacity_ == 0) return 0;

        const size_t r = read_index_.load(std::memory_order_relaxed);
        const size_t w = write_index_.load(std::memory_order_acquire);
        const size_t avail = w - r;
        const size_t to_read = std::min(max_count, avail);
        if (to_read == 0) return 0;

        const size_t start = r & mask_;
        const size_t first_chunk = std::min(to_read, capacity_ - start);
        std::memcpy(out, &storage_[start], first_chunk * sizeof(float));

        const size_t second_chunk = to_read - first_chunk;
        if (second_chunk > 0) {
            std::memcpy(out + first_chunk, &storage_[0], second_chunk * sizeof(float));
        }

        read_index_.store(r + to_read, std::memory_order_release);
        return to_read;
    }

private:
    std::vector<float> storage_;
    size_t capacity_ = 0;
    size_t mask_ = 0;
    alignas(64) std::atomic<size_t> read_index_{0};
    alignas(64) std::atomic<size_t> write_index_{0};
    std::atomic<uint64_t> dropped_samples_{0};
};

}  // namespace dxr::autotune
