#include "dxr_audio_encoder.h"
#include "dxr_mp3_tables.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <new>
#include <string>

namespace dxr {
namespace encoder {

namespace {

constexpr double kPi = 3.14159265358979323846;
constexpr int32_t kMaxChannels = 2;
constexpr int32_t kSubbands = 32;
constexpr int32_t kGranuleSamples = 576;
constexpr int32_t kFrameSamples = 1152;
constexpr int32_t kMaxFrameBytes = 1536;
constexpr int32_t kMaxQuantValue = 8191;
// Empirically matched ISO PQMF analysis (241) + MDCT overlap (288) = 529 -> +48 samples margin = 576
// Note: dr_mp3 adds 529 decoder delay to stored_delay and subtracts 529 from stored_padding.
constexpr int32_t kAnalysisDelayFrames = 528;
constexpr int32_t kDecoderDelayFrames = 529;

struct BitWriter {
    uint8_t* data = nullptr;
    size_t capacity_bytes = 0;
    size_t bit_pos = 0;

    void reset(uint8_t* dst, size_t cap) noexcept {
        data = dst;
        capacity_bytes = cap;
        bit_pos = 0;
        std::memset(dst, 0, cap);
    }

    void putBits(uint32_t value, int32_t num_bits) noexcept {
        if (num_bits <= 0) return;
        for (int32_t i = num_bits - 1; i >= 0; --i) {
            const size_t byte_idx = bit_pos >> 3;
            const int32_t bit_in_byte = 7 - static_cast<int32_t>(bit_pos & 7u);
            if (byte_idx < capacity_bytes) {
                if ((value >> i) & 1u) {
                    data[byte_idx] |= static_cast<uint8_t>(1u << bit_in_byte);
                }
            }
            ++bit_pos;
        }
    }
};

struct GranuleSideInfo {
    int32_t part2_3_length = 0;
    int32_t big_values = 0;
    int32_t global_gain = 210;
    int32_t table_select[3] = {0, 0, 0};
    int32_t region0_count = 0;
    int32_t region1_count = 0;
    int32_t count1_table_select = 0;
    int32_t region0_end = 0;
    int32_t region1_end = 0;
};

int32_t bitrateToMpeg1Index(int32_t bitrate_kbps) noexcept {
    switch (bitrate_kbps) {
        case 128: return 9;
        case 160: return 10;
        case 192: return 11;
        case 224: return 12;
        case 256: return 13;
        case 320: return 14;
        default: return -1;
    }
}

int32_t sampleRateToMpeg1Index(int32_t sample_rate) noexcept {
    switch (sample_rate) {
        case 44100: return 0;
        case 48000: return 1;
        case 32000: return 2;
        default: return -1;
    }
}

inline const uint32_t* huffmanTablePtr(int32_t table_id, int32_t& out_dim) noexcept {
    switch (table_id) {
        case 1: out_dim = 2; return mp3_tables::kHuffTab1;
        case 2: out_dim = 3; return mp3_tables::kHuffTab2;
        case 5: out_dim = 4; return mp3_tables::kHuffTab5;
        case 7: out_dim = 6; return mp3_tables::kHuffTab7;
        case 10: out_dim = 8; return mp3_tables::kHuffTab10;
        case 15: out_dim = 16; return mp3_tables::kHuffTab15;
        default:
            if (table_id >= 16 && table_id <= 23) {
                out_dim = 16;
                return mp3_tables::kHuffTab16;
            }
            if (table_id >= 24 && table_id <= 31) {
                out_dim = 16;
                return mp3_tables::kHuffTab24;
            }
            out_dim = 0;
            return nullptr;
    }
}

int32_t countRegionBits(
    const int32_t* ix,
    int32_t start,
    int32_t end,
    int32_t table_id
) noexcept {
    if (start >= end) return 0;
    if (table_id == 0) {
        for (int32_t i = start; i < end; ++i) {
            if (ix[i] != 0) return 1000000;
        }
        return 0;
    }
    int32_t dim = 0;
    const uint32_t* tbl = huffmanTablePtr(table_id, dim);
    if (tbl == nullptr || dim <= 0) return 1000000;
    const int32_t linbits = mp3_tables::kHuffLinbits[table_id];
    const int32_t max_mag = (linbits > 0) ? (15 + ((1 << linbits) - 1)) : (dim - 1);

    int32_t bits = 0;
    for (int32_t i = start; i < end; i += 2) {
        int32_t ax = std::abs(ix[i]);
        int32_t ay = std::abs(ix[i + 1]);
        if (ax > max_mag || ay > max_mag) return 1000000;

        int32_t hx = (ax >= 15 && linbits > 0) ? 15 : ax;
        int32_t hy = (ay >= 15 && linbits > 0) ? 15 : ay;
        const uint32_t entry = tbl[hx * dim + hy];
        bits += static_cast<int32_t>(entry >> 24);
        if (hx == 15 && linbits > 0) bits += linbits;
        if (ax != 0) bits += 1;
        if (hy == 15 && linbits > 0) bits += linbits;
        if (ay != 0) bits += 1;
    }
    return bits;
}

int32_t chooseBestTableForRegion(
    const int32_t* ix,
    int32_t start,
    int32_t end,
    int32_t& out_bits
) noexcept {
    if (start >= end) {
        out_bits = 0;
        return 0;
    }
    int32_t max_val = 0;
    for (int32_t i = start; i < end; ++i) {
        const int32_t a = std::abs(ix[i]);
        if (a > max_val) max_val = a;
    }
    if (max_val == 0) {
        out_bits = 0;
        return 0;
    }

    int32_t candidates[10];
    int32_t cand_count = 0;
    if (max_val <= 1) {
        candidates[cand_count++] = 1;
        candidates[cand_count++] = 2;
    } else if (max_val <= 2) {
        candidates[cand_count++] = 2;
        candidates[cand_count++] = 5;
    } else if (max_val <= 3) {
        candidates[cand_count++] = 5;
        candidates[cand_count++] = 7;
    } else if (max_val <= 5) {
        candidates[cand_count++] = 7;
        candidates[cand_count++] = 10;
    } else if (max_val <= 7) {
        candidates[cand_count++] = 10;
        candidates[cand_count++] = 15;
    } else if (max_val <= 15) {
        candidates[cand_count++] = 15;
        candidates[cand_count++] = 16;
        candidates[cand_count++] = 24;
    } else {
        // Need linbits >= ceil(log2(max_val - 14))
        const int32_t excess = max_val - 15;
        int32_t req_linbits = 1;
        while (((1 << req_linbits) - 1) < excess && req_linbits < 13) {
            ++req_linbits;
        }
        // Pick smallest linbits table from family 16..23 and family 24..31
        for (int32_t t = 16; t <= 23; ++t) {
            if (mp3_tables::kHuffLinbits[t] >= req_linbits) {
                candidates[cand_count++] = t;
                break;
            }
        }
        for (int32_t t = 24; t <= 31; ++t) {
            if (mp3_tables::kHuffLinbits[t] >= req_linbits) {
                candidates[cand_count++] = t;
                break;
            }
        }
    }

    int32_t best_table = candidates[0];
    int32_t best_bits = 1000000;
    for (int32_t c = 0; c < cand_count; ++c) {
        const int32_t b = countRegionBits(ix, start, end, candidates[c]);
        if (b < best_bits) {
            best_bits = b;
            best_table = candidates[c];
        }
    }
    out_bits = best_bits;
    return best_table;
}

void writeRegionHuffman(
    BitWriter& bw,
    const int32_t* ix,
    int32_t start,
    int32_t end,
    int32_t table_id
) noexcept {
    if (start >= end || table_id == 0) return;
    int32_t dim = 0;
    const uint32_t* tbl = huffmanTablePtr(table_id, dim);
    if (tbl == nullptr || dim <= 0) return;
    const int32_t linbits = mp3_tables::kHuffLinbits[table_id];

    for (int32_t i = start; i < end; i += 2) {
        const int32_t vx = ix[i];
        const int32_t vy = ix[i + 1];
        const int32_t ax = std::abs(vx);
        const int32_t ay = std::abs(vy);
        const int32_t hx = (ax >= 15 && linbits > 0) ? 15 : ax;
        const int32_t hy = (ay >= 15 && linbits > 0) ? 15 : ay;

        const uint32_t entry = tbl[hx * dim + hy];
        bw.putBits(entry & 0x00FFFFFFu, static_cast<int32_t>(entry >> 24));
        if (hx == 15 && linbits > 0) {
            bw.putBits(static_cast<uint32_t>(ax - 15), linbits);
        }
        if (ax != 0) {
            bw.putBits(vx < 0 ? 1u : 0u, 1);
        }
        if (hy == 15 && linbits > 0) {
            bw.putBits(static_cast<uint32_t>(ay - 15), linbits);
        }
        if (ay != 0) {
            bw.putBits(vy < 0 ? 1u : 0u, 1);
        }
    }
}

void writeBigEndianU32(uint8_t* dst, uint32_t v) noexcept {
    dst[0] = static_cast<uint8_t>((v >> 24) & 0xFFu);
    dst[1] = static_cast<uint8_t>((v >> 16) & 0xFFu);
    dst[2] = static_cast<uint8_t>((v >> 8) & 0xFFu);
    dst[3] = static_cast<uint8_t>(v & 0xFFu);
}

}  // namespace

struct DxrMp3Encoder::Impl {
    AudioEncoderConfig config{};
    ByteWriteCallback on_write = nullptr;
    ByteSeekWriteCallback on_patch = nullptr;
    void* user_data = nullptr;
    bool open = false;
    bool finished = false;
    std::string last_error;

