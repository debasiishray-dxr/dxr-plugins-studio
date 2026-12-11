#include "dxr_fft.h"

#include <cmath>
#include <utility>

namespace dxr::autotune {

namespace {
constexpr double kTwoPi = 6.283185307179586476925286766559;
}

void Radix2Fft::configure(size_t fft_size) {
    size_t n = 16;
    int32_t bits = 4;
    while (n < fft_size && n < (size_t(1) << 16)) {
        n <<= 1;
        ++bits;
    }

    n_ = n;
    log2_n_ = bits;
    bit_rev_.resize(n_);
    for (size_t i = 0; i < n_; ++i) {
        size_t x = i;
        size_t rev = 0;
        for (int32_t b = 0; b < log2_n_; ++b) {
            rev = (rev << 1) | (x & 1u);
            x >>= 1;
        }
        bit_rev_[i] = rev;
    }

    const size_t half = n_ >> 1;
    cos_table_.resize(half);
    sin_table_.resize(half);
    for (size_t k = 0; k < half; ++k) {
        const double angle = -kTwoPi * static_cast<double>(k) / static_cast<double>(n_);
        cos_table_[k] = static_cast<float>(std::cos(angle));
        sin_table_[k] = static_cast<float>(std::sin(angle));
    }
}

size_t Radix2Fft::memoryFootprintBytes() const noexcept {
    return sizeof(*this) +
           bit_rev_.capacity() * sizeof(size_t) +
           cos_table_.capacity() * sizeof(float) +
           sin_table_.capacity() * sizeof(float);
}

void Radix2Fft::transform(float* real, float* imag, bool inverse) const noexcept {
    if (n_ == 0 || real == nullptr || imag == nullptr) return;

    // Bit-reversal permutation
    for (size_t i = 0; i < n_; ++i) {
        const size_t j = bit_rev_[i];
        if (i < j) {
            std::swap(real[i], real[j]);
            std::swap(imag[i], imag[j]);
        }
    }

    // Iterative radix-2 butterflies
    const float sin_sign = inverse ? -1.0f : 1.0f;
    for (size_t len = 2; len <= n_; len <<= 1) {
        const size_t half = len >> 1;
        const size_t step = n_ / len;

        for (size_t start = 0; start < n_; start += len) {
            size_t tw_idx = 0;
            for (size_t k = 0; k < half; ++k) {
                const float wr = cos_table_[tw_idx];
                const float wi = sin_table_[tw_idx] * sin_sign;
                tw_idx += step;

                const size_t idx_even = start + k;
                const size_t idx_odd = idx_even + half;

                const float or_val = real[idx_odd];
                const float oi_val = imag[idx_odd];

                const float tr = wr * or_val - wi * oi_val;
                const float ti = wr * oi_val + wi * or_val;

                const float er = real[idx_even];
                const float ei = imag[idx_even];

                real[idx_even] = er + tr;
                imag[idx_even] = ei + ti;
                real[idx_odd] = er - tr;
                imag[idx_odd] = ei - ti;
            }
        }
    }

    if (inverse) {
        const float inv_n = 1.0f / static_cast<float>(n_);
        for (size_t i = 0; i < n_; ++i) {
            real[i] *= inv_n;
            imag[i] *= inv_n;
        }
    }
}

}  // namespace dxr::autotune
