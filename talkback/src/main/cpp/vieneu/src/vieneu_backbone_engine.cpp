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

#ifndef HWCAP2_I8MM
#define HWCAP2_I8MM (1UL << 13)
#endif

bool detect_i8mm() {
#if defined(__linux__) && defined(__aarch64__)
    return (getauxval(AT_HWCAP2) & HWCAP2_I8MM) != 0;
#else
    return false;
#endif
}

bool detect_fphp() {
#if defined(__linux__) && defined(__aarch64__)
    return (getauxval(AT_HWCAP) & (1UL << 9)) != 0;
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

inline void dot3_f32_f16(
    const float* a0,
    const float* a1,
    const float* a2,
    const uint16_t* b,
    int n,
    float& out0,
    float& out1,
    float& out2
) {
    float s0 = 0.0f;
    float s1 = 0.0f;
    float s2 = 0.0f;
    int i = 0;
#if defined(__aarch64__)
    float32x4_t c00 = vdupq_n_f32(0.0f), c01 = vdupq_n_f32(0.0f);
    float32x4_t c10 = vdupq_n_f32(0.0f), c11 = vdupq_n_f32(0.0f);
    float32x4_t c20 = vdupq_n_f32(0.0f), c21 = vdupq_n_f32(0.0f);
    for (; i + 8 <= n; i += 8) {
        float16x8_t hb = vreinterpretq_f16_u16(vld1q_u16(b + i));
        float32x4_t bl = vcvt_f32_f16(vget_low_f16(hb));
        float32x4_t bh = vcvt_f32_f16(vget_high_f16(hb));
        c00 = vfmaq_f32(c00, vld1q_f32(a0 + i), bl);
        c01 = vfmaq_f32(c01, vld1q_f32(a0 + i + 4), bh);
        c10 = vfmaq_f32(c10, vld1q_f32(a1 + i), bl);
        c11 = vfmaq_f32(c11, vld1q_f32(a1 + i + 4), bh);
        c20 = vfmaq_f32(c20, vld1q_f32(a2 + i), bl);
        c21 = vfmaq_f32(c21, vld1q_f32(a2 + i + 4), bh);
    }
    s0 = vaddvq_f32(vaddq_f32(c00, c01));
    s1 = vaddvq_f32(vaddq_f32(c10, c11));
    s2 = vaddvq_f32(vaddq_f32(c20, c21));
#endif
    for (; i < n; ++i) {
        const float bv = f16_to_f32_scalar(b[i]);
        s0 += a0[i] * bv;
        s1 += a1[i] * bv;
        s2 += a2[i] * bv;
    }
    out0 = s0;
    out1 = s1;
    out2 = s2;
}

inline void fmadd3_f16_to_f32(
    float* acc0,
    float* acc1,
    float* acc2,
    const uint16_t* v,
    float w0,
    float w1,
    float w2,
    int n
) {
    int i = 0;
#if defined(__aarch64__)
    const float32x4_t vw0 = vdupq_n_f32(w0);
    const float32x4_t vw1 = vdupq_n_f32(w1);
    const float32x4_t vw2 = vdupq_n_f32(w2);
    for (; i + 8 <= n; i += 8) {
        float16x8_t hv = vreinterpretq_f16_u16(vld1q_u16(v + i));
        float32x4_t vl = vcvt_f32_f16(vget_low_f16(hv));
        float32x4_t vh = vcvt_f32_f16(vget_high_f16(hv));
        vst1q_f32(acc0 + i, vfmaq_f32(vld1q_f32(acc0 + i), vl, vw0));
        vst1q_f32(acc0 + i + 4, vfmaq_f32(vld1q_f32(acc0 + i + 4), vh, vw0));
        vst1q_f32(acc1 + i, vfmaq_f32(vld1q_f32(acc1 + i), vl, vw1));
        vst1q_f32(acc1 + i + 4, vfmaq_f32(vld1q_f32(acc1 + i + 4), vh, vw1));
        vst1q_f32(acc2 + i, vfmaq_f32(vld1q_f32(acc2 + i), vl, vw2));
        vst1q_f32(acc2 + i + 4, vfmaq_f32(vld1q_f32(acc2 + i + 4), vh, vw2));
    }
#endif
    for (; i < n; ++i) {
        const float vv = f16_to_f32_scalar(v[i]);
        acc0[i] += w0 * vv;
        acc1[i] += w1 * vv;
        acc2[i] += w2 * vv;
    }
}

inline void fmadd3_2x_f16_to_f32(
    float* acc0,
    float* acc1,
    float* acc2,
    const uint16_t* va,
    const uint16_t* vb,
    float wa0,
    float wa1,
    float wa2,
    float wb0,
    float wb1,
    float wb2,
    int n
) {
    int i = 0;
#if defined(__aarch64__)
    const float32x4_t vwa0 = vdupq_n_f32(wa0), vwa1 = vdupq_n_f32(wa1), vwa2 = vdupq_n_f32(wa2);
    const float32x4_t vwb0 = vdupq_n_f32(wb0), vwb1 = vdupq_n_f32(wb1), vwb2 = vdupq_n_f32(wb2);
    for (; i + 8 <= n; i += 8) {
        float16x8_t hva = vreinterpretq_f16_u16(vld1q_u16(va + i));
        float16x8_t hvb = vreinterpretq_f16_u16(vld1q_u16(vb + i));
        float32x4_t val = vcvt_f32_f16(vget_low_f16(hva));
        float32x4_t vah = vcvt_f32_f16(vget_high_f16(hva));
        float32x4_t vbl = vcvt_f32_f16(vget_low_f16(hvb));
        float32x4_t vbh = vcvt_f32_f16(vget_high_f16(hvb));
        vst1q_f32(acc0 + i, vfmaq_f32(vfmaq_f32(vld1q_f32(acc0 + i), val, vwa0), vbl, vwb0));
        vst1q_f32(acc0 + i + 4, vfmaq_f32(vfmaq_f32(vld1q_f32(acc0 + i + 4), vah, vwa0), vbh, vwb0));
        vst1q_f32(acc1 + i, vfmaq_f32(vfmaq_f32(vld1q_f32(acc1 + i), val, vwa1), vbl, vwb1));
        vst1q_f32(acc1 + i + 4, vfmaq_f32(vfmaq_f32(vld1q_f32(acc1 + i + 4), vah, vwa1), vbh, vwb1));
        vst1q_f32(acc2 + i, vfmaq_f32(vfmaq_f32(vld1q_f32(acc2 + i), val, vwa2), vbl, vwb2));
        vst1q_f32(acc2 + i + 4, vfmaq_f32(vfmaq_f32(vld1q_f32(acc2 + i + 4), vah, vwa2), vbh, vwb2));
    }
#endif
    for (; i < n; ++i) {
        const float vfa = f16_to_f32_scalar(va[i]);
        const float vfb = f16_to_f32_scalar(vb[i]);
        acc0[i] = (acc0[i] + wa0 * vfa) + wb0 * vfb;
        acc1[i] = (acc1[i] + wa1 * vfa) + wb1 * vfb;
        acc2[i] = (acc2[i] + wa2 * vfa) + wb2 * vfb;
    }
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
    std::string& out_fp32_weight,
    bool& is_mm,
    bool& is_nbits,
    bool& is_fp32_mm
) {
    size_t pos = start;
    std::string op_type;
    std::string node_name;
    std::vector<std::string> inputs;
    is_mm = false;
    is_nbits = false;
    is_fp32_mm = false;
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
    } else if (op_type == "MatMul" && inputs.size() >= 2) {
        out_fp32_weight = inputs[1];
        is_fp32_mm = true;
    }
    return true;
}

