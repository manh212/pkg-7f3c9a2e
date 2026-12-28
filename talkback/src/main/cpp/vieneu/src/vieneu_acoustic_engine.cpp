#include "vieneu_acoustic_engine.h"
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
#define VIENEU_AC_NEON 1
#endif

#if defined(__linux__) && defined(__aarch64__)
#include <sys/auxv.h>
#ifndef AT_HWCAP
#define AT_HWCAP 16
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
};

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
        } else {
            if (!skip_field(buf, end, pos, wt)) return false;
        }
    }
    return true;
}

bool extract_float_vec(const ParsedTensor& t, size_t expected, float*& dst) {
    dst = static_cast<float*>(alloc64(expected * sizeof(float)));
    if (!dst) return false;
    if (t.raw_ptr && t.raw_len == expected * sizeof(float)) {
        std::memcpy(dst, t.raw_ptr, expected * sizeof(float));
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

bool load_transposed_i8(
    const ParsedTensor& w_t,
    const ParsedTensor& s_t,
    int in_dim,
    int out_dim,
    int8_t*& dst_w,
    float*& dst_s,
    int32_t*& dst_sums
) {
    if (w_t.dtype != 3 || w_t.dims.size() != 2 || w_t.dims[0] != in_dim || w_t.dims[1] != out_dim) return false;
    if (!w_t.raw_ptr || w_t.raw_len != static_cast<size_t>(in_dim) * static_cast<size_t>(out_dim)) return false;
    if (!extract_float_vec(s_t, static_cast<size_t>(out_dim), dst_s)) return false;

    dst_w = static_cast<int8_t*>(alloc64(static_cast<size_t>(out_dim) * static_cast<size_t>(in_dim)));
    dst_sums = static_cast<int32_t*>(alloc64(static_cast<size_t>(out_dim) * sizeof(int32_t)));
    if (!dst_w || !dst_sums) {
        std::free(dst_w);
        std::free(dst_s);
        std::free(dst_sums);
        dst_w = nullptr;
        dst_s = nullptr;
        dst_sums = nullptr;
        return false;
    }
    const auto* src = reinterpret_cast<const int8_t*>(w_t.raw_ptr);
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
#ifdef VIENEU_AC_NEON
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
#ifdef VIENEU_AC_NEON
    float32x4_t vinv = vdupq_n_f32(inv);
    for (; i + 4 <= n; i += 4) {
        vst1q_f32(out + i, vmulq_f32(vmulq_f32(vld1q_f32(x + i), vinv), vld1q_f32(w + i)));
    }
#endif
    for (; i < n; ++i) out[i] = x[i] * inv * w[i];
}


inline float fast_silu_scalar(float x) {
    return x / (1.0f + std::exp(-x));
}

#ifdef VIENEU_AC_NEON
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
#ifdef VIENEU_AC_NEON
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
#ifdef VIENEU_AC_NEON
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

float dot_f32(const float* a, const float* b, int n) {
    float sum = 0.0f;
    int i = 0;
#ifdef VIENEU_AC_NEON
    float32x4_t acc0 = vdupq_n_f32(0.0f);
    float32x4_t acc1 = vdupq_n_f32(0.0f);
    for (; i + 8 <= n; i += 8) {
        acc0 = vmlaq_f32(acc0, vld1q_f32(a + i), vld1q_f32(b + i));
        acc1 = vmlaq_f32(acc1, vld1q_f32(a + i + 4), vld1q_f32(b + i + 4));
    }
    acc0 = vaddq_f32(acc0, acc1);
#if defined(__aarch64__)
    sum = vaddvq_f32(acc0);
#else
    float tmp[4];
    vst1q_f32(tmp, acc0);
    sum = tmp[0] + tmp[1] + tmp[2] + tmp[3];
#endif
#endif
    for (; i < n; ++i) sum += a[i] * b[i];
    return sum;
}

void add_inplace(float* dst, const float* src, int n) {
    int i = 0;
#ifdef VIENEU_AC_NEON
    for (; i + 4 <= n; i += 4) {
        vst1q_f32(dst + i, vaddq_f32(vld1q_f32(dst + i), vld1q_f32(src + i)));
    }
#endif
    for (; i < n; ++i) dst[i] += src[i];
}

}

void NativeAcousticEngine::free_linear(QuantLinear& ql) {
    std::free(ql.w);
    std::free(ql.scales);
    std::free(ql.row_sums);
    ql.w = nullptr;
    ql.scales = nullptr;
    ql.row_sums = nullptr;
}

NativeAcousticEngine::NativeAcousticEngine(const std::string& onnx_path)
    : has_sdot_(detect_sdot()) {
    std::ifstream ifs(onnx_path, std::ios::binary | std::ios::ate);
    if (!ifs.is_open()) return;
    const std::streamsize sz = ifs.tellg();
    if (sz <= 64) return;
    ifs.seekg(0, std::ios::beg);
    std::vector<uint8_t> buf(static_cast<size_t>(sz));
    if (!ifs.read(reinterpret_cast<char*>(buf.data()), sz)) return;

    size_t pos = 0;
    size_t graph_start = 0, graph_end = 0;
    while (pos < buf.size()) {
        uint64_t tag = 0;
        if (!read_varint(buf.data(), buf.size(), pos, tag)) return;
        uint32_t fn = static_cast<uint32_t>(tag >> 3);
        uint32_t wt = static_cast<uint32_t>(tag & 7u);
        if (fn == 7 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf.data(), buf.size(), pos, ln) || pos + ln > buf.size()) return;
            graph_start = pos;
            graph_end = pos + static_cast<size_t>(ln);
            break;
        }
        if (!skip_field(buf.data(), buf.size(), pos, wt)) return;
    }
    if (graph_end <= graph_start) return;

    std::unordered_map<std::string, ParsedTensor> inits;
    std::unordered_map<std::string, std::string> role_to_w;
    std::unordered_map<std::string, std::string> role_to_s;
    ParsedTensor pos_emb_tensor;
    bool found_pos_emb = false;

    pos = graph_start;
    while (pos < graph_end) {
        uint64_t tag = 0;
        if (!read_varint(buf.data(), graph_end, pos, tag)) return;
        uint32_t fn = static_cast<uint32_t>(tag >> 3);
        uint32_t wt = static_cast<uint32_t>(tag & 7u);
        if (fn == 5 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf.data(), graph_end, pos, ln) || pos + ln > graph_end) return;
            ParsedTensor t;
            if (parse_tensor_proto(buf.data(), pos, pos + static_cast<size_t>(ln), t) && !t.name.empty()) {
                inits.emplace(t.name, std::move(t));
            }
            pos += static_cast<size_t>(ln);
        } else if (fn == 1 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf.data(), graph_end, pos, ln) || pos + ln > graph_end) return;
            size_t nstart = pos;
            size_t nend = pos + static_cast<size_t>(ln);
            std::string op;
            std::vector<std::string> nins, nouts;
            size_t attr_tstart = 0, attr_tend = 0;
            size_t npos = nstart;
            while (npos < nend) {
                uint64_t ntag = 0;
                if (!read_varint(buf.data(), nend, npos, ntag)) break;
                uint32_t nfn = static_cast<uint32_t>(ntag >> 3);
                uint32_t nwt = static_cast<uint32_t>(ntag & 7u);
                if (nfn == 1 && nwt == 2) {
                    uint64_t l2 = 0;
                    if (!read_varint(buf.data(), nend, npos, l2) || npos + l2 > nend) break;
                    nins.emplace_back(reinterpret_cast<const char*>(buf.data() + npos), static_cast<size_t>(l2));
                    npos += static_cast<size_t>(l2);
                } else if (nfn == 2 && nwt == 2) {
                    uint64_t l2 = 0;
                    if (!read_varint(buf.data(), nend, npos, l2) || npos + l2 > nend) break;
                    nouts.emplace_back(reinterpret_cast<const char*>(buf.data() + npos), static_cast<size_t>(l2));
                    npos += static_cast<size_t>(l2);
                } else if (nfn == 4 && nwt == 2) {
                    uint64_t l2 = 0;
                    if (!read_varint(buf.data(), nend, npos, l2) || npos + l2 > nend) break;
                    op.assign(reinterpret_cast<const char*>(buf.data() + npos), static_cast<size_t>(l2));
                    npos += static_cast<size_t>(l2);
                } else if (nfn == 5 && nwt == 2) {
                    uint64_t l2 = 0;
                    if (!read_varint(buf.data(), nend, npos, l2) || npos + l2 > nend) break;
                    size_t apos = npos, aend = npos + static_cast<size_t>(l2);
                    std::string aname;
                    size_t ts = 0, te = 0;
                    while (apos < aend) {
                        uint64_t atag = 0;
                        if (!read_varint(buf.data(), aend, apos, atag)) break;
                        uint32_t afn = static_cast<uint32_t>(atag >> 3);
                        uint32_t awt = static_cast<uint32_t>(atag & 7u);
                        if (afn == 1 && awt == 2) {
                            uint64_t l3 = 0;
                            if (!read_varint(buf.data(), aend, apos, l3) || apos + l3 > aend) break;
                            aname.assign(reinterpret_cast<const char*>(buf.data() + apos), static_cast<size_t>(l3));
                            apos += static_cast<size_t>(l3);
                        } else if (afn == 5 && awt == 2) {
                            uint64_t l3 = 0;
                            if (!read_varint(buf.data(), aend, apos, l3) || apos + l3 > aend) break;
                            ts = apos;
                            te = apos + static_cast<size_t>(l3);
                            apos += static_cast<size_t>(l3);
                        } else {
                            if (!skip_field(buf.data(), aend, apos, awt)) break;
                        }
                    }
                    if (aname == "value" && te > ts) {
                        attr_tstart = ts;
                        attr_tend = te;
                    }
                    npos += static_cast<size_t>(l2);
                } else {
                    if (!skip_field(buf.data(), nend, npos, nwt)) break;
                }
            }
            if (op == "Constant" && attr_tend > attr_tstart && !found_pos_emb) {
                ParsedTensor ct;
                if (parse_tensor_proto(buf.data(), attr_tstart, attr_tend, ct) &&
                    ct.dtype == 1 && ct.dims.size() == 2 && ct.dims[0] == kMaxPos && ct.dims[1] == kHidden) {
                    pos_emb_tensor = std::move(ct);
                    found_pos_emb = true;
                }
            } else if (op == "MatMulInteger" && nins.size() >= 2 && !nouts.empty()) {
                const std::string& out0 = nouts[0];
                const char* roles[] = {"qkv", "o_proj", "ff_gate", "ff_up", "ff_down"};
                for (const char* role : roles) {
                    if (out0.find(role) != std::string::npos) {
                        role_to_w[role] = nins[1];
                        break;
                    }
                }
            } else if (op == "Mul" && nins.size() == 2 && !nouts.empty()) {
                const std::string& out0 = nouts[0];
                const char* roles[] = {"qkv", "o_proj", "ff_gate", "ff_up", "ff_down"};
                for (const char* role : roles) {
                    if (out0.find(role) != std::string::npos && out0.find("scale") != std::string::npos) {
                        role_to_s[role] = nins[1];
                        break;
                    }
                }
            }
            pos += static_cast<size_t>(ln);
        } else {
            if (!skip_field(buf.data(), graph_end, pos, wt)) return;
        }
    }

    if (!found_pos_emb) return;
    if (!extract_float_vec(pos_emb_tensor, static_cast<size_t>(kMaxPos * kHidden), pos_emb_)) return;

    auto load_norm = [&](const char* name, size_t n, float*& dst) -> bool {
        auto it = inits.find(name);
        return it != inits.end() && extract_float_vec(it->second, n, dst);
    };
    if (!load_norm("c.layers.0.norm1.weight", kHidden, norm1_w_)) return;
    if (!load_norm("c.layers.0.attn.q_norm.weight", kHeadDim, q_norm_w_)) return;
    if (!load_norm("c.layers.0.attn.k_norm.weight", kHeadDim, k_norm_w_)) return;
    if (!load_norm("c.layers.0.norm2.weight", kHidden, norm2_w_)) return;
    if (!load_norm("c.final_norm.weight", kHidden, final_norm_w_)) return;

    auto load_role = [&](const char* role, int in_dim, int out_dim, QuantLinear& ql) -> bool {
        auto iw = role_to_w.find(role);
        auto is = role_to_s.find(role);
        if (iw == role_to_w.end() || is == role_to_s.end()) return false;
        auto tw = inits.find(iw->second);
        auto ts = inits.find(is->second);
        if (tw == inits.end() || ts == inits.end()) return false;
        ql.in_dim = in_dim;
        ql.out_dim = out_dim;
        return load_transposed_i8(tw->second, ts->second, in_dim, out_dim, ql.w, ql.scales, ql.row_sums);
    };

    if (!load_role("qkv", kHidden, 3 * kHidden, qkv_)) return;
    if (!load_role("o_proj", kHidden, kHidden, o_proj_)) return;
    if (!load_role("ff_gate", kHidden, kInter, ff_gate_)) return;
    if (!load_role("ff_up", kHidden, kInter, ff_up_)) return;
    if (!load_role("ff_down", kInter, kHidden, ff_down_)) return;

    valid_ = true;
}

