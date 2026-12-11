#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

namespace dxr::autotune {

/**
 * Independently authored iterative radix-2 Cooley-Tukey complex FFT.
 *
 * All lookup tables (bit-reversal indices and twiddle factors) are precomputed once in
 * configure() so forward() and inverse() perform ZERO heap allocations in real-time processing.
 */
class Radix2Fft {
public:
    Radix2Fft() = default;

    void configure(size_t fft_size);

    size_t size() const noexcept { return n_; }

    size_t memoryFootprintBytes() const noexcept;

    /**
     * In-place forward or inverse DFT on separate real/imag arrays of length size().
     * When inverse == true, applies 1/N normalization.
     */
    void transform(float* real, float* imag, bool inverse) const noexcept;

private:
    size_t n_ = 0;
    int32_t log2_n_ = 0;
    std::vector<size_t> bit_rev_;
    std::vector<float> cos_table_;
    std::vector<float> sin_table_;
};

}  // namespace dxr::autotune