bool parse_graph_proto(
    const uint8_t* buf,
    size_t start,
    size_t end,
    std::unordered_map<std::string, ParsedTensor>& inits,
    std::vector<std::string>& mm_weights,
    std::unordered_map<std::string, NBitsNode>& nbits_nodes,
    std::vector<std::string>& fp32_mm_weights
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
            std::string fw;
            NBitsNode nb;
            bool is_mm = false;
            bool is_nb = false;
            bool is_fp32 = false;
            if (!parse_node_info(buf, pos, pos + static_cast<size_t>(ln), w, nb, fw, is_mm, is_nb, is_fp32)) return false;
            if (is_mm) mm_weights.push_back(std::move(w));
            if (is_nb && !nb.name.empty()) nbits_nodes[nb.name] = std::move(nb);
            if (is_fp32) fp32_mm_weights.push_back(std::move(fw));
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

bool read_tensor_floats_stream(
    const ParsedTensor& t,
    std::ifstream& dfs,
    size_t dfs_size,
    size_t expected,
    float* dst
) {
    if (t.dtype != 1) return false;
    const size_t expected_bytes = expected * sizeof(float);
    if (t.external) {
        if (!dfs.is_open()) return false;
        const size_t avail = t.ext_length > 0 ? t.ext_length : (t.ext_offset <= dfs_size ? dfs_size - t.ext_offset : 0);
        if (avail < expected_bytes || t.ext_offset > dfs_size || expected_bytes > dfs_size - t.ext_offset) return false;
        dfs.clear();
        dfs.seekg(static_cast<std::streamoff>(t.ext_offset), std::ios::beg);
        return static_cast<bool>(dfs.read(reinterpret_cast<char*>(dst), static_cast<std::streamsize>(expected_bytes)));
    }
    if (t.raw_ptr && t.raw_len >= expected_bytes) {
        std::memcpy(dst, t.raw_ptr, expected_bytes);
        return true;
    }
    if (t.float_vals.size() >= expected) {
        std::memcpy(dst, t.float_vals.data(), expected_bytes);
        return true;
    }
    return false;
}

bool extract_float_vec_stream(
    const ParsedTensor& t,
    std::ifstream& dfs,
    size_t dfs_size,
    size_t expected,
    float*& out
) {
    out = static_cast<float*>(alloc64(expected * sizeof(float)));
    if (!out) return false;
    if (read_tensor_floats_stream(t, dfs, dfs_size, expected, out)) return true;
    std::free(out);
    out = nullptr;
    return false;
}

bool transpose_f32_to_f16_stream(
    const ParsedTensor& t,
    std::ifstream& dfs,
    size_t dfs_size,
    int in_dim,
    int out_dim,
    std::vector<float>& scratch,
    uint16_t* dst_w
) {
    const size_t total = static_cast<size_t>(in_dim) * static_cast<size_t>(out_dim);
    if (scratch.size() < total) scratch.resize(total);
    if (!read_tensor_floats_stream(t, dfs, dfs_size, total, scratch.data())) return false;
    const float* src = scratch.data();
    std::vector<float> row_tmp(static_cast<size_t>(in_dim));
    for (int r = 0; r < out_dim; ++r) {
        for (int c = 0; c < in_dim; ++c) {
            row_tmp[static_cast<size_t>(c)] = src[static_cast<size_t>(c) * static_cast<size_t>(out_dim) + static_cast<size_t>(r)];
        }
        store_f32_to_f16(row_tmp.data(), dst_w + static_cast<size_t>(r) * static_cast<size_t>(in_dim), in_dim);
    }
    return true;
}

inline void pack_pair_k8(const int8_t* r0, const int8_t* r1, int in_dim, int8_t* dst) {
    const int k_tiles = in_dim / 8;
    for (int kt = 0; kt < k_tiles; ++kt) {
        std::memcpy(dst + static_cast<size_t>(kt) * 16 + 0, r0 + kt * 8, 8);
        std::memcpy(dst + static_cast<size_t>(kt) * 16 + 8, r1 + kt * 8, 8);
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
    if ((out_dim & 3) != 0 || (in_dim & 15) != 0) return false;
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
    for (int r = 0; r < out_dim; r += 4) {
        int8_t* p = dst_w + static_cast<size_t>(r) * static_cast<size_t>(in_dim);
        int32_t rs0 = 0, rs1 = 0, rs2 = 0, rs3 = 0;
        for (int j = 0; j < in_dim; j += 16, p += 64) {
            for (int k = 0; k < 16; ++k) {
                const size_t base = static_cast<size_t>(j + k) * static_cast<size_t>(out_dim) + static_cast<size_t>(r);
                const int8_t v0 = src[base + 0];
                const int8_t v1 = src[base + 1];
                const int8_t v2 = src[base + 2];
                const int8_t v3 = src[base + 3];
                p[0 + k] = v0;
                p[16 + k] = v1;
                p[32 + k] = v2;
                p[48 + k] = v3;
                rs0 += static_cast<int32_t>(v0);
                rs1 += static_cast<int32_t>(v1);
                rs2 += static_cast<int32_t>(v2);
                rs3 += static_cast<int32_t>(v3);
            }
        }
        dst_sums[r + 0] = rs0;
        dst_sums[r + 1] = rs1;
        dst_sums[r + 2] = rs2;
        dst_sums[r + 3] = rs3;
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
    for (int r = 0; r < out_dim; r += 4) {
        const size_t grp_w = static_cast<size_t>(r) * nb * 64;
        const size_t grp_s = static_cast<size_t>(r) * nb;
        for (int b = 0; b < nb; ++b) {
            uint8_t* dg = dst_q4 + grp_w + static_cast<size_t>(b) * 256;
            float* ds = dst_scales + grp_s + static_cast<size_t>(b) * 4;
            for (int lane = 0; lane < 4; ++lane) {
                const size_t sr = static_cast<size_t>(row_offset + r + lane);
                ds[lane] = src_scales[sr * nb + b];
                const uint8_t* sb = src_q4 + sr * row_bytes + b * 64;
                uint8_t* db = dg + lane * 64;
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
    for (; i + 8 <= n; i += 8) {
        vst1q_f32(dst + i, vaddq_f32(vld1q_f32(dst + i), vld1q_f32(src + i)));
        vst1q_f32(dst + i + 4, vaddq_f32(vld1q_f32(dst + i + 4), vld1q_f32(src + i + 4)));
    }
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
    float32x4_t vmin0 = vdupq_n_f32(0.0f);
    float32x4_t vmin1 = vdupq_n_f32(0.0f);
    float32x4_t vmax0 = vdupq_n_f32(0.0f);
    float32x4_t vmax1 = vdupq_n_f32(0.0f);
    for (; j + 8 <= n; j += 8) {
        float32x4_t v0 = vld1q_f32(x + j);
        float32x4_t v1 = vld1q_f32(x + j + 4);
        vmin0 = vminq_f32(vmin0, v0);
        vmin1 = vminq_f32(vmin1, v1);
        vmax0 = vmaxq_f32(vmax0, v0);
        vmax1 = vmaxq_f32(vmax1, v1);
    }
    float32x4_t vmin = vminq_f32(vmin0, vmin1);
    float32x4_t vmax = vmaxq_f32(vmax0, vmax1);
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
    const size_t grp_stride = static_cast<size_t>(4) * static_cast<size_t>(in_dim);
    int r = 0;
    for (; r + 8 <= out_dim; r += 8) {
        const int8_t* p0 = w + static_cast<size_t>(r) * static_cast<size_t>(in_dim);
        const int8_t* p1 = p0 + grp_stride;
        int32x4_t a0 = vdupq_n_s32(0), a1 = vdupq_n_s32(0), a2 = vdupq_n_s32(0), a3 = vdupq_n_s32(0);
        int32x4_t a4 = vdupq_n_s32(0), a5 = vdupq_n_s32(0), a6 = vdupq_n_s32(0), a7 = vdupq_n_s32(0);
        int j = 0;
        for (; j + 32 <= in_dim; j += 32, p0 += 128, p1 += 128) {
            __builtin_prefetch(p0 + 512, 0, 0);
            __builtin_prefetch(p1 + 512, 0, 0);
            int8x16_t vx0 = vld1q_s8(qx + j);
            int8x16_t vx1 = vld1q_s8(qx + j + 16);
            a0 = vdotq_s32(a0, vld1q_s8(p0 + 0), vx0);
            a1 = vdotq_s32(a1, vld1q_s8(p0 + 16), vx0);
            a2 = vdotq_s32(a2, vld1q_s8(p0 + 32), vx0);
            a3 = vdotq_s32(a3, vld1q_s8(p0 + 48), vx0);
            a4 = vdotq_s32(a4, vld1q_s8(p1 + 0), vx0);
            a5 = vdotq_s32(a5, vld1q_s8(p1 + 16), vx0);
            a6 = vdotq_s32(a6, vld1q_s8(p1 + 32), vx0);
            a7 = vdotq_s32(a7, vld1q_s8(p1 + 48), vx0);
            a0 = vdotq_s32(a0, vld1q_s8(p0 + 64), vx1);
            a1 = vdotq_s32(a1, vld1q_s8(p0 + 80), vx1);
            a2 = vdotq_s32(a2, vld1q_s8(p0 + 96), vx1);
            a3 = vdotq_s32(a3, vld1q_s8(p0 + 112), vx1);
            a4 = vdotq_s32(a4, vld1q_s8(p1 + 64), vx1);
            a5 = vdotq_s32(a5, vld1q_s8(p1 + 80), vx1);
            a6 = vdotq_s32(a6, vld1q_s8(p1 + 96), vx1);
            a7 = vdotq_s32(a7, vld1q_s8(p1 + 112), vx1);
        }
        for (; j < in_dim; j += 16, p0 += 64, p1 += 64) {
            int8x16_t vx = vld1q_s8(qx + j);
            a0 = vdotq_s32(a0, vld1q_s8(p0 + 0), vx);
            a1 = vdotq_s32(a1, vld1q_s8(p0 + 16), vx);
            a2 = vdotq_s32(a2, vld1q_s8(p0 + 32), vx);
            a3 = vdotq_s32(a3, vld1q_s8(p0 + 48), vx);
            a4 = vdotq_s32(a4, vld1q_s8(p1 + 0), vx);
            a5 = vdotq_s32(a5, vld1q_s8(p1 + 16), vx);
            a6 = vdotq_s32(a6, vld1q_s8(p1 + 32), vx);
            a7 = vdotq_s32(a7, vld1q_s8(p1 + 48), vx);
        }
        int32x4_t sums0 = vpaddq_s32(vpaddq_s32(a0, a1), vpaddq_s32(a2, a3));
        int32x4_t sums1 = vpaddq_s32(vpaddq_s32(a4, a5), vpaddq_s32(a6, a7));
        float32x4_t fsum0 = vcvtq_f32_s32(vmlsq_n_s32(sums0, vld1q_s32(row_sums + r + 0), qa.zp_shifted));
        float32x4_t fsum1 = vcvtq_f32_s32(vmlsq_n_s32(sums1, vld1q_s32(row_sums + r + 4), qa.zp_shifted));
        vst1q_f32(out + r + 0, vmulq_f32(fsum0, vmulq_n_f32(vld1q_f32(scales + r + 0), qa.scale)));
        vst1q_f32(out + r + 4, vmulq_f32(fsum1, vmulq_n_f32(vld1q_f32(scales + r + 4), qa.scale)));
    }
    for (; r + 4 <= out_dim; r += 4) {
        const int8_t* p = w + static_cast<size_t>(r) * static_cast<size_t>(in_dim);
        int32x4_t a0 = vdupq_n_s32(0), a1 = vdupq_n_s32(0), a2 = vdupq_n_s32(0), a3 = vdupq_n_s32(0);
        for (int j = 0; j < in_dim; j += 16, p += 64) {
            __builtin_prefetch(p + 256, 0, 0);
            int8x16_t vx = vld1q_s8(qx + j);
            a0 = vdotq_s32(a0, vld1q_s8(p + 0), vx);
            a1 = vdotq_s32(a1, vld1q_s8(p + 16), vx);
            a2 = vdotq_s32(a2, vld1q_s8(p + 32), vx);
            a3 = vdotq_s32(a3, vld1q_s8(p + 48), vx);
        }
        int32x4_t sums = vpaddq_s32(vpaddq_s32(a0, a1), vpaddq_s32(a2, a3));
        float32x4_t fsum = vcvtq_f32_s32(vmlsq_n_s32(sums, vld1q_s32(row_sums + r), qa.zp_shifted));
        vst1q_f32(out + r, vmulq_f32(fsum, vmulq_n_f32(vld1q_f32(scales + r), qa.scale)));
    }
}

__attribute__((target("dotprod")))
void gemv_i8_sdot_silu_dual(
    const int8_t* wg,
    const float* sg,
    const int32_t* rsg,
    const int8_t* wu,
    const float* su,
    const int32_t* rsu,
    int out_dim,
    int in_dim,
    const int8_t* qx,
    QuantAct qa,
    float* out
) {
    const float32x4_t one = vdupq_n_f32(1.0f);
    for (int r = 0; r + 4 <= out_dim; r += 4) {
        const size_t off = static_cast<size_t>(r) * static_cast<size_t>(in_dim);
        const int8_t* pg = wg + off;
        const int8_t* pu = wu + off;
        int32x4_t g0 = vdupq_n_s32(0), g1 = vdupq_n_s32(0), g2 = vdupq_n_s32(0), g3 = vdupq_n_s32(0);
        int32x4_t u0 = vdupq_n_s32(0), u1 = vdupq_n_s32(0), u2 = vdupq_n_s32(0), u3 = vdupq_n_s32(0);
        int j = 0;
        for (; j + 32 <= in_dim; j += 32, pg += 128, pu += 128) {
            __builtin_prefetch(pg + 512, 0, 0);
            __builtin_prefetch(pu + 512, 0, 0);
            int8x16_t vx0 = vld1q_s8(qx + j);
            int8x16_t vx1 = vld1q_s8(qx + j + 16);
            g0 = vdotq_s32(g0, vld1q_s8(pg + 0), vx0);
            g1 = vdotq_s32(g1, vld1q_s8(pg + 16), vx0);
            g2 = vdotq_s32(g2, vld1q_s8(pg + 32), vx0);
            g3 = vdotq_s32(g3, vld1q_s8(pg + 48), vx0);
            u0 = vdotq_s32(u0, vld1q_s8(pu + 0), vx0);
            u1 = vdotq_s32(u1, vld1q_s8(pu + 16), vx0);
            u2 = vdotq_s32(u2, vld1q_s8(pu + 32), vx0);
            u3 = vdotq_s32(u3, vld1q_s8(pu + 48), vx0);
            g0 = vdotq_s32(g0, vld1q_s8(pg + 64), vx1);
            g1 = vdotq_s32(g1, vld1q_s8(pg + 80), vx1);
            g2 = vdotq_s32(g2, vld1q_s8(pg + 96), vx1);
            g3 = vdotq_s32(g3, vld1q_s8(pg + 112), vx1);
            u0 = vdotq_s32(u0, vld1q_s8(pu + 64), vx1);
            u1 = vdotq_s32(u1, vld1q_s8(pu + 80), vx1);
            u2 = vdotq_s32(u2, vld1q_s8(pu + 96), vx1);
            u3 = vdotq_s32(u3, vld1q_s8(pu + 112), vx1);
        }
        for (; j < in_dim; j += 16, pg += 64, pu += 64) {
            int8x16_t vx = vld1q_s8(qx + j);
            g0 = vdotq_s32(g0, vld1q_s8(pg + 0), vx);
            g1 = vdotq_s32(g1, vld1q_s8(pg + 16), vx);
            g2 = vdotq_s32(g2, vld1q_s8(pg + 32), vx);
            g3 = vdotq_s32(g3, vld1q_s8(pg + 48), vx);
            u0 = vdotq_s32(u0, vld1q_s8(pu + 0), vx);
            u1 = vdotq_s32(u1, vld1q_s8(pu + 16), vx);
            u2 = vdotq_s32(u2, vld1q_s8(pu + 32), vx);
            u3 = vdotq_s32(u3, vld1q_s8(pu + 48), vx);
        }
        int32x4_t sg_sum = vpaddq_s32(vpaddq_s32(g0, g1), vpaddq_s32(g2, g3));
        int32x4_t su_sum = vpaddq_s32(vpaddq_s32(u0, u1), vpaddq_s32(u2, u3));
        float32x4_t gv = vmulq_f32(vcvtq_f32_s32(vmlsq_n_s32(sg_sum, vld1q_s32(rsg + r), qa.zp_shifted)), vmulq_n_f32(vld1q_f32(sg + r), qa.scale));
        float32x4_t uv = vmulq_f32(vcvtq_f32_s32(vmlsq_n_s32(su_sum, vld1q_s32(rsu + r), qa.zp_shifted)), vmulq_n_f32(vld1q_f32(su + r), qa.scale));
        float32x4_t denom = vaddq_f32(one, fast_exp_neg_neon(gv));
        vst1q_f32(out + r, vdivq_f32(vmulq_f32(gv, uv), denom));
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
    const uint8x16_t m0f = vdupq_n_u8(0x0Fu);
    int r = 0;
    for (; r + 8 <= out_dim; r += 8) {
        const uint8_t* p0 = w_q4 + static_cast<size_t>(r) * nb * 64;
        const uint8_t* p1 = p0 + static_cast<size_t>(4) * nb * 64;
        const float* sc0 = scales + static_cast<size_t>(r) * nb;
        const float* sc1 = sc0 + static_cast<size_t>(4) * nb;
        float32x4_t vsum0 = vdupq_n_f32(0.0f);
        float32x4_t vsum1 = vdupq_n_f32(0.0f);
        for (int b = 0; b < nb; ++b, p0 += 256, p1 += 256, sc0 += 4, sc1 += 4) {
            __builtin_prefetch(p0 + 512, 0, 0);
            __builtin_prefetch(p1 + 512, 0, 0);
            const int8_t* xb = qx + b * 128;
            int8x16_t x0 = vld1q_s8(xb + 0);
            int8x16_t x1 = vld1q_s8(xb + 16);
            int8x16_t x2 = vld1q_s8(xb + 32);
            int8x16_t x3 = vld1q_s8(xb + 48);
            int8x16_t x4 = vld1q_s8(xb + 64);
            int8x16_t x5 = vld1q_s8(xb + 80);
            int8x16_t x6 = vld1q_s8(xb + 96);
            int8x16_t x7 = vld1q_s8(xb + 112);

            const int32x4_t vxm = vdupq_n_s32(x_sums8[b]);
            const float xs = x_scales[b];

            int32x4_t a0 = dot128_q4_sdot(p0 + 0, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t a1 = dot128_q4_sdot(p0 + 64, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t a2 = dot128_q4_sdot(p0 + 128, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t a3 = dot128_q4_sdot(p0 + 192, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t d0 = vsubq_s32(vpaddq_s32(vpaddq_s32(a0, a1), vpaddq_s32(a2, a3)), vxm);
            vsum0 = vfmaq_f32(vsum0, vcvtq_f32_s32(d0), vmulq_n_f32(vld1q_f32(sc0), xs));

            int32x4_t b0 = dot128_q4_sdot(p1 + 0, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t b1 = dot128_q4_sdot(p1 + 64, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t b2 = dot128_q4_sdot(p1 + 128, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t b3 = dot128_q4_sdot(p1 + 192, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t d1 = vsubq_s32(vpaddq_s32(vpaddq_s32(b0, b1), vpaddq_s32(b2, b3)), vxm);
            vsum1 = vfmaq_f32(vsum1, vcvtq_f32_s32(d1), vmulq_n_f32(vld1q_f32(sc1), xs));
        }
        vst1q_f32(out + r, vsum0);
        vst1q_f32(out + r + 4, vsum1);
    }
    for (; r + 4 <= out_dim; r += 4) {
        const uint8_t* p = w_q4 + static_cast<size_t>(r) * nb * 64;
        const float* sc = scales + static_cast<size_t>(r) * nb;
        float32x4_t vsum = vdupq_n_f32(0.0f);
        for (int b = 0; b < nb; ++b, p += 256, sc += 4) {
            __builtin_prefetch(p + 512, 0, 0);
            const int8_t* xb = qx + b * 128;
            int8x16_t x0 = vld1q_s8(xb + 0);
            int8x16_t x1 = vld1q_s8(xb + 16);
            int8x16_t x2 = vld1q_s8(xb + 32);
            int8x16_t x3 = vld1q_s8(xb + 48);
            int8x16_t x4 = vld1q_s8(xb + 64);
            int8x16_t x5 = vld1q_s8(xb + 80);
            int8x16_t x6 = vld1q_s8(xb + 96);
            int8x16_t x7 = vld1q_s8(xb + 112);

            int32x4_t a0 = dot128_q4_sdot(p + 0, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t a1 = dot128_q4_sdot(p + 64, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t a2 = dot128_q4_sdot(p + 128, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t a3 = dot128_q4_sdot(p + 192, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t dots = vpaddq_s32(vpaddq_s32(a0, a1), vpaddq_s32(a2, a3));
            dots = vsubq_s32(dots, vdupq_n_s32(x_sums8[b]));
            vsum = vfmaq_f32(vsum, vcvtq_f32_s32(dots), vmulq_n_f32(vld1q_f32(sc), x_scales[b]));
        }
        vst1q_f32(out + r, vsum);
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
    for (int r = r0; r + 4 <= r1; r += 4) {
        const int8_t* w_grp = w + static_cast<size_t>(r) * stride;
        const float s0 = scales[r + 0], s1 = scales[r + 1], s2 = scales[r + 2], s3 = scales[r + 3];
        const int32_t rs0 = row_sums[r + 0], rs1 = row_sums[r + 1], rs2 = row_sums[r + 2], rs3 = row_sums[r + 3];
        const int32x4_t vrs = {rs0, rs1, rs2, rs3};
        const float32x4_t vs = {s0, s1, s2, s3};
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
            const int8_t* p = w_grp;
            for (int j = 0; j < in_dim; j += 16, p += 64) {
                int8x16_t vw0 = vld1q_s8(p + 0);
                int8x16_t vw1 = vld1q_s8(p + 16);
                int8x16_t vw2 = vld1q_s8(p + 32);
                int8x16_t vw3 = vld1q_s8(p + 48);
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
            const int8_t* p = w_grp;
            for (int j = 0; j < in_dim; j += 16, p += 64) {
                int8x16_t vx0 = vld1q_s8(x0 + j);
                c0 = vdotq_s32(c0, vld1q_s8(p + 0), vx0);
                c1 = vdotq_s32(c1, vld1q_s8(p + 16), vx0);
                c2 = vdotq_s32(c2, vld1q_s8(p + 32), vx0);
                c3 = vdotq_s32(c3, vld1q_s8(p + 48), vx0);
            }
            int32x4_t sums = vpaddq_s32(vpaddq_s32(c0, c1), vpaddq_s32(c2, c3));
            float32x4_t f = vcvtq_f32_s32(vmlsq_n_s32(sums, vrs, qas[b].zp_shifted));
            vst1q_f32(out_base + static_cast<size_t>(b) * out_dim + r, vmulq_f32(f, vmulq_n_f32(vs, qas[b].scale)));
        }
    }
}

__attribute__((target("i8mm")))
void gemm_prepacked_i8mm(
    const int8_t* w_pack4,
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

    for (int r = r0; r + 4 <= r1; r += 4) {
        const int8_t* wp_base = w_pack4 + static_cast<size_t>(r) * static_cast<size_t>(in_dim);
        const float32x4_t vs = vld1q_f32(scales + r);
        const int32x4_t vrs = vld1q_s32(row_sums + r);

        auto store_pair = [&](int b0, int b1, int32x4_t c0, int32x4_t c1) {
            int32x4_t d0 = vuzp1q_s32(c0, c1);
            int32x4_t d1 = vuzp2q_s32(c0, c1);
            float32x4_t f0 = vcvtq_f32_s32(vmlsq_n_s32(d0, vrs, qas[b0].zp_shifted));
            float32x4_t f1 = vcvtq_f32_s32(vmlsq_n_s32(d1, vrs, qas[b1].zp_shifted));
            vst1q_f32(out_base + static_cast<size_t>(b0) * out_dim + r, vmulq_f32(f0, vmulq_n_f32(vs, qas[b0].scale)));
            vst1q_f32(out_base + static_cast<size_t>(b1) * out_dim + r, vmulq_f32(f1, vmulq_n_f32(vs, qas[b1].scale)));
        };

        int bp = 0;
        for (; bp + 4 <= b_pairs; bp += 4) {
            const int8_t* xp0 = x_pack + static_cast<size_t>(bp + 0) * tile_stride;
            const int8_t* xp1 = x_pack + static_cast<size_t>(bp + 1) * tile_stride;
            const int8_t* xp2 = x_pack + static_cast<size_t>(bp + 2) * tile_stride;
            const int8_t* xp3 = x_pack + static_cast<size_t>(bp + 3) * tile_stride;
            int32x4_t c00 = vdupq_n_s32(0), c01 = vdupq_n_s32(0), c02 = vdupq_n_s32(0), c03 = vdupq_n_s32(0);
            int32x4_t c10 = vdupq_n_s32(0), c11 = vdupq_n_s32(0), c12 = vdupq_n_s32(0), c13 = vdupq_n_s32(0);
            const int8_t* p = wp_base;
            for (int kt = 0; kt < k_tiles; kt += 2, p += 64) {
                int64x2_t w0 = vreinterpretq_s64_s8(vld1q_s8(p + 0));
                int64x2_t w1 = vreinterpretq_s64_s8(vld1q_s8(p + 16));
                int64x2_t w2 = vreinterpretq_s64_s8(vld1q_s8(p + 32));
                int64x2_t w3 = vreinterpretq_s64_s8(vld1q_s8(p + 48));
                int8x16_t va0_lo = vreinterpretq_s8_s64(vtrn1q_s64(w0, w1));
                int8x16_t va0_hi = vreinterpretq_s8_s64(vtrn2q_s64(w0, w1));
                int8x16_t va1_lo = vreinterpretq_s8_s64(vtrn1q_s64(w2, w3));
                int8x16_t va1_hi = vreinterpretq_s8_s64(vtrn2q_s64(w2, w3));
                const int off_lo = kt * 16;
                const int off_hi = off_lo + 16;
                int8x16_t vb0 = vld1q_s8(xp0 + off_lo);
                int8x16_t vb1 = vld1q_s8(xp1 + off_lo);
                int8x16_t vb2 = vld1q_s8(xp2 + off_lo);
                int8x16_t vb3 = vld1q_s8(xp3 + off_lo);
                c00 = vmmlaq_s32(c00, va0_lo, vb0);
                c01 = vmmlaq_s32(c01, va0_lo, vb1);
                c02 = vmmlaq_s32(c02, va0_lo, vb2);
                c03 = vmmlaq_s32(c03, va0_lo, vb3);
                c10 = vmmlaq_s32(c10, va1_lo, vb0);
                c11 = vmmlaq_s32(c11, va1_lo, vb1);
                c12 = vmmlaq_s32(c12, va1_lo, vb2);
                c13 = vmmlaq_s32(c13, va1_lo, vb3);
                vb0 = vld1q_s8(xp0 + off_hi);
                vb1 = vld1q_s8(xp1 + off_hi);
                vb2 = vld1q_s8(xp2 + off_hi);
                vb3 = vld1q_s8(xp3 + off_hi);
                c00 = vmmlaq_s32(c00, va0_hi, vb0);
                c01 = vmmlaq_s32(c01, va0_hi, vb1);
                c02 = vmmlaq_s32(c02, va0_hi, vb2);
                c03 = vmmlaq_s32(c03, va0_hi, vb3);
                c10 = vmmlaq_s32(c10, va1_hi, vb0);
                c11 = vmmlaq_s32(c11, va1_hi, vb1);
                c12 = vmmlaq_s32(c12, va1_hi, vb2);
                c13 = vmmlaq_s32(c13, va1_hi, vb3);
            }
            const int b0 = bp * 2;
            store_pair(b0 + 0, b0 + 1, c00, c10);
            store_pair(b0 + 2, b0 + 3, c01, c11);
            store_pair(b0 + 4, b0 + 5, c02, c12);
            store_pair(b0 + 6, b0 + 7, c03, c13);
        }
        for (; bp + 2 <= b_pairs; bp += 2) {
            const int8_t* xp0 = x_pack + static_cast<size_t>(bp + 0) * tile_stride;
            const int8_t* xp1 = x_pack + static_cast<size_t>(bp + 1) * tile_stride;
            int32x4_t c00 = vdupq_n_s32(0), c01 = vdupq_n_s32(0);
            int32x4_t c10 = vdupq_n_s32(0), c11 = vdupq_n_s32(0);
            const int8_t* p = wp_base;
            for (int kt = 0; kt < k_tiles; kt += 2, p += 64) {
                int64x2_t w0 = vreinterpretq_s64_s8(vld1q_s8(p + 0));
                int64x2_t w1 = vreinterpretq_s64_s8(vld1q_s8(p + 16));
                int64x2_t w2 = vreinterpretq_s64_s8(vld1q_s8(p + 32));
                int64x2_t w3 = vreinterpretq_s64_s8(vld1q_s8(p + 48));
                int8x16_t va0_lo = vreinterpretq_s8_s64(vtrn1q_s64(w0, w1));
                int8x16_t va0_hi = vreinterpretq_s8_s64(vtrn2q_s64(w0, w1));
                int8x16_t va1_lo = vreinterpretq_s8_s64(vtrn1q_s64(w2, w3));
                int8x16_t va1_hi = vreinterpretq_s8_s64(vtrn2q_s64(w2, w3));
                int8x16_t vb0_lo = vld1q_s8(xp0 + kt * 16);
                int8x16_t vb1_lo = vld1q_s8(xp1 + kt * 16);
                c00 = vmmlaq_s32(c00, va0_lo, vb0_lo);
                c01 = vmmlaq_s32(c01, va0_lo, vb1_lo);
                c10 = vmmlaq_s32(c10, va1_lo, vb0_lo);
                c11 = vmmlaq_s32(c11, va1_lo, vb1_lo);
                int8x16_t vb0_hi = vld1q_s8(xp0 + (kt + 1) * 16);
                int8x16_t vb1_hi = vld1q_s8(xp1 + (kt + 1) * 16);
                c00 = vmmlaq_s32(c00, va0_hi, vb0_hi);
                c01 = vmmlaq_s32(c01, va0_hi, vb1_hi);
                c10 = vmmlaq_s32(c10, va1_hi, vb0_hi);
                c11 = vmmlaq_s32(c11, va1_hi, vb1_hi);
            }
            const int b0 = bp * 2;
            store_pair(b0 + 0, b0 + 1, c00, c10);
            store_pair(b0 + 2, b0 + 3, c01, c11);
        }
        for (; bp < b_pairs; ++bp) {
            const int8_t* xp0 = x_pack + static_cast<size_t>(bp) * tile_stride;
            int32x4_t c00 = vdupq_n_s32(0), c10 = vdupq_n_s32(0);
            const int8_t* p = wp_base;
            for (int kt = 0; kt < k_tiles; kt += 2, p += 64) {
                int64x2_t w0 = vreinterpretq_s64_s8(vld1q_s8(p + 0));
                int64x2_t w1 = vreinterpretq_s64_s8(vld1q_s8(p + 16));
                int64x2_t w2 = vreinterpretq_s64_s8(vld1q_s8(p + 32));
                int64x2_t w3 = vreinterpretq_s64_s8(vld1q_s8(p + 48));
                int8x16_t vb0_lo = vld1q_s8(xp0 + kt * 16);
                int8x16_t vb0_hi = vld1q_s8(xp0 + (kt + 1) * 16);
                c00 = vmmlaq_s32(c00, vreinterpretq_s8_s64(vtrn1q_s64(w0, w1)), vb0_lo);
                c10 = vmmlaq_s32(c10, vreinterpretq_s8_s64(vtrn1q_s64(w2, w3)), vb0_lo);
                c00 = vmmlaq_s32(c00, vreinterpretq_s8_s64(vtrn2q_s64(w0, w1)), vb0_hi);
                c10 = vmmlaq_s32(c10, vreinterpretq_s8_s64(vtrn2q_s64(w2, w3)), vb0_hi);
            }
            store_pair(bp * 2, bp * 2 + 1, c00, c10);
        }
        if (has_tail_b) {
            const int b0 = b_pairs * 2;
            const int8_t* xp_last = x_pack + static_cast<size_t>(b_pairs) * tile_stride;
            int32x4_t c00 = vdupq_n_s32(0), c10 = vdupq_n_s32(0);
            const int8_t* p = wp_base;
            for (int kt = 0; kt < k_tiles; kt += 2, p += 64) {
                int64x2_t w0 = vreinterpretq_s64_s8(vld1q_s8(p + 0));
                int64x2_t w1 = vreinterpretq_s64_s8(vld1q_s8(p + 16));
                int64x2_t w2 = vreinterpretq_s64_s8(vld1q_s8(p + 32));
                int64x2_t w3 = vreinterpretq_s64_s8(vld1q_s8(p + 48));
                int8x16_t vb0_lo = vld1q_s8(xp_last + kt * 16);
                int8x16_t vb0_hi = vld1q_s8(xp_last + (kt + 1) * 16);
                c00 = vmmlaq_s32(c00, vreinterpretq_s8_s64(vtrn1q_s64(w0, w1)), vb0_lo);
                c10 = vmmlaq_s32(c10, vreinterpretq_s8_s64(vtrn1q_s64(w2, w3)), vb0_lo);
                c00 = vmmlaq_s32(c00, vreinterpretq_s8_s64(vtrn2q_s64(w0, w1)), vb0_hi);
                c10 = vmmlaq_s32(c10, vreinterpretq_s8_s64(vtrn2q_s64(w2, w3)), vb0_hi);
            }
            int32x4_t d0 = vuzp1q_s32(c00, c10);
            float32x4_t f0 = vcvtq_f32_s32(vmlsq_n_s32(d0, vrs, qas[b0].zp_shifted));
            vst1q_f32(out_base + static_cast<size_t>(b0) * out_dim + r, vmulq_f32(f0, vmulq_n_f32(vs, qas[b0].scale)));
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
    const size_t blk_pack_stride = 16 * 16;
    const size_t tok_pack_stride = static_cast<size_t>(nb) * blk_pack_stride;
    const int b_pairs = batch / 2;
    const bool has_tail_b = (batch & 1) != 0;

    alignas(64) int8_t wp0_all[24 * 256];
    alignas(64) int8_t wp1_all[24 * 256];
    alignas(64) int8_t wp2_all[24 * 256];
    alignas(64) int8_t wp3_all[24 * 256];

    int r = r0;
    for (; r + 8 <= r1; r += 8) {
        const uint8_t* p0 = w_q4 + static_cast<size_t>(r) * nb * 64;
        const uint8_t* p1 = w_q4 + static_cast<size_t>(r + 4) * nb * 64;
        const float* sc0_base = scales + static_cast<size_t>(r) * nb;
        const float* sc1_base = scales + static_cast<size_t>(r + 4) * nb;
        for (int blk = 0; blk < nb; ++blk) {
            const uint8_t* pg0 = p0 + static_cast<size_t>(blk) * 256;
            const uint8_t* pg1 = p1 + static_cast<size_t>(blk) * 256;
            unpack_q4_pair_block128_i8mm(pg0 + 0, pg0 + 64, wp0_all + static_cast<size_t>(blk) * 256);
            unpack_q4_pair_block128_i8mm(pg0 + 128, pg0 + 192, wp1_all + static_cast<size_t>(blk) * 256);
            unpack_q4_pair_block128_i8mm(pg1 + 0, pg1 + 64, wp2_all + static_cast<size_t>(blk) * 256);
            unpack_q4_pair_block128_i8mm(pg1 + 128, pg1 + 192, wp3_all + static_cast<size_t>(blk) * 256);
        }

        int bp = 0;
        for (; bp + 2 <= b_pairs; bp += 2) {
            const int8_t* xp0_base = x_pack + static_cast<size_t>(bp + 0) * tok_pack_stride;
            const int8_t* xp1_base = x_pack + static_cast<size_t>(bp + 1) * tok_pack_stride;
            const int b0 = bp * 2, b1 = b0 + 1, b2 = b0 + 2, b3 = b0 + 3;
            const float* xs0_p = x_scales + static_cast<size_t>(b0) * nb;
            const float* xs1_p = x_scales + static_cast<size_t>(b1) * nb;
            const float* xs2_p = x_scales + static_cast<size_t>(b2) * nb;
            const float* xs3_p = x_scales + static_cast<size_t>(b3) * nb;
            const int32_t* xm0_p = x_sums8 + static_cast<size_t>(b0) * nb;
            const int32_t* xm1_p = x_sums8 + static_cast<size_t>(b1) * nb;
            const int32_t* xm2_p = x_sums8 + static_cast<size_t>(b2) * nb;
            const int32_t* xm3_p = x_sums8 + static_cast<size_t>(b3) * nb;

            float32x4_t acc0l = vdupq_n_f32(0.0f), acc0h = vdupq_n_f32(0.0f);
            float32x4_t acc1l = vdupq_n_f32(0.0f), acc1h = vdupq_n_f32(0.0f);
            float32x4_t acc2l = vdupq_n_f32(0.0f), acc2h = vdupq_n_f32(0.0f);
            float32x4_t acc3l = vdupq_n_f32(0.0f), acc3h = vdupq_n_f32(0.0f);

            for (int blk = 0; blk < nb; ++blk) {
                const int8_t* wp0 = wp0_all + static_cast<size_t>(blk) * 256;
                const int8_t* wp1 = wp1_all + static_cast<size_t>(blk) * 256;
                const int8_t* wp2 = wp2_all + static_cast<size_t>(blk) * 256;
                const int8_t* wp3 = wp3_all + static_cast<size_t>(blk) * 256;
                const int8_t* xp0 = xp0_base + static_cast<size_t>(blk) * blk_pack_stride;
                const int8_t* xp1 = xp1_base + static_cast<size_t>(blk) * blk_pack_stride;
                int32x4_t c00 = vdupq_n_s32(0), c01 = vdupq_n_s32(0);
                int32x4_t c10 = vdupq_n_s32(0), c11 = vdupq_n_s32(0);
                int32x4_t c20 = vdupq_n_s32(0), c21 = vdupq_n_s32(0);
                int32x4_t c30 = vdupq_n_s32(0), c31 = vdupq_n_s32(0);
                for (int kt = 0; kt < 16; ++kt) {
                    int8x16_t vb0 = vld1q_s8(xp0 + kt * 16);
                    int8x16_t vb1 = vld1q_s8(xp1 + kt * 16);
                    int8x16_t va0 = vld1q_s8(wp0 + kt * 16);
                    int8x16_t va1 = vld1q_s8(wp1 + kt * 16);
                    int8x16_t va2 = vld1q_s8(wp2 + kt * 16);
                    int8x16_t va3 = vld1q_s8(wp3 + kt * 16);
                    c00 = vmmlaq_s32(c00, va0, vb0); c01 = vmmlaq_s32(c01, va0, vb1);
                    c10 = vmmlaq_s32(c10, va1, vb0); c11 = vmmlaq_s32(c11, va1, vb1);
                    c20 = vmmlaq_s32(c20, va2, vb0); c21 = vmmlaq_s32(c21, va2, vb1);
                    c30 = vmmlaq_s32(c30, va3, vb0); c31 = vmmlaq_s32(c31, va3, vb1);
                }
                float32x4_t vs0 = vld1q_f32(sc0_base + static_cast<size_t>(blk) * 4);
                float32x4_t vs1 = vld1q_f32(sc1_base + static_cast<size_t>(blk) * 4);
                int32x4_t vxm0 = vdupq_n_s32(xm0_p[blk]);
                int32x4_t vxm1 = vdupq_n_s32(xm1_p[blk]);
                int32x4_t vxm2 = vdupq_n_s32(xm2_p[blk]);
                int32x4_t vxm3 = vdupq_n_s32(xm3_p[blk]);
                float xs0 = xs0_p[blk], xs1 = xs1_p[blk], xs2 = xs2_p[blk], xs3 = xs3_p[blk];
                acc0l = vfmaq_f32(acc0l, vcvtq_f32_s32(vsubq_s32(vuzp1q_s32(c00, c10), vxm0)), vmulq_n_f32(vs0, xs0));
                acc0h = vfmaq_f32(acc0h, vcvtq_f32_s32(vsubq_s32(vuzp1q_s32(c20, c30), vxm0)), vmulq_n_f32(vs1, xs0));
                acc1l = vfmaq_f32(acc1l, vcvtq_f32_s32(vsubq_s32(vuzp2q_s32(c00, c10), vxm1)), vmulq_n_f32(vs0, xs1));
                acc1h = vfmaq_f32(acc1h, vcvtq_f32_s32(vsubq_s32(vuzp2q_s32(c20, c30), vxm1)), vmulq_n_f32(vs1, xs1));
                acc2l = vfmaq_f32(acc2l, vcvtq_f32_s32(vsubq_s32(vuzp1q_s32(c01, c11), vxm2)), vmulq_n_f32(vs0, xs2));
                acc2h = vfmaq_f32(acc2h, vcvtq_f32_s32(vsubq_s32(vuzp1q_s32(c21, c31), vxm2)), vmulq_n_f32(vs1, xs2));
                acc3l = vfmaq_f32(acc3l, vcvtq_f32_s32(vsubq_s32(vuzp2q_s32(c01, c11), vxm3)), vmulq_n_f32(vs0, xs3));
                acc3h = vfmaq_f32(acc3h, vcvtq_f32_s32(vsubq_s32(vuzp2q_s32(c21, c31), vxm3)), vmulq_n_f32(vs1, xs3));
            }
            float* o0 = out_base + static_cast<size_t>(b0) * out_dim + r;
            float* o1 = out_base + static_cast<size_t>(b1) * out_dim + r;
            float* o2 = out_base + static_cast<size_t>(b2) * out_dim + r;
            float* o3 = out_base + static_cast<size_t>(b3) * out_dim + r;
            vst1q_f32(o0, acc0l); vst1q_f32(o0 + 4, acc0h);
            vst1q_f32(o1, acc1l); vst1q_f32(o1 + 4, acc1h);
            vst1q_f32(o2, acc2l); vst1q_f32(o2 + 4, acc2h);
            vst1q_f32(o3, acc3l); vst1q_f32(o3 + 4, acc3h);
        }
        for (; bp < b_pairs; ++bp) {
            const int8_t* xp0_base = x_pack + static_cast<size_t>(bp) * tok_pack_stride;
            const int b0 = bp * 2, b1 = b0 + 1;
            const float* xs0_p = x_scales + static_cast<size_t>(b0) * nb;
            const float* xs1_p = x_scales + static_cast<size_t>(b1) * nb;
            const int32_t* xm0_p = x_sums8 + static_cast<size_t>(b0) * nb;
            const int32_t* xm1_p = x_sums8 + static_cast<size_t>(b1) * nb;
            float32x4_t acc0l = vdupq_n_f32(0.0f), acc0h = vdupq_n_f32(0.0f);
            float32x4_t acc1l = vdupq_n_f32(0.0f), acc1h = vdupq_n_f32(0.0f);
            for (int blk = 0; blk < nb; ++blk) {
                const int8_t* wp0 = wp0_all + static_cast<size_t>(blk) * 256;
                const int8_t* wp1 = wp1_all + static_cast<size_t>(blk) * 256;
                const int8_t* wp2 = wp2_all + static_cast<size_t>(blk) * 256;
                const int8_t* wp3 = wp3_all + static_cast<size_t>(blk) * 256;
                const int8_t* xp0 = xp0_base + static_cast<size_t>(blk) * blk_pack_stride;
                int32x4_t c00 = vdupq_n_s32(0), c10 = vdupq_n_s32(0);
                int32x4_t c20 = vdupq_n_s32(0), c30 = vdupq_n_s32(0);
                for (int kt = 0; kt < 16; ++kt) {
                    int8x16_t vb0 = vld1q_s8(xp0 + kt * 16);
                    c00 = vmmlaq_s32(c00, vld1q_s8(wp0 + kt * 16), vb0);
                    c10 = vmmlaq_s32(c10, vld1q_s8(wp1 + kt * 16), vb0);
                    c20 = vmmlaq_s32(c20, vld1q_s8(wp2 + kt * 16), vb0);
                    c30 = vmmlaq_s32(c30, vld1q_s8(wp3 + kt * 16), vb0);
                }
                float32x4_t vs0 = vld1q_f32(sc0_base + static_cast<size_t>(blk) * 4);
                float32x4_t vs1 = vld1q_f32(sc1_base + static_cast<size_t>(blk) * 4);
                int32x4_t vxm0 = vdupq_n_s32(xm0_p[blk]);
                int32x4_t vxm1 = vdupq_n_s32(xm1_p[blk]);
                float xs0 = xs0_p[blk], xs1 = xs1_p[blk];
                acc0l = vfmaq_f32(acc0l, vcvtq_f32_s32(vsubq_s32(vuzp1q_s32(c00, c10), vxm0)), vmulq_n_f32(vs0, xs0));
                acc0h = vfmaq_f32(acc0h, vcvtq_f32_s32(vsubq_s32(vuzp1q_s32(c20, c30), vxm0)), vmulq_n_f32(vs1, xs0));
                acc1l = vfmaq_f32(acc1l, vcvtq_f32_s32(vsubq_s32(vuzp2q_s32(c00, c10), vxm1)), vmulq_n_f32(vs0, xs1));
                acc1h = vfmaq_f32(acc1h, vcvtq_f32_s32(vsubq_s32(vuzp2q_s32(c20, c30), vxm1)), vmulq_n_f32(vs1, xs1));
            }
            float* o0 = out_base + static_cast<size_t>(b0) * out_dim + r;
            float* o1 = out_base + static_cast<size_t>(b1) * out_dim + r;
            vst1q_f32(o0, acc0l); vst1q_f32(o0 + 4, acc0h);
            vst1q_f32(o1, acc1l); vst1q_f32(o1 + 4, acc1h);
        }
        if (has_tail_b) {
            const int b0 = b_pairs * 2;
            const int8_t* xp0_base = x_pack + static_cast<size_t>(b_pairs) * tok_pack_stride;
            const float* xs0_p = x_scales + static_cast<size_t>(b0) * nb;
            const int32_t* xm0_p = x_sums8 + static_cast<size_t>(b0) * nb;
            float32x4_t acc0l = vdupq_n_f32(0.0f), acc0h = vdupq_n_f32(0.0f);
            for (int blk = 0; blk < nb; ++blk) {
                const int8_t* wp0 = wp0_all + static_cast<size_t>(blk) * 256;
                const int8_t* wp1 = wp1_all + static_cast<size_t>(blk) * 256;
                const int8_t* wp2 = wp2_all + static_cast<size_t>(blk) * 256;
                const int8_t* wp3 = wp3_all + static_cast<size_t>(blk) * 256;
                const int8_t* xp0 = xp0_base + static_cast<size_t>(blk) * blk_pack_stride;
                int32x4_t c00 = vdupq_n_s32(0), c10 = vdupq_n_s32(0);
                int32x4_t c20 = vdupq_n_s32(0), c30 = vdupq_n_s32(0);
                for (int kt = 0; kt < 16; ++kt) {
                    int8x16_t vb0 = vld1q_s8(xp0 + kt * 16);
                    c00 = vmmlaq_s32(c00, vld1q_s8(wp0 + kt * 16), vb0);
                    c10 = vmmlaq_s32(c10, vld1q_s8(wp1 + kt * 16), vb0);
                    c20 = vmmlaq_s32(c20, vld1q_s8(wp2 + kt * 16), vb0);
                    c30 = vmmlaq_s32(c30, vld1q_s8(wp3 + kt * 16), vb0);
                }
                float32x4_t vs0 = vld1q_f32(sc0_base + static_cast<size_t>(blk) * 4);
                float32x4_t vs1 = vld1q_f32(sc1_base + static_cast<size_t>(blk) * 4);
                int32x4_t vxm0 = vdupq_n_s32(xm0_p[blk]);
                float xs0 = xs0_p[blk];
                acc0l = vfmaq_f32(acc0l, vcvtq_f32_s32(vsubq_s32(vuzp1q_s32(c00, c10), vxm0)), vmulq_n_f32(vs0, xs0));
                acc0h = vfmaq_f32(acc0h, vcvtq_f32_s32(vsubq_s32(vuzp1q_s32(c20, c30), vxm0)), vmulq_n_f32(vs1, xs0));
            }
            float* o0 = out_base + static_cast<size_t>(b0) * out_dim + r;
            vst1q_f32(o0, acc0l); vst1q_f32(o0 + 4, acc0h);
        }
    }

    for (; r + 4 <= r1; r += 4) {
        const uint8_t* p = w_q4 + static_cast<size_t>(r) * nb * 64;
        const float* sc_base = scales + static_cast<size_t>(r) * nb;
        for (int blk = 0; blk < nb; ++blk) {
            const uint8_t* pg = p + static_cast<size_t>(blk) * 256;
            unpack_q4_pair_block128_i8mm(pg + 0, pg + 64, wp0_all + static_cast<size_t>(blk) * 256);
            unpack_q4_pair_block128_i8mm(pg + 128, pg + 192, wp1_all + static_cast<size_t>(blk) * 256);
        }

        int bp = 0;
        for (; bp + 2 <= b_pairs; bp += 2) {
            const int8_t* xp0_base = x_pack + static_cast<size_t>(bp + 0) * tok_pack_stride;
            const int8_t* xp1_base = x_pack + static_cast<size_t>(bp + 1) * tok_pack_stride;
            const int b0 = bp * 2, b1 = b0 + 1, b2 = b0 + 2, b3 = b0 + 3;
            const float* xs0_p = x_scales + static_cast<size_t>(b0) * nb;
            const float* xs1_p = x_scales + static_cast<size_t>(b1) * nb;
            const float* xs2_p = x_scales + static_cast<size_t>(b2) * nb;
            const float* xs3_p = x_scales + static_cast<size_t>(b3) * nb;
            const int32_t* xm0_p = x_sums8 + static_cast<size_t>(b0) * nb;
            const int32_t* xm1_p = x_sums8 + static_cast<size_t>(b1) * nb;
            const int32_t* xm2_p = x_sums8 + static_cast<size_t>(b2) * nb;
            const int32_t* xm3_p = x_sums8 + static_cast<size_t>(b3) * nb;

            float32x4_t acc0 = vdupq_n_f32(0.0f);
            float32x4_t acc1 = vdupq_n_f32(0.0f);
            float32x4_t acc2 = vdupq_n_f32(0.0f);
            float32x4_t acc3 = vdupq_n_f32(0.0f);

            for (int blk = 0; blk < nb; ++blk) {
                const int8_t* wp0 = wp0_all + static_cast<size_t>(blk) * 256;
                const int8_t* wp1 = wp1_all + static_cast<size_t>(blk) * 256;
                const int8_t* xp0 = xp0_base + static_cast<size_t>(blk) * blk_pack_stride;
                const int8_t* xp1 = xp1_base + static_cast<size_t>(blk) * blk_pack_stride;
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
                float32x4_t vs = vld1q_f32(sc_base + static_cast<size_t>(blk) * 4);
                int32x4_t d0 = vsubq_s32(vuzp1q_s32(c00, c10), vdupq_n_s32(xm0_p[blk]));
                int32x4_t d1 = vsubq_s32(vuzp2q_s32(c00, c10), vdupq_n_s32(xm1_p[blk]));
                int32x4_t d2 = vsubq_s32(vuzp1q_s32(c01, c11), vdupq_n_s32(xm2_p[blk]));
                int32x4_t d3 = vsubq_s32(vuzp2q_s32(c01, c11), vdupq_n_s32(xm3_p[blk]));
                acc0 = vfmaq_f32(acc0, vcvtq_f32_s32(d0), vmulq_n_f32(vs, xs0_p[blk]));
                acc1 = vfmaq_f32(acc1, vcvtq_f32_s32(d1), vmulq_n_f32(vs, xs1_p[blk]));
                acc2 = vfmaq_f32(acc2, vcvtq_f32_s32(d2), vmulq_n_f32(vs, xs2_p[blk]));
                acc3 = vfmaq_f32(acc3, vcvtq_f32_s32(d3), vmulq_n_f32(vs, xs3_p[blk]));
            }
            vst1q_f32(out_base + static_cast<size_t>(b0) * out_dim + r, acc0);
            vst1q_f32(out_base + static_cast<size_t>(b1) * out_dim + r, acc1);
            vst1q_f32(out_base + static_cast<size_t>(b2) * out_dim + r, acc2);
            vst1q_f32(out_base + static_cast<size_t>(b3) * out_dim + r, acc3);
        }
        for (; bp < b_pairs; ++bp) {
            const int8_t* xp0_base = x_pack + static_cast<size_t>(bp) * tok_pack_stride;
            const int b0 = bp * 2, b1 = b0 + 1;
            const float* xs0_p = x_scales + static_cast<size_t>(b0) * nb;
            const float* xs1_p = x_scales + static_cast<size_t>(b1) * nb;
            const int32_t* xm0_p = x_sums8 + static_cast<size_t>(b0) * nb;
            const int32_t* xm1_p = x_sums8 + static_cast<size_t>(b1) * nb;
            float32x4_t acc0 = vdupq_n_f32(0.0f);
            float32x4_t acc1 = vdupq_n_f32(0.0f);
            for (int blk = 0; blk < nb; ++blk) {
                const int8_t* wp0 = wp0_all + static_cast<size_t>(blk) * 256;
                const int8_t* wp1 = wp1_all + static_cast<size_t>(blk) * 256;
                const int8_t* xp0 = xp0_base + static_cast<size_t>(blk) * blk_pack_stride;
                int32x4_t c00 = vdupq_n_s32(0), c10 = vdupq_n_s32(0);
                for (int kt = 0; kt < 16; ++kt) {
                    int8x16_t vb0 = vld1q_s8(xp0 + kt * 16);
                    c00 = vmmlaq_s32(c00, vld1q_s8(wp0 + kt * 16), vb0);
                    c10 = vmmlaq_s32(c10, vld1q_s8(wp1 + kt * 16), vb0);
                }
                float32x4_t vs = vld1q_f32(sc_base + static_cast<size_t>(blk) * 4);
                int32x4_t d0 = vsubq_s32(vuzp1q_s32(c00, c10), vdupq_n_s32(xm0_p[blk]));
                int32x4_t d1 = vsubq_s32(vuzp2q_s32(c00, c10), vdupq_n_s32(xm1_p[blk]));
                acc0 = vfmaq_f32(acc0, vcvtq_f32_s32(d0), vmulq_n_f32(vs, xs0_p[blk]));
                acc1 = vfmaq_f32(acc1, vcvtq_f32_s32(d1), vmulq_n_f32(vs, xs1_p[blk]));
            }
            vst1q_f32(out_base + static_cast<size_t>(b0) * out_dim + r, acc0);
            vst1q_f32(out_base + static_cast<size_t>(b1) * out_dim + r, acc1);
        }
        if (has_tail_b) {
            const int b0 = b_pairs * 2;
            const int8_t* xp0_base = x_pack + static_cast<size_t>(b_pairs) * tok_pack_stride;
            const float* xs0_p = x_scales + static_cast<size_t>(b0) * nb;
            const int32_t* xm0_p = x_sums8 + static_cast<size_t>(b0) * nb;
            float32x4_t acc0 = vdupq_n_f32(0.0f);
            for (int blk = 0; blk < nb; ++blk) {
                const int8_t* wp0 = wp0_all + static_cast<size_t>(blk) * 256;
                const int8_t* wp1 = wp1_all + static_cast<size_t>(blk) * 256;
                const int8_t* xp0 = xp0_base + static_cast<size_t>(blk) * blk_pack_stride;
                int32x4_t c00 = vdupq_n_s32(0), c10 = vdupq_n_s32(0);
                for (int kt = 0; kt < 16; ++kt) {
                    int8x16_t vb0 = vld1q_s8(xp0 + kt * 16);
                    c00 = vmmlaq_s32(c00, vld1q_s8(wp0 + kt * 16), vb0);
                    c10 = vmmlaq_s32(c10, vld1q_s8(wp1 + kt * 16), vb0);
                }
                float32x4_t vs = vld1q_f32(sc_base + static_cast<size_t>(blk) * 4);
                int32x4_t d0 = vsubq_s32(vuzp1q_s32(c00, c10), vdupq_n_s32(xm0_p[blk]));
                acc0 = vfmaq_f32(acc0, vcvtq_f32_s32(d0), vmulq_n_f32(vs, xs0_p[blk]));
            }
            vst1q_f32(out_base + static_cast<size_t>(b0) * out_dim + r, acc0);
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
    for (int r = 0; r + 4 <= out_dim; r += 4) {
        const int8_t* p = w + static_cast<size_t>(r) * static_cast<size_t>(in_dim);
        int32_t sums[4] = {0, 0, 0, 0};
#ifdef VIENEU_BB_NEON
        int32x4_t a0 = vdupq_n_s32(0), a1 = vdupq_n_s32(0), a2 = vdupq_n_s32(0), a3 = vdupq_n_s32(0);
        for (int j = 0; j < in_dim; j += 16, p += 64) {
            int8x16_t vx = vld1q_s8(qx + j);
            int8x8_t vxl = vget_low_s8(vx), vxh = vget_high_s8(vx);
            int8x16_t w0 = vld1q_s8(p + 0), w1 = vld1q_s8(p + 16), w2 = vld1q_s8(p + 32), w3 = vld1q_s8(p + 48);
            a0 = vpadalq_s16(a0, vmull_s8(vget_low_s8(w0), vxl)); a0 = vpadalq_s16(a0, vmull_s8(vget_high_s8(w0), vxh));
            a1 = vpadalq_s16(a1, vmull_s8(vget_low_s8(w1), vxl)); a1 = vpadalq_s16(a1, vmull_s8(vget_high_s8(w1), vxh));
            a2 = vpadalq_s16(a2, vmull_s8(vget_low_s8(w2), vxl)); a2 = vpadalq_s16(a2, vmull_s8(vget_high_s8(w2), vxh));
            a3 = vpadalq_s16(a3, vmull_s8(vget_low_s8(w3), vxl)); a3 = vpadalq_s16(a3, vmull_s8(vget_high_s8(w3), vxh));
        }
#if defined(__aarch64__)
        vst1q_s32(sums, vpaddq_s32(vpaddq_s32(a0, a1), vpaddq_s32(a2, a3)));
#else
        int32_t t0[4], t1[4], t2[4], t3[4];
        vst1q_s32(t0, a0); vst1q_s32(t1, a1); vst1q_s32(t2, a2); vst1q_s32(t3, a3);
        sums[0] = t0[0] + t0[1] + t0[2] + t0[3];
        sums[1] = t1[0] + t1[1] + t1[2] + t1[3];
        sums[2] = t2[0] + t2[1] + t2[2] + t2[3];
        sums[3] = t3[0] + t3[1] + t3[2] + t3[3];
#endif
#else
        for (int j = 0; j < in_dim; j += 16, p += 64) {
            const int8_t* xj = qx + j;
            for (int lane = 0; lane < 4; ++lane) {
                const int8_t* pl = p + lane * 16;
                int32_t acc = sums[lane];
                for (int k = 0; k < 16; ++k) acc += static_cast<int32_t>(pl[k]) * static_cast<int32_t>(xj[k]);
                sums[lane] = acc;
            }
        }
#endif
        for (int lane = 0; lane < 4; ++lane) {
            out[r + lane] = static_cast<float>(sums[lane] - qa.zp_shifted * row_sums[r + lane]) * (scales[r + lane] * qa.scale);
        }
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
    for (int r = 0; r + 4 <= out_dim; r += 4) {
        const uint8_t* p = w_q4 + static_cast<size_t>(r) * nb * 64;
        const float* sc = scales + static_cast<size_t>(r) * nb;
        float totals[4] = {0.0f, 0.0f, 0.0f, 0.0f};
        for (int b = 0; b < nb; ++b, p += 256, sc += 4) {
            const int8_t* xb = qx + b * 128;
            const int32_t xm = x_sums8[b];
            const float xs = x_scales[b];
            for (int lane = 0; lane < 4; ++lane) {
                const uint8_t* pl = p + lane * 64;
                int32_t acc = 0;
                for (int i = 0; i < 64; ++i) {
                    uint8_t byte = pl[i];
                    acc += static_cast<int32_t>(byte & 0x0Fu) * static_cast<int32_t>(xb[i]);
                    acc += static_cast<int32_t>(byte >> 4) * static_cast<int32_t>(xb[i + 64]);
                }
                totals[lane] += static_cast<float>(acc - xm) * (sc[lane] * xs);
            }
        }
        out[r + 0] = totals[0];
        out[r + 1] = totals[1];
        out[r + 2] = totals[2];
        out[r + 3] = totals[3];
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

#if defined(__aarch64__)
__attribute__((target("fp16")))
inline float32x4_t hsum4_f16_bb(float16x8_t d0, float16x8_t d1, float16x8_t d2, float16x8_t d3) {
    float16x8_t s = vpaddq_f16(vpaddq_f16(d0, d1), vpaddq_f16(d2, d3));
    return vpaddq_f32(vcvt_f32_f16(vget_low_f16(s)), vcvt_f32_f16(vget_high_f16(s)));
}

__attribute__((target("fp16")))
void gemv_f16_asimdhp(
    const uint16_t* w_f16,
    int out_dim,
    int in_dim,
    const uint16_t* x_f16,
    float* out
) {
    const float16_t* wf = reinterpret_cast<const float16_t*>(w_f16);
    const float16_t* xf = reinterpret_cast<const float16_t*>(x_f16);
    const size_t stride = static_cast<size_t>(in_dim);
    int r = 0;
    for (; r + 4 <= out_dim; r += 4) {
        const float16_t* w0 = wf + static_cast<size_t>(r + 0) * stride;
        const float16_t* w1 = wf + static_cast<size_t>(r + 1) * stride;
        const float16_t* w2 = wf + static_cast<size_t>(r + 2) * stride;
        const float16_t* w3 = wf + static_cast<size_t>(r + 3) * stride;
        float32x4_t vsum = vdupq_n_f32(0.0f);
        for (int kb = 0; kb < in_dim; kb += 128) {
            const int ke = std::min(in_dim, kb + 128);
            float16x8_t a0 = vdupq_n_f16(0.0f), a1 = vdupq_n_f16(0.0f);
            float16x8_t a2 = vdupq_n_f16(0.0f), a3 = vdupq_n_f16(0.0f);
            for (int k = kb; k < ke; k += 8) {
                if (k + 64 < in_dim) {
                    __builtin_prefetch(w0 + k + 64, 0, 0);
                    __builtin_prefetch(w1 + k + 64, 0, 0);
                    __builtin_prefetch(w2 + k + 64, 0, 0);
                    __builtin_prefetch(w3 + k + 64, 0, 0);
                }
                float16x8_t vx = vld1q_f16(xf + k);
                a0 = vfmaq_f16(a0, vld1q_f16(w0 + k), vx);
                a1 = vfmaq_f16(a1, vld1q_f16(w1 + k), vx);
                a2 = vfmaq_f16(a2, vld1q_f16(w2 + k), vx);
                a3 = vfmaq_f16(a3, vld1q_f16(w3 + k), vx);
            }
            vsum = vaddq_f32(vsum, hsum4_f16_bb(a0, a1, a2, a3));
        }
        vst1q_f32(out + r, vsum);
    }
    for (; r < out_dim; ++r) {
        const float16_t* wr = wf + static_cast<size_t>(r) * stride;
        float sum = 0.0f;
        for (int kb = 0; kb < in_dim; kb += 128) {
            const int ke = std::min(in_dim, kb + 128);
            float16x8_t a0 = vdupq_n_f16(0.0f);
            for (int k = kb; k < ke; k += 8) {
                a0 = vfmaq_f16(a0, vld1q_f16(wr + k), vld1q_f16(xf + k));
            }
            float32x4_t s = vaddq_f32(vcvt_f32_f16(vget_low_f16(a0)), vcvt_f32_f16(vget_high_f16(a0)));
            sum += vaddvq_f32(s);
        }
        out[r] = sum;
    }
}

__attribute__((target("fp16")))
void gemm_f16_asimdhp_slice(
    const uint16_t* w_f16,
    int r0,
    int r1,
    int out_dim,
    int in_dim,
    int batch,
    const uint16_t* x_f16_base,
    float* out_base
) {
    const float16_t* wf = reinterpret_cast<const float16_t*>(w_f16);
    const float16_t* xf_base = reinterpret_cast<const float16_t*>(x_f16_base);
    const size_t stride = static_cast<size_t>(in_dim);
    int r = r0;
    for (; r + 4 <= r1; r += 4) {
        const float16_t* w0 = wf + static_cast<size_t>(r + 0) * stride;
        const float16_t* w1 = wf + static_cast<size_t>(r + 1) * stride;
        const float16_t* w2 = wf + static_cast<size_t>(r + 2) * stride;
        const float16_t* w3 = wf + static_cast<size_t>(r + 3) * stride;
        int b = 0;
        for (; b + 4 <= batch; b += 4) {
            const float16_t* x0 = xf_base + static_cast<size_t>(b + 0) * stride;
            const float16_t* x1 = xf_base + static_cast<size_t>(b + 1) * stride;
            const float16_t* x2 = xf_base + static_cast<size_t>(b + 2) * stride;
            const float16_t* x3 = xf_base + static_cast<size_t>(b + 3) * stride;
            float32x4_t acc0 = vdupq_n_f32(0.0f);
            float32x4_t acc1 = vdupq_n_f32(0.0f);
            float32x4_t acc2 = vdupq_n_f32(0.0f);
            float32x4_t acc3 = vdupq_n_f32(0.0f);
            for (int kb = 0; kb < in_dim; kb += 128) {
                const int ke = std::min(in_dim, kb + 128);
                float16x8_t c00 = vdupq_n_f16(0.0f), c01 = vdupq_n_f16(0.0f), c02 = vdupq_n_f16(0.0f), c03 = vdupq_n_f16(0.0f);
                float16x8_t c10 = vdupq_n_f16(0.0f), c11 = vdupq_n_f16(0.0f), c12 = vdupq_n_f16(0.0f), c13 = vdupq_n_f16(0.0f);
                float16x8_t c20 = vdupq_n_f16(0.0f), c21 = vdupq_n_f16(0.0f), c22 = vdupq_n_f16(0.0f), c23 = vdupq_n_f16(0.0f);
                float16x8_t c30 = vdupq_n_f16(0.0f), c31 = vdupq_n_f16(0.0f), c32 = vdupq_n_f16(0.0f), c33 = vdupq_n_f16(0.0f);
                for (int k = kb; k < ke; k += 8) {
                    float16x8_t vw0 = vld1q_f16(w0 + k);
                    float16x8_t vw1 = vld1q_f16(w1 + k);
                    float16x8_t vw2 = vld1q_f16(w2 + k);
                    float16x8_t vw3 = vld1q_f16(w3 + k);
                    float16x8_t vx0 = vld1q_f16(x0 + k);
                    c00 = vfmaq_f16(c00, vw0, vx0); c10 = vfmaq_f16(c10, vw1, vx0);
                    c20 = vfmaq_f16(c20, vw2, vx0); c30 = vfmaq_f16(c30, vw3, vx0);
                    float16x8_t vx1 = vld1q_f16(x1 + k);
                    c01 = vfmaq_f16(c01, vw0, vx1); c11 = vfmaq_f16(c11, vw1, vx1);
                    c21 = vfmaq_f16(c21, vw2, vx1); c31 = vfmaq_f16(c31, vw3, vx1);
                    float16x8_t vx2 = vld1q_f16(x2 + k);
                    c02 = vfmaq_f16(c02, vw0, vx2); c12 = vfmaq_f16(c12, vw1, vx2);
                    c22 = vfmaq_f16(c22, vw2, vx2); c32 = vfmaq_f16(c32, vw3, vx2);
                    float16x8_t vx3 = vld1q_f16(x3 + k);
                    c03 = vfmaq_f16(c03, vw0, vx3); c13 = vfmaq_f16(c13, vw1, vx3);
                    c23 = vfmaq_f16(c23, vw2, vx3); c33 = vfmaq_f16(c33, vw3, vx3);
                }
                acc0 = vaddq_f32(acc0, hsum4_f16_bb(c00, c10, c20, c30));
                acc1 = vaddq_f32(acc1, hsum4_f16_bb(c01, c11, c21, c31));
                acc2 = vaddq_f32(acc2, hsum4_f16_bb(c02, c12, c22, c32));
                acc3 = vaddq_f32(acc3, hsum4_f16_bb(c03, c13, c23, c33));
            }
            vst1q_f32(out_base + static_cast<size_t>(b + 0) * out_dim + r, acc0);
            vst1q_f32(out_base + static_cast<size_t>(b + 1) * out_dim + r, acc1);
            vst1q_f32(out_base + static_cast<size_t>(b + 2) * out_dim + r, acc2);
            vst1q_f32(out_base + static_cast<size_t>(b + 3) * out_dim + r, acc3);
        }
        for (; b < batch; ++b) {
            const float16_t* x0 = xf_base + static_cast<size_t>(b) * stride;
            float32x4_t acc0 = vdupq_n_f32(0.0f);
            for (int kb = 0; kb < in_dim; kb += 128) {
                const int ke = std::min(in_dim, kb + 128);
                float16x8_t c0 = vdupq_n_f16(0.0f), c1 = vdupq_n_f16(0.0f);
                float16x8_t c2 = vdupq_n_f16(0.0f), c3 = vdupq_n_f16(0.0f);
                for (int k = kb; k < ke; k += 8) {
                    float16x8_t vx0 = vld1q_f16(x0 + k);
                    c0 = vfmaq_f16(c0, vld1q_f16(w0 + k), vx0);
                    c1 = vfmaq_f16(c1, vld1q_f16(w1 + k), vx0);
                    c2 = vfmaq_f16(c2, vld1q_f16(w2 + k), vx0);
                    c3 = vfmaq_f16(c3, vld1q_f16(w3 + k), vx0);
                }
                acc0 = vaddq_f32(acc0, hsum4_f16_bb(c0, c1, c2, c3));
            }
            vst1q_f32(out_base + static_cast<size_t>(b) * out_dim + r, acc0);
        }
    }
    for (; r < r1; ++r) {
        const float16_t* wr = wf + static_cast<size_t>(r) * stride;
        for (int b = 0; b < batch; ++b) {
            const float16_t* x0 = xf_base + static_cast<size_t>(b) * stride;
            float sum = 0.0f;
            for (int kb = 0; kb < in_dim; kb += 128) {
                const int ke = std::min(in_dim, kb + 128);
                float16x8_t c0 = vdupq_n_f16(0.0f);
                for (int k = kb; k < ke; k += 8) {
                    c0 = vfmaq_f16(c0, vld1q_f16(wr + k), vld1q_f16(x0 + k));
                }
                float32x4_t s = vaddq_f32(vcvt_f32_f16(vget_low_f16(c0)), vcvt_f32_f16(vget_high_f16(c0)));
                sum += vaddvq_f32(s);
            }
            out_base[static_cast<size_t>(b) * out_dim + r] = sum;
        }
    }
}
#endif

void gemv_f16_fallback(
    const uint16_t* w_f16,
    int out_dim,
    int in_dim,
    const float* x_f32,
    float* out
) {
    const size_t stride = static_cast<size_t>(in_dim);
    for (int r = 0; r < out_dim; ++r) {
        out[r] = dot_f32_f16(x_f32, w_f16 + static_cast<size_t>(r) * stride, in_dim);
    }
}

void gemv_f16_slice(
    bool has_fphp,
    const uint16_t* w_f16,
    int r0,
    int r1,
    int in_dim,
    const uint16_t* x_f16,
    const float* x_f32,
    float* dst
) {
    const int count = r1 - r0;
    const size_t off = static_cast<size_t>(r0) * static_cast<size_t>(in_dim);
#if defined(__aarch64__)
    if (has_fphp) {
        gemv_f16_asimdhp(w_f16 + off, count, in_dim, x_f16, dst);
        return;
    }
#else
    (void)has_fphp;
    (void)x_f16;
#endif
    gemv_f16_fallback(w_f16 + off, count, in_dim, x_f32, dst);
}

void gemm_f16_slice(
    bool has_fphp,
    const uint16_t* w_f16,
    int r0,
    int r1,
    int out_dim,
    int in_dim,
    int batch,
    const uint16_t* x_f16_base,
    const float* x_f32_base,
    float* out_base
) {
#if defined(__aarch64__)
    if (has_fphp) {
        gemm_f16_asimdhp_slice(w_f16, r0, r1, out_dim, in_dim, batch, x_f16_base, out_base);
        return;
    }
#else
    (void)has_fphp;
    (void)x_f16_base;
#endif
    const size_t stride = static_cast<size_t>(in_dim);
    for (int r = r0; r < r1; ++r) {
        const uint16_t* wr = w_f16 + static_cast<size_t>(r) * stride;
        for (int b = 0; b < batch; ++b) {
            out_base[static_cast<size_t>(b) * out_dim + r] =
                dot_f32_f16(x_f32_base + static_cast<size_t>(b) * stride, wr, in_dim);
        }
    }
}

}

void NativeBackboneEngine::free_linear(QuantLinear& ql) {
    std::free(ql.w);
    std::free(ql.w_q4);
    std::free(ql.w_f16);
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
    : has_sdot_(detect_sdot()), has_i8mm_(detect_i8mm()), has_fphp_(detect_fphp()) {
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
    std::vector<std::string> fp32_mm_raw;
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
            if (!parse_graph_proto(onnx_buf.data(), pos, pos + static_cast<size_t>(ln), inits, mm_weights, nbits_nodes, fp32_mm_raw)) return;
            pos += static_cast<size_t>(ln);
        } else {
            if (!skip_field(onnx_buf.data(), end, pos, wt)) return;
        }
    }

    std::vector<std::string> fp32_mm_weights;
    if (nbits_nodes.size() < static_cast<size_t>(kLayers * 4) && mm_weights.size() != static_cast<size_t>(kLayers * 7)) {
        for (const std::string& wname : fp32_mm_raw) {
            auto it = inits.find(wname);
            if (it != inits.end() && it->second.dtype == 1 && it->second.dims.size() == 2) {
                fp32_mm_weights.push_back(wname);
            }
        }
    }

    std::vector<uint8_t> ext_buf;
    std::ifstream dfs;
    size_t dfs_size = 0;
    if (nbits_nodes.size() >= static_cast<size_t>(kLayers * 4)) {
        is_q4_ = true;
    } else if (mm_weights.size() == static_cast<size_t>(kLayers * 7)) {
        std::ifstream ifs_ext(shared_data_path, std::ios::binary | std::ios::ate);
        if (!ifs_ext.is_open()) return;
        const std::streamsize data_sz = ifs_ext.tellg();
        if (data_sz <= 0) return;
        ext_buf.resize(static_cast<size_t>(data_sz));
        ifs_ext.seekg(0, std::ios::beg);
        if (!ifs_ext.read(reinterpret_cast<char*>(ext_buf.data()), data_sz)) return;
    } else if (fp32_mm_weights.size() == static_cast<size_t>(kLayers * 7)) {
        is_fp16_ = true;
        if (!shared_data_path.empty()) {
            dfs.open(shared_data_path, std::ios::binary | std::ios::ate);
            if (!dfs.is_open()) return;
            const std::streamsize data_sz = dfs.tellg();
            if (data_sz <= 0) return;
            dfs_size = static_cast<size_t>(data_sz);
        }
    } else {
        return;
    }

    auto load_norm = [&](const std::string& name, size_t n, float*& dst) -> bool {
        auto it = inits.find(name);
        if (it == inits.end()) return false;
        if (is_fp16_) return extract_float_vec_stream(it->second, dfs, dfs_size, n, dst);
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
    } else if (is_fp16_) {
        std::vector<float> tmp_w;
        auto alloc_fp16 = [&](QuantLinear& ql, int in_dim, int out_dim) -> bool {
            ql.in_dim = in_dim;
            ql.out_dim = out_dim;
            ql.q4 = false;
            ql.fp16 = true;
            ql.w_f16 = static_cast<uint16_t*>(alloc64(static_cast<size_t>(out_dim) * static_cast<size_t>(in_dim) * sizeof(uint16_t)));
            return ql.w_f16 != nullptr;
        };

        auto load_fp16_linear = [&](const std::string& w_name, int in_dim, int out_dim, QuantLinear& ql) -> bool {
            auto tw = inits.find(w_name);
            if (tw == inits.end()) return false;
            if (!alloc_fp16(ql, in_dim, out_dim)) return false;
            return transpose_f32_to_f16_stream(tw->second, dfs, dfs_size, in_dim, out_dim, tmp_w, ql.w_f16);
        };

        auto load_fp16_fused_qkv = [&](int base_idx, QuantLinear& qkv) -> bool {
            if (!alloc_fp16(qkv, kHidden, kQkvDim)) return false;
            const int dims[3] = {kHidden, kKvDim, kKvDim};
            int row_off = 0;
            for (int k = 0; k < 3; ++k) {
                auto tw = inits.find(fp32_mm_weights[static_cast<size_t>(base_idx + k)]);
                if (tw == inits.end()) return false;
                if (!transpose_f32_to_f16_stream(
                        tw->second, dfs, dfs_size, kHidden, dims[k], tmp_w,
                        qkv.w_f16 + static_cast<size_t>(row_off) * kHidden)) {
                    return false;
                }
                row_off += dims[k];
            }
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
            if (!load_fp16_fused_qkv(base, lay.qkv_proj)) return;
            if (!load_fp16_linear(fp32_mm_weights[static_cast<size_t>(base + 3)], kHidden, kHidden, lay.o_proj)) return;
            if (!load_fp16_linear(fp32_mm_weights[static_cast<size_t>(base + 4)], kHidden, kInter, lay.gate_proj)) return;
            if (!load_fp16_linear(fp32_mm_weights[static_cast<size_t>(base + 5)], kHidden, kInter, lay.up_proj)) return;
            if (!load_fp16_linear(fp32_mm_weights[static_cast<size_t>(base + 6)], kInter, kHidden, lay.down_proj)) return;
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
    if (is_fp16_) {
        if (scr_xh_h_.size() < seq * kHidden) scr_xh_h_.resize(seq * kHidden);
        if (scr_xh_i_.size() < seq * kInter) scr_xh_i_.resize(seq * kInter);
    } else {
        if (scr_qx_h_.size() < seq * kHidden) scr_qx_h_.resize(seq * kHidden);
        if (scr_qx_i_.size() < seq * kInter) scr_qx_i_.resize(seq * kInter);
        if (scr_xpack_.size() < static_cast<size_t>(b_pairs) * static_cast<size_t>(kInter) * 2) {
            scr_xpack_.resize(static_cast<size_t>(b_pairs) * static_cast<size_t>(kInter) * 2);
        }
        if (scr_xscales_.size() < seq * max_nb) scr_xscales_.resize(seq * max_nb);
        if (scr_xsums_.size() < seq * max_nb) scr_xsums_.resize(seq * max_nb);
    }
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
        int bp0 = 0, bp1 = 0;
        split_range(b_pairs, 1, tid, nthreads, bp0, bp1);
        const int t0 = std::min(bp0 * 2, prompt_len);
        const int t1 = std::min(bp1 * 2, prompt_len);
        int kv_r0 = 0, kv_r1 = 0;
        split_range(kKvHeads, 1, tid, nthreads, kv_r0, kv_r1);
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

        auto run_gemm_slice = [&](const QuantLinear& ql, const int8_t* qx, const uint16_t* xh, const float* xf, float* out_base) {
            int r0 = 0, r1 = 0;
            split_range(ql.out_dim, 16, tid, nthreads, r0, r1);
            if (r0 >= r1) return;
            if (ql.fp16) {
                gemm_f16_slice(has_fphp_, ql.w_f16, r0, r1, ql.out_dim, ql.in_dim, prompt_len, xh, xf, out_base);
                return;
            }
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
            if (has_i8mm_ && ql.w && prompt_len >= 4) {
                gemm_prepacked_i8mm(
                    ql.w, ql.scales, ql.row_sums, r0, r1, ql.out_dim, ql.in_dim, prompt_len,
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
            for (int r = r0; r + 4 <= r1; r += 4) {
                const int8_t* w_grp = ql.w + static_cast<size_t>(r) * stride;
                for (int b = 0; b < prompt_len; ++b) {
                    const int8_t* xb = qx + static_cast<size_t>(b) * stride;
                    int32_t sums[4] = {0, 0, 0, 0};
                    const int8_t* p = w_grp;
                    for (int j = 0; j < ql.in_dim; j += 16, p += 64) {
                        const int8_t* xj = xb + j;
                        for (int lane = 0; lane < 4; ++lane) {
                            const int8_t* pl = p + lane * 16;
                            int32_t acc = sums[lane];
                            for (int k = 0; k < 16; ++k) acc += static_cast<int32_t>(pl[k]) * static_cast<int32_t>(xj[k]);
                            sums[lane] = acc;
                        }
                    }
                    float* ob = out_base + static_cast<size_t>(b) * ql.out_dim + r;
                    for (int lane = 0; lane < 4; ++lane) {
                        ob[lane] = static_cast<float>(sums[lane] - qas[b].zp_shifted * ql.row_sums[r + lane]) *
                            (ql.scales[r + lane] * qas[b].scale);
                    }
                }
            }
        };

        auto quantize_tokens = [&](const float* src, int in_dim, int8_t* qx, uint16_t* xh) {
            if (is_fp16_) {
                if (has_fphp_) {
                    for (int t = t0; t < t1; ++t) {
                        store_f32_to_f16(src + static_cast<size_t>(t) * in_dim, xh + static_cast<size_t>(t) * in_dim, in_dim);
                    }
                }
                return;
            }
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
                pack_x_for_i8mm(qx, in_dim);
            }
        };

        alignas(64) float scores0[kMaxSeq];
        alignas(64) float scores1[kMaxSeq];
        alignas(64) float scores2[kMaxSeq];
        alignas(64) float kh_tmp[kHeadDim];

        for (int l = 0; l < kLayers; ++l) {
            const Layer& lay = layers_[l];
            const size_t layer_kv_base = static_cast<size_t>(l) * kKvHeads * kMaxSeq * kHeadDim;

            if (l == 0) {
                for (int t = t0; t < t1; ++t) {
                    rms_norm(scr_x_.data() + static_cast<size_t>(t) * kHidden, lay.in_norm, scr_norm_.data() + static_cast<size_t>(t) * kHidden, kHidden, kEps);
                }
            } else {
                for (int t = t0; t < t1; ++t) {
                    float* xt = scr_x_.data() + static_cast<size_t>(t) * kHidden;
                    add_inplace(xt, scr_proj_.data() + static_cast<size_t>(t) * kHidden, kHidden);
                    rms_norm(xt, lay.in_norm, scr_norm_.data() + static_cast<size_t>(t) * kHidden, kHidden, kEps);
                }
            }
            quantize_tokens(scr_norm_.data(), kHidden, scr_qx_h_.data(), scr_xh_h_.data());
            barrier.wait();

            run_gemm_slice(lay.qkv_proj, scr_qx_h_.data(), scr_xh_h_.data(), scr_norm_.data(), scr_qkv_.data());
            barrier.wait();

            const bool is_last_layer = (l + 1 == kLayers);
            const int last_t = prompt_len - 1;
            const size_t last_off = static_cast<size_t>(last_t) * kHidden;

            for (int t = t0; t < t1; ++t) {
                float* qkv_t = scr_qkv_.data() + static_cast<size_t>(t) * kQkvDim;
                float* q_t = qkv_t;
                const float* k_t = qkv_t + kHidden;
                const float* v_t = qkv_t + kHidden + kKvDim;
                const float* cos_p = rope_cos_ + t * half;
                const float* sin_p = rope_sin_ + t * half;
                if (!is_last_layer || t == last_t) {
                    for (int h = 0; h < kHeads; ++h) {
                        float* qh = q_t + h * kHeadDim;
                        rms_norm(qh, lay.q_norm, qh, kHeadDim, kEps);
                        apply_rope(qh, cos_p, sin_p, kHeadDim);
                    }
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

            const int attn_t_start = is_last_layer ? last_t : 0;
            if (nthreads <= kKvHeads) {
                for (int kvh = kv_r0; kvh < kv_r1; ++kvh) {
                    const size_t head_base = layer_kv_base + static_cast<size_t>(kvh) * kMaxSeq * kHeadDim;
                    const uint16_t* kc = k_cache_ + head_base;
                    const uint16_t* vc = v_cache_ + head_base;
                    const int h_base = kvh * kGqaGroup;
                    for (int t = attn_t_start; t < prompt_len; ++t) {
                        const float* qh0 = scr_qkv_.data() + static_cast<size_t>(t) * kQkvDim + h_base * kHeadDim;
                        const float* qh1 = qh0 + kHeadDim;
                        const float* qh2 = qh1 + kHeadDim;
                        float max0 = -1e30f, max1 = -1e30f, max2 = -1e30f;
                        for (int s = 0; s <= t; ++s) {
                            if (s + 2 <= t) __builtin_prefetch(kc + static_cast<size_t>(s + 2) * kHeadDim, 0, 0);
                            float sc0, sc1, sc2;
                            dot3_f32_f16(qh0, qh1, qh2, kc + static_cast<size_t>(s) * kHeadDim, kHeadDim, sc0, sc1, sc2);
                            sc0 *= inv_sqrt_d; sc1 *= inv_sqrt_d; sc2 *= inv_sqrt_d;
                            scores0[s] = sc0; scores1[s] = sc1; scores2[s] = sc2;
                            if (sc0 > max0) max0 = sc0;
                            if (sc1 > max1) max1 = sc1;
                            if (sc2 > max2) max2 = sc2;
                        }
                        softmax_inplace(scores0, t + 1, max0);
                        softmax_inplace(scores1, t + 1, max1);
                        softmax_inplace(scores2, t + 1, max2);
                        float* ao0 = scr_attn_.data() + static_cast<size_t>(t) * kHidden + h_base * kHeadDim;
                        float* ao1 = ao0 + kHeadDim;
                        float* ao2 = ao1 + kHeadDim;
                        std::memset(ao0, 0, static_cast<size_t>(kGqaGroup * kHeadDim) * sizeof(float));
                        int s = 0;
                        for (; s + 1 <= t; s += 2) {
                            if (s + 4 <= t) __builtin_prefetch(vc + static_cast<size_t>(s + 4) * kHeadDim, 0, 0);
                            fmadd3_2x_f16_to_f32(
                                ao0, ao1, ao2,
                                vc + static_cast<size_t>(s) * kHeadDim,
                                vc + static_cast<size_t>(s + 1) * kHeadDim,
                                scores0[s], scores1[s], scores2[s],
                                scores0[s + 1], scores1[s + 1], scores2[s + 1],
                                kHeadDim);
                        }
                        if (s <= t) {
                            fmadd3_f16_to_f32(ao0, ao1, ao2, vc + static_cast<size_t>(s) * kHeadDim, scores0[s], scores1[s], scores2[s], kHeadDim);
                        }
                    }
                }
            } else {
                for (int h = h0; h < h1; ++h) {
                    const int kvh = h / kGqaGroup;
                    const size_t head_base = layer_kv_base + static_cast<size_t>(kvh) * kMaxSeq * kHeadDim;
                    const uint16_t* kc = k_cache_ + head_base;
                    const uint16_t* vc = v_cache_ + head_base;
                    for (int t = attn_t_start; t < prompt_len; ++t) {
                        const float* qh = scr_qkv_.data() + static_cast<size_t>(t) * kQkvDim + h * kHeadDim;
                        float max_s = -1e30f;
                        for (int s = 0; s <= t; ++s) {
                            float sc = dot_f32_f16(qh, kc + static_cast<size_t>(s) * kHeadDim, kHeadDim) * inv_sqrt_d;
                            scores0[s] = sc;
                            if (sc > max_s) max_s = sc;
                        }
                        softmax_inplace(scores0, t + 1, max_s);
                        float* ao = scr_attn_.data() + static_cast<size_t>(t) * kHidden + h * kHeadDim;
                        std::memset(ao, 0, kHeadDim * sizeof(float));
                        for (int s = 0; s <= t; ++s) {
                            fmadd_f16_to_f32(ao, vc + static_cast<size_t>(s) * kHeadDim, scores0[s], kHeadDim);
                        }
                    }
                }
            }
            barrier.wait();

            if (is_last_layer) {
                int hid_r0 = 0, hid_r1 = 0;
                split_range(kHidden, 16, tid, nthreads, hid_r0, hid_r1);
                int int_r0 = 0, int_r1 = 0;
                split_range(kInter, 16, tid, nthreads, int_r0, int_r1);

                alignas(64) float x_last[kHidden];
                alignas(64) float h_last[kHidden];
                alignas(64) uint16_t xh_last[kInter];
                alignas(64) int8_t qx_last[kInter];
                alignas(64) float xs_last[kInter / kQ4Block];
                alignas(64) int32_t xm_last[kInter / kQ4Block];
                alignas(64) float up_strip[64];
                QuantAct qa_last{0.0f, 0};
                const float* cur_f32 = h_last;

                auto prep_last = [&](const float* src, int dim) {
                    cur_f32 = src;
                    if (is_fp16_) {
                        if (has_fphp_) store_f32_to_f16(src, xh_last, dim);
                    } else if (is_q4_) {
                        quantize_vec_blk128(src, dim, qx_last, xs_last, xm_last);
                    } else {
                        qa_last = quantize_vec_asym_i8(src, dim, qx_last);
                    }
                };

                auto run_gemv_last = [&](const QuantLinear& ql, int r0, int r1, float* dst) {
                    if (r0 >= r1) return;
                    if (ql.fp16) {
                        gemv_f16_slice(has_fphp_, ql.w_f16, r0, r1, ql.in_dim, xh_last, cur_f32, dst);
                    } else if (ql.q4) {
                        gemv_q4_slice(has_sdot_, ql.w_q4, ql.scales, r0, r1, ql.in_dim, qx_last, xs_last, xm_last, dst);
                    } else {
                        gemv_i8_slice(has_sdot_, ql.w, ql.scales, ql.row_sums, r0, r1, ql.in_dim, qx_last, qa_last, dst);
                    }
                };

                prep_last(scr_attn_.data() + last_off, kHidden);
                run_gemv_last(lay.o_proj, hid_r0, hid_r1, scr_proj_.data() + last_off + hid_r0);
                barrier.wait();

                std::memcpy(x_last, scr_x_.data() + last_off, kHidden * sizeof(float));
                add_inplace(x_last, scr_proj_.data() + last_off, kHidden);
                rms_norm(x_last, lay.post_norm, h_last, kHidden, kEps);
                prep_last(h_last, kHidden);

                float* ffn_last = scr_gate_.data();
#if defined(__aarch64__)
                if (!lay.gate_proj.fp16 && !lay.gate_proj.q4 && has_sdot_) {
                    if (int_r0 < int_r1) {
                        const size_t off = static_cast<size_t>(int_r0) * kHidden;
                        gemv_i8_sdot_silu_dual(
                            lay.gate_proj.w + off, lay.gate_proj.scales + int_r0, lay.gate_proj.row_sums + int_r0,
                            lay.up_proj.w + off, lay.up_proj.scales + int_r0, lay.up_proj.row_sums + int_r0,
                            int_r1 - int_r0, kHidden, qx_last, qa_last, ffn_last + int_r0);
                    }
                } else
#endif
                {
                    for (int blk = int_r0; blk < int_r1; blk += 64) {
                        const int end_r = std::min(blk + 64, int_r1);
                        run_gemv_last(lay.gate_proj, blk, end_r, ffn_last + blk);
                        run_gemv_last(lay.up_proj, blk, end_r, up_strip);
                        silu_mul_inplace(ffn_last + blk, up_strip, end_r - blk);
                    }
                }
                barrier.wait();

                prep_last(ffn_last, kInter);
                run_gemv_last(lay.down_proj, hid_r0, hid_r1, scr_proj_.data() + last_off + hid_r0);
                barrier.wait();

                if (tid == 0) {
                    add_inplace(x_last, scr_proj_.data() + last_off, kHidden);
                    std::memcpy(scr_x_.data() + last_off, x_last, kHidden * sizeof(float));
                }
                break;
            }

            quantize_tokens(scr_attn_.data(), kHidden, scr_qx_h_.data(), scr_xh_h_.data());
            barrier.wait();

            run_gemm_slice(lay.o_proj, scr_qx_h_.data(), scr_xh_h_.data(), scr_attn_.data(), scr_proj_.data());
            barrier.wait();

            for (int t = t0; t < t1; ++t) {
                float* xt = scr_x_.data() + static_cast<size_t>(t) * kHidden;
                add_inplace(xt, scr_proj_.data() + static_cast<size_t>(t) * kHidden, kHidden);
                rms_norm(xt, lay.post_norm, scr_norm_.data() + static_cast<size_t>(t) * kHidden, kHidden, kEps);
            }
            quantize_tokens(scr_norm_.data(), kHidden, scr_qx_h_.data(), scr_xh_h_.data());
            barrier.wait();

            run_gemm_slice(lay.gate_proj, scr_qx_h_.data(), scr_xh_h_.data(), scr_norm_.data(), scr_gate_.data());
            run_gemm_slice(lay.up_proj, scr_qx_h_.data(), scr_xh_h_.data(), scr_norm_.data(), scr_up_.data());
            barrier.wait();

            for (int t = t0; t < t1; ++t) {
                silu_mul_inplace(
                    scr_gate_.data() + static_cast<size_t>(t) * kInter,
                    scr_up_.data() + static_cast<size_t>(t) * kInter,
                    kInter);
            }
            quantize_tokens(scr_gate_.data(), kInter, scr_qx_i_.data(), scr_xh_i_.data());
            barrier.wait();

            run_gemm_slice(lay.down_proj, scr_qx_i_.data(), scr_xh_i_.data(), scr_gate_.data(), scr_proj_.data());
            barrier.wait();
        }
    });

    kv_len_ = prompt_len;
    rms_norm(scr_x_.data() + static_cast<size_t>(prompt_len - 1) * kHidden, final_norm_, out_last_hidden, kHidden, kEps);
    if (prompt_len > 256) {
        std::vector<float>().swap(scr_x_);
        std::vector<float>().swap(scr_norm_);
        std::vector<uint16_t>().swap(scr_xh_h_);
        std::vector<uint16_t>().swap(scr_xh_i_);
        std::vector<int8_t>().swap(scr_qx_h_);
        std::vector<int8_t>().swap(scr_qx_i_);
        std::vector<int8_t>().swap(scr_xpack_);
        std::vector<float>().swap(scr_xscales_);
        std::vector<int32_t>().swap(scr_xsums_);
        std::vector<float>().swap(scr_qkv_);
        std::vector<float>().swap(scr_attn_);
        std::vector<float>().swap(scr_proj_);
        std::vector<float>().swap(scr_gate_);
        std::vector<float>().swap(scr_up_);
    }
    return true;
}

bool NativeBackboneEngine::decode_step(const float* token_embed, int pos, float* out_hidden) {
    if (!valid_ || !token_embed || !out_hidden || pos < 0 || pos >= kMaxSeq || kv_len_ >= kMaxSeq) return false;

    alignas(64) float x_final[kHidden];
    alignas(64) float qkv[kQkvDim];
    alignas(64) float attn_out[kHidden];
    alignas(64) float o_out[kHidden];
    alignas(64) float ffn[kInter];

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
        int kv_r0 = 0, kv_r1 = 0;
        split_range(kKvHeads, 1, tid, nthreads, kv_r0, kv_r1);

        alignas(64) float x_loc[kHidden];
        alignas(64) float h_loc[kHidden];
        alignas(64) uint16_t xh_loc[kInter];
        alignas(64) int8_t qx_loc[kInter];
        alignas(64) float xs_loc[kInter / kQ4Block];
        alignas(64) int32_t xm_loc[kInter / kQ4Block];
        alignas(64) float scores0[kMaxSeq];
        alignas(64) float scores1[kMaxSeq];
        alignas(64) float scores2[kMaxSeq];
        alignas(64) float q_loc[kGqaGroup * kHeadDim];
        alignas(64) float k_loc[kHeadDim];
        alignas(64) float v_loc[kHeadDim];
        alignas(64) float up_strip[64];
        QuantAct qa_loc{0.0f, 0};
        const float* cur_x_f32 = h_loc;

        std::memcpy(x_loc, token_embed, kHidden * sizeof(float));

        auto prep_act = [&](const float* src, int dim) {
            cur_x_f32 = src;
            if (is_fp16_) {
                if (has_fphp_) store_f32_to_f16(src, xh_loc, dim);
            } else if (is_q4_) {
                quantize_vec_blk128(src, dim, qx_loc, xs_loc, xm_loc);
            } else {
                qa_loc = quantize_vec_asym_i8(src, dim, qx_loc);
            }
        };

        auto run_gemv_to = [&](const QuantLinear& ql, int r0, int r1, float* dst) {
            if (r0 >= r1) return;
            if (ql.fp16) {
                gemv_f16_slice(has_fphp_, ql.w_f16, r0, r1, ql.in_dim, xh_loc, cur_x_f32, dst);
            } else if (ql.q4) {
                gemv_q4_slice(has_sdot_, ql.w_q4, ql.scales, r0, r1, ql.in_dim, qx_loc, xs_loc, xm_loc, dst);
            } else {
                gemv_i8_slice(has_sdot_, ql.w, ql.scales, ql.row_sums, r0, r1, ql.in_dim, qx_loc, qa_loc, dst);
            }
        };

        auto run_gemv = [&](const QuantLinear& ql, int r0, int r1, float* dst) {
            run_gemv_to(ql, r0, r1, dst + r0);
        };

        for (int l = 0; l < kLayers; ++l) {
            const Layer& lay = layers_[l];
            const size_t layer_kv_base = static_cast<size_t>(l) * kKvHeads * kMaxSeq * kHeadDim;

            rms_norm(x_loc, lay.in_norm, h_loc, kHidden, kEps);
            prep_act(h_loc, kHidden);

            if (nthreads <= kKvHeads) {
                for (int kvh = kv_r0; kvh < kv_r1; ++kvh) {
                    const int q_off = kvh * kGqaGroup * kHeadDim;
                    const int k_off = kHidden + kvh * kHeadDim;
                    const int v_off = kHidden + kKvDim + kvh * kHeadDim;
                    run_gemv_to(lay.qkv_proj, q_off, q_off + kGqaGroup * kHeadDim, q_loc);
                    run_gemv_to(lay.qkv_proj, k_off, k_off + kHeadDim, k_loc);
                    run_gemv_to(lay.qkv_proj, v_off, v_off + kHeadDim, v_loc);

                    const size_t head_base = layer_kv_base + static_cast<size_t>(kvh) * kMaxSeq * kHeadDim;
                    rms_norm(k_loc, lay.k_norm, k_loc, kHeadDim, kEps);
                    apply_rope(k_loc, cos_p, sin_p, kHeadDim);
                    store_f32_to_f16(k_loc, k_cache_ + head_base + static_cast<size_t>(kv_slot) * kHeadDim, kHeadDim);
                    store_f32_to_f16(v_loc, v_cache_ + head_base + static_cast<size_t>(kv_slot) * kHeadDim, kHeadDim);

                    float* q0 = q_loc;
                    float* q1 = q_loc + kHeadDim;
                    float* q2 = q_loc + 2 * kHeadDim;
                    rms_norm(q0, lay.q_norm, q0, kHeadDim, kEps); apply_rope(q0, cos_p, sin_p, kHeadDim);
                    rms_norm(q1, lay.q_norm, q1, kHeadDim, kEps); apply_rope(q1, cos_p, sin_p, kHeadDim);
                    rms_norm(q2, lay.q_norm, q2, kHeadDim, kEps); apply_rope(q2, cos_p, sin_p, kHeadDim);

                    const uint16_t* kc = k_cache_ + head_base;
                    const uint16_t* vc = v_cache_ + head_base;
                    float max0 = -1e30f, max1 = -1e30f, max2 = -1e30f;
                    for (int t = 0; t < seq; ++t) {
                        if (t + 2 < seq) __builtin_prefetch(kc + static_cast<size_t>(t + 2) * kHeadDim, 0, 0);
                        float s0, s1, s2;
                        dot3_f32_f16(q0, q1, q2, kc + static_cast<size_t>(t) * kHeadDim, kHeadDim, s0, s1, s2);
                        s0 *= inv_sqrt_d; s1 *= inv_sqrt_d; s2 *= inv_sqrt_d;
                        scores0[t] = s0; scores1[t] = s1; scores2[t] = s2;
                        if (s0 > max0) max0 = s0;
                        if (s1 > max1) max1 = s1;
                        if (s2 > max2) max2 = s2;
                    }
                    softmax_inplace(scores0, seq, max0);
                    softmax_inplace(scores1, seq, max1);
                    softmax_inplace(scores2, seq, max2);
                    float* ao0 = attn_out + q_off;
                    float* ao1 = ao0 + kHeadDim;
                    float* ao2 = ao1 + kHeadDim;
                    std::memset(ao0, 0, static_cast<size_t>(kGqaGroup * kHeadDim) * sizeof(float));
                    int t = 0;
                    for (; t + 1 < seq; t += 2) {
                        if (t + 4 < seq) __builtin_prefetch(vc + static_cast<size_t>(t + 4) * kHeadDim, 0, 0);
                        fmadd3_2x_f16_to_f32(
                            ao0, ao1, ao2,
                            vc + static_cast<size_t>(t) * kHeadDim,
                            vc + static_cast<size_t>(t + 1) * kHeadDim,
                            scores0[t], scores1[t], scores2[t],
                            scores0[t + 1], scores1[t + 1], scores2[t + 1],
                            kHeadDim);
                    }
                    if (t < seq) {
                        fmadd3_f16_to_f32(ao0, ao1, ao2, vc + static_cast<size_t>(t) * kHeadDim, scores0[t], scores1[t], scores2[t], kHeadDim);
                    }
                }
            } else {
                run_gemv(lay.qkv_proj, qkv_r0, qkv_r1, qkv);
                barrier.wait();

                const float* k_raw = qkv + kHidden;
                const float* v_raw = qkv + kHidden + kKvDim;
                for (int kvh = kv_r0; kvh < kv_r1; ++kvh) {
                    const size_t head_base = layer_kv_base + static_cast<size_t>(kvh) * kMaxSeq * kHeadDim;
                    rms_norm(k_raw + kvh * kHeadDim, lay.k_norm, k_loc, kHeadDim, kEps);
                    apply_rope(k_loc, cos_p, sin_p, kHeadDim);
                    store_f32_to_f16(k_loc, k_cache_ + head_base + static_cast<size_t>(kv_slot) * kHeadDim, kHeadDim);
                    store_f32_to_f16(v_raw + kvh * kHeadDim, v_cache_ + head_base + static_cast<size_t>(kv_slot) * kHeadDim, kHeadDim);

                    const uint16_t* kc = k_cache_ + head_base;
                    const uint16_t* vc = v_cache_ + head_base;
                    const int hd_end = (kvh + 1) * kGqaGroup;
                    for (int hd = kvh * kGqaGroup; hd < hd_end; ++hd) {
                        float* qh = qkv + hd * kHeadDim;
                        rms_norm(qh, lay.q_norm, qh, kHeadDim, kEps);
                        apply_rope(qh, cos_p, sin_p, kHeadDim);

                        float max_s = -1e30f;
                        for (int t = 0; t < seq; ++t) {
                            float s = dot_f32_f16(qh, kc + static_cast<size_t>(t) * kHeadDim, kHeadDim) * inv_sqrt_d;
                            scores0[t] = s;
                            if (s > max_s) max_s = s;
                        }
                        softmax_inplace(scores0, seq, max_s);
                        float* ao = attn_out + hd * kHeadDim;
                        std::memset(ao, 0, kHeadDim * sizeof(float));
                        for (int t = 0; t < seq; ++t) {
                            fmadd_f16_to_f32(ao, vc + static_cast<size_t>(t) * kHeadDim, scores0[t], kHeadDim);
                        }
                    }
                }
            }
            barrier.wait();

            prep_act(attn_out, kHidden);

            run_gemv(lay.o_proj, hid_r0, hid_r1, o_out);
            barrier.wait();

            add_inplace(x_loc, o_out, kHidden);
            rms_norm(x_loc, lay.post_norm, h_loc, kHidden, kEps);
            prep_act(h_loc, kHidden);

#if defined(__aarch64__)
            if (!lay.gate_proj.fp16 && !lay.gate_proj.q4 && has_sdot_) {
                if (int_r0 < int_r1) {
                    const size_t off = static_cast<size_t>(int_r0) * kHidden;
                    gemv_i8_sdot_silu_dual(
                        lay.gate_proj.w + off, lay.gate_proj.scales + int_r0, lay.gate_proj.row_sums + int_r0,
                        lay.up_proj.w + off, lay.up_proj.scales + int_r0, lay.up_proj.row_sums + int_r0,
                        int_r1 - int_r0, kHidden, qx_loc, qa_loc, ffn + int_r0);
                }
            } else
#endif
            {
                for (int blk = int_r0; blk < int_r1; blk += 64) {
                    const int end_r = std::min(blk + 64, int_r1);
                    const int cnt = end_r - blk;
                    if (lay.gate_proj.fp16) {
                        gemv_f16_slice(has_fphp_, lay.gate_proj.w_f16, blk, end_r, kHidden, xh_loc, cur_x_f32, ffn + blk);
                        gemv_f16_slice(has_fphp_, lay.up_proj.w_f16, blk, end_r, kHidden, xh_loc, cur_x_f32, up_strip);
                    } else if (lay.gate_proj.q4) {
                        gemv_q4_slice(has_sdot_, lay.gate_proj.w_q4, lay.gate_proj.scales, blk, end_r, kHidden, qx_loc, xs_loc, xm_loc, ffn + blk);
                        gemv_q4_slice(has_sdot_, lay.up_proj.w_q4, lay.up_proj.scales, blk, end_r, kHidden, qx_loc, xs_loc, xm_loc, up_strip);
                    } else {
                        gemv_i8_slice(has_sdot_, lay.gate_proj.w, lay.gate_proj.scales, lay.gate_proj.row_sums, blk, end_r, kHidden, qx_loc, qa_loc, ffn + blk);
                        gemv_i8_slice(has_sdot_, lay.up_proj.w, lay.up_proj.scales, lay.up_proj.row_sums, blk, end_r, kHidden, qx_loc, qa_loc, up_strip);
                    }
                    silu_mul_inplace(ffn + blk, up_strip, cnt);
                }
            }
            barrier.wait();

            prep_act(ffn, kInter);

            run_gemv(lay.down_proj, hid_r0, hid_r1, o_out);
            barrier.wait();

            add_inplace(x_loc, o_out, kHidden);
        }

        if (tid == 0) {
            std::memcpy(x_final, x_loc, kHidden * sizeof(float));
        }
    });

    kv_len_ = seq;
    rms_norm(x_final, final_norm_, out_hidden, kHidden, kEps);
    return true;
}

}
