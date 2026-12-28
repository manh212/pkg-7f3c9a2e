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
    if (bytes == 0) return nullptr;
    void* p = nullptr;
    if (posix_memalign(&p, 64, bytes) != 0) return nullptr;
    return p;
}

bool read_varint(const uint8_t* buf, size_t end, size_t& pos, uint64_t& out) {
    out = 0;
    int shift = 0;
    while (pos < end) {
        uint8_t b = buf[pos++];
        out |= static_cast<uint64_t>(b & 0x7Fu) << shift;
        if ((b & 0x80u) == 0) return true;
        shift += 7;
        if (shift > 63) return false;
    }
    return false;
}

bool skip_field(const uint8_t* buf, size_t end, size_t& pos, uint32_t wt) {
    uint64_t v = 0;
    if (wt == 0) return read_varint(buf, end, pos, v);
    if (wt == 1) { if (pos + 8 > end) return false; pos += 8; return true; }
    if (wt == 2) { if (!read_varint(buf, end, pos, v) || pos + v > end) return false; pos += static_cast<size_t>(v); return true; }
    if (wt == 5) { if (pos + 4 > end) return false; pos += 4; return true; }
    return false;
}

struct ParsedTensor {
    std::string name;
    int32_t dtype = 0;
    std::vector<int64_t> dims;
    std::vector<float> fdata;
    const uint8_t* raw_ptr = nullptr;
    size_t raw_len = 0;
    bool has_ext = false;
    size_t ext_offset = 0;
    size_t ext_length = 0;
};

bool parse_kv_entry(const uint8_t* buf, size_t start, size_t end, std::string& key, std::string& val) {
    size_t pos = start;
    while (pos < end) {
        uint64_t tag = 0;
        if (!read_varint(buf, end, pos, tag)) return false;
        uint32_t fn = static_cast<uint32_t>(tag >> 3);
        uint32_t wt = static_cast<uint32_t>(tag & 7u);
        if (fn == 1 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            key.assign(reinterpret_cast<const char*>(buf + pos), static_cast<size_t>(ln));
            pos += static_cast<size_t>(ln);
        } else if (fn == 2 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            val.assign(reinterpret_cast<const char*>(buf + pos), static_cast<size_t>(ln));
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
        if (fn == 1) {
            if (wt == 0) {
                uint64_t d = 0;
                if (!read_varint(buf, end, pos, d)) return false;
                t.dims.push_back(static_cast<int64_t>(d));
            } else if (wt == 2) {
                uint64_t ln = 0;
                if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
                size_t sub_end = pos + static_cast<size_t>(ln);
                while (pos < sub_end) {
                    uint64_t d = 0;
                    if (!read_varint(buf, sub_end, pos, d)) return false;
                    t.dims.push_back(static_cast<int64_t>(d));
                }
            } else {
                if (!skip_field(buf, end, pos, wt)) return false;
            }
        } else if (fn == 2 && wt == 0) {
            uint64_t dt = 0;
            if (!read_varint(buf, end, pos, dt)) return false;
            t.dtype = static_cast<int32_t>(dt);
        } else if (fn == 4) {
            if (wt == 5) {
                if (pos + 4 > end) return false;
                float f = 0.0f;
                std::memcpy(&f, buf + pos, 4);
                t.fdata.push_back(f);
                pos += 4;
            } else if (wt == 2) {
                uint64_t ln = 0;
                if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
                size_t cnt = static_cast<size_t>(ln) / 4;
                size_t old_sz = t.fdata.size();
                t.fdata.resize(old_sz + cnt);
                std::memcpy(t.fdata.data() + old_sz, buf + pos, cnt * 4);
                pos += static_cast<size_t>(ln);
            } else {
                if (!skip_field(buf, end, pos, wt)) return false;
            }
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
            if (k == "offset") {
                t.ext_offset = static_cast<size_t>(std::strtoull(v.c_str(), nullptr, 10));
                t.has_ext = true;
            } else if (k == "length") {
                t.ext_length = static_cast<size_t>(std::strtoull(v.c_str(), nullptr, 10));
                t.has_ext = true;
            }
            pos += static_cast<size_t>(ln);
        } else {
            if (!skip_field(buf, end, pos, wt)) return false;
        }
    }
    return true;
}

bool parse_node_matmul_weight(const uint8_t* buf, size_t start, size_t end, std::string& out_weight_name) {
    size_t pos = start;
    std::string op_type;
    std::vector<std::string> inputs;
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
        } else if (fn == 4 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            op_type.assign(reinterpret_cast<const char*>(buf + pos), static_cast<size_t>(ln));
            pos += static_cast<size_t>(ln);
        } else {
            if (!skip_field(buf, end, pos, wt)) return false;
        }
    }
    if ((op_type == "MatMulInteger" || op_type == "MatMulIntegerToFloat" || op_type == "DynamicQuantizeMatMul") && inputs.size() >= 2) {
        out_weight_name = inputs[1];
        return true;
    }
    return false;
}

bool parse_graph_proto(
    const uint8_t* buf,
    size_t start,
    size_t end,
    std::unordered_map<std::string, ParsedTensor>& inits,
    std::vector<std::string>& mm_weights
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
            std::string w_name;
            if (parse_node_matmul_weight(buf, pos, pos + static_cast<size_t>(ln), w_name)) {
                mm_weights.push_back(std::move(w_name));
            }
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
    if (t.has_ext) {
        if (t.ext_length != expected_bytes || t.ext_offset + expected_bytes > ext_buf.size()) return nullptr;
        return ext_buf.data() + t.ext_offset;
    }
    if (t.raw_ptr && t.raw_len == expected_bytes) return t.raw_ptr;
    return nullptr;
}