    int32_t sr_idx = 0;
    int32_t bitrate_idx = 11;
    int32_t side_info_bytes = 32;
    int32_t base_frame_bytes = 626;
    int32_t pad_remainder_step = 0;
    int32_t pad_accumulator = 0;

    // Precomputed DSP tables (initialized once per encoder open; ~24 KB total)
    float pqmf_c[512]{};
    float pqmf_m[32][64]{};
    float mdct_cos[18][36]{};
    float mdct_win[36]{};
    float pow34_gain_scale[256]{};
    uint16_t sfb_bounds[23]{};

    // Per-channel streaming analysis state
    float pqmf_x[kMaxChannels][512]{};
    float prev_subband[kMaxChannels][kSubbands][18]{};

    // Input accumulation buffer (one MPEG-1 frame = 1152 samples per channel)
    float input_pcm[kMaxChannels][kFrameSamples]{};
    int32_t input_fill = 0;

    // Working buffers for encoding 2 granules x 2 channels
    float mdct_spec[2][kMaxChannels][kGranuleSamples]{};
    int32_t quant_ix[2][kMaxChannels][kGranuleSamples]{};
    GranuleSideInfo side_info[2][kMaxChannels]{};
    uint8_t frame_buf[kMaxFrameBytes]{};
    uint8_t info_frame_buf[kMaxFrameBytes]{};
    int32_t info_frame_bytes = 0;

