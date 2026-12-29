#include "vieneu_backbone_engine.h"
#include "meridian_thread_pool.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <unordered_map>
#include <vector>

#if defined(__aarch64__) || defined(__ARM_NEON)
#include <arm_neon.h>
#define VIENEU_BB_NEON 1
#endif

#if defined(__linux__) && defined(__aarch64__)
#include <sys/auxv.h>
#ifndef AT_HWCAP
#define AT_HWCAP 16
#endif
#ifndef AT_HWCAP2
#define AT_HWCAP2 26
#endif
#endif

namespace meridian_vieneu {

namespace {

bool detect_sdot() {
#if defined(__linux__) && defined(__aarch64__)
    return (getauxval(AT_HWCAP) & (1UL << 20)) != 0;
#else
    return false;
#endif
}

bool detect_i8mm() {
#if defined(__linux__) && defined(__aarch64__)
    return (getauxval(AT_HWCAP2) & (1UL << 1)) != 0;
#else
    return false;
#endif
}

void* alloc64(size_t bytes) {
    void* p = nullptr;
    if (posix_memalign(&p, 64, bytes == 0 ? 64 : bytes) != 0) return nullptr;
    return p;
}

inline uint16_t f32_to_f16_scalar(float f) {
    uint32_t x;
    std::memcpy(&x, &f, sizeof(x));
    uint32_t sign = (x >> 16) & 0x8000u;
    int32_t exp = static_cast<int32_t>((x >> 23) & 0xFFu) - 127 + 15;
    uint32_t mant = x & 0x7FFFFFu;
    if (exp <= 0) {
        if (exp < -10) return static_cast<uint16_t>(sign);
        mant |= 0x800000u;
        uint32_t shift = static_cast<uint32_t>(14 - exp);
        return static_cast<uint16_t>(sign | ((mant + (1u << (shift - 1))) >> shift));
    }
    if (exp >= 31) return static_cast<uint16_t>(sign | 0x7C00u);
    uint32_t round_bit = (mant + 0x1000u) >> 13;
    if (round_bit >= 0x400u) {
        ++exp;
        round_bit = 0;
        if (exp >= 31) return static_cast<uint16_t>(sign | 0x7C00u);
    }
    return static_cast<uint16_t>(sign | (static_cast<uint32_t>(exp) << 10) | round_bit);
}

inline float f16_to_f32_scalar(uint16_t h) {
    uint32_t sign = (static_cast<uint32_t>(h) & 0x8000u) << 16;
    uint32_t exp = (static_cast<uint32_t>(h) >> 10) & 0x1Fu;
    uint32_t mant = static_cast<uint32_t>(h) & 0x3FFu;
    uint32_t bits = 0;
    if (exp == 0) {
        if (mant == 0) {
            bits = sign;
        } else {
            exp = 1;
            while ((mant & 0x400u) == 0) {
                mant <<= 1;
                --exp;
            }
            mant &= 0x3FFu;
            bits = sign | ((exp + 127 - 15) << 23) | (mant << 13);
        }
    } else if (exp == 31) {
        bits = sign | 0x7F800000u | (mant << 13);
    } else {
        bits = sign | ((exp + 127 - 15) << 23) | (mant << 13);
    }
    float out;
    std::memcpy(&out, &bits, sizeof(out));
    return out;
}

inline void store_f32_to_f16(const float* src, uint16_t* dst, int n) {
    int i = 0;
#if defined(__aarch64__)
    for (; i + 8 <= n; i += 8) {
        float16x4_t lo = vcvt_f16_f32(vld1q_f32(src + i));
        float16x4_t hi = vcvt_f16_f32(vld1q_f32(src + i + 4));
        vst1q_u16(dst + i, vreinterpretq_u16_f16(vcombine_f16(lo, hi)));
    }
#endif
    for (; i < n; ++i) dst[i] = f32_to_f16_scalar(src[i]);
}

inline float dot_f32_f16(const float* a, const uint16_t* b, int n) {
    float s = 0.0f;
    int i = 0;
#if defined(__aarch64__)
    float32x4_t acc0 = vdupq_n_f32(0.0f);
    float32x4_t acc1 = vdupq_n_f32(0.0f);
    for (; i + 8 <= n; i += 8) {
        float16x8_t hb = vreinterpretq_f16_u16(vld1q_u16(b + i));
        acc0 = vfmaq_f32(acc0, vld1q_f32(a + i), vcvt_f32_f16(vget_low_f16(hb)));
        acc1 = vfmaq_f32(acc1, vld1q_f32(a + i + 4), vcvt_f32_f16(vget_high_f16(hb)));
    }
    s = vaddvq_f32(vaddq_f32(acc0, acc1));
#endif
    for (; i < n; ++i) s += a[i] * f16_to_f32_scalar(b[i]);
    return s;
}

inline void fmadd_f16_to_f32(float* acc, const uint16_t* v, float w, int n) {
    int i = 0;
#if defined(__aarch64__)
    float32x4_t vw = vdupq_n_f32(w);
    for (; i + 8 <= n; i += 8) {
        float16x8_t hv = vreinterpretq_f16_u16(vld1q_u16(v + i));
        vst1q_f32(acc + i, vfmaq_f32(vld1q_f32(acc + i), vcvt_f32_f16(vget_low_f16(hv)), vw));
        vst1q_f32(acc + i + 4, vfmaq_f32(vld1q_f32(acc + i + 4), vcvt_f32_f16(vget_high_f16(hv)), vw));
    }
#endif
    for (; i < n; ++i) acc[i] += w * f16_to_f32_scalar(v[i]);
}

bool read_varint(const uint8_t* buf, size_t end, size_t& pos, uint64_t& out) {
    uint64_t val = 0;
    int shift = 0;
    while (pos < end) {
        uint8_t b = buf[pos++];
        val |= static_cast<uint64_t>(b & 0x7Fu) << shift;
        if ((b & 0x80u) == 0) {
            out = val;
            return true;
        }
        shift += 7;
        if (shift > 63) return false;
    }
    return false;
}

bool skip_field(const uint8_t* buf, size_t end, size_t& pos, uint32_t wt) {
    uint64_t tmp = 0;
    switch (wt) {
        case 0: return read_varint(buf, end, pos, tmp);
        case 1: if (pos + 8 > end) return false; pos += 8; return true;
        case 2: if (!read_varint(buf, end, pos, tmp) || pos + tmp > end) return false; pos += static_cast<size_t>(tmp); return true;
        case 5: if (pos + 4 > end) return false; pos += 4; return true;
        default: return false;
    }
}

struct ParsedTensor {
    std::string name;
    int32_t dtype = 0;
    std::vector<int64_t> dims;
    const uint8_t* raw_ptr = nullptr;
    size_t raw_len = 0;
    std::vector<float> float_vals;
    bool external = false;
    size_t ext_offset = 0;
    size_t ext_length = 0;
};

struct NBitsNode {
    std::string name;
    std::string weight_name;
    std::string scale_name;
};

bool parse_kv_entry(const uint8_t* buf, size_t start, size_t end, std::string& key, std::string& val) {
    size_t pos = start;
    while (pos < end) {
        uint64_t tag = 0;
        if (!read_varint(buf, end, pos, tag)) return false;
        uint32_t fn = static_cast<uint32_t>(tag >> 3);
        uint32_t wt = static_cast<uint32_t>(tag & 7u);
        if ((fn == 1 || fn == 2) && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            std::string s(reinterpret_cast<const char*>(buf + pos), static_cast<size_t>(ln));
            if (fn == 1) key = std::move(s);
            else val = std::move(s);
            pos += static_cast<size_t>(ln);
        } else {
            if (!skip_field(buf, end, pos, wt)) return false;
        }
    }
    return true;
}

bool parse_tensor_proto(const uint8_t* buf, size_t start, size_t end, ParsedTensor& t) {
    size_t pos = start;
    while (pos < end) {
        uint64_t tag = 0;
        if (!read_varint(buf, end, pos, tag)) return false;
        uint32_t fn = static_cast<uint32_t>(tag >> 3);
        uint32_t wt = static_cast<uint32_t>(tag & 7u);
        if (fn == 1 && wt == 0) {
            uint64_t v = 0;
            if (!read_varint(buf, end, pos, v)) return false;
            t.dims.push_back(static_cast<int64_t>(v));
        } else if (fn == 1 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            size_t sub_end = pos + static_cast<size_t>(ln);
            while (pos < sub_end) {
                uint64_t v = 0;
                if (!read_varint(buf, sub_end, pos, v)) return false;
                t.dims.push_back(static_cast<int64_t>(v));
            }
        } else if (fn == 2 && wt == 0) {
            uint64_t v = 0;
            if (!read_varint(buf, end, pos, v)) return false;
            t.dtype = static_cast<int32_t>(v);
        } else if (fn == 4 && wt == 5) {
            if (pos + 4 > end) return false;
            float f = 0.0f;
            std::memcpy(&f, buf + pos, 4);
            t.float_vals.push_back(f);
            pos += 4;
        } else if (fn == 4 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            size_t cnt = static_cast<size_t>(ln) / 4;
            size_t base = t.float_vals.size();
            t.float_vals.resize(base + cnt);
            std::memcpy(t.float_vals.data() + base, buf + pos, cnt * 4);
            pos += static_cast<size_t>(ln);
        } else if (fn == 8 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            t.name.assign(reinterpret_cast<const char*>(buf + pos), static_cast<size_t>(ln));
            pos += static_cast<size_t>(ln);
        } else if (fn == 9 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            t.raw_ptr = buf + pos;
            t.raw_len = static_cast<size_t>(ln);
            pos += static_cast<size_t>(ln);
        } else if (fn == 13 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            std::string k, v;
            if (!parse_kv_entry(buf, pos, pos + static_cast<size_t>(ln), k, v)) return false;
            if (k == "offset") t.ext_offset = static_cast<size_t>(std::stoull(v));
            else if (k == "length") t.ext_length = static_cast<size_t>(std::stoull(v));
            pos += static_cast<size_t>(ln);
        } else if (fn == 14 && wt == 0) {
            uint64_t v = 0;
            if (!read_varint(buf, end, pos, v)) return false;
            t.external = (v == 1);
        } else {
            if (!skip_field(buf, end, pos, wt)) return false;
        }
    }
    return true;
}

bool parse_node_info(
    const uint8_t* buf,
    size_t start,
    size_t end,
    std::string& out_mm_weight,
    NBitsNode& out_nbits,
    bool& is_mm,
    bool& is_nbits
) {
    size_t pos = start;
    std::string op_type;
    std::string node_name;
    std::vector<std::string> inputs;
    is_mm = false;
    is_nbits = false;
    while (pos < end) {
        uint64_t tag = 0;
        if (!read_varint(buf, end, pos, tag)) return false;
        uint32_t fn = static_cast<uint32_t>(tag >> 3);
        uint32_t wt = static_cast<uint32_t>(tag & 7u);
        if (fn == 1 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            inputs.emplace_back(reinterpret_cast<const char*>(buf + pos), static_cast<size_t>(ln));
            pos += static_cast<size_t>(ln);
        } else if (fn == 3 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            node_name.assign(reinterpret_cast<const char*>(buf + pos), static_cast<size_t>(ln));
            pos += static_cast<size_t>(ln);
        } else if (fn == 4 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            op_type.assign(reinterpret_cast<const char*>(buf + pos), static_cast<size_t>(ln));
            pos += static_cast<size_t>(ln);
        } else {
            if (!skip_field(buf, end, pos, wt)) return false;
        }
    }
    if ((op_type == "MatMulInteger" || op_type == "MatMulIntegerToFloat" || op_type == "DynamicQuantizeMatMul") &&
        inputs.size() >= 2) {
        out_mm_weight = inputs[1];
        is_mm = true;
    } else if (op_type == "MatMulNBits" && inputs.size() >= 3) {
        out_nbits.name = std::move(node_name);
        out_nbits.weight_name = inputs[1];
        out_nbits.scale_name = inputs[2];
        is_nbits = true;
    }
    return true;
}

bool parse_graph_proto(
    const uint8_t* buf,
    size_t start,
    size_t end,
    std::unordered_map<std::string, ParsedTensor>& inits,
    std::vector<std::string>& mm_weights,
    std::unordered_map<std::string, NBitsNode>& nbits_nodes
) {
    size_t pos = start;
    while (pos < end) {
        uint64_t tag = 0;
        if (!read_varint(buf, end, pos, tag)) return false;
        uint32_t fn = static_cast<uint32_t>(tag >> 3);
        uint32_t wt = static_cast<uint32_t>(tag & 7u);
        if (fn == 1 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            std::string w;
            NBitsNode nb;
            bool is_mm = false;
            bool is_nb = false;
            if (!parse_node_info(buf, pos, pos + static_cast<size_t>(ln), w, nb, is_mm, is_nb)) return false;
            if (is_mm) mm_weights.push_back(std::move(w));
            if (is_nb && !nb.name.empty()) nbits_nodes[nb.name] = std::move(nb);
            pos += static_cast<size_t>(ln);
        } else if (fn == 5 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            ParsedTensor t;
            if (!parse_tensor_proto(buf, pos, pos + static_cast<size_t>(ln), t)) return false;
            if (!t.name.empty()) inits[t.name] = std::move(t);
            pos += static_cast<size_t>(ln);
        } else {
            if (!skip_field(buf, end, pos, wt)) return false;
        }
    }
    return true;
}

const uint8_t* resolve_tensor_bytes(
    const ParsedTensor& t,
    const std::vector<uint8_t>& ext_buf,
    size_t expected_bytes
) {
    if (t.external) {
        if (t.ext_length < expected_bytes || t.ext_offset + expected_bytes > ext_buf.size()) return nullptr;
        return ext_buf.data() + t.ext_offset;
    }
    if (!t.raw_ptr || t.raw_len < expected_bytes) return nullptr;
    return t.raw_ptr;
}

bool extract_float_vec(
    const ParsedTensor& t,
    const std::vector<uint8_t>& ext_buf,
    size_t expected,
    float*& out
) {
    if (t.dtype != 1) return false;
    out = static_cast<float*>(alloc64(expected * sizeof(float)));
    if (!out) return false;
    const uint8_t* bytes = resolve_tensor_bytes(t, ext_buf, expected * sizeof(float));
    if (bytes) {
        std::memcpy(out, bytes, expected * sizeof(float));
        return true;
    }
    if (t.float_vals.size() >= expected) {
        std::memcpy(out, t.float_vals.data(), expected * sizeof(float));
        return true;
    }
    std::free(out);
    out = nullptr;
    return false;
}

inline void pack_pair_k8(const int8_t* r0, const int8_t* r1, int in_dim, int8_t* dst) {
    const int k_tiles = in_dim / 8;
    for (int kt = 0; kt < k_tiles; ++kt) {
        std::memcpy(dst + static_cast<size_t>(kt) * 16 + 0, r0 + kt * 8, 8);
        std::memcpy(dst + static_cast<size_t>(kt) * 16 + 8, r1 + kt * 8, 8);
    }
}

void prepack_i8mm_matrix(const int8_t* w, int out_dim, int in_dim, int8_t*& dst) {
    if ((out_dim & 1) != 0 || (in_dim & 7) != 0) return;
    const size_t total = static_cast<size_t>(out_dim) * static_cast<size_t>(in_dim);
    dst = static_cast<int8_t*>(alloc64(total));
    if (!dst) return;
    const int r_pairs = out_dim / 2;
    const size_t tile_stride = static_cast<size_t>(in_dim) * 2;
    for (int rp = 0; rp < r_pairs; ++rp) {
        const int8_t* r0 = w + static_cast<size_t>(rp * 2) * static_cast<size_t>(in_dim);
        const int8_t* r1 = r0 + in_dim;
        pack_pair_k8(r0, r1, in_dim, dst + static_cast<size_t>(rp) * tile_stride);
    }
}

bool transpose_i8_into(
    const ParsedTensor& w_t,
    const ParsedTensor& s_t,
    const std::vector<uint8_t>& ext_buf,
    int in_dim,
    int out_dim,
    int8_t* dst_w,
    float* dst_scales,
    int32_t* dst_sums
) {
    if (w_t.dtype != 3 || s_t.dtype != 1) return false;
    const size_t w_bytes = static_cast<size_t>(in_dim) * static_cast<size_t>(out_dim);
    const uint8_t* raw = resolve_tensor_bytes(w_t, ext_buf, w_bytes);
    if (!raw) return false;

    const size_t s_bytes = static_cast<size_t>(out_dim) * sizeof(float);
    const uint8_t* s_raw = resolve_tensor_bytes(s_t, ext_buf, s_bytes);
    if (s_raw) {
        std::memcpy(dst_scales, s_raw, s_bytes);
    } else if (s_t.float_vals.size() >= static_cast<size_t>(out_dim)) {
        std::memcpy(dst_scales, s_t.float_vals.data(), s_bytes);
    } else {
        return false;
    }

    const auto* src = reinterpret_cast<const int8_t*>(raw);
    for (int r = 0; r < out_dim; ++r) {
        int8_t* row = dst_w + static_cast<size_t>(r) * static_cast<size_t>(in_dim);
        int32_t rsum = 0;
        for (int c = 0; c < in_dim; ++c) {
            int8_t v = src[static_cast<size_t>(c) * static_cast<size_t>(out_dim) + static_cast<size_t>(r)];
            row[c] = v;
            rsum += static_cast<int32_t>(v);
        }
        dst_sums[r] = rsum;
    }
    return true;
}

void repack_q4_rows_split64(
    const uint8_t* src_q4,
    const float* src_scales,
    int row_offset,
    int out_dim,
    int in_dim,
    uint8_t* dst_q4,
    float* dst_scales
) {
    const int nb = in_dim / 128;
    const size_t row_bytes = static_cast<size_t>(nb) * 64;
    for (int r = 0; r < out_dim; ++r) {
        const size_t sr = static_cast<size_t>(row_offset + r);
        std::memcpy(dst_scales + static_cast<size_t>(r) * nb, src_scales + sr * nb, static_cast<size_t>(nb) * sizeof(float));
        const uint8_t* srow = src_q4 + sr * row_bytes;
        uint8_t* drow = dst_q4 + static_cast<size_t>(r) * row_bytes;
        for (int b = 0; b < nb; ++b) {
            const uint8_t* sb = srow + b * 64;
            uint8_t* db = drow + b * 64;
            uint8_t tmp[128];
            for (int i = 0; i < 64; ++i) {
                tmp[2 * i + 0] = sb[i] & 0x0Fu;
                tmp[2 * i + 1] = (sb[i] >> 4) & 0x0Fu;
            }
            for (int i = 0; i < 64; ++i) {
                db[i] = static_cast<uint8_t>(tmp[i] | (tmp[i + 64] << 4));
            }
        }
    }
}

void rms_norm(const float* x, const float* w, float* out, int n, float eps) {
    float sum_sq = 0.0f;
    int i = 0;
#ifdef VIENEU_BB_NEON
    float32x4_t acc0 = vdupq_n_f32(0.0f);
    float32x4_t acc1 = vdupq_n_f32(0.0f);
    for (; i + 8 <= n; i += 8) {
        float32x4_t v0 = vld1q_f32(x + i);
        float32x4_t v1 = vld1q_f32(x + i + 4);
        acc0 = vmlaq_f32(acc0, v0, v0);
        acc1 = vmlaq_f32(acc1, v1, v1);
    }
    acc0 = vaddq_f32(acc0, acc1);
#if defined(__aarch64__)
    sum_sq = vaddvq_f32(acc0);
#else
    float tmp[4];
    vst1q_f32(tmp, acc0);
    sum_sq = tmp[0] + tmp[1] + tmp[2] + tmp[3];
#endif
#endif
    for (; i < n; ++i) sum_sq += x[i] * x[i];
    const float inv = 1.0f / std::sqrt(sum_sq / static_cast<float>(n) + eps);
    i = 0;
#ifdef VIENEU_BB_NEON
    float32x4_t vinv = vdupq_n_f32(inv);
    for (; i + 4 <= n; i += 4) {
        vst1q_f32(out + i, vmulq_f32(vmulq_f32(vld1q_f32(x + i), vinv), vld1q_f32(w + i)));
    }
#endif
    for (; i < n; ++i) out[i] = x[i] * inv * w[i];
}

void apply_rope(float* v, const float* cos_p, const float* sin_p, int head_dim) {
    const int half = head_dim / 2;
    int i = 0;
#ifdef VIENEU_BB_NEON
    for (; i + 4 <= half; i += 4) {
        float32x4_t x1 = vld1q_f32(v + i);
        float32x4_t x2 = vld1q_f32(v + i + half);
        float32x4_t c = vld1q_f32(cos_p + i);
        float32x4_t s = vld1q_f32(sin_p + i);
        vst1q_f32(v + i, vmlsq_f32(vmulq_f32(x1, c), x2, s));
        vst1q_f32(v + i + half, vmlaq_f32(vmulq_f32(x2, c), x1, s));
    }
#endif
    for (; i < half; ++i) {
        const float x1 = v[i];
        const float x2 = v[i + half];
        const float c = cos_p[i];
        const float s = sin_p[i];
        v[i] = x1 * c - x2 * s;
        v[i + half] = x2 * c + x1 * s;
    }
}

void add_inplace(float* dst, const float* src, int n) {
    int i = 0;
#ifdef VIENEU_BB_NEON
    for (; i + 4 <= n; i += 4) {
        vst1q_f32(dst + i, vaddq_f32(vld1q_f32(dst + i), vld1q_f32(src + i)));
    }
#endif
    for (; i < n; ++i) dst[i] += src[i];
}

inline float fast_silu_scalar(float x) {
    return x / (1.0f + std::exp(-x));
}

#ifdef VIENEU_BB_NEON
inline float32x4_t fast_exp_neg_neon(float32x4_t x) {
    const float32x4_t lo = vdupq_n_f32(-88.0f);
    const float32x4_t hi = vdupq_n_f32(88.0f);
    float32x4_t z = vminq_f32(vmaxq_f32(vnegq_f32(x), lo), hi);
    const float32x4_t log2e = vdupq_n_f32(1.4426950408889634f);
    const float32x4_t ln2_hi = vdupq_n_f32(0.693359375f);
    const float32x4_t ln2_lo = vdupq_n_f32(-2.12194440e-4f);
    float32x4_t fx = vmulq_f32(z, log2e);
    int32x4_t k = vcvtnq_s32_f32(fx);
    float32x4_t fk = vcvtq_f32_s32(k);
    float32x4_t r = vmlsq_f32(vmlsq_f32(z, fk, ln2_hi), fk, ln2_lo);
    float32x4_t p = vdupq_n_f32(1.3888889e-3f);
    p = vmlaq_f32(vdupq_n_f32(8.3333333e-3f), p, r);
    p = vmlaq_f32(vdupq_n_f32(4.1666667e-2f), p, r);
    p = vmlaq_f32(vdupq_n_f32(1.6666667e-1f), p, r);
    p = vmlaq_f32(vdupq_n_f32(5.0000000e-1f), p, r);
    p = vmlaq_f32(vdupq_n_f32(1.0f), p, r);
    p = vmlaq_f32(vdupq_n_f32(1.0f), p, r);
    int32x4_t pow2k = vshlq_n_s32(vaddq_s32(k, vdupq_n_s32(127)), 23);
    return vmulq_f32(p, vreinterpretq_f32_s32(pow2k));
}

inline float32x4_t fast_exp_pos_neon(float32x4_t z) {
    return fast_exp_neg_neon(vnegq_f32(z));
}
#endif

void silu_mul_inplace(float* gate, const float* up, int n) {
    int i = 0;
#if defined(__aarch64__)
    const float32x4_t one = vdupq_n_f32(1.0f);
    for (; i + 4 <= n; i += 4) {
        float32x4_t g = vld1q_f32(gate + i);
        float32x4_t u = vld1q_f32(up + i);
        float32x4_t denom = vaddq_f32(one, fast_exp_neg_neon(g));
        vst1q_f32(gate + i, vdivq_f32(vmulq_f32(g, u), denom));
    }
#endif
    for (; i < n; ++i) {
        gate[i] = fast_silu_scalar(gate[i]) * up[i];
    }
}

void softmax_inplace(float* scores, int n, float max_s) {
    float sum_p = 0.0f;
    int t = 0;
#if defined(__aarch64__)
    float32x4_t vmax = vdupq_n_f32(max_s);
    float32x4_t vsum = vdupq_n_f32(0.0f);
    for (; t + 4 <= n; t += 4) {
        float32x4_t ev = fast_exp_pos_neon(vsubq_f32(vld1q_f32(scores + t), vmax));
        vst1q_f32(scores + t, ev);
        vsum = vaddq_f32(vsum, ev);
    }
    sum_p = vaddvq_f32(vsum);
#endif
    for (; t < n; ++t) {
        float e = std::exp(scores[t] - max_s);
        scores[t] = e;
        sum_p += e;
    }
    const float inv_p = sum_p > 0.0f ? (1.0f / sum_p) : 0.0f;
    t = 0;
#if defined(__aarch64__)
    float32x4_t vinv = vdupq_n_f32(inv_p);
    for (; t + 4 <= n; t += 4) {
        vst1q_f32(scores + t, vmulq_f32(vld1q_f32(scores + t), vinv));
    }
#endif
    for (; t < n; ++t) scores[t] *= inv_p;
}

struct QuantAct {
    float scale;
    int32_t zp_shifted;
};

QuantAct quantize_vec_asym_i8(const float* x, int n, int8_t* qx) {
    float min_v = 0.0f;
    float max_v = 0.0f;
    int j = 0;
#ifdef VIENEU_BB_NEON
    float32x4_t vmin = vdupq_n_f32(0.0f);
    float32x4_t vmax = vdupq_n_f32(0.0f);
    for (; j + 4 <= n; j += 4) {
        float32x4_t v = vld1q_f32(x + j);
        vmin = vminq_f32(vmin, v);
        vmax = vmaxq_f32(vmax, v);
    }
#if defined(__aarch64__)
    min_v = vminvq_f32(vmin);
    max_v = vmaxvq_f32(vmax);
#else
    float tmin[4], tmax[4];
    vst1q_f32(tmin, vmin);
    vst1q_f32(tmax, vmax);
    min_v = std::min(std::min(tmin[0], tmin[1]), std::min(tmin[2], tmin[3]));
    max_v = std::max(std::max(tmax[0], tmax[1]), std::max(tmax[2], tmax[3]));
#endif
#endif
    for (; j < n; ++j) {
        if (x[j] < min_v) min_v = x[j];
        if (x[j] > max_v) max_v = x[j];
    }
    const float range = max_v - min_v;
    if (range < 1e-12f) {
        std::memset(qx, 0, static_cast<size_t>(n));
        return {0.0f, 0};
    }
    const float scale = range / 255.0f;
    const float inv = 255.0f / range;
    int zp_u8 = static_cast<int>(std::lrintf(-min_v * inv));
    if (zp_u8 < 0) zp_u8 = 0;
    else if (zp_u8 > 255) zp_u8 = 255;
    const int32_t zp_shifted = zp_u8 - 128;
    const float fzp_shifted = static_cast<float>(zp_shifted);

    j = 0;
#if defined(__aarch64__)
    const float32x4_t vinv = vdupq_n_f32(inv);
    const float32x4_t vzp = vdupq_n_f32(fzp_shifted);
    for (; j + 16 <= n; j += 16) {
        int32x4_t i0 = vcvtnq_s32_f32(vmlaq_f32(vzp, vld1q_f32(x + j + 0), vinv));
        int32x4_t i1 = vcvtnq_s32_f32(vmlaq_f32(vzp, vld1q_f32(x + j + 4), vinv));
        int32x4_t i2 = vcvtnq_s32_f32(vmlaq_f32(vzp, vld1q_f32(x + j + 8), vinv));
        int32x4_t i3 = vcvtnq_s32_f32(vmlaq_f32(vzp, vld1q_f32(x + j + 12), vinv));
        int16x8_t s01 = vcombine_s16(vqmovn_s32(i0), vqmovn_s32(i1));
        int16x8_t s23 = vcombine_s16(vqmovn_s32(i2), vqmovn_s32(i3));
        vst1q_s8(qx + j, vcombine_s8(vqmovn_s16(s01), vqmovn_s16(s23)));
    }
#endif
    for (; j < n; ++j) {
        int q = static_cast<int>(std::lrintf(x[j] * inv + fzp_shifted));
        if (q > 127) q = 127;
        else if (q < -128) q = -128;
        qx[j] = static_cast<int8_t>(q);
    }
    return {scale, zp_shifted};
}

void quantize_vec_blk128(const float* x, int n, int8_t* qx, float* x_scales, int32_t* x_sums8) {
    const int nb = n / 128;
    for (int b = 0; b < nb; ++b) {
        const float* xb = x + b * 128;
        int8_t* qb = qx + b * 128;
        float max_abs = 0.0f;
#if defined(__aarch64__)
        float32x4_t vm0 = vdupq_n_f32(0.0f);
        float32x4_t vm1 = vdupq_n_f32(0.0f);
        for (int j = 0; j < 128; j += 8) {
            vm0 = vmaxq_f32(vm0, vabsq_f32(vld1q_f32(xb + j)));
            vm1 = vmaxq_f32(vm1, vabsq_f32(vld1q_f32(xb + j + 4)));
        }
        max_abs = vmaxvq_f32(vmaxq_f32(vm0, vm1));
#else
        for (int j = 0; j < 128; ++j) {
            float a = std::fabs(xb[j]);
            if (a > max_abs) max_abs = a;
        }
#endif
        if (max_abs < 1e-12f) {
            std::memset(qb, 0, 128);
            x_scales[b] = 0.0f;
            x_sums8[b] = 0;
            continue;
        }
        const float scale = max_abs / 127.0f;
        const float inv = 127.0f / max_abs;
        x_scales[b] = scale;
        int32_t sum = 0;
#if defined(__aarch64__)
        const float32x4_t vinv = vdupq_n_f32(inv);
        int32x4_t vsum = vdupq_n_s32(0);
        for (int j = 0; j < 128; j += 16) {
            int32x4_t i0 = vcvtnq_s32_f32(vmulq_f32(vld1q_f32(xb + j + 0), vinv));
            int32x4_t i1 = vcvtnq_s32_f32(vmulq_f32(vld1q_f32(xb + j + 4), vinv));
            int32x4_t i2 = vcvtnq_s32_f32(vmulq_f32(vld1q_f32(xb + j + 8), vinv));
            int32x4_t i3 = vcvtnq_s32_f32(vmulq_f32(vld1q_f32(xb + j + 12), vinv));
            int16x8_t s01 = vcombine_s16(vqmovn_s32(i0), vqmovn_s32(i1));
            int16x8_t s23 = vcombine_s16(vqmovn_s32(i2), vqmovn_s32(i3));
            int8x16_t qv = vcombine_s8(vqmovn_s16(s01), vqmovn_s16(s23));
            vst1q_s8(qb + j, qv);
            vsum = vpadalq_s16(vsum, vpaddlq_s8(qv));
        }
        sum = vaddvq_s32(vsum);
#else
        for (int j = 0; j < 128; ++j) {
            int q = static_cast<int>(std::lrintf(xb[j] * inv));
            if (q > 127) q = 127;
            else if (q < -127) q = -127;
            qb[j] = static_cast<int8_t>(q);
            sum += q;
        }
#endif
        x_sums8[b] = sum * 8;
    }
}

#if defined(__aarch64__)
__attribute__((target("dotprod")))
void gemv_i8_sdot(
    const int8_t* w,
    const float* scales,
    const int32_t* row_sums,
    int out_dim,
    int in_dim,
    const int8_t* qx,
    QuantAct qa,
    float* out
) {
    const size_t stride = static_cast<size_t>(in_dim);
    int r = 0;
    for (; r + 4 <= out_dim; r += 4) {
        const int8_t* w0 = w + static_cast<size_t>(r + 0) * stride;
        const int8_t* w1 = w + static_cast<size_t>(r + 1) * stride;
        const int8_t* w2 = w + static_cast<size_t>(r + 2) * stride;
        const int8_t* w3 = w + static_cast<size_t>(r + 3) * stride;
        int32x4_t a0 = vdupq_n_s32(0);
        int32x4_t a1 = vdupq_n_s32(0);
        int32x4_t a2 = vdupq_n_s32(0);
        int32x4_t a3 = vdupq_n_s32(0);
        int j = 0;
        for (; j + 16 <= in_dim; j += 16) {
            __builtin_prefetch(w0 + j + 128, 0, 0);
            __builtin_prefetch(w1 + j + 128, 0, 0);
            __builtin_prefetch(w2 + j + 128, 0, 0);
            __builtin_prefetch(w3 + j + 128, 0, 0);
            int8x16_t vx = vld1q_s8(qx + j);
            a0 = vdotq_s32(a0, vld1q_s8(w0 + j), vx);
            a1 = vdotq_s32(a1, vld1q_s8(w1 + j), vx);
            a2 = vdotq_s32(a2, vld1q_s8(w2 + j), vx);
            a3 = vdotq_s32(a3, vld1q_s8(w3 + j), vx);
        }
        int32x4_t p01 = vpaddq_s32(a0, a1);
        int32x4_t p23 = vpaddq_s32(a2, a3);
        int32x4_t sums = vpaddq_s32(p01, p23);
        int32x4_t rsums = vld1q_s32(row_sums + r);
        float32x4_t fsum = vcvtq_f32_s32(vmlsq_n_s32(sums, rsums, qa.zp_shifted));
        float32x4_t sc = vmulq_n_f32(vld1q_f32(scales + r), qa.scale);
        vst1q_f32(out + r, vmulq_f32(fsum, sc));
    }
    for (; r < out_dim; ++r) {
        const int8_t* wr = w + static_cast<size_t>(r) * stride;
        int32x4_t acc = vdupq_n_s32(0);
        for (int j = 0; j + 16 <= in_dim; j += 16) {
            acc = vdotq_s32(acc, vld1q_s8(wr + j), vld1q_s8(qx + j));
        }
        out[r] = static_cast<float>(vaddvq_s32(acc) - qa.zp_shifted * row_sums[r]) * (scales[r] * qa.scale);
    }
}

__attribute__((target("dotprod")))
inline int32x4_t dot128_q4_sdot(
    const uint8_t* p,
    uint8x16_t m0f,
    int8x16_t x0, int8x16_t x1, int8x16_t x2, int8x16_t x3,
    int8x16_t x4, int8x16_t x5, int8x16_t x6, int8x16_t x7
) {
    uint8x16_t v0 = vld1q_u8(p + 0);
    uint8x16_t v1 = vld1q_u8(p + 16);
    uint8x16_t v2 = vld1q_u8(p + 32);
    uint8x16_t v3 = vld1q_u8(p + 48);
    int32x4_t acc = vdupq_n_s32(0);
    acc = vdotq_s32(acc, vreinterpretq_s8_u8(vandq_u8(v0, m0f)), x0);
    acc = vdotq_s32(acc, vreinterpretq_s8_u8(vandq_u8(v1, m0f)), x1);
    acc = vdotq_s32(acc, vreinterpretq_s8_u8(vandq_u8(v2, m0f)), x2);
    acc = vdotq_s32(acc, vreinterpretq_s8_u8(vandq_u8(v3, m0f)), x3);
    acc = vdotq_s32(acc, vreinterpretq_s8_u8(vshrq_n_u8(v0, 4)), x4);
    acc = vdotq_s32(acc, vreinterpretq_s8_u8(vshrq_n_u8(v1, 4)), x5);
    acc = vdotq_s32(acc, vreinterpretq_s8_u8(vshrq_n_u8(v2, 4)), x6);
    acc = vdotq_s32(acc, vreinterpretq_s8_u8(vshrq_n_u8(v3, 4)), x7);
    return acc;
}

__attribute__((target("dotprod")))
void gemv_q4_sdot(
    const uint8_t* w_q4,
    const float* scales,
    int out_dim,
    int in_dim,
    const int8_t* qx,
    const float* x_scales,
    const int32_t* x_sums8,
    float* out
) {
    const int nb = in_dim / 128;
    const size_t row_bytes = static_cast<size_t>(nb) * 64;
    const uint8x16_t m0f = vdupq_n_u8(0x0Fu);
    int r = 0;
    for (; r + 4 <= out_dim; r += 4) {
        const uint8_t* w0 = w_q4 + static_cast<size_t>(r + 0) * row_bytes;
        const uint8_t* w1 = w_q4 + static_cast<size_t>(r + 1) * row_bytes;
        const uint8_t* w2 = w_q4 + static_cast<size_t>(r + 2) * row_bytes;
        const uint8_t* w3 = w_q4 + static_cast<size_t>(r + 3) * row_bytes;
        const float* s0 = scales + static_cast<size_t>(r + 0) * nb;
        const float* s1 = scales + static_cast<size_t>(r + 1) * nb;
        const float* s2 = scales + static_cast<size_t>(r + 2) * nb;
        const float* s3 = scales + static_cast<size_t>(r + 3) * nb;
        float sum0 = 0.0f;
        float sum1 = 0.0f;
        float sum2 = 0.0f;
        float sum3 = 0.0f;
        for (int b = 0; b < nb; ++b) {
            const int8_t* xb = qx + b * 128;
            int8x16_t x0 = vld1q_s8(xb + 0);
            int8x16_t x1 = vld1q_s8(xb + 16);
            int8x16_t x2 = vld1q_s8(xb + 32);
            int8x16_t x3 = vld1q_s8(xb + 48);
            int8x16_t x4 = vld1q_s8(xb + 64);
            int8x16_t x5 = vld1q_s8(xb + 80);
            int8x16_t x6 = vld1q_s8(xb + 96);
            int8x16_t x7 = vld1q_s8(xb + 112);

            const uint8_t* p0 = w0 + b * 64;
            const uint8_t* p1 = w1 + b * 64;
            const uint8_t* p2 = w2 + b * 64;
            const uint8_t* p3 = w3 + b * 64;
            __builtin_prefetch(p0 + 128, 0, 0);
            __builtin_prefetch(p1 + 128, 0, 0);
            __builtin_prefetch(p2 + 128, 0, 0);
            __builtin_prefetch(p3 + 128, 0, 0);

            int32x4_t a0 = dot128_q4_sdot(p0, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t a1 = dot128_q4_sdot(p1, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t a2 = dot128_q4_sdot(p2, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t a3 = dot128_q4_sdot(p3, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t dots = vpaddq_s32(vpaddq_s32(a0, a1), vpaddq_s32(a2, a3));
            dots = vsubq_s32(dots, vdupq_n_s32(x_sums8[b]));
            const float xs = x_scales[b];
            sum0 += static_cast<float>(vgetq_lane_s32(dots, 0)) * (s0[b] * xs);
            sum1 += static_cast<float>(vgetq_lane_s32(dots, 1)) * (s1[b] * xs);
            sum2 += static_cast<float>(vgetq_lane_s32(dots, 2)) * (s2[b] * xs);
            sum3 += static_cast<float>(vgetq_lane_s32(dots, 3)) * (s3[b] * xs);
        }
        out[r + 0] = sum0;
        out[r + 1] = sum1;
        out[r + 2] = sum2;
        out[r + 3] = sum3;
    }
    for (; r < out_dim; ++r) {
        const uint8_t* wr = w_q4 + static_cast<size_t>(r) * row_bytes;
        const float* sr = scales + static_cast<size_t>(r) * nb;
        float sum = 0.0f;
        for (int b = 0; b < nb; ++b) {
            const int8_t* xb = qx + b * 128;
            const uint8_t* p = wr + b * 64;
            uint8x16_t v0 = vld1q_u8(p + 0);
            uint8x16_t v1 = vld1q_u8(p + 16);
            uint8x16_t v2 = vld1q_u8(p + 32);
            uint8x16_t v3 = vld1q_u8(p + 48);
            int32x4_t acc = vdupq_n_s32(0);
            acc = vdotq_s32(acc, vreinterpretq_s8_u8(vandq_u8(v0, m0f)), vld1q_s8(xb + 0));
            acc = vdotq_s32(acc, vreinterpretq_s8_u8(vandq_u8(v1, m0f)), vld1q_s8(xb + 16));
            acc = vdotq_s32(acc, vreinterpretq_s8_u8(vandq_u8(v2, m0f)), vld1q_s8(xb + 32));
            acc = vdotq_s32(acc, vreinterpretq_s8_u8(vandq_u8(v3, m0f)), vld1q_s8(xb + 48));
            acc = vdotq_s32(acc, vreinterpretq_s8_u8(vshrq_n_u8(v0, 4)), vld1q_s8(xb + 64));
            acc = vdotq_s32(acc, vreinterpretq_s8_u8(vshrq_n_u8(v1, 4)), vld1q_s8(xb + 80));
            acc = vdotq_s32(acc, vreinterpretq_s8_u8(vshrq_n_u8(v2, 4)), vld1q_s8(xb + 96));
            acc = vdotq_s32(acc, vreinterpretq_s8_u8(vshrq_n_u8(v3, 4)), vld1q_s8(xb + 112));
            sum += static_cast<float>(vaddvq_s32(acc) - x_sums8[b]) * (sr[b] * x_scales[b]);
        }
        out[r] = sum;
    }
}

__attribute__((target("dotprod")))
void gemm_ws_sdot(
    const int8_t* w,
    const float* scales,
    const int32_t* row_sums,
    int r0,
    int r1,
    int out_dim,
    int in_dim,
    int batch,
    const int8_t* qx_base,
    const QuantAct* qas,
    float* out_base
) {
    const size_t stride = static_cast<size_t>(in_dim);
    int r = r0;
    for (; r + 4 <= r1; r += 4) {
        const int8_t* w0 = w + static_cast<size_t>(r + 0) * stride;
        const int8_t* w1 = w + static_cast<size_t>(r + 1) * stride;
        const int8_t* w2 = w + static_cast<size_t>(r + 2) * stride;
        const int8_t* w3 = w + static_cast<size_t>(r + 3) * stride;
        const float s0 = scales[r + 0], s1 = scales[r + 1], s2 = scales[r + 2], s3 = scales[r + 3];
        const int32_t rs0 = row_sums[r + 0], rs1 = row_sums[r + 1], rs2 = row_sums[r + 2], rs3 = row_sums[r + 3];
        int b = 0;
        for (; b + 4 <= batch; b += 4) {
            const int8_t* x0 = qx_base + static_cast<size_t>(b + 0) * stride;
            const int8_t* x1 = qx_base + static_cast<size_t>(b + 1) * stride;
            const int8_t* x2 = qx_base + static_cast<size_t>(b + 2) * stride;
            const int8_t* x3 = qx_base + static_cast<size_t>(b + 3) * stride;
            int32x4_t c00 = vdupq_n_s32(0), c01 = vdupq_n_s32(0), c02 = vdupq_n_s32(0), c03 = vdupq_n_s32(0);
            int32x4_t c10 = vdupq_n_s32(0), c11 = vdupq_n_s32(0), c12 = vdupq_n_s32(0), c13 = vdupq_n_s32(0);
            int32x4_t c20 = vdupq_n_s32(0), c21 = vdupq_n_s32(0), c22 = vdupq_n_s32(0), c23 = vdupq_n_s32(0);
            int32x4_t c30 = vdupq_n_s32(0), c31 = vdupq_n_s32(0), c32 = vdupq_n_s32(0), c33 = vdupq_n_s32(0);
            for (int j = 0; j + 16 <= in_dim; j += 16) {
                int8x16_t vw0 = vld1q_s8(w0 + j);
                int8x16_t vw1 = vld1q_s8(w1 + j);
                int8x16_t vw2 = vld1q_s8(w2 + j);
                int8x16_t vw3 = vld1q_s8(w3 + j);
                int8x16_t vx0 = vld1q_s8(x0 + j);
                c00 = vdotq_s32(c00, vw0, vx0); c10 = vdotq_s32(c10, vw1, vx0);
                c20 = vdotq_s32(c20, vw2, vx0); c30 = vdotq_s32(c30, vw3, vx0);
                int8x16_t vx1 = vld1q_s8(x1 + j);
                c01 = vdotq_s32(c01, vw0, vx1); c11 = vdotq_s32(c11, vw1, vx1);
                c21 = vdotq_s32(c21, vw2, vx1); c31 = vdotq_s32(c31, vw3, vx1);
                int8x16_t vx2 = vld1q_s8(x2 + j);
                c02 = vdotq_s32(c02, vw0, vx2); c12 = vdotq_s32(c12, vw1, vx2);
                c22 = vdotq_s32(c22, vw2, vx2); c32 = vdotq_s32(c32, vw3, vx2);
                int8x16_t vx3 = vld1q_s8(x3 + j);
                c03 = vdotq_s32(c03, vw0, vx3); c13 = vdotq_s32(c13, vw1, vx3);
                c23 = vdotq_s32(c23, vw2, vx3); c33 = vdotq_s32(c33, vw3, vx3);
            }
            const int32x4_t vrs = {rs0, rs1, rs2, rs3};
            const float32x4_t vs = {s0, s1, s2, s3};
            auto store_col = [&](int bi, int32x4_t a0, int32x4_t a1, int32x4_t a2, int32x4_t a3) {
                int32x4_t sums = vpaddq_s32(vpaddq_s32(a0, a1), vpaddq_s32(a2, a3));
                float32x4_t f = vcvtq_f32_s32(vmlsq_n_s32(sums, vrs, qas[bi].zp_shifted));
                vst1q_f32(out_base + static_cast<size_t>(bi) * out_dim + r, vmulq_f32(f, vmulq_n_f32(vs, qas[bi].scale)));
            };
            store_col(b + 0, c00, c10, c20, c30);
            store_col(b + 1, c01, c11, c21, c31);
            store_col(b + 2, c02, c12, c22, c32);
            store_col(b + 3, c03, c13, c23, c33);
        }
        for (; b < batch; ++b) {
            const int8_t* x0 = qx_base + static_cast<size_t>(b) * stride;
            int32x4_t c0 = vdupq_n_s32(0), c1 = vdupq_n_s32(0), c2 = vdupq_n_s32(0), c3 = vdupq_n_s32(0);
            for (int j = 0; j + 16 <= in_dim; j += 16) {
                int8x16_t vx0 = vld1q_s8(x0 + j);
                c0 = vdotq_s32(c0, vld1q_s8(w0 + j), vx0);
                c1 = vdotq_s32(c1, vld1q_s8(w1 + j), vx0);
                c2 = vdotq_s32(c2, vld1q_s8(w2 + j), vx0);
                c3 = vdotq_s32(c3, vld1q_s8(w3 + j), vx0);
            }
            int32x4_t sums = vpaddq_s32(vpaddq_s32(c0, c1), vpaddq_s32(c2, c3));
            const int32x4_t vrs = {rs0, rs1, rs2, rs3};
            const float32x4_t vs = {s0, s1, s2, s3};
            float32x4_t f = vcvtq_f32_s32(vmlsq_n_s32(sums, vrs, qas[b].zp_shifted));
            vst1q_f32(out_base + static_cast<size_t>(b) * out_dim + r, vmulq_f32(f, vmulq_n_f32(vs, qas[b].scale)));
        }
    }
    for (; r < r1; ++r) {
        const int8_t* wr = w + static_cast<size_t>(r) * stride;
        const float sr = scales[r];
        const int32_t rs = row_sums[r];
        for (int b = 0; b < batch; ++b) {
            const int8_t* x0 = qx_base + static_cast<size_t>(b) * stride;
            int32x4_t c0 = vdupq_n_s32(0);
            for (int j = 0; j + 16 <= in_dim; j += 16) {
                c0 = vdotq_s32(c0, vld1q_s8(wr + j), vld1q_s8(x0 + j));
            }
            out_base[static_cast<size_t>(b) * out_dim + r] =
                static_cast<float>(vaddvq_s32(c0) - qas[b].zp_shifted * rs) * (sr * qas[b].scale);
        }
    }
}

__attribute__((target("i8mm")))
void gemm_prepacked_i8mm(
    const int8_t* w_i8mm,
    const float* scales,
    const int32_t* row_sums,
    int r0,
    int r1,
    int out_dim,
    int in_dim,
    int batch,
    const int8_t* x_pack,
    const QuantAct* qas,
    float* out_base
) {
    const int k_tiles = in_dim / 8;
    const size_t tile_stride = static_cast<size_t>(k_tiles) * 16;
    const int b_pairs = batch / 2;
    const bool has_tail_b = (batch & 1) != 0;

    int r = r0;
    for (; r + 4 <= r1; r += 4) {
        const int8_t* wp0 = w_i8mm + static_cast<size_t>(r / 2 + 0) * tile_stride;
        const int8_t* wp1 = w_i8mm + static_cast<size_t>(r / 2 + 1) * tile_stride;
        const float s0 = scales[r + 0], s1 = scales[r + 1], s2 = scales[r + 2], s3 = scales[r + 3];
        const int32_t rs0 = row_sums[r + 0], rs1 = row_sums[r + 1], rs2 = row_sums[r + 2], rs3 = row_sums[r + 3];

        int bp = 0;
        for (; bp + 2 <= b_pairs; bp += 2) {
            const int8_t* xp0 = x_pack + static_cast<size_t>(bp + 0) * tile_stride;
            const int8_t* xp1 = x_pack + static_cast<size_t>(bp + 1) * tile_stride;
            int32x4_t c00 = vdupq_n_s32(0), c01 = vdupq_n_s32(0);
            int32x4_t c10 = vdupq_n_s32(0), c11 = vdupq_n_s32(0);
            for (int kt = 0; kt < k_tiles; ++kt) {
                int8x16_t va0 = vld1q_s8(wp0 + kt * 16);
                int8x16_t va1 = vld1q_s8(wp1 + kt * 16);
                int8x16_t vb0 = vld1q_s8(xp0 + kt * 16);
                int8x16_t vb1 = vld1q_s8(xp1 + kt * 16);
                c00 = vmmlaq_s32(c00, va0, vb0);
                c01 = vmmlaq_s32(c01, va0, vb1);
                c10 = vmmlaq_s32(c10, va1, vb0);
                c11 = vmmlaq_s32(c11, va1, vb1);
            }
            const int b0 = bp * 2, b1 = b0 + 1, b2 = b0 + 2, b3 = b0 + 3;
            float* o0 = out_base + static_cast<size_t>(b0) * out_dim + r;
            float* o1 = out_base + static_cast<size_t>(b1) * out_dim + r;
            float* o2 = out_base + static_cast<size_t>(b2) * out_dim + r;
            float* o3 = out_base + static_cast<size_t>(b3) * out_dim + r;
            o0[0] = static_cast<float>(vgetq_lane_s32(c00, 0) - qas[b0].zp_shifted * rs0) * (s0 * qas[b0].scale);
            o1[0] = static_cast<float>(vgetq_lane_s32(c00, 1) - qas[b1].zp_shifted * rs0) * (s0 * qas[b1].scale);
            o0[1] = static_cast<float>(vgetq_lane_s32(c00, 2) - qas[b0].zp_shifted * rs1) * (s1 * qas[b0].scale);
            o1[1] = static_cast<float>(vgetq_lane_s32(c00, 3) - qas[b1].zp_shifted * rs1) * (s1 * qas[b1].scale);
            o0[2] = static_cast<float>(vgetq_lane_s32(c10, 0) - qas[b0].zp_shifted * rs2) * (s2 * qas[b0].scale);
            o1[2] = static_cast<float>(vgetq_lane_s32(c10, 1) - qas[b1].zp_shifted * rs2) * (s2 * qas[b1].scale);
            o0[3] = static_cast<float>(vgetq_lane_s32(c10, 2) - qas[b0].zp_shifted * rs3) * (s3 * qas[b0].scale);
            o1[3] = static_cast<float>(vgetq_lane_s32(c10, 3) - qas[b1].zp_shifted * rs3) * (s3 * qas[b1].scale);

            o2[0] = static_cast<float>(vgetq_lane_s32(c01, 0) - qas[b2].zp_shifted * rs0) * (s0 * qas[b2].scale);
            o3[0] = static_cast<float>(vgetq_lane_s32(c01, 1) - qas[b3].zp_shifted * rs0) * (s0 * qas[b3].scale);
            o2[1] = static_cast<float>(vgetq_lane_s32(c01, 2) - qas[b2].zp_shifted * rs1) * (s1 * qas[b2].scale);
            o3[1] = static_cast<float>(vgetq_lane_s32(c01, 3) - qas[b3].zp_shifted * rs1) * (s1 * qas[b3].scale);
            o2[2] = static_cast<float>(vgetq_lane_s32(c11, 0) - qas[b2].zp_shifted * rs2) * (s2 * qas[b2].scale);
            o3[2] = static_cast<float>(vgetq_lane_s32(c11, 1) - qas[b3].zp_shifted * rs2) * (s2 * qas[b3].scale);
            o2[3] = static_cast<float>(vgetq_lane_s32(c11, 2) - qas[b2].zp_shifted * rs3) * (s3 * qas[b2].scale);
            o3[3] = static_cast<float>(vgetq_lane_s32(c11, 3) - qas[b3].zp_shifted * rs3) * (s3 * qas[b3].scale);
        }
        for (; bp < b_pairs; ++bp) {
            const int8_t* xp0 = x_pack + static_cast<size_t>(bp) * tile_stride;
            int32x4_t c00 = vdupq_n_s32(0), c10 = vdupq_n_s32(0);
            for (int kt = 0; kt < k_tiles; ++kt) {
                int8x16_t vb0 = vld1q_s8(xp0 + kt * 16);
                c00 = vmmlaq_s32(c00, vld1q_s8(wp0 + kt * 16), vb0);
                c10 = vmmlaq_s32(c10, vld1q_s8(wp1 + kt * 16), vb0);
            }
            const int b0 = bp * 2, b1 = b0 + 1;
            float* o0 = out_base + static_cast<size_t>(b0) * out_dim + r;
            float* o1 = out_base + static_cast<size_t>(b1) * out_dim + r;
            o0[0] = static_cast<float>(vgetq_lane_s32(c00, 0) - qas[b0].zp_shifted * rs0) * (s0 * qas[b0].scale);
            o1[0] = static_cast<float>(vgetq_lane_s32(c00, 1) - qas[b1].zp_shifted * rs0) * (s0 * qas[b1].scale);
            o0[1] = static_cast<float>(vgetq_lane_s32(c00, 2) - qas[b0].zp_shifted * rs1) * (s1 * qas[b0].scale);
            o1[1] = static_cast<float>(vgetq_lane_s32(c00, 3) - qas[b1].zp_shifted * rs1) * (s1 * qas[b1].scale);
            o0[2] = static_cast<float>(vgetq_lane_s32(c10, 0) - qas[b0].zp_shifted * rs2) * (s2 * qas[b0].scale);
            o1[2] = static_cast<float>(vgetq_lane_s32(c10, 1) - qas[b1].zp_shifted * rs2) * (s2 * qas[b1].scale);
            o0[3] = static_cast<float>(vgetq_lane_s32(c10, 2) - qas[b0].zp_shifted * rs3) * (s3 * qas[b0].scale);
            o1[3] = static_cast<float>(vgetq_lane_s32(c10, 3) - qas[b1].zp_shifted * rs3) * (s3 * qas[b1].scale);
        }
        if (has_tail_b) {
            const int b0 = b_pairs * 2;
            const int8_t* xp_last = x_pack + static_cast<size_t>(b_pairs) * tile_stride;
            int32x4_t c00 = vdupq_n_s32(0), c10 = vdupq_n_s32(0);
            for (int kt = 0; kt < k_tiles; ++kt) {
                int8x16_t vb0 = vld1q_s8(xp_last + kt * 16);
                c00 = vmmlaq_s32(c00, vld1q_s8(wp0 + kt * 16), vb0);
                c10 = vmmlaq_s32(c10, vld1q_s8(wp1 + kt * 16), vb0);
            }
            float* o0 = out_base + static_cast<size_t>(b0) * out_dim + r;
            o0[0] = static_cast<float>(vgetq_lane_s32(c00, 0) - qas[b0].zp_shifted * rs0) * (s0 * qas[b0].scale);
            o0[1] = static_cast<float>(vgetq_lane_s32(c00, 2) - qas[b0].zp_shifted * rs1) * (s1 * qas[b0].scale);
            o0[2] = static_cast<float>(vgetq_lane_s32(c10, 0) - qas[b0].zp_shifted * rs2) * (s2 * qas[b0].scale);
            o0[3] = static_cast<float>(vgetq_lane_s32(c10, 2) - qas[b0].zp_shifted * rs3) * (s3 * qas[b0].scale);
        }
    }
    for (; r + 2 <= r1; r += 2) {
        const int8_t* wp0 = w_i8mm + static_cast<size_t>(r / 2) * tile_stride;
        const float s0 = scales[r + 0], s1 = scales[r + 1];
        const int32_t rs0 = row_sums[r + 0], rs1 = row_sums[r + 1];
        for (int bp = 0; bp < b_pairs; ++bp) {
            const int8_t* xp0 = x_pack + static_cast<size_t>(bp) * tile_stride;
            int32x4_t c00 = vdupq_n_s32(0);
            for (int kt = 0; kt < k_tiles; ++kt) {
                c00 = vmmlaq_s32(c00, vld1q_s8(wp0 + kt * 16), vld1q_s8(xp0 + kt * 16));
            }
            const int b0 = bp * 2, b1 = b0 + 1;
            out_base[static_cast<size_t>(b0) * out_dim + r + 0] = static_cast<float>(vgetq_lane_s32(c00, 0) - qas[b0].zp_shifted * rs0) * (s0 * qas[b0].scale);
            out_base[static_cast<size_t>(b1) * out_dim + r + 0] = static_cast<float>(vgetq_lane_s32(c00, 1) - qas[b1].zp_shifted * rs0) * (s0 * qas[b1].scale);
            out_base[static_cast<size_t>(b0) * out_dim + r + 1] = static_cast<float>(vgetq_lane_s32(c00, 2) - qas[b0].zp_shifted * rs1) * (s1 * qas[b0].scale);
            out_base[static_cast<size_t>(b1) * out_dim + r + 1] = static_cast<float>(vgetq_lane_s32(c00, 3) - qas[b1].zp_shifted * rs1) * (s1 * qas[b1].scale);
        }
        if (has_tail_b) {
            const int b0 = b_pairs * 2;
            const int8_t* xp_last = x_pack + static_cast<size_t>(b_pairs) * tile_stride;
            int32x4_t c00 = vdupq_n_s32(0);
            for (int kt = 0; kt < k_tiles; ++kt) {
                c00 = vmmlaq_s32(c00, vld1q_s8(wp0 + kt * 16), vld1q_s8(xp_last + kt * 16));
            }
            out_base[static_cast<size_t>(b0) * out_dim + r + 0] = static_cast<float>(vgetq_lane_s32(c00, 0) - qas[b0].zp_shifted * rs0) * (s0 * qas[b0].scale);
            out_base[static_cast<size_t>(b0) * out_dim + r + 1] = static_cast<float>(vgetq_lane_s32(c00, 2) - qas[b0].zp_shifted * rs1) * (s1 * qas[b0].scale);
        }
    }
}

inline void unpack_q4_pair_block128_i8mm(const uint8_t* w0, const uint8_t* w1, int8_t* dst256) {
    const uint8x16_t m0f = vdupq_n_u8(0x0Fu);
    for (int g = 0; g < 4; ++g) {
        uint8x16_t a = vld1q_u8(w0 + g * 16);
        uint8x16_t b = vld1q_u8(w1 + g * 16);
        int8x16_t alo = vreinterpretq_s8_u8(vandq_u8(a, m0f));
        int8x16_t blo = vreinterpretq_s8_u8(vandq_u8(b, m0f));
        int8x16_t ahi = vreinterpretq_s8_u8(vshrq_n_u8(a, 4));
        int8x16_t bhi = vreinterpretq_s8_u8(vshrq_n_u8(b, 4));
        vst1q_s8(dst256 + (g * 2 + 0) * 16, vcombine_s8(vget_low_s8(alo), vget_low_s8(blo)));
        vst1q_s8(dst256 + (g * 2 + 1) * 16, vcombine_s8(vget_high_s8(alo), vget_high_s8(blo)));
        vst1q_s8(dst256 + (8 + g * 2 + 0) * 16, vcombine_s8(vget_low_s8(ahi), vget_low_s8(bhi)));
        vst1q_s8(dst256 + (8 + g * 2 + 1) * 16, vcombine_s8(vget_high_s8(ahi), vget_high_s8(bhi)));
    }
}

__attribute__((target("i8mm")))
void gemm_q4_i8mm_slice(
    const uint8_t* w_q4,
    const float* scales,
    int r0,
    int r1,
    int out_dim,
    int in_dim,
    int batch,
    const int8_t* x_pack,
    const float* x_scales,
    const int32_t* x_sums8,
    float* out_base
) {
    const int nb = in_dim / 128;
    const size_t row_bytes = static_cast<size_t>(nb) * 64;
    const size_t blk_pack_stride = 16 * 16;
    const size_t tok_pack_stride = static_cast<size_t>(nb) * blk_pack_stride;
    const int b_pairs = batch / 2;
    const bool has_tail_b = (batch & 1) != 0;

    alignas(64) int8_t wp0[256];
    alignas(64) int8_t wp1[256];

    for (int b = 0; b < batch; ++b) {
        std::memset(out_base + static_cast<size_t>(b) * out_dim + r0, 0, static_cast<size_t>(r1 - r0) * sizeof(float));
    }

    int r = r0;
    for (; r + 4 <= r1; r += 4) {
        const uint8_t* wr0 = w_q4 + static_cast<size_t>(r + 0) * row_bytes;
        const uint8_t* wr1 = w_q4 + static_cast<size_t>(r + 1) * row_bytes;
        const uint8_t* wr2 = w_q4 + static_cast<size_t>(r + 2) * row_bytes;
        const uint8_t* wr3 = w_q4 + static_cast<size_t>(r + 3) * row_bytes;
        const float* sc0 = scales + static_cast<size_t>(r + 0) * nb;
        const float* sc1 = scales + static_cast<size_t>(r + 1) * nb;
        const float* sc2 = scales + static_cast<size_t>(r + 2) * nb;
        const float* sc3 = scales + static_cast<size_t>(r + 3) * nb;

        for (int blk = 0; blk < nb; ++blk) {
            unpack_q4_pair_block128_i8mm(wr0 + blk * 64, wr1 + blk * 64, wp0);
            unpack_q4_pair_block128_i8mm(wr2 + blk * 64, wr3 + blk * 64, wp1);
            const float s0 = sc0[blk], s1 = sc1[blk], s2 = sc2[blk], s3 = sc3[blk];

            int bp = 0;
            for (; bp + 2 <= b_pairs; bp += 2) {
                const int8_t* xp0 = x_pack + static_cast<size_t>(bp + 0) * tok_pack_stride + static_cast<size_t>(blk) * blk_pack_stride;
                const int8_t* xp1 = x_pack + static_cast<size_t>(bp + 1) * tok_pack_stride + static_cast<size_t>(blk) * blk_pack_stride;
                int32x4_t c00 = vdupq_n_s32(0), c01 = vdupq_n_s32(0);
                int32x4_t c10 = vdupq_n_s32(0), c11 = vdupq_n_s32(0);
                for (int kt = 0; kt < 16; ++kt) {
                    int8x16_t va0 = vld1q_s8(wp0 + kt * 16);
                    int8x16_t va1 = vld1q_s8(wp1 + kt * 16);
                    int8x16_t vb0 = vld1q_s8(xp0 + kt * 16);
                    int8x16_t vb1 = vld1q_s8(xp1 + kt * 16);
                    c00 = vmmlaq_s32(c00, va0, vb0);
                    c01 = vmmlaq_s32(c01, va0, vb1);
                    c10 = vmmlaq_s32(c10, va1, vb0);
                    c11 = vmmlaq_s32(c11, va1, vb1);
                }
                const int b0 = bp * 2, b1 = b0 + 1, b2 = b0 + 2, b3 = b0 + 3;
                const float xs0 = x_scales[b0 * nb + blk], xs1 = x_scales[b1 * nb + blk];
                const float xs2 = x_scales[b2 * nb + blk], xs3 = x_scales[b3 * nb + blk];
                const int32_t xm0 = x_sums8[b0 * nb + blk], xm1 = x_sums8[b1 * nb + blk];
                const int32_t xm2 = x_sums8[b2 * nb + blk], xm3 = x_sums8[b3 * nb + blk];
                float* o0 = out_base + static_cast<size_t>(b0) * out_dim + r;
                float* o1 = out_base + static_cast<size_t>(b1) * out_dim + r;
                float* o2 = out_base + static_cast<size_t>(b2) * out_dim + r;
                float* o3 = out_base + static_cast<size_t>(b3) * out_dim + r;
                o0[0] += static_cast<float>(vgetq_lane_s32(c00, 0) - xm0) * (s0 * xs0);
                o1[0] += static_cast<float>(vgetq_lane_s32(c00, 1) - xm1) * (s0 * xs1);
                o0[1] += static_cast<float>(vgetq_lane_s32(c00, 2) - xm0) * (s1 * xs0);
                o1[1] += static_cast<float>(vgetq_lane_s32(c00, 3) - xm1) * (s1 * xs1);
                o0[2] += static_cast<float>(vgetq_lane_s32(c10, 0) - xm0) * (s2 * xs0);
                o1[2] += static_cast<float>(vgetq_lane_s32(c10, 1) - xm1) * (s2 * xs1);
                o0[3] += static_cast<float>(vgetq_lane_s32(c10, 2) - xm0) * (s3 * xs0);
                o1[3] += static_cast<float>(vgetq_lane_s32(c10, 3) - xm1) * (s3 * xs1);

                o2[0] += static_cast<float>(vgetq_lane_s32(c01, 0) - xm2) * (s0 * xs2);
                o3[0] += static_cast<float>(vgetq_lane_s32(c01, 1) - xm3) * (s0 * xs3);
                o2[1] += static_cast<float>(vgetq_lane_s32(c01, 2) - xm2) * (s1 * xs2);
                o3[1] += static_cast<float>(vgetq_lane_s32(c01, 3) - xm3) * (s1 * xs3);
                o2[2] += static_cast<float>(vgetq_lane_s32(c11, 0) - xm2) * (s2 * xs2);
                o3[2] += static_cast<float>(vgetq_lane_s32(c11, 1) - xm3) * (s2 * xs3);
                o2[3] += static_cast<float>(vgetq_lane_s32(c11, 2) - xm2) * (s3 * xs2);
                o3[3] += static_cast<float>(vgetq_lane_s32(c11, 3) - xm3) * (s3 * xs3);
            }
            for (; bp < b_pairs; ++bp) {
                const int8_t* xp0 = x_pack + static_cast<size_t>(bp) * tok_pack_stride + static_cast<size_t>(blk) * blk_pack_stride;
                int32x4_t c00 = vdupq_n_s32(0), c10 = vdupq_n_s32(0);
                for (int kt = 0; kt < 16; ++kt) {
                    int8x16_t vb0 = vld1q_s8(xp0 + kt * 16);
                    c00 = vmmlaq_s32(c00, vld1q_s8(wp0 + kt * 16), vb0);
                    c10 = vmmlaq_s32(c10, vld1q_s8(wp1 + kt * 16), vb0);
                }
                const int b0 = bp * 2, b1 = b0 + 1;
                const float xs0 = x_scales[b0 * nb + blk], xs1 = x_scales[b1 * nb + blk];
                const int32_t xm0 = x_sums8[b0 * nb + blk], xm1 = x_sums8[b1 * nb + blk];
                float* o0 = out_base + static_cast<size_t>(b0) * out_dim + r;
                float* o1 = out_base + static_cast<size_t>(b1) * out_dim + r;
                o0[0] += static_cast<float>(vgetq_lane_s32(c00, 0) - xm0) * (s0 * xs0);
                o1[0] += static_cast<float>(vgetq_lane_s32(c00, 1) - xm1) * (s0 * xs1);
                o0[1] += static_cast<float>(vgetq_lane_s32(c00, 2) - xm0) * (s1 * xs0);
                o1[1] += static_cast<float>(vgetq_lane_s32(c00, 3) - xm1) * (s1 * xs1);
                o0[2] += static_cast<float>(vgetq_lane_s32(c10, 0) - xm0) * (s2 * xs0);
                o1[2] += static_cast<float>(vgetq_lane_s32(c10, 1) - xm1) * (s2 * xs1);
                o0[3] += static_cast<float>(vgetq_lane_s32(c10, 2) - xm0) * (s3 * xs0);
                o1[3] += static_cast<float>(vgetq_lane_s32(c10, 3) - xm1) * (s3 * xs1);
            }
            if (has_tail_b) {
                const int b0 = b_pairs * 2;
                const int8_t* xp0 = x_pack + static_cast<size_t>(b_pairs) * tok_pack_stride + static_cast<size_t>(blk) * blk_pack_stride;
                int32x4_t c00 = vdupq_n_s32(0), c10 = vdupq_n_s32(0);
                for (int kt = 0; kt < 16; ++kt) {
                    int8x16_t vb0 = vld1q_s8(xp0 + kt * 16);
                    c00 = vmmlaq_s32(c00, vld1q_s8(wp0 + kt * 16), vb0);
                    c10 = vmmlaq_s32(c10, vld1q_s8(wp1 + kt * 16), vb0);
                }
                const float xs0 = x_scales[b0 * nb + blk];
                const int32_t xm0 = x_sums8[b0 * nb + blk];
                float* o0 = out_base + static_cast<size_t>(b0) * out_dim + r;
                o0[0] += static_cast<float>(vgetq_lane_s32(c00, 0) - xm0) * (s0 * xs0);
                o0[1] += static_cast<float>(vgetq_lane_s32(c00, 2) - xm0) * (s1 * xs0);
                o0[2] += static_cast<float>(vgetq_lane_s32(c10, 0) - xm0) * (s2 * xs0);
                o0[3] += static_cast<float>(vgetq_lane_s32(c10, 2) - xm0) * (s3 * xs0);
            }
        }
    }
    for (; r + 2 <= r1; r += 2) {
        const uint8_t* wr0 = w_q4 + static_cast<size_t>(r + 0) * row_bytes;
        const uint8_t* wr1 = w_q4 + static_cast<size_t>(r + 1) * row_bytes;
        const float* sc0 = scales + static_cast<size_t>(r + 0) * nb;
        const float* sc1 = scales + static_cast<size_t>(r + 1) * nb;
        for (int blk = 0; blk < nb; ++blk) {
            unpack_q4_pair_block128_i8mm(wr0 + blk * 64, wr1 + blk * 64, wp0);
            const float s0 = sc0[blk], s1 = sc1[blk];
            for (int bp = 0; bp < b_pairs; ++bp) {
                const int8_t* xp0 = x_pack + static_cast<size_t>(bp) * tok_pack_stride + static_cast<size_t>(blk) * blk_pack_stride;
                int32x4_t c00 = vdupq_n_s32(0);
                for (int kt = 0; kt < 16; ++kt) {
                    c00 = vmmlaq_s32(c00, vld1q_s8(wp0 + kt * 16), vld1q_s8(xp0 + kt * 16));
                }
                const int b0 = bp * 2, b1 = b0 + 1;
                const float xs0 = x_scales[b0 * nb + blk], xs1 = x_scales[b1 * nb + blk];
                const int32_t xm0 = x_sums8[b0 * nb + blk], xm1 = x_sums8[b1 * nb + blk];
                out_base[static_cast<size_t>(b0) * out_dim + r + 0] += static_cast<float>(vgetq_lane_s32(c00, 0) - xm0) * (s0 * xs0);
                out_base[static_cast<size_t>(b1) * out_dim + r + 0] += static_cast<float>(vgetq_lane_s32(c00, 1) - xm1) * (s0 * xs1);
                out_base[static_cast<size_t>(b0) * out_dim + r + 1] += static_cast<float>(vgetq_lane_s32(c00, 2) - xm0) * (s1 * xs0);
                out_base[static_cast<size_t>(b1) * out_dim + r + 1] += static_cast<float>(vgetq_lane_s32(c00, 3) - xm1) * (s1 * xs1);
            }
            if (has_tail_b) {
                const int b0 = b_pairs * 2;
                const int8_t* xp0 = x_pack + static_cast<size_t>(b_pairs) * tok_pack_stride + static_cast<size_t>(blk) * blk_pack_stride;
                int32x4_t c00 = vdupq_n_s32(0);
                for (int kt = 0; kt < 16; ++kt) {
                    c00 = vmmlaq_s32(c00, vld1q_s8(wp0 + kt * 16), vld1q_s8(xp0 + kt * 16));
                }
                const float xs0 = x_scales[b0 * nb + blk];
                const int32_t xm0 = x_sums8[b0 * nb + blk];
                out_base[static_cast<size_t>(b0) * out_dim + r + 0] += static_cast<float>(vgetq_lane_s32(c00, 0) - xm0) * (s0 * xs0);
                out_base[static_cast<size_t>(b0) * out_dim + r + 1] += static_cast<float>(vgetq_lane_s32(c00, 2) - xm0) * (s1 * xs0);
            }
        }
    }
}
#endif

void gemv_i8_fallback(
    const int8_t* w,
    const float* scales,
    const int32_t* row_sums,
    int out_dim,
    int in_dim,
    const int8_t* qx,
    QuantAct qa,
    float* out
) {
    const size_t stride = static_cast<size_t>(in_dim);
    for (int r = 0; r < out_dim; ++r) {
        const int8_t* wr = w + static_cast<size_t>(r) * stride;
        int32_t sum = 0;
        int j = 0;
#ifdef VIENEU_BB_NEON
        int32x4_t acc = vdupq_n_s32(0);
        for (; j + 16 <= in_dim; j += 16) {
            int8x16_t vw = vld1q_s8(wr + j);
            int8x16_t vx = vld1q_s8(qx + j);
            acc = vpadalq_s16(acc, vmull_s8(vget_low_s8(vw), vget_low_s8(vx)));
            acc = vpadalq_s16(acc, vmull_s8(vget_high_s8(vw), vget_high_s8(vx)));
        }
#if defined(__aarch64__)
        sum = vaddvq_s32(acc);
#else
        int32_t tmp[4];
        vst1q_s32(tmp, acc);
        sum = tmp[0] + tmp[1] + tmp[2] + tmp[3];
#endif
#endif
        for (; j < in_dim; ++j) sum += static_cast<int32_t>(wr[j]) * static_cast<int32_t>(qx[j]);
        out[r] = static_cast<float>(sum - qa.zp_shifted * row_sums[r]) * (scales[r] * qa.scale);
    }
}

void gemv_q4_fallback(
    const uint8_t* w_q4,
    const float* scales,
    int out_dim,
    int in_dim,
    const int8_t* qx,
    const float* x_scales,
    const int32_t* x_sums8,
    float* out
) {
    const int nb = in_dim / 128;
    const size_t row_bytes = static_cast<size_t>(nb) * 64;
    for (int r = 0; r < out_dim; ++r) {
        const uint8_t* wr = w_q4 + static_cast<size_t>(r) * row_bytes;
        const float* sr = scales + static_cast<size_t>(r) * nb;
        float total = 0.0f;
        for (int b = 0; b < nb; ++b) {
            const uint8_t* p = wr + b * 64;
            const int8_t* xb = qx + b * 128;
            int32_t acc = 0;
            for (int i = 0; i < 64; ++i) {
                uint8_t byte = p[i];
                acc += static_cast<int32_t>(byte & 0x0Fu) * static_cast<int32_t>(xb[i]);
                acc += static_cast<int32_t>(byte >> 4) * static_cast<int32_t>(xb[i + 64]);
            }
            total += static_cast<float>(acc - x_sums8[b]) * (sr[b] * x_scales[b]);
        }
        out[r] = total;
    }
}

void gemv_i8_slice(
    bool has_sdot,
    const int8_t* w,
    const float* scales,
    const int32_t* row_sums,
    int r0,
    int r1,
    int in_dim,
    const int8_t* qx,
    QuantAct qa,
    float* dst
) {
    const int count = r1 - r0;
    const size_t off = static_cast<size_t>(r0) * static_cast<size_t>(in_dim);
#if defined(__aarch64__)
    if (has_sdot) {
        gemv_i8_sdot(w + off, scales + r0, row_sums + r0, count, in_dim, qx, qa, dst);
        return;
    }
#else
    (void)has_sdot;
#endif
    gemv_i8_fallback(w + off, scales + r0, row_sums + r0, count, in_dim, qx, qa, dst);
}

void gemv_q4_slice(
    bool has_sdot,
    const uint8_t* w_q4,
    const float* scales,
    int r0,
    int r1,
    int in_dim,
    const int8_t* qx,
    const float* x_scales,
    const int32_t* x_sums8,
    float* dst
) {
    const int count = r1 - r0;
    const int nb = in_dim / 128;
    const size_t w_off = static_cast<size_t>(r0) * static_cast<size_t>(nb) * 64;
    const size_t s_off = static_cast<size_t>(r0) * static_cast<size_t>(nb);
#if defined(__aarch64__)
    if (has_sdot) {
        gemv_q4_sdot(w_q4 + w_off, scales + s_off, count, in_dim, qx, x_scales, x_sums8, dst);
        return;
    }
#else
    (void)has_sdot;
#endif
    gemv_q4_fallback(w_q4 + w_off, scales + s_off, count, in_dim, qx, x_scales, x_sums8, dst);
}

}

void NativeBackboneEngine::free_linear(QuantLinear& ql) {
    std::free(ql.w);
    std::free(ql.w_i8mm);
    std::free(ql.w_q4);
    std::free(ql.scales);
    std::free(ql.row_sums);
    ql = QuantLinear{};
}

void NativeBackboneEngine::init_rope() {
    const int half = kHeadDim / 2;
    rope_cos_ = static_cast<float*>(alloc64(static_cast<size_t>(kMaxSeq) * static_cast<size_t>(half) * sizeof(float)));
    rope_sin_ = static_cast<float*>(alloc64(static_cast<size_t>(kMaxSeq) * static_cast<size_t>(half) * sizeof(float)));
    if (!rope_cos_ || !rope_sin_) return;
    double inv_freq[kHeadDim / 2];
    for (int i = 0; i < half; ++i) {
        inv_freq[i] = 1.0 / std::pow(static_cast<double>(kRopeTheta), static_cast<double>(2 * i) / static_cast<double>(kHeadDim));
    }
    for (int pos = 0; pos < kMaxSeq; ++pos) {
        float* c = rope_cos_ + pos * half;
        float* s = rope_sin_ + pos * half;
        for (int i = 0; i < half; ++i) {
            double ang = static_cast<double>(pos) * inv_freq[i];
            c[i] = static_cast<float>(std::cos(ang));
            s[i] = static_cast<float>(std::sin(ang));
        }
    }
}

NativeBackboneEngine::NativeBackboneEngine(const std::string& decode_onnx_path, const std::string& shared_data_path)
    : has_sdot_(detect_sdot()), has_i8mm_(detect_i8mm()) {
    std::ifstream ofs(decode_onnx_path, std::ios::binary | std::ios::ate);
    if (!ofs.is_open()) return;
    const std::streamsize onnx_sz = ofs.tellg();
    if (onnx_sz <= 0) return;
    std::vector<uint8_t> onnx_buf(static_cast<size_t>(onnx_sz));
    ofs.seekg(0, std::ios::beg);
    if (!ofs.read(reinterpret_cast<char*>(onnx_buf.data()), onnx_sz)) return;

    std::unordered_map<std::string, ParsedTensor> inits;
    std::vector<std::string> mm_weights;
    std::unordered_map<std::string, NBitsNode> nbits_nodes;
    size_t pos = 0;
    const size_t end = onnx_buf.size();
    while (pos < end) {
        uint64_t tag = 0;
        if (!read_varint(onnx_buf.data(), end, pos, tag)) return;
        uint32_t fn = static_cast<uint32_t>(tag >> 3);
        uint32_t wt = static_cast<uint32_t>(tag & 7u);
        if (fn == 7 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(onnx_buf.data(), end, pos, ln) || pos + ln > end) return;
            if (!parse_graph_proto(onnx_buf.data(), pos, pos + static_cast<size_t>(ln), inits, mm_weights, nbits_nodes)) return;
            pos += static_cast<size_t>(ln);
        } else {
            if (!skip_field(onnx_buf.data(), end, pos, wt)) return;
        }
    }

    std::vector<uint8_t> ext_buf;
    if (nbits_nodes.size() >= static_cast<size_t>(kLayers * 4)) {
        is_q4_ = true;
    } else {
        if (mm_weights.size() != static_cast<size_t>(kLayers * 7)) return;
        std::ifstream dfs(shared_data_path, std::ios::binary | std::ios::ate);
        if (!dfs.is_open()) return;
        const std::streamsize data_sz = dfs.tellg();
        if (data_sz <= 0) return;
        ext_buf.resize(static_cast<size_t>(data_sz));
        dfs.seekg(0, std::ios::beg);
        if (!dfs.read(reinterpret_cast<char*>(ext_buf.data()), data_sz)) return;
    }

    auto load_norm = [&](const std::string& name, size_t n, float*& dst) -> bool {
        auto it = inits.find(name);
        if (it == inits.end()) return false;
        return extract_float_vec(it->second, ext_buf, n, dst);
    };

    if (is_q4_) {
        auto load_q4_slice = [&](const std::string& node_name, int row_off, int out_dim, int in_dim, QuantLinear& ql) -> bool {
            auto nit = nbits_nodes.find(node_name);
            if (nit == nbits_nodes.end()) return false;
            auto tw = inits.find(nit->second.weight_name);
            auto ts = inits.find(nit->second.scale_name);
            if (tw == inits.end() || ts == inits.end()) return false;
            if (tw->second.dtype != 2 || ts->second.dtype != 1) return false;
            const int nb = in_dim / kQ4Block;
            const size_t total_rows = static_cast<size_t>(row_off + out_dim);
            const uint8_t* w_raw = resolve_tensor_bytes(tw->second, ext_buf, total_rows * nb * 64);
            const uint8_t* s_raw = resolve_tensor_bytes(ts->second, ext_buf, total_rows * nb * sizeof(float));
            if (!w_raw) return false;
            const float* s_ptr = s_raw
                ? reinterpret_cast<const float*>(s_raw)
                : (ts->second.float_vals.size() >= total_rows * nb ? ts->second.float_vals.data() : nullptr);
            if (!s_ptr) return false;
            ql.in_dim = in_dim;
            ql.out_dim = out_dim;
            ql.q4 = true;
            ql.w_q4 = static_cast<uint8_t*>(alloc64(static_cast<size_t>(out_dim) * nb * 64));
            ql.scales = static_cast<float*>(alloc64(static_cast<size_t>(out_dim) * nb * sizeof(float)));
            if (!ql.w_q4 || !ql.scales) return false;
            repack_q4_rows_split64(w_raw, s_ptr, row_off, out_dim, in_dim, ql.w_q4, ql.scales);
            return true;
        };

        for (int l = 0; l < kLayers; ++l) {
            const std::string pfx = "c.layers." + std::to_string(l) + ".";
            const std::string opt = "opt/l" + std::to_string(l) + "_";
            Layer& lay = layers_[l];
            if (!load_norm(pfx + "input_layernorm.weight", kHidden, lay.in_norm)) return;
            if (!load_norm(pfx + "self_attn.q_norm.weight", kHeadDim, lay.q_norm)) return;
            if (!load_norm(pfx + "self_attn.k_norm.weight", kHeadDim, lay.k_norm)) return;
            if (!load_norm(pfx + "post_attention_layernorm.weight", kHidden, lay.post_norm)) return;
            if (!load_q4_slice(opt + "qkv_mm", 0, kQkvDim, kHidden, lay.qkv_proj)) return;
            if (!load_q4_slice(opt + "o_mm", 0, kHidden, kHidden, lay.o_proj)) return;
            if (!load_q4_slice(opt + "gu_mm", 0, kInter, kHidden, lay.gate_proj)) return;
            if (!load_q4_slice(opt + "gu_mm", kInter, kInter, kHidden, lay.up_proj)) return;
            if (!load_q4_slice(opt + "dn_mm", 0, kHidden, kInter, lay.down_proj)) return;
        }
    } else {
        auto alloc_linear = [&](QuantLinear& ql, int in_dim, int out_dim) -> bool {
            ql.in_dim = in_dim;
            ql.out_dim = out_dim;
            ql.q4 = false;
            ql.w = static_cast<int8_t*>(alloc64(static_cast<size_t>(out_dim) * static_cast<size_t>(in_dim)));
            ql.scales = static_cast<float*>(alloc64(static_cast<size_t>(out_dim) * sizeof(float)));
            ql.row_sums = static_cast<int32_t*>(alloc64(static_cast<size_t>(out_dim) * sizeof(int32_t)));
            return ql.w && ql.scales && ql.row_sums;
        };

        auto load_linear = [&](const std::string& w_name, int in_dim, int out_dim, QuantLinear& ql) -> bool {
            if (w_name.size() <= 10) return false;
            const std::string s_name = w_name.substr(0, w_name.size() - 10) + "_scale";
            auto tw = inits.find(w_name);
            auto ts = inits.find(s_name);
            if (tw == inits.end() || ts == inits.end()) return false;
            if (!alloc_linear(ql, in_dim, out_dim)) return false;
            if (!transpose_i8_into(tw->second, ts->second, ext_buf, in_dim, out_dim, ql.w, ql.scales, ql.row_sums)) return false;
            if (has_i8mm_) prepack_i8mm_matrix(ql.w, out_dim, in_dim, ql.w_i8mm);
            return true;
        };

        auto load_fused_qkv = [&](int base_idx, QuantLinear& qkv) -> bool {
            if (!alloc_linear(qkv, kHidden, kQkvDim)) return false;
            const int dims[3] = {kHidden, kKvDim, kKvDim};
            int row_off = 0;
            for (int k = 0; k < 3; ++k) {
                const std::string& w_name = mm_weights[static_cast<size_t>(base_idx + k)];
                if (w_name.size() <= 10) return false;
                const std::string s_name = w_name.substr(0, w_name.size() - 10) + "_scale";
                auto tw = inits.find(w_name);
                auto ts = inits.find(s_name);
                if (tw == inits.end() || ts == inits.end()) return false;
                if (!transpose_i8_into(
                        tw->second, ts->second, ext_buf, kHidden, dims[k],
                        qkv.w + static_cast<size_t>(row_off) * kHidden,
                        qkv.scales + row_off,
                        qkv.row_sums + row_off)) {
                    return false;
                }
                row_off += dims[k];
            }
            if (has_i8mm_) prepack_i8mm_matrix(qkv.w, kQkvDim, kHidden, qkv.w_i8mm);
            return true;
        };

        for (int l = 0; l < kLayers; ++l) {
            const std::string pfx = "c.layers." + std::to_string(l) + ".";
            Layer& lay = layers_[l];
            if (!load_norm(pfx + "input_layernorm.weight", kHidden, lay.in_norm)) return;
            if (!load_norm(pfx + "self_attn.q_norm.weight", kHeadDim, lay.q_norm)) return;
            if (!load_norm(pfx + "self_attn.k_norm.weight", kHeadDim, lay.k_norm)) return;
            if (!load_norm(pfx + "post_attention_layernorm.weight", kHidden, lay.post_norm)) return;

            const int base = l * 7;
            if (!load_fused_qkv(base, lay.qkv_proj)) return;
            if (!load_linear(mm_weights[static_cast<size_t>(base + 3)], kHidden, kHidden, lay.o_proj)) return;
            if (!load_linear(mm_weights[static_cast<size_t>(base + 4)], kHidden, kInter, lay.gate_proj)) return;
            if (!load_linear(mm_weights[static_cast<size_t>(base + 5)], kHidden, kInter, lay.up_proj)) return;
            if (!load_linear(mm_weights[static_cast<size_t>(base + 6)], kInter, kHidden, lay.down_proj)) return;
        }
    }

    if (!load_norm("c.norm.weight", kHidden, final_norm_)) return;

    init_rope();
    const size_t kv_elems = static_cast<size_t>(kLayers) * kKvHeads * kMaxSeq * kHeadDim;
    k_cache_ = static_cast<uint16_t*>(alloc64(kv_elems * sizeof(uint16_t)));
    v_cache_ = static_cast<uint16_t*>(alloc64(kv_elems * sizeof(uint16_t)));
    if (!rope_cos_ || !rope_sin_ || !k_cache_ || !v_cache_) return;

    valid_ = true;
}

NativeBackboneEngine::~NativeBackboneEngine() {
    for (int l = 0; l < kLayers; ++l) {
        std::free(layers_[l].in_norm);
        std::free(layers_[l].q_norm);
        std::free(layers_[l].k_norm);
        std::free(layers_[l].post_norm);
        free_linear(layers_[l].qkv_proj);
        free_linear(layers_[l].o_proj);
        free_linear(layers_[l].gate_proj);
        free_linear(layers_[l].up_proj);
        free_linear(layers_[l].down_proj);
    }
    std::free(final_norm_);
    std::free(rope_cos_);
    std::free(rope_sin_);
    std::free(k_cache_);
    std::free(v_cache_);
}

bool NativeBackboneEngine::prefill(const float* prompt_embeds, int prompt_len, float* out_last_hidden) {
    if (!valid_ || !prompt_embeds || !out_last_hidden || prompt_len <= 0 || prompt_len > kMaxSeq) return false;
    kv_len_ = 0;

    const size_t seq = static_cast<size_t>(prompt_len);
    const int b_pairs = (prompt_len + 1) / 2;
    const int max_nb = kInter / kQ4Block;

    if (scr_x_.size() < seq * kHidden) scr_x_.resize(seq * kHidden);
    if (scr_norm_.size() < seq * kHidden) scr_norm_.resize(seq * kHidden);
    if (scr_qx_h_.size() < seq * kHidden) scr_qx_h_.resize(seq * kHidden);
    if (scr_qx_i_.size() < seq * kInter) scr_qx_i_.resize(seq * kInter);
    if (scr_xpack_.size() < static_cast<size_t>(b_pairs) * static_cast<size_t>(kInter) * 2) {
        scr_xpack_.resize(static_cast<size_t>(b_pairs) * static_cast<size_t>(kInter) * 2);
    }
    if (scr_xscales_.size() < seq * max_nb) scr_xscales_.resize(seq * max_nb);
    if (scr_xsums_.size() < seq * max_nb) scr_xsums_.resize(seq * max_nb);
    if (scr_qkv_.size() < seq * kQkvDim) scr_qkv_.resize(seq * kQkvDim);
    if (scr_attn_.size() < seq * kHidden) scr_attn_.resize(seq * kHidden);
    if (scr_proj_.size() < seq * kHidden) scr_proj_.resize(seq * kHidden);
    if (scr_gate_.size() < seq * kInter) scr_gate_.resize(seq * kInter);
    if (scr_up_.size() < seq * kInter) scr_up_.resize(seq * kInter);

    std::memcpy(scr_x_.data(), prompt_embeds, seq * kHidden * sizeof(float));
    std::vector<QuantAct> qas(seq);

    const float inv_sqrt_d = 1.0f / std::sqrt(static_cast<float>(kHeadDim));
    const int half = kHeadDim / 2;

    MeridianThreadPool::shared().run_persistent([&](int tid, int nthreads, SpinBarrier& barrier) {
        int t0 = 0, t1 = 0;
        split_range(prompt_len, 1, tid, nthreads, t0, t1);
        int bp0 = 0, bp1 = 0;
        split_range(b_pairs, 1, tid, nthreads, bp0, bp1);
        int h0 = 0, h1 = 0;
        split_range(kHeads, 1, tid, nthreads, h0, h1);

        auto pack_x_for_i8mm = [&](const int8_t* qx, int in_dim) {
            const size_t stride = static_cast<size_t>(in_dim);
            const size_t tile_stride = static_cast<size_t>(in_dim) * 2;
            for (int bp = bp0; bp < bp1; ++bp) {
                const int8_t* r0p = qx + static_cast<size_t>(bp * 2) * stride;
                const int8_t* r1p = (bp * 2 + 1 < prompt_len) ? (r0p + stride) : r0p;
                pack_pair_k8(r0p, r1p, in_dim, scr_xpack_.data() + static_cast<size_t>(bp) * tile_stride);
            }
        };

        auto run_gemm_slice = [&](const QuantLinear& ql, const int8_t* qx, float* out_base) {
            int r0 = 0, r1 = 0;
            split_range(ql.out_dim, 16, tid, nthreads, r0, r1);
            if (r0 >= r1) return;
            if (ql.q4) {
#if defined(__aarch64__)
                if (has_i8mm_ && prompt_len >= 4) {
                    gemm_q4_i8mm_slice(
                        ql.w_q4, ql.scales, r0, r1, ql.out_dim, ql.in_dim, prompt_len,
                        scr_xpack_.data(), scr_xscales_.data(), scr_xsums_.data(), out_base);
                    return;
                }
#endif
                const int nb = ql.in_dim / kQ4Block;
                for (int b = 0; b < prompt_len; ++b) {
                    gemv_q4_slice(
                        has_sdot_, ql.w_q4, ql.scales, r0, r1, ql.in_dim,
                        qx + static_cast<size_t>(b) * ql.in_dim,
                        scr_xscales_.data() + static_cast<size_t>(b) * nb,
                        scr_xsums_.data() + static_cast<size_t>(b) * nb,
                        out_base + static_cast<size_t>(b) * ql.out_dim + r0);
                }
                return;
            }
#if defined(__aarch64__)
            if (has_i8mm_ && ql.w_i8mm && prompt_len >= 4) {
                gemm_prepacked_i8mm(
                    ql.w_i8mm, ql.scales, ql.row_sums, r0, r1, ql.out_dim, ql.in_dim, prompt_len,
                    scr_xpack_.data(), qas.data(), out_base);
                return;
            }
            if (has_sdot_) {
                gemm_ws_sdot(
                    ql.w, ql.scales, ql.row_sums, r0, r1, ql.out_dim, ql.in_dim, prompt_len,
                    qx, qas.data(), out_base);
                return;
            }
#endif
            const size_t stride = static_cast<size_t>(ql.in_dim);
            for (int r = r0; r < r1; ++r) {
                const int8_t* wr = ql.w + static_cast<size_t>(r) * stride;
                const float sr = ql.scales[r];
                const int32_t rs = ql.row_sums[r];
                for (int b = 0; b < prompt_len; ++b) {
                    const int8_t* xb = qx + static_cast<size_t>(b) * stride;
                    int32_t sum = 0;
                    for (int j = 0; j < ql.in_dim; ++j) sum += static_cast<int32_t>(wr[j]) * static_cast<int32_t>(xb[j]);
                    out_base[static_cast<size_t>(b) * ql.out_dim + r] =
                        static_cast<float>(sum - qas[b].zp_shifted * rs) * (sr * qas[b].scale);
                }
            }
        };

        auto quantize_tokens = [&](const float* src, int in_dim, int8_t* qx) {
            if (is_q4_) {
                const int nb = in_dim / kQ4Block;
                for (int t = t0; t < t1; ++t) {
                    quantize_vec_blk128(
                        src + static_cast<size_t>(t) * in_dim, in_dim,
                        qx + static_cast<size_t>(t) * in_dim,
                        scr_xscales_.data() + static_cast<size_t>(t) * nb,
                        scr_xsums_.data() + static_cast<size_t>(t) * nb);
                }
            } else {
                for (int t = t0; t < t1; ++t) {
                    qas[t] = quantize_vec_asym_i8(
                        src + static_cast<size_t>(t) * in_dim, in_dim,
                        qx + static_cast<size_t>(t) * in_dim);
                }
            }
            if (has_i8mm_ && prompt_len >= 4) {
                barrier.wait();
                pack_x_for_i8mm(qx, in_dim);
            }
        };

        alignas(64) float scores[kMaxSeq];
        alignas(64) float kh_tmp[kHeadDim];

        for (int l = 0; l < kLayers; ++l) {
            const Layer& lay = layers_[l];
            const size_t layer_kv_base = static_cast<size_t>(l) * kKvHeads * kMaxSeq * kHeadDim;

            for (int t = t0; t < t1; ++t) {
                rms_norm(scr_x_.data() + static_cast<size_t>(t) * kHidden, lay.in_norm, scr_norm_.data() + static_cast<size_t>(t) * kHidden, kHidden, kEps);
            }
            quantize_tokens(scr_norm_.data(), kHidden, scr_qx_h_.data());
            barrier.wait();

            run_gemm_slice(lay.qkv_proj, scr_qx_h_.data(), scr_qkv_.data());
            barrier.wait();

            for (int t = t0; t < t1; ++t) {
                float* qkv_t = scr_qkv_.data() + static_cast<size_t>(t) * kQkvDim;
                float* q_t = qkv_t;
                const float* k_t = qkv_t + kHidden;
                const float* v_t = qkv_t + kHidden + kKvDim;
                const float* cos_p = rope_cos_ + t * half;
                const float* sin_p = rope_sin_ + t * half;
                for (int h = 0; h < kHeads; ++h) {
                    float* qh = q_t + h * kHeadDim;
                    rms_norm(qh, lay.q_norm, qh, kHeadDim, kEps);
                    apply_rope(qh, cos_p, sin_p, kHeadDim);
                }
                for (int kvh = 0; kvh < kKvHeads; ++kvh) {
                    const size_t head_base = layer_kv_base + static_cast<size_t>(kvh) * kMaxSeq * kHeadDim;
                    rms_norm(k_t + kvh * kHeadDim, lay.k_norm, kh_tmp, kHeadDim, kEps);
                    apply_rope(kh_tmp, cos_p, sin_p, kHeadDim);
                    store_f32_to_f16(kh_tmp, k_cache_ + head_base + static_cast<size_t>(t) * kHeadDim, kHeadDim);
                    store_f32_to_f16(v_t + kvh * kHeadDim, v_cache_ + head_base + static_cast<size_t>(t) * kHeadDim, kHeadDim);
                }
            }
            barrier.wait();

            for (int h = h0; h < h1; ++h) {
                const int kvh = h / kGqaGroup;
                const size_t head_base = layer_kv_base + static_cast<size_t>(kvh) * kMaxSeq * kHeadDim;
                const uint16_t* kc = k_cache_ + head_base;
                const uint16_t* vc = v_cache_ + head_base;
                for (int t = 0; t < prompt_len; ++t) {
                    const float* qh = scr_qkv_.data() + static_cast<size_t>(t) * kQkvDim + h * kHeadDim;
                    float max_s = -1e30f;
                    for (int s = 0; s <= t; ++s) {
                        float sc = dot_f32_f16(qh, kc + static_cast<size_t>(s) * kHeadDim, kHeadDim) * inv_sqrt_d;
                        scores[s] = sc;
                        if (sc > max_s) max_s = sc;
                    }
                    softmax_inplace(scores, t + 1, max_s);
                    float* ao = scr_attn_.data() + static_cast<size_t>(t) * kHidden + h * kHeadDim;
                    std::memset(ao, 0, kHeadDim * sizeof(float));
                    for (int s = 0; s <= t; ++s) {
                        fmadd_f16_to_f32(ao, vc + static_cast<size_t>(s) * kHeadDim, scores[s], kHeadDim);
                    }
                }
            }
            barrier.wait();

            quantize_tokens(scr_attn_.data(), kHidden, scr_qx_h_.data());
            barrier.wait();

            run_gemm_slice(lay.o_proj, scr_qx_h_.data(), scr_proj_.data());
            barrier.wait();

            for (int t = t0; t < t1; ++t) {
                float* xt = scr_x_.data() + static_cast<size_t>(t) * kHidden;
                add_inplace(xt, scr_proj_.data() + static_cast<size_t>(t) * kHidden, kHidden);
                rms_norm(xt, lay.post_norm, scr_norm_.data() + static_cast<size_t>(t) * kHidden, kHidden, kEps);
            }
            quantize_tokens(scr_norm_.data(), kHidden, scr_qx_h_.data());
            barrier.wait();

            run_gemm_slice(lay.gate_proj, scr_qx_h_.data(), scr_gate_.data());
            run_gemm_slice(lay.up_proj, scr_qx_h_.data(), scr_up_.data());
            barrier.wait();

            for (int t = t0; t < t1; ++t) {
                silu_mul_inplace(
                    scr_gate_.data() + static_cast<size_t>(t) * kInter,
                    scr_up_.data() + static_cast<size_t>(t) * kInter,
                    kInter);
            }
            quantize_tokens(scr_gate_.data(), kInter, scr_qx_i_.data());
            barrier.wait();

            run_gemm_slice(lay.down_proj, scr_qx_i_.data(), scr_proj_.data());
            barrier.wait();

            for (int t = t0; t < t1; ++t) {
                add_inplace(scr_x_.data() + static_cast<size_t>(t) * kHidden, scr_proj_.data() + static_cast<size_t>(t) * kHidden, kHidden);
            }
            barrier.wait();
        }
    });

    kv_len_ = prompt_len;
    rms_norm(scr_x_.data() + static_cast<size_t>(prompt_len - 1) * kHidden, final_norm_, out_last_hidden, kHidden, kEps);
    return true;
}

bool NativeBackboneEngine::decode_step(const float* token_embed, int pos, float* out_hidden) {
    if (!valid_ || !token_embed || !out_hidden || pos < 0 || pos >= kMaxSeq || kv_len_ >= kMaxSeq) return false;

    alignas(64) float x[kHidden];
    alignas(64) float h[kHidden];
    alignas(64) int8_t qx[kInter];
    alignas(64) float x_scales[kInter / kQ4Block];
    alignas(64) int32_t x_sums8[kInter / kQ4Block];
    QuantAct qa_shared{0.0f, 0};
    alignas(64) float qkv[kQkvDim];
    alignas(64) float attn_out[kHidden];
    alignas(64) float o_out[kHidden];
    alignas(64) float ffn[kInter];

    std::memcpy(x, token_embed, kHidden * sizeof(float));

    const int kv_slot = kv_len_;
    const int seq = kv_slot + 1;
    const float inv_sqrt_d = 1.0f / std::sqrt(static_cast<float>(kHeadDim));
    const int half = kHeadDim / 2;
    const float* cos_p = rope_cos_ + pos * half;
    const float* sin_p = rope_sin_ + pos * half;

    MeridianThreadPool::shared().run_persistent([&](int tid, int nthreads, SpinBarrier& barrier) {
        int qkv_r0 = 0, qkv_r1 = 0;
        split_range(kQkvDim, 16, tid, nthreads, qkv_r0, qkv_r1);
        int hid_r0 = 0, hid_r1 = 0;
        split_range(kHidden, 16, tid, nthreads, hid_r0, hid_r1);
        int int_r0 = 0, int_r1 = 0;
        split_range(kInter, 16, tid, nthreads, int_r0, int_r1);
        int hd_r0 = 0, hd_r1 = 0;
        split_range(kHeads, 1, tid, nthreads, hd_r0, hd_r1);
        int kv_r0 = 0, kv_r1 = 0;
        split_range(kKvHeads, 1, tid, nthreads, kv_r0, kv_r1);

        alignas(64) float scores[kMaxSeq];
        alignas(64) float kh_tmp[kHeadDim];
        alignas(64) float up_strip[64];

        auto run_gemv = [&](const QuantLinear& ql, int r0, int r1, float* dst) {
            if (r0 >= r1) return;
            if (ql.q4) {
                gemv_q4_slice(has_sdot_, ql.w_q4, ql.scales, r0, r1, ql.in_dim, qx, x_scales, x_sums8, dst + r0);
            } else {
                gemv_i8_slice(has_sdot_, ql.w, ql.scales, ql.row_sums, r0, r1, ql.in_dim, qx, qa_shared, dst + r0);
            }
        };

        for (int l = 0; l < kLayers; ++l) {
            const Layer& lay = layers_[l];
            const size_t layer_kv_base = static_cast<size_t>(l) * kKvHeads * kMaxSeq * kHeadDim;

            if (tid == 0) {
                rms_norm(x, lay.in_norm, h, kHidden, kEps);
                if (is_q4_) quantize_vec_blk128(h, kHidden, qx, x_scales, x_sums8);
                else qa_shared = quantize_vec_asym_i8(h, kHidden, qx);
            }
            barrier.wait();

            run_gemv(lay.qkv_proj, qkv_r0, qkv_r1, qkv);
            barrier.wait();

            const float* k_raw = qkv + kHidden;
            const float* v_raw = qkv + kHidden + kKvDim;
            for (int kvh = kv_r0; kvh < kv_r1; ++kvh) {
                const size_t head_base = layer_kv_base + static_cast<size_t>(kvh) * kMaxSeq * kHeadDim;
                rms_norm(k_raw + kvh * kHeadDim, lay.k_norm, kh_tmp, kHeadDim, kEps);
                apply_rope(kh_tmp, cos_p, sin_p, kHeadDim);
                store_f32_to_f16(kh_tmp, k_cache_ + head_base + static_cast<size_t>(kv_slot) * kHeadDim, kHeadDim);
                store_f32_to_f16(v_raw + kvh * kHeadDim, v_cache_ + head_base + static_cast<size_t>(kv_slot) * kHeadDim, kHeadDim);
            }
            barrier.wait();

            for (int hd = hd_r0; hd < hd_r1; ++hd) {
                float* qh = qkv + hd * kHeadDim;
                rms_norm(qh, lay.q_norm, qh, kHeadDim, kEps);
                apply_rope(qh, cos_p, sin_p, kHeadDim);

                const int kvh = hd / kGqaGroup;
                const size_t head_base = layer_kv_base + static_cast<size_t>(kvh) * kMaxSeq * kHeadDim;
                const uint16_t* kc = k_cache_ + head_base;
                const uint16_t* vc = v_cache_ + head_base;

                float max_s = -1e30f;
                for (int t = 0; t < seq; ++t) {
                    float s = dot_f32_f16(qh, kc + static_cast<size_t>(t) * kHeadDim, kHeadDim) * inv_sqrt_d;
                    scores[t] = s;
                    if (s > max_s) max_s = s;
                }
                softmax_inplace(scores, seq, max_s);
                float* ao = attn_out + hd * kHeadDim;
                std::memset(ao, 0, kHeadDim * sizeof(float));
                for (int t = 0; t < seq; ++t) {
                    fmadd_f16_to_f32(ao, vc + static_cast<size_t>(t) * kHeadDim, scores[t], kHeadDim);
                }
            }
            barrier.wait();

            if (tid == 0) {
                if (is_q4_) quantize_vec_blk128(attn_out, kHidden, qx, x_scales, x_sums8);
                else qa_shared = quantize_vec_asym_i8(attn_out, kHidden, qx);
            }
            barrier.wait();

            run_gemv(lay.o_proj, hid_r0, hid_r1, o_out);
            barrier.wait();

            if (tid == 0) {
                add_inplace(x, o_out, kHidden);
                rms_norm(x, lay.post_norm, h, kHidden, kEps);
                if (is_q4_) quantize_vec_blk128(h, kHidden, qx, x_scales, x_sums8);
                else qa_shared = quantize_vec_asym_i8(h, kHidden, qx);
            }
            barrier.wait();

            for (int blk = int_r0; blk < int_r1; blk += 64) {
                const int end_r = std::min(blk + 64, int_r1);
                const int cnt = end_r - blk;
                if (lay.gate_proj.q4) {
                    gemv_q4_slice(has_sdot_, lay.gate_proj.w_q4, lay.gate_proj.scales, blk, end_r, kHidden, qx, x_scales, x_sums8, ffn + blk);
                    gemv_q4_slice(has_sdot_, lay.up_proj.w_q4, lay.up_proj.scales, blk, end_r, kHidden, qx, x_scales, x_sums8, up_strip);
                } else {
                    gemv_i8_slice(has_sdot_, lay.gate_proj.w, lay.gate_proj.scales, lay.gate_proj.row_sums, blk, end_r, kHidden, qx, qa_shared, ffn + blk);
                    gemv_i8_slice(has_sdot_, lay.up_proj.w, lay.up_proj.scales, lay.up_proj.row_sums, blk, end_r, kHidden, qx, qa_shared, up_strip);
                }
                silu_mul_inplace(ffn + blk, up_strip, cnt);
            }
            barrier.wait();

            if (tid == 0) {
                if (is_q4_) quantize_vec_blk128(ffn, kInter, qx, x_scales, x_sums8);
                else qa_shared = quantize_vec_asym_i8(ffn, kInter, qx);
            }
            barrier.wait();

            run_gemv(lay.down_proj, hid_r0, hid_r1, o_out);
            barrier.wait();

            if (tid == 0) {
                add_inplace(x, o_out, kHidden);
            }
            barrier.wait();
        }
    });

    kv_len_ = seq;
    rms_norm(x, final_norm_, out_hidden, kHidden, kEps);
    return true;
}

}
