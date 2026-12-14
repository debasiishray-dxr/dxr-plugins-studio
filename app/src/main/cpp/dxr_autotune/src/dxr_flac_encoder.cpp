#include "dxr_audio_encoder.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <new>
#include <string>
#include <vector>

namespace dxr {
namespace encoder {

namespace {

// -----------------------------------------------------------------------------
// Compact RFC 1321 MD5 for FLAC STREAMINFO PCM signature
// -----------------------------------------------------------------------------
class Md5Hasher {
public:
    Md5Hasher() { reset(); }

    void reset() noexcept {
        state_[0] = 0x67452301u;
        state_[1] = 0xefcdab89u;
        state_[2] = 0x98badcfeu;
        state_[3] = 0x10325476u;
        bit_count_ = 0;
        buf_len_ = 0;
    }

    void update(const uint8_t* data, size_t len) noexcept {
        if (len == 0) return;
        bit_count_ += static_cast<uint64_t>(len) * 8ULL;
        size_t i = 0;
        if (buf_len_ > 0) {
            while (i < len && buf_len_ < 64) {
                buffer_[buf_len_++] = data[i++];
            }
            if (buf_len_ == 64) {
                transform(buffer_);
                buf_len_ = 0;
            }
        }
        while (i + 64 <= len) {
            transform(data + i);
            i += 64;
        }
        while (i < len) {
            buffer_[buf_len_++] = data[i++];
        }
    }

    void finish(uint8_t out_digest[16]) noexcept {
        uint8_t pad[64];
        std::memset(pad, 0, sizeof(pad));
        pad[0] = 0x80;

        uint8_t len_bytes[8];
        for (int i = 0; i < 8; ++i) {
            len_bytes[i] = static_cast<uint8_t>((bit_count_ >> (i * 8)) & 0xFFu);
        }

        const size_t pad_len = (buf_len_ < 56) ? (56 - buf_len_) : (120 - buf_len_);
        update(pad, pad_len);
        // Append length without altering bit_count_ again
        for (size_t i = 0; i < 8; ++i) {
            buffer_[buf_len_++] = len_bytes[i];
        }
        if (buf_len_ == 64) {
            transform(buffer_);
            buf_len_ = 0;
        }

        for (int i = 0; i < 4; ++i) {
            out_digest[i * 4 + 0] = static_cast<uint8_t>(state_[i] & 0xFFu);
            out_digest[i * 4 + 1] = static_cast<uint8_t>((state_[i] >> 8) & 0xFFu);
            out_digest[i * 4 + 2] = static_cast<uint8_t>((state_[i] >> 16) & 0xFFu);
            out_digest[i * 4 + 3] = static_cast<uint8_t>((state_[i] >> 24) & 0xFFu);
        }
    }

private:
    static inline uint32_t rotl(uint32_t x, uint32_t n) noexcept {
        return (x << n) | (x >> (32u - n));
    }

    void transform(const uint8_t block[64]) noexcept {
        static constexpr uint32_t kShifts[64] = {
            7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
            5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
            4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
            6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21
        };
        static constexpr uint32_t kTable[64] = {
            0xd76aa478u, 0xe8c7b756u, 0x242070dbu, 0xc1bdceeeu,
            0xf57c0fafu, 0x4787c62au, 0xa8304613u, 0xfd469501u,
            0x698098d8u, 0x8b44f7afu, 0xffff5bb1u, 0x895cd7beu,
            0x6b901122u, 0xfd987193u, 0xa679438eu, 0x49b40821u,
            0xf61e2562u, 0xc040b340u, 0x265e5a51u, 0xe9b6c7aau,
            0xd62f105du, 0x02441453u, 0xd8a1e681u, 0xe7d3fbc8u,
            0x21e1cde6u, 0xc33707d6u, 0xf4d50d87u, 0x455a14edu,
            0xa9e3e905u, 0xfcefa3f8u, 0x676f02d9u, 0x8d2a4c8au,
            0xfffa3942u, 0x8771f681u, 0x6d9d6122u, 0xfde5380cu,
            0xa4beea44u, 0x4bdecfa9u, 0xf6bb4b60u, 0xbebfbc70u,
            0x289b7ec6u, 0xeaa127fau, 0xd4ef3085u, 0x04881d05u,
            0xd9d4d039u, 0xe6db99e5u, 0x1fa27cf8u, 0xc4ac5665u,
            0xf4292244u, 0x432aff97u, 0xab9423a7u, 0xfc93a039u,
            0x655b59c3u, 0x8f0ccc92u, 0xffeff47du, 0x85845dd1u,
            0x6fa87e4fu, 0xfe2ce6e0u, 0xa3014314u, 0x4e0811a1u,
            0xf7537e82u, 0xbd3af235u, 0x2ad7d2bbu, 0xeb86d391u
        };

        uint32_t m[16];
        for (int i = 0; i < 16; ++i) {
            m[i] = static_cast<uint32_t>(block[i * 4 + 0]) |
                   (static_cast<uint32_t>(block[i * 4 + 1]) << 8) |
                   (static_cast<uint32_t>(block[i * 4 + 2]) << 16) |
                   (static_cast<uint32_t>(block[i * 4 + 3]) << 24);
        }

        uint32_t a = state_[0];
        uint32_t b = state_[1];
        uint32_t c = state_[2];
        uint32_t d = state_[3];

        for (uint32_t i = 0; i < 64; ++i) {
            uint32_t f = 0;
            uint32_t g = 0;
            if (i < 16) {
                f = (b & c) | ((~b) & d);
                g = i;
            } else if (i < 32) {
                f = (d & b) | ((~d) & c);
                g = (5u * i + 1u) & 15u;
            } else if (i < 48) {
                f = b ^ c ^ d;
                g = (3u * i + 5u) & 15u;
            } else {
                f = c ^ (b | (~d));
                g = (7u * i) & 15u;
            }
            const uint32_t tmp = d;
            d = c;
            c = b;
            b = b + rotl(a + f + kTable[i] + m[g], kShifts[i]);
            a = tmp;
        }

        state_[0] += a;
        state_[1] += b;
        state_[2] += c;
        state_[3] += d;
    }