NativeAcousticEngine::~NativeAcousticEngine() {
    std::free(pos_emb_);
    std::free(norm1_w_);
    std::free(q_norm_w_);
    std::free(k_norm_w_);
    std::free(norm2_w_);
    std::free(final_norm_w_);
    free_linear(qkv_);
    free_linear(o_proj_);
    free_linear(ff_gate_);
    free_linear(ff_up_);
    free_linear(ff_down_);
}

void NativeAcousticEngine::step_token(
    const float* token_emb,
    int pos,
    int kv_len,
    float* k_cache,
    float* v_cache,
    float* out_hidden
) const {
    alignas(64) float x[kHidden];
    alignas(64) float h[kHidden];
    alignas(64) int8_t qx[kInter];
    alignas(64) float qkv_out[3 * kHidden];
    alignas(64) float attn_out[kHidden];
    alignas(64) float o_out[kHidden];
    alignas(64) float gate[kInter];

    const float* pe = pos_emb_ + static_cast<size_t>(pos) * kHidden;
    for (int i = 0; i < kHidden; ++i) x[i] = token_emb[i] + pe[i];

    rms_norm(x, norm1_w_, h, kHidden, kEps);
    const QuantAct qa1 = quantize_vec_asym_i8(h, kHidden, qx);
    gemv_i8(has_sdot_, qkv_.w, qkv_.scales, qkv_.row_sums, 3 * kHidden, kHidden, qx, qa1, qkv_out);

    const float* q_raw = qkv_out;
    const float* k_raw = qkv_out + kHidden;
    const float* v_raw = qkv_out + 2 * kHidden;

    alignas(64) float q_normed[kHeadDim];
    const float inv_sqrt_d = 1.0f / std::sqrt(static_cast<float>(kHeadDim));
    const int seq = kv_len + 1;

    for (int hd = 0; hd < kHeads; ++hd) {
        const size_t head_base = static_cast<size_t>(hd) * kMaxPos * kHeadDim;
        float* kh_slot = k_cache + head_base + static_cast<size_t>(kv_len) * kHeadDim;
        float* vh_slot = v_cache + head_base + static_cast<size_t>(kv_len) * kHeadDim;
        rms_norm(k_raw + hd * kHeadDim, k_norm_w_, kh_slot, kHeadDim, kEps);
        std::memcpy(vh_slot, v_raw + hd * kHeadDim, kHeadDim * sizeof(float));
        if (seq == 1) {
            std::memcpy(attn_out + hd * kHeadDim, v_raw + hd * kHeadDim, kHeadDim * sizeof(float));
            continue;
        }
        rms_norm(q_raw + hd * kHeadDim, q_norm_w_, q_normed, kHeadDim, kEps);

        float scores[kMaxPos];
        float max_s = -1e30f;
        for (int t = 0; t < seq; ++t) {
            const float* kt = k_cache + head_base + static_cast<size_t>(t) * kHeadDim;
            float s = dot_f32(q_normed, kt, kHeadDim) * inv_sqrt_d;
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
            const float* vt = v_cache + head_base + static_cast<size_t>(t) * kHeadDim;
            int d = 0;
#ifdef VIENEU_AC_NEON
            float32x4_t vw = vdupq_n_f32(w);
            for (; d + 4 <= kHeadDim; d += 4) {
                vst1q_f32(ao + d, vmlaq_f32(vld1q_f32(ao + d), vld1q_f32(vt + d), vw));
            }
#endif
            for (; d < kHeadDim; ++d) ao[d] += w * vt[d];
        }
    }

    const QuantAct qa2 = quantize_vec_asym_i8(attn_out, kHidden, qx);
    gemv_i8(has_sdot_, o_proj_.w, o_proj_.scales, o_proj_.row_sums, kHidden, kHidden, qx, qa2, o_out);
    add_inplace(x, o_out, kHidden);

    rms_norm(x, norm2_w_, h, kHidden, kEps);
    const QuantAct qa3 = quantize_vec_asym_i8(h, kHidden, qx);
    gemv_swiglu_i8(
        has_sdot_,
        ff_gate_.w, ff_gate_.scales, ff_gate_.row_sums,
        ff_up_.w, ff_up_.scales, ff_up_.row_sums,
        kInter, kHidden, qx, qa3, gate
    );

    const QuantAct qa4 = quantize_vec_asym_i8(gate, kInter, qx);
    gemv_i8(has_sdot_, ff_down_.w, ff_down_.scales, ff_down_.row_sums, kHidden, kInter, qx, qa4, o_out);
    add_inplace(x, o_out, kHidden);

    rms_norm(x, final_norm_w_, out_hidden, kHidden, kEps);
}