    // Counters & stats
    int64_t total_input_frames = 0;
    int64_t audio_frames_written = 0;
    int64_t total_bytes_written = 0;
    int64_t peak_heap_bytes = static_cast<int64_t>(sizeof(Impl));

    void initTables() noexcept {
        for (int32_t n = 0; n < 512; ++n) {
            const int32_t sym = (n <= 256) ? n : (512 - n);
            const float sign = (((n / 64) & 1) != 0) ? -1.0f : 1.0f;
            pqmf_c[n] = sign * (static_cast<float>(mp3_tables::kIsoPqmfHalfWindow[sym]) / (65536.0f * 32.0f));
        }
        for (int32_t k = 0; k < 32; ++k) {
            for (int32_t i = 0; i < 64; ++i) {
                pqmf_m[k][i] = static_cast<float>(
                    std::cos((2 * k + 1) * (16 - i) * kPi / 64.0)
                );
            }
        }
        // Standard ISO/IEC 11172-3 long-block MDCT with sine window.
        // Forward scale 1.0/18.0 * 2.0 = 1/9 matches dr_mp3 IMDCT unity round-trip.
        for (int32_t i = 0; i < 36; ++i) {
            mdct_win[i] = static_cast<float>(std::sin((kPi / 36.0) * (static_cast<double>(i) + 0.5)));
        }
        for (int32_t k = 0; k < 18; ++k) {
            for (int32_t i = 0; i < 36; ++i) {
                mdct_cos[k][i] = static_cast<float>(
                    (1.0 / 9.0) * std::cos((kPi / 72.0) * (2.0 * i + 19.0) * (2.0 * k + 1.0))
                );
            }
        }
        // Dequantizer computes |ix|^(4/3) * 2^((gain - 210)/4).
        // Therefore quantizer computes floor((|xr| * 2^(-(gain - 210)/4))^(3/4) + 0.4054)
        // = floor(|xr|^(3/4) * 2^(-3*(gain - 210)/16) + 0.4054).
        for (int32_t g = 0; g < 256; ++g) {
            pow34_gain_scale[g] = static_cast<float>(std::pow(2.0, -0.1875 * static_cast<double>(g - 210)));
        }
        // Precompute SFB cumulative boundaries (0..576)
        uint16_t acc = 0;
        sfb_bounds[0] = 0;
        for (int32_t b = 0; b < 22; ++b) {
            acc = static_cast<uint16_t>(acc + mp3_tables::kIsoSfbLongWidths[sr_idx][b]);
            sfb_bounds[b + 1] = acc;
        }
    }

    void writeMpegHeader(uint8_t* dst, int32_t padding_bit) const noexcept {
        dst[0] = 0xFFu;
        dst[1] = 0xFBu;  // MPEG-1, Layer III, no CRC
        dst[2] = static_cast<uint8_t>(
            ((bitrate_idx & 0x0F) << 4) |
            ((sr_idx & 0x03) << 2) |
            ((padding_bit & 0x01) << 1)
        );
        const uint8_t mode = (config.channels == 1) ? 0xC0u : 0x00u;
        dst[3] = static_cast<uint8_t>(mode | 0x04u);  // original = 1
    }

    bool writeInitialInfoFrame() noexcept {
        info_frame_bytes = base_frame_bytes;
        if (info_frame_bytes > kMaxFrameBytes) {
            last_error = "Computed MP3 frame size exceeded internal frame buffer.";
            return false;
        }
        std::memset(info_frame_buf, 0, static_cast<size_t>(info_frame_bytes));
        writeMpegHeader(info_frame_buf, 0);
        // Side info stays all-zero (silent dummy frame); Info/LAME tag begins at 4 + side_info_bytes.
        const int32_t tag_offset = 4 + side_info_bytes;
        if (tag_offset + 52 <= info_frame_bytes) {
            info_frame_buf[tag_offset + 0] = 'I';
            info_frame_buf[tag_offset + 1] = 'n';
            info_frame_buf[tag_offset + 2] = 'f';
            info_frame_buf[tag_offset + 3] = 'o';
            // Flags: FRAMES (0x01) | BYTES (0x02) -> 16 bytes header, followed immediately by 36-byte LAME tag
            writeBigEndianU32(info_frame_buf + tag_offset + 4, 0x00000003u);
            writeBigEndianU32(info_frame_buf + tag_offset + 8, 0u);
            writeBigEndianU32(info_frame_buf + tag_offset + 12, static_cast<uint32_t>(info_frame_bytes));

            const int32_t lame_off = tag_offset + 16;
            std::memcpy(info_frame_buf + lame_off, "DXRMP3100", 9);
            info_frame_buf[lame_off + 9] = 0x01u;  // CBR method
            info_frame_buf[lame_off + 20] = static_cast<uint8_t>(std::min(config.bitrate_kbps, 255));
        }

        if (!on_write(user_data, info_frame_buf, static_cast<size_t>(info_frame_bytes))) {
            last_error = "Failed to write initial MP3 Info header frame.";
            return false;
        }
        total_bytes_written += info_frame_bytes;
        return true;
    }