    uint32_t state_[4]{};
    uint64_t bit_count_ = 0;
    uint8_t buffer_[64]{};
    size_t buf_len_ = 0;
};

// -----------------------------------------------------------------------------
// RFC 9639 CRC-8 (poly 0x07) and CRC-16 (poly 0x8005)
// -----------------------------------------------------------------------------
uint8_t computeCrc8(const uint8_t* data, size_t len) noexcept {
    uint8_t crc = 0;
    for (size_t i = 0; i < len; ++i) {
        crc ^= data[i];
        for (int b = 0; b < 8; ++b) {
            if (crc & 0x80u) {
                crc = static_cast<uint8_t>((crc << 1) ^ 0x07u);
            } else {
                crc = static_cast<uint8_t>(crc << 1);
            }
        }
    }
    return crc;
}

uint16_t computeCrc16(const uint8_t* data, size_t len) noexcept {
    uint16_t crc = 0;
    for (size_t i = 0; i < len; ++i) {
        crc ^= static_cast<uint16_t>(data[i]) << 8;
        for (int b = 0; b < 8; ++b) {
            if (crc & 0x8000u) {
                crc = static_cast<uint16_t>((crc << 1) ^ 0x8005u);
            } else {
                crc = static_cast<uint16_t>(crc << 1);
            }
        }
    }
    return crc;
}

// -----------------------------------------------------------------------------
// MSB-first BitWriter backed by a reusable pre-allocated byte vector
// -----------------------------------------------------------------------------
class BitWriter {
public:
    explicit BitWriter(std::vector<uint8_t>& out) : out_(out) {
        out_.clear();
    }

    void writeBits(uint64_t value, int count) {
        if (count <= 0) return;
        const uint64_t mask = (count == 64) ? ~0ULL : ((1ULL << count) - 1ULL);
        uint64_t v = value & mask;
        while (count > 0) {
            const int space = 8 - bit_pos_;
            if (count >= space) {
                const int shift = count - space;
                current_byte_ |= static_cast<uint8_t>((v >> shift) & ((1u << space) - 1u));
                out_.push_back(current_byte_);
                current_byte_ = 0;
                bit_pos_ = 0;
                count -= space;
            } else {
                const int shift = space - count;
                current_byte_ |= static_cast<uint8_t>((v & ((1ULL << count) - 1ULL)) << shift);
                bit_pos_ += count;
                count = 0;
            }
        }
    }

    void writeSignedBits(int64_t value, int count) {
        writeBits(static_cast<uint64_t>(value), count);
    }

    void writeUnary(uint64_t q) {
        while (q >= 32) {
            writeBits(0, 32);
            q -= 32;
        }
        if (q > 0) {
            writeBits(0, static_cast<int>(q));
        }
        writeBits(1, 1);
    }