bool NativeAcousticEngine::generate_frame(
    const NativeHeadBank& head_bank,
    const float* global_hidden,
    const float* speech_start_emb,
    const float* audio_emb_fp32,
    const float* text_emb_fp32,
    int speech_end_id,
    int audio_vocab,
    int codebooks,
    const double* draws,
    int32_t* histories_flat,
    int32_t* ring_buf_flat,
    int32_t* ring_pos,
    int32_t* ring_size,
    float penalty,
    float temp,
    int top_k,
    float top_p,
    int32_t* out_codes,
    bool* out_ended
) const {
    if (!valid_ || !head_bank.valid() || !global_hidden || !speech_start_emb || !audio_emb_fp32 ||
        !draws || !histories_flat || !ring_buf_flat || !ring_pos || !ring_size || !out_codes || !out_ended) {
        return false;
    }

    alignas(64) float k_cache[kHeads * kMaxPos * kHeadDim];
    alignas(64) float v_cache[kHeads * kMaxPos * kHeadDim];
    alignas(64) float slot_hidden[kHidden];
    alignas(64) float step_hidden[kHidden];

    step_token(global_hidden, 0, 0, k_cache, v_cache, slot_hidden);
    step_token(speech_start_emb, 1, 1, k_cache, v_cache, step_hidden);

    for (int ch = 0; ch < codebooks; ++ch) {
        if (ch > 0) {
            const int prev_code = out_codes[ch - 1];
            const size_t emb_off = (static_cast<size_t>(ch - 1) * static_cast<size_t>(audio_vocab) + static_cast<size_t>(prev_code)) * kHidden;
            step_token(audio_emb_fp32 + emb_off, ch + 1, ch + 1, k_cache, v_cache, step_hidden);
        }
        int32_t* hist = histories_flat + static_cast<size_t>(ch) * static_cast<size_t>(audio_vocab);
        const int token = head_bank.project_and_sample_audio(ch, step_hidden, hist, draws[ch], penalty, temp, top_k, top_p);
        out_codes[ch] = token;
        hist[token] += 1;
        int32_t* ring = ring_buf_flat + static_cast<size_t>(ch) * 64;
        if (ring_size[ch] < 64) {
            ring[(ring_pos[ch] + ring_size[ch]) & 63] = token;
            ring_size[ch] += 1;
        } else {
            const int old_tok = ring[ring_pos[ch]];
            hist[old_tok] -= 1;
            ring[ring_pos[ch]] = token;
            ring_pos[ch] = (ring_pos[ch] + 1) & 63;
        }
    }

    *out_ended = head_bank.is_speech_end(slot_hidden, text_emb_fp32, speech_end_id);
    return true;
}

}