    void analyzeGranuleChannel(int32_t ch, const float* pcm576, float* out_mdct576) noexcept {
        float subband[kSubbands][18];
        float* x = pqmf_x[ch];

        // 18 slots x 32 samples = 576 PCM samples -> 32 subbands x 18 samples
        for (int32_t slot = 0; slot < 18; ++slot) {
            // Shift 512-sample FIFO right by 32
            std::memmove(x + 32, x, 480 * sizeof(float));
            const float* src = pcm576 + slot * 32;
            for (int32_t i = 0; i < 32; ++i) {
                x[31 - i] = src[i];
            }

            float y[64];
            for (int32_t i = 0; i < 64; ++i) {
                float sum = 0.0f;
                for (int32_t j = 0; j < 8; ++j) {
                    const int32_t idx = i + 64 * j;
                    sum += pqmf_c[idx] * x[idx];
                }
                y[i] = sum;
            }

            for (int32_t sb = 0; sb < kSubbands; ++sb) {
                float s = 0.0f;
                const float* m_row = pqmf_m[sb];
                for (int32_t i = 0; i < 64; ++i) {
                    s += m_row[i] * y[i];
                }
                // ISO/IEC 11172-3 Layer III frequency inversion on odd subbands at odd time slots
                if ((sb & 1) != 0 && (slot & 1) != 0) {
                    s = -s;
                }
                subband[sb][slot] = s;
            }
        }

        // 36-point -> 18-point MDCT per subband with 50% overlap from previous granule
        for (int32_t sb = 0; sb < kSubbands; ++sb) {
            float block36[36];
            for (int32_t i = 0; i < 18; ++i) {
                block36[i] = prev_subband[ch][sb][i] * mdct_win[i];
                block36[18 + i] = subband[sb][i] * mdct_win[18 + i];
                prev_subband[ch][sb][i] = subband[sb][i];
            }

            float* dst = out_mdct576 + sb * 18;
            for (int32_t k = 0; k < 18; ++k) {
                float sum = 0.0f;
                const float* c_row = mdct_cos[k];
                for (int32_t i = 0; i < 36; ++i) {
                    sum += block36[i] * c_row[i];
                }
                dst[k] = sum;
            }
        }

        // Forward ISO anti-aliasing butterflies across the 31 internal subband boundaries
        for (int32_t sb = 0; sb < kSubbands - 1; ++sb) {
            float* boundary = out_mdct576 + sb * 18;
            for (int32_t i = 0; i < 8; ++i) {
                const float u = boundary[18 + i];
                const float d = boundary[17 - i];
                const float cs = mp3_tables::kAaCs[i];
                const float ca = mp3_tables::kAaCa[i];
                boundary[18 + i] = u * cs + d * ca;
                boundary[17 - i] = d * cs - u * ca;
            }
        }
    }