    void writeUtf8Uint32(uint32_t v) {
        if (v <= 0x7Fu) {
            writeBits(v, 8);
        } else if (v <= 0x7FFu) {
            writeBits(0xC0u | (v >> 6), 8);
            writeBits(0x80u | (v & 0x3Fu), 8);
        } else if (v <= 0xFFFFu) {
            writeBits(0xE0u | (v >> 12), 8);
            writeBits(0x80u | ((v >> 6) & 0x3Fu), 8);
            writeBits(0x80u | (v & 0x3Fu), 8);
        } else if (v <= 0x1FFFFFu) {
            writeBits(0xF0u | (v >> 18), 8);
            writeBits(0x80u | ((v >> 12) & 0x3Fu), 8);
            writeBits(0x80u | ((v >> 6) & 0x3Fu), 8);
            writeBits(0x80u | (v & 0x3Fu), 8);
        } else if (v <= 0x3FFFFFFu) {
            writeBits(0xF8u | (v >> 24), 8);
            writeBits(0x80u | ((v >> 18) & 0x3Fu), 8);
            writeBits(0x80u | ((v >> 12) & 0x3Fu), 8);
            writeBits(0x80u | ((v >> 6) & 0x3Fu), 8);
            writeBits(0x80u | (v & 0x3Fu), 8);
        } else {
            writeBits(0xFCu | (v >> 30), 8);
            writeBits(0x80u | ((v >> 24) & 0x3Fu), 8);
            writeBits(0x80u | ((v >> 18) & 0x3Fu), 8);
            writeBits(0x80u | ((v >> 12) & 0x3Fu), 8);
            writeBits(0x80u | ((v >> 6) & 0x3Fu), 8);
            writeBits(0x80u | (v & 0x3Fu), 8);
        }
    }

    void alignToByte() {
        if (bit_pos_ > 0) {
            out_.push_back(current_byte_);
            current_byte_ = 0;
            bit_pos_ = 0;
        }
    }