bool extract_float_vec(
    const ParsedTensor& t,
    const std::vector<uint8_t>& ext_buf,
    size_t expected,
    float*& dst
) {
    dst = static_cast<float*>(alloc64(expected * sizeof(float)));
    if (!dst) return false;
    const uint8_t* bytes = resolve_tensor_bytes(t, ext_buf, expected * sizeof(float));
    if (bytes) {
        std::memcpy(dst, bytes, expected * sizeof(float));
        return true;
    }
    if (t.fdata.size() == expected) {
        std::memcpy(dst, t.fdata.data(), expected * sizeof(float));
        return true;
    }
    std::free(dst);
    dst = nullptr;
    return false;
}

bool transpose_i8_into(
    const ParsedTensor& w_t,
    const ParsedTensor& s_t,
    const std::vector<uint8_t>& ext_buf,
    int in_dim,
    int out_dim,
    int8_t* dst_w,
    float* dst_s,
    int32_t* dst_sums
) {
    if (w_t.dtype != 3 || w_t.dims.size() != 2 || w_t.dims[0] != in_dim || w_t.dims[1] != out_dim) return false;
    const size_t w_bytes = static_cast<size_t>(in_dim) * static_cast<size_t>(out_dim);
    const uint8_t* raw = resolve_tensor_bytes(w_t, ext_buf, w_bytes);
    if (!raw) return false;

    const size_t s_bytes = static_cast<size_t>(out_dim) * sizeof(float);
    const uint8_t* s_raw = resolve_tensor_bytes(s_t, ext_buf, s_bytes);
    if (s_raw) {
        std::memcpy(dst_s, s_raw, s_bytes);
    } else if (s_t.fdata.size() == static_cast<size_t>(out_dim)) {
        std::memcpy(dst_s, s_t.fdata.data(), s_bytes);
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
    for (int i = 0; i < half; ++i) {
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

float dot_f32(const float* a, const float* b, int n) {
    float s = 0.0f;
    int i = 0;
#ifdef VIENEU_BB_NEON
    float32x4_t acc0 = vdupq_n_f32(0.0f);
    float32x4_t acc1 = vdupq_n_f32(0.0f);
    for (; i + 8 <= n; i += 8) {
        acc0 = vmlaq_f32(acc0, vld1q_f32(a + i), vld1q_f32(b + i));
        acc1 = vmlaq_f32(acc1, vld1q_f32(a + i + 4), vld1q_f32(b + i + 4));
    }
    acc0 = vaddq_f32(acc0, acc1);
#if defined(__aarch64__)
    s = vaddvq_f32(acc0);
#else
    float tmp[4];
    vst1q_f32(tmp, acc0);
    s = tmp[0] + tmp[1] + tmp[2] + tmp[3];
#endif
#endif
    for (; i < n; ++i) s += a[i] * b[i];
    return s;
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
    int r = 0;
    const size_t stride = static_cast<size_t>(in_dim);
    const int32_t zp = qa.zp_shifted;
    const float xs = qa.scale;
    for (; r + 4 <= out_dim; r += 4) {
        const int8_t* w0 = w + static_cast<size_t>(r + 0) * stride;
        const int8_t* w1 = w + static_cast<size_t>(r + 1) * stride;
        const int8_t* w2 = w + static_cast<size_t>(r + 2) * stride;
        const int8_t* w3 = w + static_cast<size_t>(r + 3) * stride;
        int32x4_t acc0 = vdupq_n_s32(0);
        int32x4_t acc1 = vdupq_n_s32(0);
        int32x4_t acc2 = vdupq_n_s32(0);
        int32x4_t acc3 = vdupq_n_s32(0);
        for (int j = 0; j < in_dim; j += 16) {
            __builtin_prefetch(w0 + j + 128, 0, 0);
            __builtin_prefetch(w1 + j + 128, 0, 0);
            __builtin_prefetch(w2 + j + 128, 0, 0);
            __builtin_prefetch(w3 + j + 128, 0, 0);
            const int8x16_t vx = vld1q_s8(qx + j);
            acc0 = vdotq_s32(acc0, vld1q_s8(w0 + j), vx);
            acc1 = vdotq_s32(acc1, vld1q_s8(w1 + j), vx);
            acc2 = vdotq_s32(acc2, vld1q_s8(w2 + j), vx);
            acc3 = vdotq_s32(acc3, vld1q_s8(w3 + j), vx);
        }
        out[r + 0] = static_cast<float>(vaddvq_s32(acc0) - zp * row_sums[r + 0]) * (scales[r + 0] * xs);
        out[r + 1] = static_cast<float>(vaddvq_s32(acc1) - zp * row_sums[r + 1]) * (scales[r + 1] * xs);
        out[r + 2] = static_cast<float>(vaddvq_s32(acc2) - zp * row_sums[r + 2]) * (scales[r + 2] * xs);
        out[r + 3] = static_cast<float>(vaddvq_s32(acc3) - zp * row_sums[r + 3]) * (scales[r + 3] * xs);
    }
    for (; r < out_dim; ++r) {
        const int8_t* wr = w + static_cast<size_t>(r) * stride;
        int32x4_t acc = vdupq_n_s32(0);
        for (int j = 0; j < in_dim; j += 16) {
            acc = vdotq_s32(acc, vld1q_s8(wr + j), vld1q_s8(qx + j));
        }
        out[r] = static_cast<float>(vaddvq_s32(acc) - zp * row_sums[r]) * (scales[r] * xs);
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

            for (int j = 0; j < in_dim; j += 16) {
                const int8x16_t vx0 = vld1q_s8(x0 + j);
                const int8x16_t vx1 = vld1q_s8(x1 + j);
                const int8x16_t vx2 = vld1q_s8(x2 + j);
                const int8x16_t vx3 = vld1q_s8(x3 + j);

                const int8x16_t vw0 = vld1q_s8(w0 + j);
                c00 = vdotq_s32(c00, vw0, vx0);
                c01 = vdotq_s32(c01, vw0, vx1);
                c02 = vdotq_s32(c02, vw0, vx2);
                c03 = vdotq_s32(c03, vw0, vx3);

                const int8x16_t vw1 = vld1q_s8(w1 + j);
                c10 = vdotq_s32(c10, vw1, vx0);
                c11 = vdotq_s32(c11, vw1, vx1);
                c12 = vdotq_s32(c12, vw1, vx2);
                c13 = vdotq_s32(c13, vw1, vx3);

                const int8x16_t vw2 = vld1q_s8(w2 + j);
                c20 = vdotq_s32(c20, vw2, vx0);
                c21 = vdotq_s32(c21, vw2, vx1);
                c22 = vdotq_s32(c22, vw2, vx2);
                c23 = vdotq_s32(c23, vw2, vx3);

                const int8x16_t vw3 = vld1q_s8(w3 + j);
                c30 = vdotq_s32(c30, vw3, vx0);
                c31 = vdotq_s32(c31, vw3, vx1);
                c32 = vdotq_s32(c32, vw3, vx2);
                c33 = vdotq_s32(c33, vw3, vx3);
            }

            float* o0 = out_base + static_cast<size_t>(b + 0) * out_dim + r;
            float* o1 = out_base + static_cast<size_t>(b + 1) * out_dim + r;
            float* o2 = out_base + static_cast<size_t>(b + 2) * out_dim + r;
            float* o3 = out_base + static_cast<size_t>(b + 3) * out_dim + r;

            o0[0] = static_cast<float>(vaddvq_s32(c00) - qas[b + 0].zp_shifted * rs0) * (s0 * qas[b + 0].scale);
            o0[1] = static_cast<float>(vaddvq_s32(c10) - qas[b + 0].zp_shifted * rs1) * (s1 * qas[b + 0].scale);
            o0[2] = static_cast<float>(vaddvq_s32(c20) - qas[b + 0].zp_shifted * rs2) * (s2 * qas[b + 0].scale);
            o0[3] = static_cast<float>(vaddvq_s32(c30) - qas[b + 0].zp_shifted * rs3) * (s3 * qas[b + 0].scale);

            o1[0] = static_cast<float>(vaddvq_s32(c01) - qas[b + 1].zp_shifted * rs0) * (s0 * qas[b + 1].scale);
            o1[1] = static_cast<float>(vaddvq_s32(c11) - qas[b + 1].zp_shifted * rs1) * (s1 * qas[b + 1].scale);
            o1[2] = static_cast<float>(vaddvq_s32(c21) - qas[b + 1].zp_shifted * rs2) * (s2 * qas[b + 1].scale);
            o1[3] = static_cast<float>(vaddvq_s32(c31) - qas[b + 1].zp_shifted * rs3) * (s3 * qas[b + 1].scale);

            o2[0] = static_cast<float>(vaddvq_s32(c02) - qas[b + 2].zp_shifted * rs0) * (s0 * qas[b + 2].scale);
            o2[1] = static_cast<float>(vaddvq_s32(c12) - qas[b + 2].zp_shifted * rs1) * (s1 * qas[b + 2].scale);
            o2[2] = static_cast<float>(vaddvq_s32(c22) - qas[b + 2].zp_shifted * rs2) * (s2 * qas[b + 2].scale);
            o2[3] = static_cast<float>(vaddvq_s32(c32) - qas[b + 2].zp_shifted * rs3) * (s3 * qas[b + 2].scale);

            o3[0] = static_cast<float>(vaddvq_s32(c03) - qas[b + 3].zp_shifted * rs0) * (s0 * qas[b + 3].scale);
            o3[1] = static_cast<float>(vaddvq_s32(c13) - qas[b + 3].zp_shifted * rs1) * (s1 * qas[b + 3].scale);
            o3[2] = static_cast<float>(vaddvq_s32(c23) - qas[b + 3].zp_shifted * rs2) * (s2 * qas[b + 3].scale);
            o3[3] = static_cast<float>(vaddvq_s32(c33) - qas[b + 3].zp_shifted * rs3) * (s3 * qas[b + 3].scale);
        }
        for (; b < batch; ++b) {
            const int8_t* x0 = qx_base + static_cast<size_t>(b) * stride;
            int32x4_t a0 = vdupq_n_s32(0), a1 = vdupq_n_s32(0), a2 = vdupq_n_s32(0), a3 = vdupq_n_s32(0);
            for (int j = 0; j < in_dim; j += 16) {
                const int8x16_t vx = vld1q_s8(x0 + j);
                a0 = vdotq_s32(a0, vld1q_s8(w0 + j), vx);
                a1 = vdotq_s32(a1, vld1q_s8(w1 + j), vx);
                a2 = vdotq_s32(a2, vld1q_s8(w2 + j), vx);
                a3 = vdotq_s32(a3, vld1q_s8(w3 + j), vx);
            }
            float* o0 = out_base + static_cast<size_t>(b) * out_dim + r;
            o0[0] = static_cast<float>(vaddvq_s32(a0) - qas[b].zp_shifted * rs0) * (s0 * qas[b].scale);
            o0[1] = static_cast<float>(vaddvq_s32(a1) - qas[b].zp_shifted * rs1) * (s1 * qas[b].scale);
            o0[2] = static_cast<float>(vaddvq_s32(a2) - qas[b].zp_shifted * rs2) * (s2 * qas[b].scale);
            o0[3] = static_cast<float>(vaddvq_s32(a3) - qas[b].zp_shifted * rs3) * (s3 * qas[b].scale);
        }
    }
    for (; r < r1; ++r) {
        const int8_t* wr = w + static_cast<size_t>(r) * stride;
        const float sr = scales[r];
        const int32_t rs = row_sums[r];
        for (int b = 0; b < batch; ++b) {
            const int8_t* x0 = qx_base + static_cast<size_t>(b) * stride;
            int32x4_t acc = vdupq_n_s32(0);
            for (int j = 0; j < in_dim; j += 16) {
                acc = vdotq_s32(acc, vld1q_s8(wr + j), vld1q_s8(x0 + j));
            }
            out_base[static_cast<size_t>(b) * out_dim + r] = static_cast<float>(vaddvq_s32(acc) - qas[b].zp_shifted * rs) * (sr * qas[b].scale);
        }
    }
}

inline void pack_pair_k8(const int8_t* r0, const int8_t* r1, int in_dim, int8_t* dst) {
    const int k_tiles = in_dim / 8;
    for (int kt = 0; kt < k_tiles; ++kt) {
        std::memcpy(dst + kt * 16, r0 + kt * 8, 8);
        std::memcpy(dst + kt * 16 + 8, r1 + kt * 8, 8);
    }
}

__attribute__((target("i8mm")))
void gemm_ws_i8mm(
    const int8_t* w,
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
    const size_t stride = static_cast<size_t>(in_dim);
    const int k_tiles = in_dim / 8;
    const size_t tile_stride = static_cast<size_t>(k_tiles) * 16;
    const int b_pairs = batch / 2;
    const int b_even = b_pairs * 2;
    std::vector<int8_t> wp0(tile_stride);
    std::vector<int8_t> wp1(tile_stride);

    auto store_2x2 = [&](int r, int b, int32x4_t c) {
        int32_t t[4];
        vst1q_s32(t, c);
        const float sr0 = scales[r + 0];
        const float sr1 = scales[r + 1];
        const int32_t rs0 = row_sums[r + 0];
        const int32_t rs1 = row_sums[r + 1];
        const QuantAct& qa0 = qas[b + 0];
        const QuantAct& qa1 = qas[b + 1];
        float* o0 = out_base + static_cast<size_t>(b + 0) * out_dim + r;
        float* o1 = out_base + static_cast<size_t>(b + 1) * out_dim + r;
        o0[0] = static_cast<float>(t[0] - qa0.zp_shifted * rs0) * (sr0 * qa0.scale);
        o0[1] = static_cast<float>(t[2] - qa0.zp_shifted * rs1) * (sr1 * qa0.scale);
        o1[0] = static_cast<float>(t[1] - qa1.zp_shifted * rs0) * (sr0 * qa1.scale);
        o1[1] = static_cast<float>(t[3] - qa1.zp_shifted * rs1) * (sr1 * qa1.scale);
    };

    int r = r0;
    for (; r + 4 <= r1; r += 4) {
        pack_pair_k8(w + static_cast<size_t>(r + 0) * stride, w + static_cast<size_t>(r + 1) * stride, in_dim, wp0.data());
        pack_pair_k8(w + static_cast<size_t>(r + 2) * stride, w + static_cast<size_t>(r + 3) * stride, in_dim, wp1.data());
        int bp = 0;
        for (; bp + 1 < b_pairs; bp += 2) {
            const int8_t* xp0 = x_pack + static_cast<size_t>(bp + 0) * tile_stride;
            const int8_t* xp1 = x_pack + static_cast<size_t>(bp + 1) * tile_stride;
            int32x4_t c00 = vdupq_n_s32(0), c01 = vdupq_n_s32(0);
            int32x4_t c10 = vdupq_n_s32(0), c11 = vdupq_n_s32(0);
            for (int kt = 0; kt < k_tiles; ++kt) {
                const int off = kt * 16;
                const int8x16_t vw0 = vld1q_s8(wp0.data() + off);
                const int8x16_t vw1 = vld1q_s8(wp1.data() + off);
                const int8x16_t vx0 = vld1q_s8(xp0 + off);
                const int8x16_t vx1 = vld1q_s8(xp1 + off);
                c00 = vmmlaq_s32(c00, vw0, vx0);
                c01 = vmmlaq_s32(c01, vw0, vx1);
                c10 = vmmlaq_s32(c10, vw1, vx0);
                c11 = vmmlaq_s32(c11, vw1, vx1);
            }
            store_2x2(r + 0, bp * 2 + 0, c00);
            store_2x2(r + 0, bp * 2 + 2, c01);
            store_2x2(r + 2, bp * 2 + 0, c10);
            store_2x2(r + 2, bp * 2 + 2, c11);
        }
        for (; bp < b_pairs; ++bp) {
            const int8_t* xp0 = x_pack + static_cast<size_t>(bp) * tile_stride;
            int32x4_t c0 = vdupq_n_s32(0), c1 = vdupq_n_s32(0);
            for (int kt = 0; kt < k_tiles; ++kt) {
                const int off = kt * 16;
                const int8x16_t vx0 = vld1q_s8(xp0 + off);
                c0 = vmmlaq_s32(c0, vld1q_s8(wp0.data() + off), vx0);
                c1 = vmmlaq_s32(c1, vld1q_s8(wp1.data() + off), vx0);
            }
            store_2x2(r + 0, bp * 2, c0);
            store_2x2(r + 2, bp * 2, c1);
        }
        if (b_even < batch) {
            const int8_t* xp_last = x_pack + static_cast<size_t>(b_pairs) * tile_stride;
            int32x4_t c0 = vdupq_n_s32(0), c1 = vdupq_n_s32(0);
            for (int kt = 0; kt < k_tiles; ++kt) {
                const int off = kt * 16;
                const int8x16_t vx = vld1q_s8(xp_last + off);
                c0 = vmmlaq_s32(c0, vld1q_s8(wp0.data() + off), vx);
                c1 = vmmlaq_s32(c1, vld1q_s8(wp1.data() + off), vx);
            }
            int32_t t0[4], t1[4];
            vst1q_s32(t0, c0);
            vst1q_s32(t1, c1);
            const QuantAct& qa = qas[b_even];
            float* o = out_base + static_cast<size_t>(b_even) * out_dim + r;
            o[0] = static_cast<float>(t0[0] - qa.zp_shifted * row_sums[r + 0]) * (scales[r + 0] * qa.scale);
            o[1] = static_cast<float>(t0[2] - qa.zp_shifted * row_sums[r + 1]) * (scales[r + 1] * qa.scale);
            o[2] = static_cast<float>(t1[0] - qa.zp_shifted * row_sums[r + 2]) * (scales[r + 2] * qa.scale);
            o[3] = static_cast<float>(t1[2] - qa.zp_shifted * row_sums[r + 3]) * (scales[r + 3] * qa.scale);
        }
    }
    for (; r + 2 <= r1; r += 2) {
        pack_pair_k8(w + static_cast<size_t>(r + 0) * stride, w + static_cast<size_t>(r + 1) * stride, in_dim, wp0.data());
        for (int bp = 0; bp < b_pairs; ++bp) {
            const int8_t* xp0 = x_pack + static_cast<size_t>(bp) * tile_stride;
            int32x4_t c0 = vdupq_n_s32(0);
            for (int kt = 0; kt < k_tiles; ++kt) {
                const int off = kt * 16;
                c0 = vmmlaq_s32(c0, vld1q_s8(wp0.data() + off), vld1q_s8(xp0 + off));
            }
            store_2x2(r, bp * 2, c0);
        }
        if (b_even < batch) {
            const int8_t* xp_last = x_pack + static_cast<size_t>(b_pairs) * tile_stride;
            int32x4_t c0 = vdupq_n_s32(0);
            for (int kt = 0; kt < k_tiles; ++kt) {
                const int off = kt * 16;
                c0 = vmmlaq_s32(c0, vld1q_s8(wp0.data() + off), vld1q_s8(xp_last + off));
            }
            int32_t t0[4];
            vst1q_s32(t0, c0);
            const QuantAct& qa = qas[b_even];
            float* o = out_base + static_cast<size_t>(b_even) * out_dim + r;
            o[0] = static_cast<float>(t0[0] - qa.zp_shifted * row_sums[r + 0]) * (scales[r + 0] * qa.scale);
            o[1] = static_cast<float>(t0[2] - qa.zp_shifted * row_sums[r + 1]) * (scales[r + 1] * qa.scale);
        }
    }
    if (r < r1) {
        for (int b = 0; b < batch; ++b) {
            const int8_t* wr = w + static_cast<size_t>(r) * stride;
            const int8_t* xp = x_pack + static_cast<size_t>(b / 2) * tile_stride + (b % 2) * 8;
            int32_t sum = 0;
            for (int kt = 0; kt < k_tiles; ++kt) {
                const int8_t* xk = xp + kt * 16;
                const int8_t* wk = wr + kt * 8;
                for (int j = 0; j < 8; ++j) sum += static_cast<int32_t>(wk[j]) * static_cast<int32_t>(xk[j]);
            }
            out_base[static_cast<size_t>(b) * out_dim + r] = static_cast<float>(sum - qas[b].zp_shifted * row_sums[r]) * (scales[r] * qas[b].scale);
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
    const int32_t zp = qa.zp_shifted;
    const float xs = qa.scale;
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
        out[r] = static_cast<float>(sum - zp * row_sums[r]) * (scales[r] * xs);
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

void gemv_i8(
    bool has_sdot,
    const int8_t* w,
    const float* scales,
    const int32_t* row_sums,
    int out_dim,
    int in_dim,
    const int8_t* qx,
    QuantAct qa,
    float* out
) {
    MeridianThreadPool::shared().parallel_for_chunks(out_dim, 16, [&](int r0, int r1) {
        gemv_i8_slice(has_sdot, w, scales, row_sums, r0, r1, in_dim, qx, qa, out + r0);
    });
}

void gemm_batch_i8(
    bool has_sdot,
    bool has_i8mm,
    const int8_t* w,
    const float* scales,
    const int32_t* row_sums,
    int out_dim,
    int in_dim,
    int batch,
    const int8_t* qx_base,
    const QuantAct* qas,
    float* out_base
) {
#if defined(__aarch64__)
    if (has_i8mm && batch >= 4 && (in_dim & 7) == 0) {
        const size_t stride = static_cast<size_t>(in_dim);
        const int b_pairs = (batch + 1) / 2;
        const size_t tile_stride = static_cast<size_t>(in_dim / 8) * 16;
        std::vector<int8_t> x_pack(static_cast<size_t>(b_pairs) * tile_stride);
        for (int bp = 0; bp < b_pairs; ++bp) {
            const int8_t* r0p = qx_base + static_cast<size_t>(bp * 2) * stride;
            const int8_t* r1p = (bp * 2 + 1 < batch) ? (qx_base + static_cast<size_t>(bp * 2 + 1) * stride) : r0p;
            pack_pair_k8(r0p, r1p, in_dim, x_pack.data() + static_cast<size_t>(bp) * tile_stride);
        }
        MeridianThreadPool::shared().parallel_for_chunks(out_dim, 16, [&](int r0, int r1) {
            gemm_ws_i8mm(w, scales, row_sums, r0, r1, out_dim, in_dim, batch, x_pack.data(), qas, out_base);
        });
        return;
    }
#else
    (void)has_i8mm;
#endif
    MeridianThreadPool::shared().parallel_for_chunks(out_dim, 16, [&](int r0, int r1) {
#if defined(__aarch64__)
        if (has_sdot) {
            gemm_ws_sdot(w, scales, row_sums, r0, r1, out_dim, in_dim, batch, qx_base, qas, out_base);
            return;
        }
#else
        (void)has_sdot;
#endif
        const size_t stride = static_cast<size_t>(in_dim);
        for (int r = r0; r < r1; ++r) {
            const int8_t* wr = w + static_cast<size_t>(r) * stride;
            const float sr = scales[r];
            const int32_t rs = row_sums[r];
            for (int b = 0; b < batch; ++b) {
                const int8_t* xb = qx_base + static_cast<size_t>(b) * stride;
                int32_t sum = 0;
                for (int j = 0; j < in_dim; ++j) sum += static_cast<int32_t>(wr[j]) * static_cast<int32_t>(xb[j]);
                out_base[static_cast<size_t>(b) * out_dim + r] = static_cast<float>(sum - qas[b].zp_shifted * rs) * (sr * qas[b].scale);
            }
        }
    });
}

void gemv_swiglu_i8(
    bool has_sdot,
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
    MeridianThreadPool::shared().parallel_for_chunks(out_dim, 16, [&](int r0, int r1) {
        alignas(64) float up_local[512];
        int p = r0;
        while (p < r1) {
            const int blk = std::min(512, r1 - p);
            gemv_i8_slice(has_sdot, wg, sg, rsg, p, p + blk, in_dim, qx, qa, out + p);
            gemv_i8_slice(has_sdot, wu, su, rsu, p, p + blk, in_dim, qx, qa, up_local);
            silu_mul_inplace(out + p, up_local, blk);
            p += blk;
        }
    });
}

}

void NativeBackboneEngine::free_linear(QuantLinear& ql) {
    std::free(ql.w);
    std::free(ql.scales);
    std::free(ql.row_sums);
    ql.w = nullptr;
    ql.scales = nullptr;
    ql.row_sums = nullptr;
    ql.out_dim = 0;
    ql.in_dim = 0;
}

void NativeBackboneEngine::init_rope() {
    const int half = kHeadDim / 2;
    rope_cos_ = static_cast<float*>(alloc64(static_cast<size_t>(kMaxSeq) * half * sizeof(float)));
    rope_sin_ = static_cast<float*>(alloc64(static_cast<size_t>(kMaxSeq) * half * sizeof(float)));
    if (!rope_cos_ || !rope_sin_) return;
    double inv_freq[kHeadDim / 2];
    for (int i = 0; i < half; ++i) {
        inv_freq[i] = 1.0 / std::pow(static_cast<double>(kRopeTheta), static_cast<double>(2 * i) / static_cast<double>(kHeadDim));
    }
    for (int pos = 0; pos < kMaxSeq; ++pos) {
        for (int i = 0; i < half; ++i) {
            const double angle = static_cast<double>(pos) * inv_freq[i];
            rope_cos_[pos * half + i] = static_cast<float>(std::cos(angle));
            rope_sin_[pos * half + i] = static_cast<float>(std::sin(angle));
        }
    }
}

NativeBackboneEngine::NativeBackboneEngine(const std::string& decode_onnx_path, const std::string& shared_data_path)
    : has_sdot_(detect_sdot()), has_i8mm_(detect_i8mm()) {
    std::ifstream ifs(decode_onnx_path, std::ios::binary | std::ios::ate);
    if (!ifs) return;
    const std::streamsize onnx_sz = ifs.tellg();
    if (onnx_sz <= 0 || onnx_sz > 32 * 1024 * 1024) return;
    ifs.seekg(0, std::ios::beg);
    std::vector<uint8_t> onnx_buf(static_cast<size_t>(onnx_sz));
    if (!ifs.read(reinterpret_cast<char*>(onnx_buf.data()), onnx_sz)) return;

    std::ifstream dfs(shared_data_path, std::ios::binary | std::ios::ate);
    if (!dfs) return;
    const std::streamsize data_sz = dfs.tellg();
    if (data_sz <= 0 || data_sz > 256 * 1024 * 1024) return;
    dfs.seekg(0, std::ios::beg);
    std::vector<uint8_t> ext_buf(static_cast<size_t>(data_sz));
    if (!dfs.read(reinterpret_cast<char*>(ext_buf.data()), data_sz)) return;

    std::unordered_map<std::string, ParsedTensor> inits;
    std::vector<std::string> mm_weights;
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
            if (!parse_graph_proto(onnx_buf.data(), pos, pos + static_cast<size_t>(ln), inits, mm_weights)) return;
            pos += static_cast<size_t>(ln);
        } else {
            if (!skip_field(onnx_buf.data(), end, pos, wt)) return;
        }
    }

    if (mm_weights.size() != static_cast<size_t>(kLayers * 7)) return;

    auto load_norm = [&](const std::string& name, size_t n, float*& dst) -> bool {
        auto it = inits.find(name);
        if (it == inits.end()) return false;
        return extract_float_vec(it->second, ext_buf, n, dst);
    };

    auto alloc_linear = [&](QuantLinear& ql, int in_dim, int out_dim) -> bool {
        ql.in_dim = in_dim;
        ql.out_dim = out_dim;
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
        return transpose_i8_into(tw->second, ts->second, ext_buf, in_dim, out_dim, ql.w, ql.scales, ql.row_sums);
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

    if (!load_norm("c.norm.weight", kHidden, final_norm_)) return;

    init_rope();
    const size_t kv_floats = static_cast<size_t>(kLayers) * kKvHeads * kMaxSeq * kHeadDim;
    k_cache_ = static_cast<float*>(alloc64(kv_floats * sizeof(float)));
    v_cache_ = static_cast<float*>(alloc64(kv_floats * sizeof(float)));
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
    std::vector<float> x(seq * kHidden);
    std::memcpy(x.data(), prompt_embeds, seq * kHidden * sizeof(float));

    std::vector<float> norm_buf(seq * kHidden);
    std::vector<int8_t> qx_hidden(seq * kHidden);
    std::vector<QuantAct> qas(seq);
    std::vector<float> qkv_buf(seq * kQkvDim);
    std::vector<float> attn_buf(seq * kHidden);
    std::vector<float> proj_buf(seq * kHidden);
    std::vector<float> gate_buf(seq * kInter);
    std::vector<float> up_buf(seq * kInter);
    std::vector<int8_t> qx_inter(seq * kInter);

    const float inv_sqrt_d = 1.0f / std::sqrt(static_cast<float>(kHeadDim));
    const int half = kHeadDim / 2;

    for (int l = 0; l < kLayers; ++l) {
        const Layer& lay = layers_[l];
        const size_t layer_kv_base = static_cast<size_t>(l) * kKvHeads * kMaxSeq * kHeadDim;

        for (int t = 0; t < prompt_len; ++t) {
            rms_norm(x.data() + static_cast<size_t>(t) * kHidden, lay.in_norm, norm_buf.data() + static_cast<size_t>(t) * kHidden, kHidden, kEps);
            qas[t] = quantize_vec_asym_i8(norm_buf.data() + static_cast<size_t>(t) * kHidden, kHidden, qx_hidden.data() + static_cast<size_t>(t) * kHidden);
        }

        gemm_batch_i8(
            has_sdot_, has_i8mm_, lay.qkv_proj.w, lay.qkv_proj.scales, lay.qkv_proj.row_sums,
            kQkvDim, kHidden, prompt_len, qx_hidden.data(), qas.data(), qkv_buf.data()
        );

        for (int t = 0; t < prompt_len; ++t) {
            float* qkv_t = qkv_buf.data() + static_cast<size_t>(t) * kQkvDim;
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
                float* kh_slot = k_cache_ + head_base + static_cast<size_t>(t) * kHeadDim;
                float* vh_slot = v_cache_ + head_base + static_cast<size_t>(t) * kHeadDim;
                rms_norm(k_t + kvh * kHeadDim, lay.k_norm, kh_slot, kHeadDim, kEps);
                apply_rope(kh_slot, cos_p, sin_p, kHeadDim);
                std::memcpy(vh_slot, v_t + kvh * kHeadDim, kHeadDim * sizeof(float));
            }
        }

        MeridianThreadPool::shared().parallel_for_chunks(kHeads, 1, [&](int h0, int h1) {
            std::vector<float> scores(static_cast<size_t>(prompt_len));
            for (int h = h0; h < h1; ++h) {
                const int kvh = h / kGqaGroup;
                const size_t head_base = layer_kv_base + static_cast<size_t>(kvh) * kMaxSeq * kHeadDim;
                const float* kc = k_cache_ + head_base;
                const float* vc = v_cache_ + head_base;
                for (int t = 0; t < prompt_len; ++t) {
                    const float* qh = qkv_buf.data() + static_cast<size_t>(t) * kQkvDim + h * kHeadDim;
                    float max_s = -1e30f;
                    for (int s = 0; s <= t; ++s) {
                        float sc = dot_f32(qh, kc + static_cast<size_t>(s) * kHeadDim, kHeadDim) * inv_sqrt_d;
                        scores[s] = sc;
                        if (sc > max_s) max_s = sc;
                    }
                    float sum_p = 0.0f;
                    for (int s = 0; s <= t; ++s) {
                        scores[s] = std::exp(scores[s] - max_s);
                        sum_p += scores[s];
                    }
                    const float inv_p = 1.0f / sum_p;
                    float* ao = attn_buf.data() + static_cast<size_t>(t) * kHidden + h * kHeadDim;
                    std::memset(ao, 0, kHeadDim * sizeof(float));
                    for (int s = 0; s <= t; ++s) {
                        const float w = scores[s] * inv_p;
                        const float* vs = vc + static_cast<size_t>(s) * kHeadDim;
                        int d = 0;
#ifdef VIENEU_BB_NEON
                        float32x4_t vw = vdupq_n_f32(w);
                        for (; d + 4 <= kHeadDim; d += 4) {
                            vst1q_f32(ao + d, vmlaq_f32(vld1q_f32(ao + d), vld1q_f32(vs + d), vw));
                        }
#endif
                        for (; d < kHeadDim; ++d) ao[d] += w * vs[d];
                    }
                }
            }
        });

        for (int t = 0; t < prompt_len; ++t) {
            qas[t] = quantize_vec_asym_i8(attn_buf.data() + static_cast<size_t>(t) * kHidden, kHidden, qx_hidden.data() + static_cast<size_t>(t) * kHidden);
        }
        gemm_batch_i8(
            has_sdot_, has_i8mm_, lay.o_proj.w, lay.o_proj.scales, lay.o_proj.row_sums,
            kHidden, kHidden, prompt_len, qx_hidden.data(), qas.data(), proj_buf.data()
        );
        for (int t = 0; t < prompt_len; ++t) {
            float* xt = x.data() + static_cast<size_t>(t) * kHidden;
            add_inplace(xt, proj_buf.data() + static_cast<size_t>(t) * kHidden, kHidden);
            rms_norm(xt, lay.post_norm, norm_buf.data() + static_cast<size_t>(t) * kHidden, kHidden, kEps);
            qas[t] = quantize_vec_asym_i8(norm_buf.data() + static_cast<size_t>(t) * kHidden, kHidden, qx_hidden.data() + static_cast<size_t>(t) * kHidden);
        }

        gemm_batch_i8(
            has_sdot_, has_i8mm_, lay.gate_proj.w, lay.gate_proj.scales, lay.gate_proj.row_sums,
            kInter, kHidden, prompt_len, qx_hidden.data(), qas.data(), gate_buf.data()
        );
        gemm_batch_i8(
            has_sdot_, has_i8mm_, lay.up_proj.w, lay.up_proj.scales, lay.up_proj.row_sums,
            kInter, kHidden, prompt_len, qx_hidden.data(), qas.data(), up_buf.data()
        );

        for (int t = 0; t < prompt_len; ++t) {
            float* gt = gate_buf.data() + static_cast<size_t>(t) * kInter;
            const float* ut = up_buf.data() + static_cast<size_t>(t) * kInter;
            silu_mul_inplace(gt, ut, kInter);
            qas[t] = quantize_vec_asym_i8(gt, kInter, qx_inter.data() + static_cast<size_t>(t) * kInter);
        }

        gemm_batch_i8(
            has_sdot_, has_i8mm_, lay.down_proj.w, lay.down_proj.scales, lay.down_proj.row_sums,
            kHidden, kInter, prompt_len, qx_inter.data(), qas.data(), proj_buf.data()
        );
        for (int t = 0; t < prompt_len; ++t) {
            add_inplace(x.data() + static_cast<size_t>(t) * kHidden, proj_buf.data() + static_cast<size_t>(t) * kHidden, kHidden);
        }
    }

    kv_len_ = prompt_len;
    rms_norm(x.data() + static_cast<size_t>(prompt_len - 1) * kHidden, final_norm_, out_last_hidden, kHidden, kEps);
    return true;
}

bool NativeBackboneEngine::decode_step(const float* token_embed, int pos, float* out_hidden) {
    if (!valid_ || !token_embed || !out_hidden || pos < 0 || pos >= kMaxSeq || kv_len_ >= kMaxSeq) return false;

    alignas(64) float x[kHidden];
    alignas(64) float h[kHidden];
    alignas(64) int8_t qx[kInter];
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

    for (int l = 0; l < kLayers; ++l) {
        const Layer& lay = layers_[l];
        const size_t layer_kv_base = static_cast<size_t>(l) * kKvHeads * kMaxSeq * kHeadDim;

        rms_norm(x, lay.in_norm, h, kHidden, kEps);
        const QuantAct qa1 = quantize_vec_asym_i8(h, kHidden, qx);
        gemv_i8(has_sdot_, lay.qkv_proj.w, lay.qkv_proj.scales, lay.qkv_proj.row_sums, kQkvDim, kHidden, qx, qa1, qkv);

        float* q_raw = qkv;
        const float* k_raw = qkv + kHidden;
        const float* v_raw = qkv + kHidden + kKvDim;

        for (int kvh = 0; kvh < kKvHeads; ++kvh) {
            const size_t head_base = layer_kv_base + static_cast<size_t>(kvh) * kMaxSeq * kHeadDim;
            float* kh_slot = k_cache_ + head_base + static_cast<size_t>(kv_slot) * kHeadDim;
            float* vh_slot = v_cache_ + head_base + static_cast<size_t>(kv_slot) * kHeadDim;
            rms_norm(k_raw + kvh * kHeadDim, lay.k_norm, kh_slot, kHeadDim, kEps);
            apply_rope(kh_slot, cos_p, sin_p, kHeadDim);
            std::memcpy(vh_slot, v_raw + kvh * kHeadDim, kHeadDim * sizeof(float));
        }

        for (int hd = 0; hd < kHeads; ++hd) {
            float* qh = q_raw + hd * kHeadDim;
            rms_norm(qh, lay.q_norm, qh, kHeadDim, kEps);
            apply_rope(qh, cos_p, sin_p, kHeadDim);

            const int kvh = hd / kGqaGroup;
            const size_t head_base = layer_kv_base + static_cast<size_t>(kvh) * kMaxSeq * kHeadDim;
            const float* kc = k_cache_ + head_base;
            const float* vc = v_cache_ + head_base;

            float scores[kMaxSeq];
            float max_s = -1e30f;
            for (int t = 0; t < seq; ++t) {
                float s = dot_f32(qh, kc + static_cast<size_t>(t) * kHeadDim, kHeadDim) * inv_sqrt_d;
                scores[t] = s;
                if (s > max_s) max_s = s;
            }
            float sum_p = 0.0f;
            for (int t = 0; t < seq; ++t) {
                scores[t] = std::exp(scores[t] - max_s);
                sum_p += scores[t];
            }
            const float inv_p = 1.0f / sum_p;
            float* ao = attn_out + hd * kHeadDim;
            std::memset(ao, 0, kHeadDim * sizeof(float));
            for (int t = 0; t < seq; ++t) {
                const float w = scores[t] * inv_p;
                const float* vt = vc + static_cast<size_t>(t) * kHeadDim;
                int d = 0;
#ifdef VIENEU_BB_NEON
                float32x4_t vw = vdupq_n_f32(w);
                for (; d + 4 <= kHeadDim; d += 4) {
                    vst1q_f32(ao + d, vmlaq_f32(vld1q_f32(ao + d), vld1q_f32(vt + d), vw));
                }
#endif
                for (; d < kHeadDim; ++d) ao[d] += w * vt[d];
            }
        }

        const QuantAct qa2 = quantize_vec_asym_i8(attn_out, kHidden, qx);
        gemv_i8(has_sdot_, lay.o_proj.w, lay.o_proj.scales, lay.o_proj.row_sums, kHidden, kHidden, qx, qa2, o_out);
        add_inplace(x, o_out, kHidden);

        rms_norm(x, lay.post_norm, h, kHidden, kEps);
        const QuantAct qa3 = quantize_vec_asym_i8(h, kHidden, qx);
        gemv_swiglu_i8(
            has_sdot_,
            lay.gate_proj.w, lay.gate_proj.scales, lay.gate_proj.row_sums,
            lay.up_proj.w, lay.up_proj.scales, lay.up_proj.row_sums,
            kInter, kHidden, qx, qa3, ffn
        );

        const QuantAct qa4 = quantize_vec_asym_i8(ffn, kInter, qx);
        gemv_i8(has_sdot_, lay.down_proj.w, lay.down_proj.scales, lay.down_proj.row_sums, kHidden, kInter, qx, qa4, o_out);
        add_inplace(x, o_out, kHidden);
    }

    kv_len_ = seq;
    rms_norm(x, final_norm_, out_hidden, kHidden, kEps);
    return true;
}

}