    int32_t quantizeAndMeasureGranule(
        const float* xr,
        const float* abs_xr_pow34,
        int32_t global_gain,
        int32_t* out_ix,
        GranuleSideInfo& out_si
    ) const noexcept {
        const float scale = pow34_gain_scale[std::clamp(global_gain, 0, 255)];
        int32_t last_nonzero = -1;
        for (int32_t i = 0; i < kGranuleSamples; ++i) {
            const float mag = abs_xr_pow34[i] * scale;
            if (mag <= 0.5946f) {
                out_ix[i] = 0;
            } else {
                int32_t q = static_cast<int32_t>(mag + 0.4054f);
                if (q > kMaxQuantValue) {
                    // Signal caller to raise global_gain (coarser quantizer)
                    return 1000000;
                }
                out_ix[i] = (xr[i] < 0.0f) ? -q : q;
                if (q != 0) last_nonzero = i;
            }
        }

        out_si.global_gain = global_gain;
        if (last_nonzero < 0) {
            out_si.big_values = 0;
            out_si.region0_count = 0;
            out_si.region1_count = 0;
            out_si.region0_end = 0;
            out_si.region1_end = 0;
            out_si.table_select[0] = 0;
            out_si.table_select[1] = 0;
            out_si.table_select[2] = 0;
            out_si.count1_table_select = 0;
            out_si.part2_3_length = 0;
            return 0;
        }

        // Split trailing +-1/0 quadruples into count1 region
        int32_t rzero = ((last_nonzero + 1) + 1) & ~1;  // even line count
        int32_t bv_lines = rzero;
        while (bv_lines >= 4) {
            if (std::abs(out_ix[bv_lines - 1]) <= 1 &&
                std::abs(out_ix[bv_lines - 2]) <= 1 &&
                std::abs(out_ix[bv_lines - 3]) <= 1 &&
                std::abs(out_ix[bv_lines - 4]) <= 1) {
                bv_lines -= 4;
            } else {
                break;
            }
        }
        // Align count1 end to multiple of 4 above bv_lines
        int32_t c1_end = bv_lines + (((rzero - bv_lines) + 3) & ~3);
        if (c1_end > kGranuleSamples) {
            c1_end = kGranuleSamples;
        }
        // Ensure bv_lines is even
        bv_lines = (bv_lines + 1) & ~1;
        if (bv_lines > c1_end) bv_lines = c1_end;

        out_si.big_values = bv_lines / 2;

        // Partition big_values into 3 SFB-aligned regions for optimal Huffman table selection
        int32_t sfb_r0 = 0;
        int32_t sfb_r1 = 1;
        for (int32_t b = 1; b <= 16; ++b) {
            if (sfb_bounds[b] <= bv_lines / 3) sfb_r0 = b - 1;
        }
        int32_t r0_end = std::min<int32_t>(sfb_bounds[sfb_r0 + 1], bv_lines);
        for (int32_t b = sfb_r0 + 2; b <= std::min(sfb_r0 + 9, 21); ++b) {
            if (sfb_bounds[b] <= (bv_lines * 2) / 3) sfb_r1 = b - (sfb_r0 + 2);
        }
        int32_t r1_end = std::min<int32_t>(sfb_bounds[sfb_r0 + sfb_r1 + 2], bv_lines);
        if (r1_end < r0_end) r1_end = r0_end;

        out_si.region0_count = sfb_r0;
        out_si.region1_count = sfb_r1;
        out_si.region0_end = r0_end;
        out_si.region1_end = r1_end;

        int32_t b0 = 0, b1 = 0, b2 = 0;
        out_si.table_select[0] = chooseBestTableForRegion(out_ix, 0, r0_end, b0);
        out_si.table_select[1] = chooseBestTableForRegion(out_ix, r0_end, r1_end, b1);
        out_si.table_select[2] = chooseBestTableForRegion(out_ix, r1_end, bv_lines, b2);

        // Count1 region bits (compare Table A vs Table B)
        int32_t c1_bits_a = 0;
        int32_t c1_bits_b = 0;
        for (int32_t i = bv_lines; i + 3 < c1_end; i += 4) {
            const int32_t v = std::abs(out_ix[i + 0]);
            const int32_t w = std::abs(out_ix[i + 1]);
            const int32_t x = std::abs(out_ix[i + 2]);
            const int32_t y = std::abs(out_ix[i + 3]);
            const int32_t mask = (v << 3) | (w << 2) | (x << 1) | y;
            const int32_t sign_bits = v + w + x + y;
            c1_bits_a += static_cast<int32_t>(mp3_tables::kCount1TableA[mask] >> 24) + sign_bits;
            c1_bits_b += 4 + sign_bits;
        }

        int32_t c1_bits = 0;
        if (c1_bits_a <= c1_bits_b) {
            out_si.count1_table_select = 0;
            c1_bits = c1_bits_a;
        } else {
            out_si.count1_table_select = 1;
            c1_bits = c1_bits_b;
        }

        const int32_t total_bits = b0 + b1 + b2 + c1_bits;
        out_si.part2_3_length = total_bits;
        return total_bits;
    }

    void encodeGranuleChannelRateControlled(int32_t gr, int32_t ch, int32_t bit_budget) noexcept {
        const float* xr = mdct_spec[gr][ch];
        float abs_pow34[kGranuleSamples];
        float max_abs = 0.0f;
        for (int32_t i = 0; i < kGranuleSamples; ++i) {
            const float a = std::fabs(xr[i]);
            if (a > max_abs) max_abs = a;
            abs_pow34[i] = (a > 1e-12f) ? std::pow(a, 0.75f) : 0.0f;
        }

        if (max_abs <= 1e-10f) {
            std::memset(quant_ix[gr][ch], 0, sizeof(quant_ix[gr][ch]));
            GranuleSideInfo& si = side_info[gr][ch];
            si = GranuleSideInfo{};
            return;
        }

        // Binary search lowest global_gain (finest quantization) whose bit count fits within bit_budget.
        const int32_t capped_budget = std::min(bit_budget, 4095);  // part2_3_length is 12-bit unsigned
        int32_t lo = 100;
        int32_t hi = 255;
        int32_t best_gain = 255;

        while (lo <= hi) {
            const int32_t mid = (lo + hi) / 2;
            GranuleSideInfo trial_si{};
            const int32_t bits = quantizeAndMeasureGranule(xr, abs_pow34, mid, quant_ix[gr][ch], trial_si);
            if (bits <= capped_budget) {
                best_gain = mid;
                hi = mid - 1;
            } else {
                lo = mid + 1;
            }
        }

        // Recompute final quantized lines and side info at best_gain
        const int32_t final_bits = quantizeAndMeasureGranule(
            xr, abs_pow34, best_gain, quant_ix[gr][ch], side_info[gr][ch]
        );
        if (final_bits > capped_budget) {
            // Fallback to silence if extreme edge case exceeded 12-bit budget even at gain=255
            std::memset(quant_ix[gr][ch], 0, sizeof(quant_ix[gr][ch]));
            side_info[gr][ch] = GranuleSideInfo{};
        }
    }