    size_t byteSize() const noexcept { return out_.size(); }
    const uint8_t* data() const noexcept { return out_.data(); }

private:
    std::vector<uint8_t>& out_;
    uint8_t current_byte_ = 0;
    int bit_pos_ = 0;
};

inline uint64_t zigzagEncode(int64_t v) noexcept {
    return (v >= 0) ? (static_cast<uint64_t>(v) << 1)
                    : ((static_cast<uint64_t>(-v) << 1) - 1ULL);
}

inline int32_t quantizeFloatToSignedInt(float sample, int bits_per_sample) noexcept {
    if (!std::isfinite(sample)) return 0;
    const double clamped = std::max(-1.0, std::min(1.0, static_cast<double>(sample)));
    if (bits_per_sample == 24) {
        constexpr double kMaxPos = 8388607.0;
        constexpr double kMinNeg = -8388608.0;
        double scaled = std::llround(clamped * kMaxPos);
        if (scaled > kMaxPos) scaled = kMaxPos;
        if (scaled < kMinNeg) scaled = kMinNeg;
        return static_cast<int32_t>(scaled);
    } else {
        constexpr double kMaxPos = 32767.0;
        constexpr double kMinNeg = -32768.0;
        double scaled = std::llround(clamped * kMaxPos);
        if (scaled > kMaxPos) scaled = kMaxPos;
        if (scaled < kMinNeg) scaled = kMinNeg;
        return static_cast<int32_t>(scaled);
    }
}

uint8_t flacSampleRateCode(int32_t sr) noexcept {
    switch (sr) {
        case 88200: return 1;
        case 176400: return 2;
        case 192000: return 3;
        case 8000: return 4;
        case 16000: return 5;
        case 22050: return 6;
        case 24000: return 7;
        case 32000: return 8;
        case 44100: return 9;
        case 48000: return 10;
        case 96000: return 11;
        default: return 0;  // Get from STREAMINFO
    }
}

uint8_t flacBitDepthCode(int32_t bps) noexcept {
    switch (bps) {
        case 8: return 1;
        case 12: return 2;
        case 16: return 4;
        case 20: return 5;
        case 24: return 6;
        default: return 0;
    }
}

void buildStreamInfoBlock(
    uint8_t out_block[38],
    int32_t min_block_size,
    int32_t max_block_size,
    uint32_t min_frame_size,
    uint32_t max_frame_size,
    int32_t sample_rate,
    int32_t channels,
    int32_t bits_per_sample,
    uint64_t total_samples,
    const uint8_t md5[16]
) noexcept {
    // Metadata block header: last_block=1 (0x80), type=0 (STREAMINFO), length=34
    out_block[0] = 0x80u;
    out_block[1] = 0x00u;
    out_block[2] = 0x00u;
    out_block[3] = 34u;

    uint8_t* p = out_block + 4;
    p[0] = static_cast<uint8_t>((min_block_size >> 8) & 0xFF);
    p[1] = static_cast<uint8_t>(min_block_size & 0xFF);
    p[2] = static_cast<uint8_t>((max_block_size >> 8) & 0xFF);
    p[3] = static_cast<uint8_t>(max_block_size & 0xFF);

    p[4] = static_cast<uint8_t>((min_frame_size >> 16) & 0xFFu);
    p[5] = static_cast<uint8_t>((min_frame_size >> 8) & 0xFFu);
    p[6] = static_cast<uint8_t>(min_frame_size & 0xFFu);

    p[7] = static_cast<uint8_t>((max_frame_size >> 16) & 0xFFu);
    p[8] = static_cast<uint8_t>((max_frame_size >> 8) & 0xFFu);
    p[9] = static_cast<uint8_t>(max_frame_size & 0xFFu);

    const uint64_t sr = static_cast<uint64_t>(sample_rate) & 0xFFFFFULL;
    const uint64_t ch = static_cast<uint64_t>(channels - 1) & 0x7ULL;
    const uint64_t bps = static_cast<uint64_t>(bits_per_sample - 1) & 0x1FULL;
    const uint64_t ts = total_samples & 0xFFFFFFFFFULL;
    const uint64_t packed = (sr << 44) | (ch << 41) | (bps << 36) | ts;

    for (int i = 0; i < 8; ++i) {
        p[10 + i] = static_cast<uint8_t>((packed >> ((7 - i) * 8)) & 0xFFu);
    }
    std::memcpy(p + 18, md5, 16);
}

struct FixedSubframePlan {
    int order = 0;
    int partition_order = 0;
    int coding_method = 0;  // 0 = 4-bit Rice (0..14), 1 = 5-bit Rice (0..30)
    int rice_params[16]{};
    uint64_t estimated_bits = 0;
    bool valid = false;
};

int chooseBestRiceParam(
    const int64_t* residuals,
    int start,
    int count,
    int max_param,
    uint64_t& out_bits
) noexcept {
    if (count <= 0) {
        out_bits = 0;
        return 0;
    }
    uint64_t sum = 0;
    uint64_t max_u = 0;
    for (int i = 0; i < count; ++i) {
        const uint64_t u = zigzagEncode(residuals[start + i]);
        sum += u;
        if (u > max_u) max_u = u;
    }
    // Initial heuristic near log2(mean)
    uint64_t mean = sum / static_cast<uint64_t>(count);
    int guess = 0;
    while ((1ULL << guess) < mean && guess < max_param) {
        ++guess;
    }
    int lo = std::max(0, guess - 2);
    int hi = std::min(max_param, guess + 3);
    // Ensure unary quotient stays bounded (<= 4096) to prevent degenerate huge unary bit runs
    while (lo < max_param && (max_u >> lo) > 4096ULL) {
        ++lo;
    }
    if (hi < lo) hi = lo;

    int best_k = lo;
    uint64_t best_cost = ~0ULL;
    for (int k = lo; k <= hi; ++k) {
        uint64_t bits = 0;
        for (int i = 0; i < count; ++i) {
            const uint64_t u = zigzagEncode(residuals[start + i]);
            bits += (u >> k) + 1ULL + static_cast<uint64_t>(k);
        }
        if (bits < best_cost) {
            best_cost = bits;
            best_k = k;
        }
    }
    out_bits = best_cost;
    return best_k;
}

void computeFixedResiduals(
    const int32_t* samples,
    int n,
    int order,
    int64_t* residuals
) noexcept {
    for (int i = order; i < n; ++i) {
        const int64_t s0 = samples[i];
        int64_t pred = 0;
        switch (order) {
            case 0:
                pred = 0;
                break;
            case 1:
                pred = samples[i - 1];
                break;
            case 2:
                pred = 2LL * samples[i - 1] - samples[i - 2];
                break;
            case 3:
                pred = 3LL * samples[i - 1] - 3LL * samples[i - 2] + samples[i - 3];
                break;
            case 4:
                pred = 4LL * samples[i - 1] - 6LL * samples[i - 2] + 4LL * samples[i - 3] - samples[i - 4];
                break;
            default:
                pred = 0;
                break;
        }
        residuals[i] = s0 - pred;
    }
}

void encodeSubframe(
    BitWriter& bw,
    const int32_t* samples,
    int n,
    int bps,
    int64_t* residual_scratch
) {
    // 1. Check CONSTANT subframe
    bool all_equal = true;
    const int32_t first = samples[0];
    for (int i = 1; i < n; ++i) {
        if (samples[i] != first) {
            all_equal = false;
            break;
        }
    }
    if (all_equal) {
        // Subframe header: 0 (pad) | 000000 (CONSTANT) | 0 (no wasted bits)
        bw.writeBits(0, 8);
        bw.writeSignedBits(first, bps);
        return;
    }

    // 2. Evaluate FIXED orders 0..4 and pick the lowest bit cost vs VERBATIM
    const uint64_t verbatim_bits = 8ULL + static_cast<uint64_t>(n) * static_cast<uint64_t>(bps);
    FixedSubframePlan best_plan;
    best_plan.estimated_bits = verbatim_bits;
    best_plan.valid = false;

    const int max_order = std::min(4, n - 1);
    int best_part_order_limit = 0;
    while (best_part_order_limit < 4 &&
           (n % (1 << (best_part_order_limit + 1)) == 0) &&
           ((n >> (best_part_order_limit + 1)) > 4)) {
        ++best_part_order_limit;
    }

    for (int order = 0; order <= max_order; ++order) {
        computeFixedResiduals(samples, n, order, residual_scratch);

        // Determine if 4-bit Rice (method 0, max k=14) or 5-bit Rice (method 1, max k=30) is needed
        uint64_t max_u_all = 0;
        for (int i = order; i < n; ++i) {
            const uint64_t u = zigzagEncode(residual_scratch[i]);
            if (u > max_u_all) max_u_all = u;
        }
        const int coding_method = ((max_u_all >> 14) > 2048ULL) ? 1 : 0;
        const int max_rice_k = (coding_method == 0) ? 14 : 30;
        const int rice_param_bits = (coding_method == 0) ? 4 : 5;

        // Try partition order 0 and best_part_order_limit (fast & high compression)
        const int p_candidates[2] = {0, best_part_order_limit};
        const int num_p = (best_part_order_limit > 0) ? 2 : 1;

        for (int pi = 0; pi < num_p; ++pi) {
            const int p = p_candidates[pi];
            const int num_parts = 1 << p;
            const int part_samples = n >> p;
            if (part_samples <= order) continue;

            FixedSubframePlan cand;
            cand.order = order;
            cand.partition_order = p;
            cand.coding_method = coding_method;

            uint64_t total_bits = 8ULL + static_cast<uint64_t>(order) * static_cast<uint64_t>(bps) + 2ULL + 4ULL;
            int offset = order;
            for (int part = 0; part < num_parts; ++part) {
                const int cnt = (part == 0) ? (part_samples - order) : part_samples;
                uint64_t part_bits = 0;
                cand.rice_params[part] = chooseBestRiceParam(
                    residual_scratch, offset, cnt, max_rice_k, part_bits
                );
                total_bits += static_cast<uint64_t>(rice_param_bits) + part_bits;
                offset += cnt;
            }
            cand.estimated_bits = total_bits;
            cand.valid = true;
            if (total_bits < best_plan.estimated_bits) {
                best_plan = cand;
            }
        }
    }

    if (!best_plan.valid || best_plan.estimated_bits >= verbatim_bits) {
        // VERBATIM subframe: 0 (pad) | 000001 (VERBATIM) | 0 (no wasted)
        bw.writeBits(0, 1);
        bw.writeBits(1, 6);
        bw.writeBits(0, 1);
        for (int i = 0; i < n; ++i) {
            bw.writeSignedBits(samples[i], bps);
        }
        return;
    }

    // Emit chosen FIXED subframe
    computeFixedResiduals(samples, n, best_plan.order, residual_scratch);
    bw.writeBits(0, 1);
    bw.writeBits(static_cast<uint64_t>(8 + best_plan.order), 6);
    bw.writeBits(0, 1);
    for (int i = 0; i < best_plan.order; ++i) {
        bw.writeSignedBits(samples[i], bps);
    }
    bw.writeBits(static_cast<uint64_t>(best_plan.coding_method), 2);
    bw.writeBits(static_cast<uint64_t>(best_plan.partition_order), 4);

    const int num_parts = 1 << best_plan.partition_order;
    const int part_samples = n >> best_plan.partition_order;
    const int rice_param_bits = (best_plan.coding_method == 0) ? 4 : 5;
    int offset = best_plan.order;
    for (int part = 0; part < num_parts; ++part) {
        const int cnt = (part == 0) ? (part_samples - best_plan.order) : part_samples;
        const int k = best_plan.rice_params[part];
        bw.writeBits(static_cast<uint64_t>(k), rice_param_bits);
        const uint64_t mask = (k == 0) ? 0ULL : ((1ULL << k) - 1ULL);
        for (int i = 0; i < cnt; ++i) {
            const uint64_t u = zigzagEncode(residual_scratch[offset + i]);
            bw.writeUnary(u >> k);
            if (k > 0) {
                bw.writeBits(u & mask, k);
            }
        }
        offset += cnt;
    }
}

void encodeFrameIntoBuffer(
    std::vector<uint8_t>& out_buf,
    uint32_t frame_number,
    int32_t sample_rate,
    int32_t channels,
    int32_t bits_per_sample,
    int block_size,
    int channel_assignment,
    const int32_t* ch0,
    int ch0_bps,
    const int32_t* ch1,
    int ch1_bps,
    int64_t* residual_scratch
) {
    BitWriter bw(out_buf);

    // Frame header sync (14 bits: 0x3FFE), reserved (0), blocking_strategy (0 = fixed)
    bw.writeBits(0x3FFE, 14);
    bw.writeBits(0, 1);
    bw.writeBits(0, 1);

    // Block size code
    int bs_code = 0;
    if (block_size == 4096) {
        bs_code = 12;
    } else if (block_size <= 256) {
        bs_code = 6;
    } else {
        bs_code = 7;
    }
    bw.writeBits(static_cast<uint64_t>(bs_code), 4);
    bw.writeBits(flacSampleRateCode(sample_rate), 4);
    bw.writeBits(static_cast<uint64_t>(channel_assignment), 4);
    bw.writeBits(flacBitDepthCode(bits_per_sample), 3);
    bw.writeBits(0, 1);

    bw.writeUtf8Uint32(frame_number);
    if (bs_code == 6) {
        bw.writeBits(static_cast<uint64_t>(block_size - 1), 8);
    } else if (bs_code == 7) {
        bw.writeBits(static_cast<uint64_t>(block_size - 1), 16);
    }

    // Header CRC-8
    const uint8_t crc8 = computeCrc8(bw.data(), bw.byteSize());
    bw.writeBits(crc8, 8);

    // Subframes
    encodeSubframe(bw, ch0, block_size, ch0_bps, residual_scratch);
    if (channels == 2) {
        encodeSubframe(bw, ch1, block_size, ch1_bps, residual_scratch);
    }

    bw.alignToByte();
    const uint16_t crc16 = computeCrc16(bw.data(), bw.byteSize());
    bw.writeBits(crc16, 16);
}

}  // namespace

struct DxrFlacEncoder::Impl {
    AudioEncoderConfig config{};
    ByteWriteCallback on_write = nullptr;
    ByteSeekWriteCallback on_patch = nullptr;
    void* user_data = nullptr;
    bool open = false;
    bool finished = false;
    std::string last_error;