    bool encodeCurrentFrame() noexcept {
        // Compute CBR frame size with exact fractional padding for 44100 Hz
        int32_t padding = 0;
        if (pad_remainder_step > 0) {
            pad_accumulator += pad_remainder_step;
            if (pad_accumulator >= config.sample_rate) {
                pad_accumulator -= config.sample_rate;
                padding = 1;
            }
        }
        const int32_t frame_bytes = base_frame_bytes + padding;
        const int32_t main_data_bytes = frame_bytes - 4 - side_info_bytes;
        const int32_t total_main_bits = main_data_bytes * 8;

        // 1. Analyze both granules for all channels
        for (int32_t gr = 0; gr < 2; ++gr) {
            for (int32_t ch = 0; ch < config.channels; ++ch) {
                analyzeGranuleChannel(ch, input_pcm[ch] + gr * kGranuleSamples, mdct_spec[gr][ch]);
            }
        }

        // 2. Allocate bits proportionally to spectral energy across (2 * channels) granules
        double energies[4] = {0.0, 0.0, 0.0, 0.0};
        const int32_t num_slots = 2 * config.channels;
        for (int32_t gr = 0; gr < 2; ++gr) {
            for (int32_t ch = 0; ch < config.channels; ++ch) {
                double e = 0.0;
                const float* xr = mdct_spec[gr][ch];
                for (int32_t i = 0; i < kGranuleSamples; ++i) {
                    e += static_cast<double>(xr[i]) * static_cast<double>(xr[i]);
                }
                energies[gr * config.channels + ch] = std::sqrt(e + 1e-12);
            }
        }

        int32_t remaining_bits = total_main_bits;
        for (int32_t gr = 0; gr < 2; ++gr) {
            for (int32_t ch = 0; ch < config.channels; ++ch) {
                const int32_t slot = gr * config.channels + ch;
                const int32_t slots_left = num_slots - slot;
                double remaining_weight = 0.0;
                for (int32_t s = slot; s < num_slots; ++s) {
                    remaining_weight += energies[s];
                }
                int32_t budget = (remaining_weight > 1e-9)
                    ? static_cast<int32_t>(std::floor(
                          static_cast<double>(remaining_bits) * (energies[slot] / remaining_weight)
                      ))
                    : (remaining_bits / slots_left);
                // Keep reasonable per-granule floor & ceiling so unused bits carry forward
                const int32_t fair_share = remaining_bits / slots_left;
                budget = std::clamp(budget, fair_share / 2, remaining_bits);
                encodeGranuleChannelRateControlled(gr, ch, budget);
                remaining_bits -= side_info[gr][ch].part2_3_length;
                if (remaining_bits < 0) remaining_bits = 0;
            }
        }

        // 3. Pack 4-byte MPEG-1 header + Side Info + Huffman main data
        BitWriter bw;
        bw.reset(frame_buf, static_cast<size_t>(frame_bytes));
        writeMpegHeader(frame_buf, padding);
        bw.bit_pos = 32;

        // Side Info header
        bw.putBits(0u, 9);  // main_data_begin = 0 (self-contained frame)
        bw.putBits(0u, (config.channels == 1) ? 5 : 3);  // private_bits
        for (int32_t ch = 0; ch < config.channels; ++ch) {
            bw.putBits(0u, 4);  // scfsi[0..3] = 0
        }

        // Granule side info (59 bits per gr/ch)
        for (int32_t gr = 0; gr < 2; ++gr) {
            for (int32_t ch = 0; ch < config.channels; ++ch) {
                const GranuleSideInfo& si = side_info[gr][ch];
                bw.putBits(static_cast<uint32_t>(si.part2_3_length), 12);
                bw.putBits(static_cast<uint32_t>(si.big_values), 9);
                bw.putBits(static_cast<uint32_t>(si.global_gain), 8);
                bw.putBits(0u, 4);  // scalefac_compress = 0
                bw.putBits(0u, 1);  // window_switching_flag = 0
                bw.putBits(static_cast<uint32_t>(si.table_select[0]), 5);
                bw.putBits(static_cast<uint32_t>(si.table_select[1]), 5);
                bw.putBits(static_cast<uint32_t>(si.table_select[2]), 5);
                bw.putBits(static_cast<uint32_t>(si.region0_count), 4);
                bw.putBits(static_cast<uint32_t>(si.region1_count), 3);
                bw.putBits(0u, 1);  // preflag = 0
                bw.putBits(0u, 1);  // scalefac_scale = 0
                bw.putBits(static_cast<uint32_t>(si.count1_table_select), 1);
            }
        }

        // Main data (Huffman bits)
        for (int32_t gr = 0; gr < 2; ++gr) {
            for (int32_t ch = 0; ch < config.channels; ++ch) {
                const GranuleSideInfo& si = side_info[gr][ch];
                const int32_t* ix = quant_ix[gr][ch];
                const size_t start_bit = bw.bit_pos;
                const int32_t bv_lines = si.big_values * 2;
                writeRegionHuffman(bw, ix, 0, si.region0_end, si.table_select[0]);
                writeRegionHuffman(bw, ix, si.region0_end, si.region1_end, si.table_select[1]);
                writeRegionHuffman(bw, ix, si.region1_end, bv_lines, si.table_select[2]);

                // Write count1 quadruples until part2_3_length is reached
                int32_t pos = bv_lines;
                while (static_cast<int32_t>(bw.bit_pos - start_bit) < si.part2_3_length && pos + 3 < kGranuleSamples) {
                    const int32_t v = std::abs(ix[pos + 0]);
                    const int32_t w = std::abs(ix[pos + 1]);
                    const int32_t x = std::abs(ix[pos + 2]);
                    const int32_t y = std::abs(ix[pos + 3]);
                    const int32_t mask = (v << 3) | (w << 2) | (x << 1) | y;
                    if (si.count1_table_select == 0) {
                        const uint32_t entry = mp3_tables::kCount1TableA[mask];
                        bw.putBits(entry & 0x00FFFFFFu, static_cast<int32_t>(entry >> 24));
                    } else {
                        bw.putBits(static_cast<uint32_t>((~mask) & 0x0F), 4);
                    }
                    if (v) bw.putBits(ix[pos + 0] < 0 ? 1u : 0u, 1);
                    if (w) bw.putBits(ix[pos + 1] < 0 ? 1u : 0u, 1);
                    if (x) bw.putBits(ix[pos + 2] < 0 ? 1u : 0u, 1);
                    if (y) bw.putBits(ix[pos + 3] < 0 ? 1u : 0u, 1);
                    pos += 4;
                }
            }
        }

        if (!on_write(user_data, frame_buf, static_cast<size_t>(frame_bytes))) {
            last_error = "Failed to write encoded MP3 audio frame.";
            return false;
        }
        ++audio_frames_written;
        total_bytes_written += frame_bytes;
        return true;
    }