    uint32_t frame_number = 0;
    int64_t frames_encoded = 0;
    int64_t bytes_written = 0;
    uint32_t min_frame_size = 0xFFFFFFu;
    uint32_t max_frame_size = 0;
    int64_t peak_heap_bytes = 0;

    Md5Hasher md5;

    // Fixed-size bounded buffers (allocated once in open())
    int32_t pending_frames = 0;
    std::vector<int32_t> left_buf;
    std::vector<int32_t> right_buf;
    std::vector<int32_t> mid_buf;
    std::vector<int32_t> side_buf;
    std::vector<int64_t> residual_scratch;
    std::vector<uint8_t> md5_pcm_buf;
    std::vector<uint8_t> frame_buf_indep;
    std::vector<uint8_t> frame_buf_ms;

    bool writeBytes(const uint8_t* data, size_t size) {
        if (!on_write || !on_write(user_data, data, size)) {
            last_error = "Failed writing FLAC encoded bytes to destination stream.";
            return false;
        }
        bytes_written += static_cast<int64_t>(size);
        return true;
    }

    bool flushBlock(int block_size) {
        if (block_size <= 0) return true;

        // Update MD5 with raw signed little-endian interleaved PCM samples
        const int bytes_per_sample = config.bits_per_sample / 8;
        const size_t pcm_bytes = static_cast<size_t>(block_size) *
                                 static_cast<size_t>(config.channels) *
                                 static_cast<size_t>(bytes_per_sample);
        uint8_t* dst = md5_pcm_buf.data();
        if (config.bits_per_sample == 16) {
            for (int i = 0; i < block_size; ++i) {
                const int32_t l = left_buf[i];
                *dst++ = static_cast<uint8_t>(l & 0xFF);
                *dst++ = static_cast<uint8_t>((l >> 8) & 0xFF);
                if (config.channels == 2) {
                    const int32_t r = right_buf[i];
                    *dst++ = static_cast<uint8_t>(r & 0xFF);
                    *dst++ = static_cast<uint8_t>((r >> 8) & 0xFF);
                }
            }
        } else {
            for (int i = 0; i < block_size; ++i) {
                const int32_t l = left_buf[i];
                *dst++ = static_cast<uint8_t>(l & 0xFF);
                *dst++ = static_cast<uint8_t>((l >> 8) & 0xFF);
                *dst++ = static_cast<uint8_t>((l >> 16) & 0xFF);
                if (config.channels == 2) {
                    const int32_t r = right_buf[i];
                    *dst++ = static_cast<uint8_t>(r & 0xFF);
                    *dst++ = static_cast<uint8_t>((r >> 8) & 0xFF);
                    *dst++ = static_cast<uint8_t>((r >> 16) & 0xFF);
                }
            }
        }
        md5.update(md5_pcm_buf.data(), pcm_bytes);

        const std::vector<uint8_t>* chosen = &frame_buf_indep;
        if (config.channels == 1) {
            encodeFrameIntoBuffer(
                frame_buf_indep,
                frame_number,
                config.sample_rate,
                1,
                config.bits_per_sample,
                block_size,
                0,
                left_buf.data(),
                config.bits_per_sample,
                nullptr,
                0,
                residual_scratch.data()
            );
        } else {
            // Evaluate Independent Stereo (0x1) vs Mid-Side Stereo (0xA)
            encodeFrameIntoBuffer(
                frame_buf_indep,
                frame_number,
                config.sample_rate,
                2,
                config.bits_per_sample,
                block_size,
                1,
                left_buf.data(),
                config.bits_per_sample,
                right_buf.data(),
                config.bits_per_sample,
                residual_scratch.data()
            );

            for (int i = 0; i < block_size; ++i) {
                const int32_t l = left_buf[i];
                const int32_t r = right_buf[i];
                const int32_t sum = l + r;
                // Floor division by 2 (exact arithmetic right shift)
                mid_buf[i] = (sum >= 0) ? (sum >> 1) : ((sum - 1) / 2);
                side_buf[i] = l - r;
            }
            encodeFrameIntoBuffer(
                frame_buf_ms,
                frame_number,
                config.sample_rate,
                2,
                config.bits_per_sample,
                block_size,
                10,  // Mid-Side
                mid_buf.data(),
                config.bits_per_sample,
                side_buf.data(),
                config.bits_per_sample + 1,
                residual_scratch.data()
            );
            if (frame_buf_ms.size() < frame_buf_indep.size()) {
                chosen = &frame_buf_ms;
            }
        }

        const uint32_t fsz = static_cast<uint32_t>(chosen->size());
        if (fsz < min_frame_size) min_frame_size = fsz;
        if (fsz > max_frame_size) max_frame_size = fsz;

        if (!writeBytes(chosen->data(), chosen->size())) {
            return false;
        }
        frame_number++;
        frames_encoded += block_size;
        return true;
    }
};

DxrFlacEncoder::DxrFlacEncoder() : impl_(new (std::nothrow) Impl()) {}

DxrFlacEncoder::~DxrFlacEncoder() {
    close();
    delete impl_;
    impl_ = nullptr;
}

bool DxrFlacEncoder::open(
    const AudioEncoderConfig& config,
    ByteWriteCallback on_write,
    ByteSeekWriteCallback on_patch,
    void* user_data
) {
    if (!impl_) return false;
    close();

    if (!on_write) {
        impl_->last_error = "FLAC output write callback is null.";
        return false;
    }
    if (config.sample_rate < 8000 || config.sample_rate > 192000) {
        impl_->last_error = "Unsupported FLAC sample rate.";
        return false;
    }
    if (config.channels != 1 && config.channels != 2) {
        impl_->last_error = "FLAC encoder supports mono (1) or stereo (2) channels.";
        return false;
    }
    if (config.bits_per_sample != 16 && config.bits_per_sample != 24) {
        impl_->last_error = "FLAC encoder supports 16-bit or 24-bit PCM.";
        return false;
    }

    impl_->config = config;
    impl_->on_write = on_write;
    impl_->on_patch = on_patch;
    impl_->user_data = user_data;
    impl_->frame_number = 0;
    impl_->frames_encoded = 0;
    impl_->bytes_written = 0;
    impl_->min_frame_size = 0xFFFFFFu;
    impl_->max_frame_size = 0;
    impl_->pending_frames = 0;
    impl_->finished = false;
    impl_->last_error.clear();
    impl_->md5.reset();

    const size_t bs = static_cast<size_t>(kDefaultBlockSize);
    impl_->left_buf.assign(bs, 0);
    impl_->right_buf.assign(config.channels == 2 ? bs : 0, 0);
    impl_->mid_buf.assign(config.channels == 2 ? bs : 0, 0);
    impl_->side_buf.assign(config.channels == 2 ? bs : 0, 0);
    impl_->residual_scratch.assign(bs, 0);
    impl_->md5_pcm_buf.assign(bs * static_cast<size_t>(config.channels) * static_cast<size_t>(config.bits_per_sample / 8), 0);
    impl_->frame_buf_indep.reserve(bs * 8 + 128);
    impl_->frame_buf_ms.reserve(config.channels == 2 ? (bs * 8 + 128) : 0);

    impl_->peak_heap_bytes = static_cast<int64_t>(
        impl_->left_buf.capacity() * sizeof(int32_t) +
        impl_->right_buf.capacity() * sizeof(int32_t) +
        impl_->mid_buf.capacity() * sizeof(int32_t) +
        impl_->side_buf.capacity() * sizeof(int32_t) +
        impl_->residual_scratch.capacity() * sizeof(int64_t) +
        impl_->md5_pcm_buf.capacity() +
        impl_->frame_buf_indep.capacity() +
        impl_->frame_buf_ms.capacity()
    );

    // Emit "fLaC" magic + initial STREAMINFO metadata block
    const uint8_t magic[4] = {'f', 'L', 'a', 'C'};
    if (!impl_->writeBytes(magic, 4)) {
        return false;
    }

    uint8_t zero_md5[16];
    std::memset(zero_md5, 0, sizeof(zero_md5));
    uint8_t stream_info[38];
    buildStreamInfoBlock(
        stream_info,
        kDefaultBlockSize,
        kDefaultBlockSize,
        0,
        0,
        config.sample_rate,
        config.channels,
        config.bits_per_sample,
        config.expected_total_frames > 0 ? static_cast<uint64_t>(config.expected_total_frames) : 0ULL,
        zero_md5
    );
    if (!impl_->writeBytes(stream_info, sizeof(stream_info))) {
        return false;
    }

    impl_->open = true;
    return true;
}

bool DxrFlacEncoder::encodeInterleavedFloat(const float* interleaved_pcm, int32_t frame_count) {
    if (!impl_ || !impl_->open || impl_->finished) return false;
    if (frame_count <= 0) return true;
    if (!interleaved_pcm) {
        impl_->last_error = "Null PCM input buffer.";
        return false;
    }

    const int ch = impl_->config.channels;
    const int bps = impl_->config.bits_per_sample;
    int32_t idx = 0;

    while (idx < frame_count) {
        const int32_t space = kDefaultBlockSize - impl_->pending_frames;
        const int32_t take = std::min(space, frame_count - idx);
        for (int32_t i = 0; i < take; ++i) {
            const int32_t dst_i = impl_->pending_frames + i;
            if (ch == 1) {
                impl_->left_buf[dst_i] = quantizeFloatToSignedInt(interleaved_pcm[idx + i], bps);
            } else {
                const size_t base = static_cast<size_t>(idx + i) * 2;
                impl_->left_buf[dst_i] = quantizeFloatToSignedInt(interleaved_pcm[base], bps);
                impl_->right_buf[dst_i] = quantizeFloatToSignedInt(interleaved_pcm[base + 1], bps);
            }
        }
        impl_->pending_frames += take;
        idx += take;

        if (impl_->pending_frames == kDefaultBlockSize) {
            if (!impl_->flushBlock(kDefaultBlockSize)) {
                return false;
            }
            impl_->pending_frames = 0;
        }
    }
    return true;
}

bool DxrFlacEncoder::finish() {
    if (!impl_ || !impl_->open) return false;
    if (impl_->finished) return true;

    if (impl_->pending_frames > 0) {
        if (!impl_->flushBlock(impl_->pending_frames)) {
            return false;
        }
        impl_->pending_frames = 0;
    }

    // Patch STREAMINFO at offset 4 with exact frame count, min/max frame size, and MD5 checksum
    if (impl_->on_patch != nullptr) {
        uint8_t md5_digest[16];
        impl_->md5.finish(md5_digest);
        uint8_t stream_info[38];
        const uint32_t min_fs = (impl_->min_frame_size == 0xFFFFFFu) ? 0u : impl_->min_frame_size;
        buildStreamInfoBlock(
            stream_info,
            kDefaultBlockSize,
            kDefaultBlockSize,
            min_fs,
            impl_->max_frame_size,
            impl_->config.sample_rate,
            impl_->config.channels,
            impl_->config.bits_per_sample,
            static_cast<uint64_t>(impl_->frames_encoded),
            md5_digest
        );
        if (!impl_->on_patch(impl_->user_data, 4, stream_info, sizeof(stream_info))) {
            impl_->last_error = "Failed finalizing FLAC STREAMINFO metadata block.";
            return false;
        }
    }

    impl_->finished = true;
    return true;
}

void DxrFlacEncoder::close() {
    if (!impl_) return;
    impl_->open = false;
    impl_->finished = false;
    impl_->pending_frames = 0;
    impl_->on_write = nullptr;
    impl_->on_patch = nullptr;
    impl_->user_data = nullptr;
}

bool DxrFlacEncoder::isOpen() const noexcept {
    return impl_ != nullptr && impl_->open;
}

AudioEncoderStats DxrFlacEncoder::stats() const noexcept {
    AudioEncoderStats s;
    if (!impl_) return s;
    s.frames_encoded = impl_->frames_encoded;
    s.bytes_written = impl_->bytes_written;
    s.peak_heap_bytes = impl_->peak_heap_bytes;
    s.encoder_delay_frames = 0;
    s.encoder_padding_frames = 0;
    return s;
}

const char* DxrFlacEncoder::lastError() const noexcept {
    return (impl_ && !impl_->last_error.empty()) ? impl_->last_error.c_str() : "";
}

}  // namespace encoder
}  // namespace dxr