    bool patchFinalInfoFrame(int32_t stored_delay, int32_t stored_padding) noexcept {
        if (on_patch == nullptr || info_frame_bytes <= 0) {
            return true;
        }
        const int32_t tag_offset = 4 + side_info_bytes;
        if (tag_offset + 52 <= info_frame_bytes) {
            writeBigEndianU32(
                info_frame_buf + tag_offset + 8,
                static_cast<uint32_t>(audio_frames_written)
            );
            writeBigEndianU32(
                info_frame_buf + tag_offset + 12,
                static_cast<uint32_t>(total_bytes_written)
            );
            const int32_t lame_off = tag_offset + 16;
            const uint32_t d12 = static_cast<uint32_t>(std::clamp(stored_delay, 0, 4095));
            const uint32_t p12 = static_cast<uint32_t>(std::clamp(stored_padding, 0, 4095));
            info_frame_buf[lame_off + 21] = static_cast<uint8_t>((d12 >> 4) & 0xFFu);
            info_frame_buf[lame_off + 22] = static_cast<uint8_t>(((d12 & 0x0Fu) << 4) | ((p12 >> 8) & 0x0Fu));
            info_frame_buf[lame_off + 23] = static_cast<uint8_t>(p12 & 0xFFu);
        }
        if (!on_patch(user_data, 0, info_frame_buf, static_cast<size_t>(info_frame_bytes))) {
            last_error = "Failed to patch final MP3 Info/LAME header frame.";
            return false;
        }
        return true;
    }
};

DxrMp3Encoder::DxrMp3Encoder() : impl_(nullptr) {}

DxrMp3Encoder::~DxrMp3Encoder() {
    close();
}

bool DxrMp3Encoder::open(
    const AudioEncoderConfig& config,
    ByteWriteCallback on_write,
    ByteSeekWriteCallback on_patch,
    void* user_data
) {
    close();
    impl_ = new (std::nothrow) Impl();
    if (impl_ == nullptr) return false;

    if (on_write == nullptr) {
        impl_->last_error = "MP3 encoder requires a valid write callback.";
        return false;
    }
    if (config.channels < 1 || config.channels > 2) {
        impl_->last_error = "MP3 encoder supports only Mono (1) or Stereo (2) channels.";
        return false;
    }
    const int32_t sr_idx = sampleRateToMpeg1Index(config.sample_rate);
    if (sr_idx < 0) {
        impl_->last_error = "MP3 encoder supports MPEG-1 sample rates: 32000, 44100, or 48000 Hz.";
        return false;
    }
    const int32_t br_idx = bitrateToMpeg1Index(config.bitrate_kbps);
    if (br_idx < 0) {
        impl_->last_error = "MP3 encoder supports CBR bitrates: 128, 192, 256, or 320 kbps.";
        return false;
    }

    impl_->config = config;
    impl_->on_write = on_write;
    impl_->on_patch = on_patch;
    impl_->user_data = user_data;
    impl_->sr_idx = sr_idx;
    impl_->bitrate_idx = br_idx;
    impl_->side_info_bytes = (config.channels == 1) ? 17 : 32;
    impl_->base_frame_bytes = (144000 * config.bitrate_kbps) / config.sample_rate;
    impl_->pad_remainder_step = (144000 * config.bitrate_kbps) % config.sample_rate;
    impl_->pad_accumulator = 0;

    impl_->initTables();
    if (!impl_->writeInitialInfoFrame()) {
        return false;
    }

    impl_->open = true;
    return true;
}

bool DxrMp3Encoder::encodeInterleavedFloat(const float* interleaved_pcm, int32_t frame_count) {
    if (impl_ == nullptr || !impl_->open || impl_->finished) return false;
    if (frame_count <= 0) return true;
    if (interleaved_pcm == nullptr) return false;

    const int32_t ch_count = impl_->config.channels;
    int32_t consumed = 0;
    while (consumed < frame_count) {
        const int32_t space = kFrameSamples - impl_->input_fill;
        const int32_t take = std::min(space, frame_count - consumed);
        for (int32_t i = 0; i < take; ++i) {
            const float* src = interleaved_pcm + (consumed + i) * ch_count;
            for (int32_t ch = 0; ch < ch_count; ++ch) {
                float s = src[ch];
                if (!std::isfinite(s)) s = 0.0f;
                s = std::clamp(s, -1.0f, 1.0f);
                impl_->input_pcm[ch][impl_->input_fill + i] = s;
            }
        }
        impl_->input_fill += take;
        consumed += take;
        impl_->total_input_frames += take;

        if (impl_->input_fill == kFrameSamples) {
            if (!impl_->encodeCurrentFrame()) {
                return false;
            }
            impl_->input_fill = 0;
        }
    }
    return true;
}

bool DxrMp3Encoder::finish() {
    if (impl_ == nullptr || !impl_->open) return false;
    if (impl_->finished) return true;

    const int32_t ch_count = impl_->config.channels;
    // Flush remaining partial frame + encoder delay + decoder delay tail so dr_mp3 gapless
    // trimming yields exact total_input_frames samples!
    const int32_t total_tail_needed = kAnalysisDelayFrames + kDecoderDelayFrames;
    int32_t trailing_zeros_to_feed = total_tail_needed;

    if (impl_->input_fill > 0) {
        const int32_t rem = kFrameSamples - impl_->input_fill;
        for (int32_t ch = 0; ch < ch_count; ++ch) {
            std::memset(impl_->input_pcm[ch] + impl_->input_fill, 0, static_cast<size_t>(rem) * sizeof(float));
        }
        if (!impl_->encodeCurrentFrame()) return false;
        impl_->input_fill = 0;
        trailing_zeros_to_feed = std::max(0, trailing_zeros_to_feed - rem);
    }

    // Feed full zero frames until we have flushed encoder + decoder delay
    while (trailing_zeros_to_feed > 0 || impl_->audio_frames_written == 0) {
        for (int32_t ch = 0; ch < ch_count; ++ch) {
            std::memset(impl_->input_pcm[ch], 0, kFrameSamples * sizeof(float));
        }
        if (!impl_->encodeCurrentFrame()) return false;
        trailing_zeros_to_feed = std::max(0, trailing_zeros_to_feed - kFrameSamples);
    }

    // Compute exact LAME gapless delay & padding for dr_mp3:
    // dr_mp3 computes:
    //   delayInPCMFrames   = stored_delay + 529
    //   paddingInPCMFrames = stored_padding - 529
    //   usable_frames      = audio_frames_written * 1152 - delayInPCMFrames - paddingInPCMFrames
    //                      = audio_frames_written * 1152 - stored_delay - stored_padding
    // Therefore:
    //   stored_delay   = kAnalysisDelayFrames (so total trim = 528 + 529 = 1057; adjusted if needed)
    //   stored_padding = audio_frames_written * 1152 - total_input_frames - stored_delay
    const int64_t raw_pcm_frames = impl_->audio_frames_written * kFrameSamples;
    const int32_t stored_delay = kAnalysisDelayFrames;
    int64_t stored_padding = raw_pcm_frames - impl_->total_input_frames - stored_delay;
    if (stored_padding < kDecoderDelayFrames) {
        // Add one more zero frame so stored_padding >= 529 (required by dr_mp3 LAME tag parser)
        for (int32_t ch = 0; ch < ch_count; ++ch) {
            std::memset(impl_->input_pcm[ch], 0, kFrameSamples * sizeof(float));
        }
        if (!impl_->encodeCurrentFrame()) return false;
        stored_padding += kFrameSamples;
    }

    const int32_t final_padding = static_cast<int32_t>(std::clamp<int64_t>(stored_padding, 0, 4095));
    if (!impl_->patchFinalInfoFrame(stored_delay, final_padding)) {
        return false;
    }

    impl_->finished = true;
    return true;
}

void DxrMp3Encoder::close() {
    if (impl_ != nullptr) {
        delete impl_;
        impl_ = nullptr;
    }
}

bool DxrMp3Encoder::isOpen() const noexcept {
    return impl_ != nullptr && impl_->open;
}

AudioEncoderStats DxrMp3Encoder::stats() const noexcept {
    AudioEncoderStats s{};
    if (impl_ != nullptr) {
        s.frames_encoded = impl_->total_input_frames;
        s.bytes_written = impl_->total_bytes_written;
        s.peak_heap_bytes = impl_->peak_heap_bytes;
        s.encoder_delay_frames = kAnalysisDelayFrames + kDecoderDelayFrames;
        const int64_t raw_pcm = impl_->audio_frames_written * kFrameSamples;
        s.encoder_padding_frames = static_cast<int32_t>(
            std::max<int64_t>(0, raw_pcm - impl_->total_input_frames - s.encoder_delay_frames)
        );
    }
    return s;
}

const char* DxrMp3Encoder::lastError() const noexcept {
    if (impl_ == nullptr) return "";
    return impl_->last_error.c_str();
}

}  // namespace encoder
}  // namespace dxr
