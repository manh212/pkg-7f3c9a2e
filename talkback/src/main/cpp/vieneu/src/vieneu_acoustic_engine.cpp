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

struct NBitsInfo {
    std::string weight_name;
    std::string scale_name;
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
    if ((out_dim & 3) != 0 || (in_dim & 15) != 0) return false;
    if (!extract_float_vec(s_t, static_cast<size_t>(out_dim), dst_s)) return false;

    dst_w = static_cast<int8_t*>(alloc64(static_cast<size_t>(out_dim) * static_cast<size_t>(in_dim)));
    dst_sums = static_cast<int32_t*>(alloc64(static_cast<size_t>(out_dim) * sizeof(int32_t)));
    if (!dst_w || !dst_sums) {
        std::free(dst_w); std::free(dst_s); std::free(dst_sums);
        dst_w = nullptr; dst_s = nullptr; dst_sums = nullptr;
        return false;
    }
    const auto* src = reinterpret_cast<const int8_t*>(w_t.raw_ptr);
    for (int r = 0; r < out_dim; r += 4) {
        int32_t rsums[4] = {0, 0, 0, 0};
        int8_t* dg = dst_w + static_cast<size_t>(r) * static_cast<size_t>(in_dim);
        for (int c = 0; c < in_dim; c += 16) {
            int8_t* blk = dg + static_cast<size_t>(c) * 4;
            for (int lane = 0; lane < 4; ++lane) {
                int8_t* dl = blk + lane * 16;
                int32_t s = 0;
                for (int k = 0; k < 16; ++k) {
                    int8_t v = src[static_cast<size_t>(c + k) * static_cast<size_t>(out_dim) + static_cast<size_t>(r + lane)];
                    dl[k] = v;
                    s += static_cast<int32_t>(v);
                }
                rsums[lane] += s;
            }
        }
        for (int lane = 0; lane < 4; ++lane) {
            dst_sums[r + lane] = rsums[lane];
        }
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

void add_inplace(float* dst, const float* src, int n) {
    int i = 0;
#ifdef VIENEU_AC_NEON
    for (; i + 4 <= n; i += 4) {
        vst1q_f32(dst + i, vaddq_f32(vld1q_f32(dst + i), vld1q_f32(src + i)));
    }
#endif
    for (; i < n; ++i) dst[i] += src[i];
}

float dot_f32(const float* a, const float* b, int n) {
    float s = 0.0f;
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
void gemv2_i8_sdot(
    const int8_t* w,
    const float* scales,
    const int32_t* row_sums,
    int out_dim,
    int in_dim,
    const int8_t* qx0,
    QuantAct qa0,
    const int8_t* qx1,
    QuantAct qa1,
    float* out0,
    float* out1
) {
    for (int r = 0; r + 4 <= out_dim; r += 4) {
        const int8_t* p = w + static_cast<size_t>(r) * static_cast<size_t>(in_dim);
        int32x4_t a0 = vdupq_n_s32(0), a1 = vdupq_n_s32(0), a2 = vdupq_n_s32(0), a3 = vdupq_n_s32(0);
        int32x4_t b0 = vdupq_n_s32(0), b1 = vdupq_n_s32(0), b2 = vdupq_n_s32(0), b3 = vdupq_n_s32(0);
        int j = 0;
        for (; j + 32 <= in_dim; j += 32, p += 128) {
            __builtin_prefetch(p + 512, 0, 0);
            int8x16_t vx0a = vld1q_s8(qx0 + j);
            int8x16_t vx1a = vld1q_s8(qx1 + j);
            int8x16_t vw0 = vld1q_s8(p + 0);
            int8x16_t vw1 = vld1q_s8(p + 16);
            int8x16_t vw2 = vld1q_s8(p + 32);
            int8x16_t vw3 = vld1q_s8(p + 48);
            a0 = vdotq_s32(a0, vw0, vx0a); b0 = vdotq_s32(b0, vw0, vx1a);
            a1 = vdotq_s32(a1, vw1, vx0a); b1 = vdotq_s32(b1, vw1, vx1a);
            a2 = vdotq_s32(a2, vw2, vx0a); b2 = vdotq_s32(b2, vw2, vx1a);
            a3 = vdotq_s32(a3, vw3, vx0a); b3 = vdotq_s32(b3, vw3, vx1a);
            int8x16_t vx0b = vld1q_s8(qx0 + j + 16);
            int8x16_t vx1b = vld1q_s8(qx1 + j + 16);
            vw0 = vld1q_s8(p + 64);
            vw1 = vld1q_s8(p + 80);
            vw2 = vld1q_s8(p + 96);
            vw3 = vld1q_s8(p + 112);
            a0 = vdotq_s32(a0, vw0, vx0b); b0 = vdotq_s32(b0, vw0, vx1b);
            a1 = vdotq_s32(a1, vw1, vx0b); b1 = vdotq_s32(b1, vw1, vx1b);
            a2 = vdotq_s32(a2, vw2, vx0b); b2 = vdotq_s32(b2, vw2, vx1b);
            a3 = vdotq_s32(a3, vw3, vx0b); b3 = vdotq_s32(b3, vw3, vx1b);
        }
        for (; j < in_dim; j += 16, p += 64) {
            int8x16_t vw0 = vld1q_s8(p + 0);
            int8x16_t vw1 = vld1q_s8(p + 16);
            int8x16_t vw2 = vld1q_s8(p + 32);
            int8x16_t vw3 = vld1q_s8(p + 48);
            int8x16_t vx0 = vld1q_s8(qx0 + j);
            int8x16_t vx1 = vld1q_s8(qx1 + j);
            a0 = vdotq_s32(a0, vw0, vx0); b0 = vdotq_s32(b0, vw0, vx1);
            a1 = vdotq_s32(a1, vw1, vx0); b1 = vdotq_s32(b1, vw1, vx1);
            a2 = vdotq_s32(a2, vw2, vx0); b2 = vdotq_s32(b2, vw2, vx1);
            a3 = vdotq_s32(a3, vw3, vx0); b3 = vdotq_s32(b3, vw3, vx1);
        }
        int32x4_t rsums = vld1q_s32(row_sums + r);
        float32x4_t sc = vld1q_f32(scales + r);
        int32x4_t sa = vpaddq_s32(vpaddq_s32(a0, a1), vpaddq_s32(a2, a3));
        int32x4_t sb = vpaddq_s32(vpaddq_s32(b0, b1), vpaddq_s32(b2, b3));
        vst1q_f32(out0 + r, vmulq_f32(vcvtq_f32_s32(vmlsq_n_s32(sa, rsums, qa0.zp_shifted)), vmulq_n_f32(sc, qa0.scale)));
        vst1q_f32(out1 + r, vmulq_f32(vcvtq_f32_s32(vmlsq_n_s32(sb, rsums, qa1.zp_shifted)), vmulq_n_f32(sc, qa1.scale)));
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
            int8x16_t x0 = vld1q_s8(xb + 0), x1 = vld1q_s8(xb + 16);
            int8x16_t x2 = vld1q_s8(xb + 32), x3 = vld1q_s8(xb + 48);
            int8x16_t x4 = vld1q_s8(xb + 64), x5 = vld1q_s8(xb + 80);
            int8x16_t x6 = vld1q_s8(xb + 96), x7 = vld1q_s8(xb + 112);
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
            int8x16_t x0 = vld1q_s8(xb + 0), x1 = vld1q_s8(xb + 16);
            int8x16_t x2 = vld1q_s8(xb + 32), x3 = vld1q_s8(xb + 48);
            int8x16_t x4 = vld1q_s8(xb + 64), x5 = vld1q_s8(xb + 80);
            int8x16_t x6 = vld1q_s8(xb + 96), x7 = vld1q_s8(xb + 112);
            int32x4_t a0 = dot128_q4_sdot(p + 0, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t a1 = dot128_q4_sdot(p + 64, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t a2 = dot128_q4_sdot(p + 128, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t a3 = dot128_q4_sdot(p + 192, m0f, x0, x1, x2, x3, x4, x5, x6, x7);
            int32x4_t dots = vsubq_s32(vpaddq_s32(vpaddq_s32(a0, a1), vpaddq_s32(a2, a3)), vdupq_n_s32(x_sums8[b]));
            vsum = vfmaq_f32(vsum, vcvtq_f32_s32(dots), vmulq_n_f32(vld1q_f32(sc), x_scales[b]));
        }
        vst1q_f32(out + r, vsum);
    }
}

__attribute__((target("dotprod")))
void gemv2_q4_sdot(
    const uint8_t* w_q4,
    const float* scales,
    int out_dim,
    int in_dim,
    const int8_t* qx0,
    const float* x_scales0,
    const int32_t* x_sums8_0,
    const int8_t* qx1,
    const float* x_scales1,
    const int32_t* x_sums8_1,
    float* out0,
    float* out1
) {
    const int nb = in_dim / 128;
    const uint8x16_t m0f = vdupq_n_u8(0x0Fu);
    for (int r = 0; r + 4 <= out_dim; r += 4) {
        const uint8_t* p = w_q4 + static_cast<size_t>(r) * nb * 64;
        const float* sc = scales + static_cast<size_t>(r) * nb;
        float32x4_t vsum0 = vdupq_n_f32(0.0f);
        float32x4_t vsum1 = vdupq_n_f32(0.0f);
        for (int b = 0; b < nb; ++b, p += 256, sc += 4) {
            __builtin_prefetch(p + 512, 0, 0);
            const int8_t* xb0 = qx0 + b * 128;
            const int8_t* xb1 = qx1 + b * 128;
            int32x4_t a0 = vdupq_n_s32(0), a1 = vdupq_n_s32(0), a2 = vdupq_n_s32(0), a3 = vdupq_n_s32(0);
            int32x4_t c0 = vdupq_n_s32(0), c1 = vdupq_n_s32(0), c2 = vdupq_n_s32(0), c3 = vdupq_n_s32(0);
            for (int g = 0; g < 4; ++g) {
                const int off = g * 16;
                int8x16_t x0l = vld1q_s8(xb0 + off);
                int8x16_t x1l = vld1q_s8(xb1 + off);
                int8x16_t x0h = vld1q_s8(xb0 + 64 + off);
                int8x16_t x1h = vld1q_s8(xb1 + 64 + off);

                uint8x16_t v0 = vld1q_u8(p + 0 + off);
                int8x16_t lo0 = vreinterpretq_s8_u8(vandq_u8(v0, m0f));
                int8x16_t hi0 = vreinterpretq_s8_u8(vshrq_n_u8(v0, 4));
                a0 = vdotq_s32(a0, lo0, x0l); c0 = vdotq_s32(c0, lo0, x1l);
                a0 = vdotq_s32(a0, hi0, x0h); c0 = vdotq_s32(c0, hi0, x1h);

                uint8x16_t v1 = vld1q_u8(p + 64 + off);
                int8x16_t lo1 = vreinterpretq_s8_u8(vandq_u8(v1, m0f));
                int8x16_t hi1 = vreinterpretq_s8_u8(vshrq_n_u8(v1, 4));
                a1 = vdotq_s32(a1, lo1, x0l); c1 = vdotq_s32(c1, lo1, x1l);
                a1 = vdotq_s32(a1, hi1, x0h); c1 = vdotq_s32(c1, hi1, x1h);

                uint8x16_t v2 = vld1q_u8(p + 128 + off);
                int8x16_t lo2 = vreinterpretq_s8_u8(vandq_u8(v2, m0f));
                int8x16_t hi2 = vreinterpretq_s8_u8(vshrq_n_u8(v2, 4));
                a2 = vdotq_s32(a2, lo2, x0l); c2 = vdotq_s32(c2, lo2, x1l);
                a2 = vdotq_s32(a2, hi2, x0h); c2 = vdotq_s32(c2, hi2, x1h);

                uint8x16_t v3 = vld1q_u8(p + 192 + off);
                int8x16_t lo3 = vreinterpretq_s8_u8(vandq_u8(v3, m0f));
                int8x16_t hi3 = vreinterpretq_s8_u8(vshrq_n_u8(v3, 4));
                a3 = vdotq_s32(a3, lo3, x0l); c3 = vdotq_s32(c3, lo3, x1l);
                a3 = vdotq_s32(a3, hi3, x0h); c3 = vdotq_s32(c3, hi3, x1h);
            }
            float32x4_t vsc = vld1q_f32(sc);
            int32x4_t dots0 = vsubq_s32(vpaddq_s32(vpaddq_s32(a0, a1), vpaddq_s32(a2, a3)), vdupq_n_s32(x_sums8_0[b]));
            int32x4_t dots1 = vsubq_s32(vpaddq_s32(vpaddq_s32(c0, c1), vpaddq_s32(c2, c3)), vdupq_n_s32(x_sums8_1[b]));
            vsum0 = vfmaq_f32(vsum0, vcvtq_f32_s32(dots0), vmulq_n_f32(vsc, x_scales0[b]));
            vsum1 = vfmaq_f32(vsum1, vcvtq_f32_s32(dots1), vmulq_n_f32(vsc, x_scales1[b]));
        }
        vst1q_f32(out0 + r, vsum0);
        vst1q_f32(out1 + r, vsum1);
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
#ifdef VIENEU_AC_NEON
        int32x4_t a0 = vdupq_n_s32(0), a1 = vdupq_n_s32(0), a2 = vdupq_n_s32(0), a3 = vdupq_n_s32(0);
        for (int j = 0; j < in_dim; j += 16, p += 64) {
            int8x16_t vx = vld1q_s8(qx + j);
            int8x8_t vxl = vget_low_s8(vx), vxh = vget_high_s8(vx);
            int8x16_t w0 = vld1q_s8(p + 0);
            int8x16_t w1 = vld1q_s8(p + 16);
            int8x16_t w2 = vld1q_s8(p + 32);
            int8x16_t w3 = vld1q_s8(p + 48);
            a0 = vpadalq_s16(a0, vmull_s8(vget_low_s8(w0), vxl)); a0 = vpadalq_s16(a0, vmull_s8(vget_high_s8(w0), vxh));
            a1 = vpadalq_s16(a1, vmull_s8(vget_low_s8(w1), vxl)); a1 = vpadalq_s16(a1, vmull_s8(vget_high_s8(w1), vxh));
            a2 = vpadalq_s16(a2, vmull_s8(vget_low_s8(w2), vxl)); a2 = vpadalq_s16(a2, vmull_s8(vget_high_s8(w2), vxh));
            a3 = vpadalq_s16(a3, vmull_s8(vget_low_s8(w3), vxl)); a3 = vpadalq_s16(a3, vmull_s8(vget_high_s8(w3), vxh));
        }
#if defined(__aarch64__)
        int32x4_t vs = vpaddq_s32(vpaddq_s32(a0, a1), vpaddq_s32(a2, a3));
        vst1q_s32(sums, vs);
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
                int32_t s = 0;
                for (int k = 0; k < 16; ++k) s += static_cast<int32_t>(pl[k]) * static_cast<int32_t>(xj[k]);
                sums[lane] += s;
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

}

void NativeAcousticEngine::free_linear(QuantLinear& ql) {
    std::free(ql.w);
    std::free(ql.w_q4);
    std::free(ql.scales);
    std::free(ql.row_sums);
    ql = QuantLinear{};
}

NativeAcousticEngine::NativeAcousticEngine(const std::string& onnx_path)
    : has_sdot_(detect_sdot()) {
    std::ifstream ifs(onnx_path, std::ios::binary | std::ios::ate);
    if (!ifs.is_open()) return;
    const std::streamsize sz = ifs.tellg();
    if (sz <= 0) return;
    std::vector<uint8_t> buf(static_cast<size_t>(sz));
    ifs.seekg(0, std::ios::beg);
    if (!ifs.read(reinterpret_cast<char*>(buf.data()), sz)) return;

    size_t pos = 0;
    const size_t end = buf.size();
    size_t graph_start = 0, graph_end = 0;
    while (pos < end) {
        uint64_t tag = 0;
        if (!read_varint(buf.data(), end, pos, tag)) return;
        uint32_t fn = static_cast<uint32_t>(tag >> 3);
        uint32_t wt = static_cast<uint32_t>(tag & 7u);
        if (fn == 7 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf.data(), end, pos, ln) || pos + ln > end) return;
            graph_start = pos;
            graph_end = pos + static_cast<size_t>(ln);
            break;
        }
        if (!skip_field(buf.data(), end, pos, wt)) return;
    }
    if (graph_end <= graph_start) return;

    std::unordered_map<std::string, ParsedTensor> inits;
    std::unordered_map<std::string, std::string> role_to_w;
    std::unordered_map<std::string, std::string> role_to_s;
    std::unordered_map<std::string, NBitsInfo> nbits_map;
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
                inits[t.name] = std::move(t);
            }
            pos += static_cast<size_t>(ln);
        } else if (fn == 1 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf.data(), graph_end, pos, ln) || pos + ln > graph_end) return;
            size_t npos = pos, nend = pos + static_cast<size_t>(ln);
            std::string op, nname;
            std::vector<std::string> nins, nouts;
            size_t attr_tstart = 0, attr_tend = 0;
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
                } else if (nfn == 3 && nwt == 2) {
                    uint64_t l2 = 0;
                    if (!read_varint(buf.data(), nend, npos, l2) || npos + l2 > nend) break;
                    nname.assign(reinterpret_cast<const char*>(buf.data() + npos), static_cast<size_t>(l2));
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
                            ts = apos; te = apos + static_cast<size_t>(l3);
                            apos += static_cast<size_t>(l3);
                        } else {
                            if (!skip_field(buf.data(), aend, apos, awt)) break;
                        }
                    }
                    if (aname == "value" && te > ts) { attr_tstart = ts; attr_tend = te; }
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
            } else if (op == "MatMulNBits" && nins.size() >= 3 && !nname.empty()) {
                nbits_map[nname] = {nins[1], nins[2]};
            } else if (op == "MatMulInteger" && nins.size() >= 2 && !nouts.empty()) {
                const std::string& out0 = nouts[0];
                const char* roles[] = {"qkv", "o_proj", "ff_gate", "ff_up", "ff_down"};
                for (const char* role : roles) {
                    if (out0.find(role) != std::string::npos) { role_to_w[role] = nins[1]; break; }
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

    auto load_norm = [&](const char* name, size_t n, float*& dst) -> bool {
        auto it = inits.find(name);
        return it != inits.end() && extract_float_vec(it->second, n, dst);
    };
    if (!load_norm("c.layers.0.norm1.weight", kHidden, norm1_w_)) return;
    if (!load_norm("c.layers.0.attn.q_norm.weight", kHeadDim, q_norm_w_)) return;
    if (!load_norm("c.layers.0.attn.k_norm.weight", kHeadDim, k_norm_w_)) return;
    if (!load_norm("c.layers.0.norm2.weight", kHidden, norm2_w_)) return;
    if (!load_norm("c.final_norm.weight", kHidden, final_norm_w_)) return;

    if (found_pos_emb) {
        if (!extract_float_vec(pos_emb_tensor, static_cast<size_t>(kMaxPos * kHidden), pos_emb_)) return;
        max_pos_ = kMaxPos;
    } else {
        auto p0 = inits.find("opt/pos_0");
        if (p0 == inits.end()) return;
        pos_emb_ = static_cast<float*>(alloc64(static_cast<size_t>(kMaxPos * kHidden) * sizeof(float)));
        if (!pos_emb_) return;
        std::memset(pos_emb_, 0, static_cast<size_t>(kMaxPos * kHidden) * sizeof(float));
        float* tmp0 = nullptr;
        if (!extract_float_vec(p0->second, static_cast<size_t>(2 * kHidden), tmp0)) return;
        std::memcpy(pos_emb_, tmp0, static_cast<size_t>(2 * kHidden) * sizeof(float));
        std::free(tmp0);
        int loaded_pos = 2;
        for (int p = 1; loaded_pos < kMaxPos; ++p) {
            auto pit = inits.find("opt/pos_" + std::to_string(p));
            if (pit == inits.end()) break;
            float* tmpp = nullptr;
            if (!extract_float_vec(pit->second, kHidden, tmpp)) break;
            std::memcpy(pos_emb_ + static_cast<size_t>(loaded_pos) * kHidden, tmpp, kHidden * sizeof(float));
            std::free(tmpp);
            ++loaded_pos;
        }
        max_pos_ = loaded_pos;
    }

    if (nbits_map.count("c0/qkv_mm") && nbits_map.count("c0/o_mm") && nbits_map.count("c0/gu_mm") && nbits_map.count("c0/ff_mm")) {
        is_q4_ = true;
        auto load_q4 = [&](const char* node_name, int row_off, int out_dim, int in_dim, QuantLinear& ql) -> bool {
            const auto& info = nbits_map[node_name];
            auto tw = inits.find(info.weight_name);
            auto ts = inits.find(info.scale_name);
            if (tw == inits.end() || ts == inits.end()) return false;
            if (tw->second.dtype != 2 || ts->second.dtype != 1) return false;
            const int nb = in_dim / kQ4Block;
            const size_t total_rows = static_cast<size_t>(row_off + out_dim);
            if (!tw->second.raw_ptr || tw->second.raw_len < total_rows * nb * 64) return false;
            const float* s_ptr = (ts->second.raw_ptr && ts->second.raw_len >= total_rows * nb * sizeof(float))
                ? reinterpret_cast<const float*>(ts->second.raw_ptr)
                : (ts->second.fdata.size() >= total_rows * nb ? ts->second.fdata.data() : nullptr);
            if (!s_ptr) return false;
            ql.in_dim = in_dim;
            ql.out_dim = out_dim;
            ql.q4 = true;
            ql.w_q4 = static_cast<uint8_t*>(alloc64(static_cast<size_t>(out_dim) * nb * 64));
            ql.scales = static_cast<float*>(alloc64(static_cast<size_t>(out_dim) * nb * sizeof(float)));
            if (!ql.w_q4 || !ql.scales) return false;
            repack_q4_rows_split64(tw->second.raw_ptr, s_ptr, row_off, out_dim, in_dim, ql.w_q4, ql.scales);
            return true;
        };
        if (!load_q4("c0/qkv_mm", 0, 3 * kHidden, kHidden, qkv_)) return;
        if (!load_q4("c0/o_mm", 0, kHidden, kHidden, o_proj_)) return;
        if (!load_q4("c0/gu_mm", 0, kInter, kHidden, ff_gate_)) return;
        if (!load_q4("c0/gu_mm", kInter, kInter, kHidden, ff_up_)) return;
        if (!load_q4("c0/ff_mm", 0, kHidden, kInter, ff_down_)) return;
    } else {
        auto load_role = [&](const char* role, int in_dim, int out_dim, QuantLinear& ql) -> bool {
            auto iw = role_to_w.find(role);
            auto is = role_to_s.find(role);
            if (iw == role_to_w.end() || is == role_to_s.end()) return false;
            auto tw = inits.find(iw->second);
            auto ts = inits.find(is->second);
            if (tw == inits.end() || ts == inits.end()) return false;
            ql.in_dim = in_dim;
            ql.out_dim = out_dim;
            ql.q4 = false;
            return load_transposed_i8(tw->second, ts->second, in_dim, out_dim, ql.w, ql.scales, ql.row_sums);
        };
        if (!load_role("qkv", kHidden, 3 * kHidden, qkv_)) return;
        if (!load_role("o_proj", kHidden, kHidden, o_proj_)) return;
        if (!load_role("ff_gate", kHidden, kInter, ff_gate_)) return;
        if (!load_role("ff_up", kHidden, kInter, ff_up_)) return;
        if (!load_role("ff_down", kInter, kHidden, ff_down_)) return;
    }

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
    alignas(64) float attn_out[kHidden];
    alignas(64) float o_out[kHidden];
    alignas(64) float gate[kInter];

    const float inv_sqrt_d = 1.0f / std::sqrt(static_cast<float>(kHeadDim));
    const int seq = kv_len + 1;

    MeridianThreadPool::shared().run_persistent([&](int tid, int nthreads, SpinBarrier& barrier) {
        int hid_r0 = 0, hid_r1 = 0; split_range(kHidden, 16, tid, nthreads, hid_r0, hid_r1);
        int int_r0 = 0, int_r1 = 0; split_range(kInter, 16, tid, nthreads, int_r0, int_r1);
        int hd_r0 = 0, hd_r1 = 0; split_range(kHeads, 1, tid, nthreads, hd_r0, hd_r1);

        alignas(64) float x_loc[kHidden];
        alignas(64) float h_loc[kHidden];
        alignas(64) int8_t qx_loc[kInter];
        alignas(64) float xs_loc[kInter / kQ4Block];
        alignas(64) int32_t xm_loc[kInter / kQ4Block];
        QuantAct qa_loc{0.0f, 0};
        alignas(64) float q_loc[kHidden];
        alignas(64) float k_loc[kHidden];
        alignas(64) float v_loc[kHidden];
        alignas(64) float up_strip[64];
        alignas(64) float q_normed[kHeadDim];

        auto run_gemv = [&](const QuantLinear& ql, int r0, int r1, float* dst) {
            if (r0 >= r1) return;
            if (ql.q4) {
                const int nb = ql.in_dim / kQ4Block;
                const size_t w_off = static_cast<size_t>(r0) * nb * 64;
                const size_t s_off = static_cast<size_t>(r0) * nb;
#if defined(__aarch64__)
                if (has_sdot_) { gemv_q4_sdot(ql.w_q4 + w_off, ql.scales + s_off, r1 - r0, ql.in_dim, qx_loc, xs_loc, xm_loc, dst); return; }
#endif
                gemv_q4_fallback(ql.w_q4 + w_off, ql.scales + s_off, r1 - r0, ql.in_dim, qx_loc, xs_loc, xm_loc, dst);
            } else {
                const size_t off = static_cast<size_t>(r0) * ql.in_dim;
#if defined(__aarch64__)
                if (has_sdot_) { gemv_i8_sdot(ql.w + off, ql.scales + r0, ql.row_sums + r0, r1 - r0, ql.in_dim, qx_loc, qa_loc, dst); return; }
#endif
                gemv_i8_fallback(ql.w + off, ql.scales + r0, ql.row_sums + r0, r1 - r0, ql.in_dim, qx_loc, qa_loc, dst);
            }
        };

        const float* pe = pos_emb_ + static_cast<size_t>(pos) * kHidden;
        for (int i = 0; i < kHidden; ++i) x_loc[i] = token_emb[i] + pe[i];
        rms_norm(x_loc, norm1_w_, h_loc, kHidden, kEps);
        if (is_q4_) quantize_vec_blk128(h_loc, kHidden, qx_loc, xs_loc, xm_loc);
        else qa_loc = quantize_vec_asym_i8(h_loc, kHidden, qx_loc);

        if (hd_r0 < hd_r1) {
            const int c0 = hd_r0 * kHeadDim;
            const int c1 = hd_r1 * kHeadDim;
            if (seq > 1) run_gemv(qkv_, c0, c1, q_loc);
            run_gemv(qkv_, kHidden + c0, kHidden + c1, k_loc);
            run_gemv(qkv_, 2 * kHidden + c0, 2 * kHidden + c1, v_loc);

            for (int hd = hd_r0; hd < hd_r1; ++hd) {
                const int loff = (hd - hd_r0) * kHeadDim;
                const size_t head_base = static_cast<size_t>(hd) * kMaxPos * kHeadDim;
                float* kh_slot = k_cache + head_base + static_cast<size_t>(kv_len) * kHeadDim;
                float* vh_slot = v_cache + head_base + static_cast<size_t>(kv_len) * kHeadDim;
                rms_norm(k_loc + loff, k_norm_w_, kh_slot, kHeadDim, kEps);
                std::memcpy(vh_slot, v_loc + loff, kHeadDim * sizeof(float));
                if (seq == 1) {
                    std::memcpy(attn_out + hd * kHeadDim, v_loc + loff, kHeadDim * sizeof(float));
                    continue;
                }
                rms_norm(q_loc + loff, q_norm_w_, q_normed, kHeadDim, kEps);
                float scores[kMaxPos];
                float max_s = -1e30f;
                for (int t = 0; t < seq; ++t) {
                    float s = dot_f32(q_normed, k_cache + head_base + static_cast<size_t>(t) * kHeadDim, kHeadDim) * inv_sqrt_d;
                    scores[t] = s;
                    if (s > max_s) max_s = s;
                }
                float sum_p = 0.0f;
                for (int t = 0; t < seq; ++t) { scores[t] = std::exp(scores[t] - max_s); sum_p += scores[t]; }
                const float inv_p = 1.0f / sum_p;
                float* ao = attn_out + hd * kHeadDim;
                std::memset(ao, 0, kHeadDim * sizeof(float));
                for (int t = 0; t < seq; ++t) {
                    const float w = scores[t] * inv_p;
                    const float* vt = v_cache + head_base + static_cast<size_t>(t) * kHeadDim;
                    int d = 0;
#ifdef VIENEU_AC_NEON
                    float32x4_t vw = vdupq_n_f32(w);
                    for (; d + 4 <= kHeadDim; d += 4) vst1q_f32(ao + d, vmlaq_f32(vld1q_f32(ao + d), vld1q_f32(vt + d), vw));
#endif
                    for (; d < kHeadDim; ++d) ao[d] += w * vt[d];
                }
            }
        }
        barrier.wait();

        if (is_q4_) quantize_vec_blk128(attn_out, kHidden, qx_loc, xs_loc, xm_loc);
        else qa_loc = quantize_vec_asym_i8(attn_out, kHidden, qx_loc);
        run_gemv(o_proj_, hid_r0, hid_r1, o_out + hid_r0);
        barrier.wait();

        add_inplace(x_loc, o_out, kHidden);
        rms_norm(x_loc, norm2_w_, h_loc, kHidden, kEps);
        if (is_q4_) quantize_vec_blk128(h_loc, kHidden, qx_loc, xs_loc, xm_loc);
        else qa_loc = quantize_vec_asym_i8(h_loc, kHidden, qx_loc);

        for (int blk = int_r0; blk < int_r1; blk += 64) {
            const int end_r = std::min(blk + 64, int_r1);
            run_gemv(ff_gate_, blk, end_r, gate + blk);
            run_gemv(ff_up_, blk, end_r, up_strip);
            silu_mul_inplace(gate + blk, up_strip, end_r - blk);
        }
        barrier.wait();

        if (is_q4_) quantize_vec_blk128(gate, kInter, qx_loc, xs_loc, xm_loc);
        else qa_loc = quantize_vec_asym_i8(gate, kInter, qx_loc);
        run_gemv(ff_down_, hid_r0, hid_r1, o_out + hid_r0);
        barrier.wait();

        if (tid == 0) {
            add_inplace(x_loc, o_out, kHidden);
            rms_norm(x_loc, final_norm_w_, out_hidden, kHidden, kEps);
        }
    });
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
    bool tuned,
    int32_t* out_codes,
    bool* out_ended
) const {
    if (!valid_ || !head_bank.valid() || !global_hidden || !speech_start_emb || !audio_emb_fp32 ||
        !draws || !histories_flat || !ring_buf_flat || !ring_pos || !ring_size || !out_codes || !out_ended ||
        codebooks <= 0 || codebooks + 1 > max_pos_) {
        return false;
    }

    alignas(64) float k_cache[kHeads * kMaxPos * kHeadDim];
    alignas(64) float v_cache[kHeads * kMaxPos * kHeadDim];
    alignas(64) float slot_hidden[kHidden];

    alignas(64) float attn0[kHidden], attn1[kHidden];
    alignas(64) float o0[kHidden], o1[kHidden];
    alignas(64) float gate0[kInter], gate1[kInter];

    int part_idx[8][64];
    float part_val[8][64];
    int part_cnt[8] = {};
    const int k_cap = std::min(std::max(1, std::min(top_k, audio_vocab)), 64);
    const float inv_sqrt_d = 1.0f / std::sqrt(static_cast<float>(kHeadDim));

    MeridianThreadPool::shared().run_persistent([&](int tid, int nthreads, SpinBarrier& barrier) {
        int hid_r0 = 0, hid_r1 = 0; split_range(kHidden, 16, tid, nthreads, hid_r0, hid_r1);
        int int_r0 = 0, int_r1 = 0; split_range(kInter, 16, tid, nthreads, int_r0, int_r1);
        int hd_r0 = 0, hd_r1 = 0; split_range(kHeads, 1, tid, nthreads, hd_r0, hd_r1);
        int hb_r0 = 0, hb_r1 = 0; split_range(audio_vocab, 16, tid, nthreads, hb_r0, hb_r1);

        alignas(64) float x0_loc[kHidden], x1_loc[kHidden];
        alignas(64) float h_loc[kHidden];
        alignas(64) int8_t qx0_loc[kInter], qx1_loc[kInter];
        alignas(64) float xs0_loc[kInter / kQ4Block], xs1_loc[kInter / kQ4Block];
        alignas(64) int32_t xm0_loc[kInter / kQ4Block], xm1_loc[kInter / kQ4Block];
        QuantAct qa0_loc{0.0f, 0}, qa1_loc{0.0f, 0};
        alignas(64) float q_loc[kHidden];
        alignas(64) float k0_loc[kHidden], k1_loc[kHidden];
        alignas(64) float v0_loc[kHidden], v1_loc[kHidden];
        alignas(64) float up_strip0[64];
        alignas(64) float up_strip1[64];
        alignas(64) float q_normed[kHeadDim];
        alignas(64) float step_hidden_loc[kHidden];
        alignas(64) int8_t hb_qx_loc[2048];
        float hb_xscale_loc = 0.0f;

        auto run_gemv1 = [&](const QuantLinear& ql, int r0, int r1, const int8_t* qx, QuantAct qa, const float* xs, const int32_t* xm, float* dst) {
            if (r0 >= r1) return;
            if (ql.q4) {
                const int nb = ql.in_dim / kQ4Block;
                const size_t w_off = static_cast<size_t>(r0) * nb * 64;
                const size_t s_off = static_cast<size_t>(r0) * nb;
#if defined(__aarch64__)
                if (has_sdot_) { gemv_q4_sdot(ql.w_q4 + w_off, ql.scales + s_off, r1 - r0, ql.in_dim, qx, xs, xm, dst); return; }
#endif
                gemv_q4_fallback(ql.w_q4 + w_off, ql.scales + s_off, r1 - r0, ql.in_dim, qx, xs, xm, dst);
            } else {
                const size_t off = static_cast<size_t>(r0) * ql.in_dim;
#if defined(__aarch64__)
                if (has_sdot_) { gemv_i8_sdot(ql.w + off, ql.scales + r0, ql.row_sums + r0, r1 - r0, ql.in_dim, qx, qa, dst); return; }
#endif
                gemv_i8_fallback(ql.w + off, ql.scales + r0, ql.row_sums + r0, r1 - r0, ql.in_dim, qx, qa, dst);
            }
        };

        auto run_gemv2 = [&](const QuantLinear& ql, int r0, int r1, float* dst0, float* dst1) {
            if (r0 >= r1) return;
            if (!ql.q4) {
                const size_t off = static_cast<size_t>(r0) * ql.in_dim;
#if defined(__aarch64__)
                if (has_sdot_) {
                    gemv2_i8_sdot(ql.w + off, ql.scales + r0, ql.row_sums + r0, r1 - r0, ql.in_dim, qx0_loc, qa0_loc, qx1_loc, qa1_loc, dst0, dst1);
                    return;
                }
#endif
                gemv_i8_fallback(ql.w + off, ql.scales + r0, ql.row_sums + r0, r1 - r0, ql.in_dim, qx0_loc, qa0_loc, dst0);
                gemv_i8_fallback(ql.w + off, ql.scales + r0, ql.row_sums + r0, r1 - r0, ql.in_dim, qx1_loc, qa1_loc, dst1);
            } else {
#if defined(__aarch64__)
                if (has_sdot_) {
                    const int nb = ql.in_dim / kQ4Block;
                    const size_t w_off = static_cast<size_t>(r0) * nb * 64;
                    const size_t s_off = static_cast<size_t>(r0) * nb;
                    gemv2_q4_sdot(ql.w_q4 + w_off, ql.scales + s_off, r1 - r0, ql.in_dim,
                        qx0_loc, xs0_loc, xm0_loc, qx1_loc, xs1_loc, xm1_loc, dst0, dst1);
                    return;
                }
#endif
                run_gemv1(ql, r0, r1, qx0_loc, qa0_loc, xs0_loc, xm0_loc, dst0);
                run_gemv1(ql, r0, r1, qx1_loc, qa1_loc, xs1_loc, xm1_loc, dst1);
            }
        };

        const float* pe0 = pos_emb_;
        const float* pe1 = pos_emb_ + kHidden;
        for (int i = 0; i < kHidden; ++i) {
            x0_loc[i] = global_hidden[i] + pe0[i];
            x1_loc[i] = speech_start_emb[i] + pe1[i];
        }
        rms_norm(x0_loc, norm1_w_, h_loc, kHidden, kEps);
        if (is_q4_) quantize_vec_blk128(h_loc, kHidden, qx0_loc, xs0_loc, xm0_loc);
        else qa0_loc = quantize_vec_asym_i8(h_loc, kHidden, qx0_loc);
        rms_norm(x1_loc, norm1_w_, h_loc, kHidden, kEps);
        if (is_q4_) quantize_vec_blk128(h_loc, kHidden, qx1_loc, xs1_loc, xm1_loc);
        else qa1_loc = quantize_vec_asym_i8(h_loc, kHidden, qx1_loc);

        if (hd_r0 < hd_r1) {
            const int c0 = hd_r0 * kHeadDim;
            const int c1 = hd_r1 * kHeadDim;
            run_gemv1(qkv_, c0, c1, qx1_loc, qa1_loc, xs1_loc, xm1_loc, q_loc);
            run_gemv2(qkv_, kHidden + c0, kHidden + c1, k0_loc, k1_loc);
            run_gemv2(qkv_, 2 * kHidden + c0, 2 * kHidden + c1, v0_loc, v1_loc);

            for (int hd = hd_r0; hd < hd_r1; ++hd) {
                const int loff = (hd - hd_r0) * kHeadDim;
                const size_t head_base = static_cast<size_t>(hd) * kMaxPos * kHeadDim;
                float* kh0 = k_cache + head_base;
                float* vh0 = v_cache + head_base;
                float* kh1 = kh0 + kHeadDim;
                float* vh1 = vh0 + kHeadDim;
                rms_norm(k0_loc + loff, k_norm_w_, kh0, kHeadDim, kEps);
                std::memcpy(vh0, v0_loc + loff, kHeadDim * sizeof(float));
                std::memcpy(attn0 + hd * kHeadDim, vh0, kHeadDim * sizeof(float));

                rms_norm(k1_loc + loff, k_norm_w_, kh1, kHeadDim, kEps);
                std::memcpy(vh1, v1_loc + loff, kHeadDim * sizeof(float));
                rms_norm(q_loc + loff, q_norm_w_, q_normed, kHeadDim, kEps);
                float s0 = dot_f32(q_normed, kh0, kHeadDim) * inv_sqrt_d;
                float s1 = dot_f32(q_normed, kh1, kHeadDim) * inv_sqrt_d;
                float m = std::max(s0, s1);
                float e0 = std::exp(s0 - m);
                float e1 = std::exp(s1 - m);
                float inv_s = 1.0f / (e0 + e1);
                float w0 = e0 * inv_s;
                float w1 = e1 * inv_s;
                float* ao1 = attn1 + hd * kHeadDim;
                for (int d = 0; d < kHeadDim; ++d) ao1[d] = w0 * vh0[d] + w1 * vh1[d];
            }
        }
        barrier.wait();

        if (is_q4_) {
            quantize_vec_blk128(attn0, kHidden, qx0_loc, xs0_loc, xm0_loc);
            quantize_vec_blk128(attn1, kHidden, qx1_loc, xs1_loc, xm1_loc);
        } else {
            qa0_loc = quantize_vec_asym_i8(attn0, kHidden, qx0_loc);
            qa1_loc = quantize_vec_asym_i8(attn1, kHidden, qx1_loc);
        }
        run_gemv2(o_proj_, hid_r0, hid_r1, o0 + hid_r0, o1 + hid_r0);
        barrier.wait();

        add_inplace(x0_loc, o0, kHidden);
        add_inplace(x1_loc, o1, kHidden);
        rms_norm(x0_loc, norm2_w_, h_loc, kHidden, kEps);
        if (is_q4_) quantize_vec_blk128(h_loc, kHidden, qx0_loc, xs0_loc, xm0_loc);
        else qa0_loc = quantize_vec_asym_i8(h_loc, kHidden, qx0_loc);
        rms_norm(x1_loc, norm2_w_, h_loc, kHidden, kEps);
        if (is_q4_) quantize_vec_blk128(h_loc, kHidden, qx1_loc, xs1_loc, xm1_loc);
        else qa1_loc = quantize_vec_asym_i8(h_loc, kHidden, qx1_loc);

        for (int blk = int_r0; blk < int_r1; blk += 64) {
            const int end_r = std::min(blk + 64, int_r1);
            const int cnt = end_r - blk;
            run_gemv2(ff_gate_, blk, end_r, gate0 + blk, gate1 + blk);
            run_gemv2(ff_up_, blk, end_r, up_strip0, up_strip1);
            silu_mul_inplace(gate0 + blk, up_strip0, cnt);
            silu_mul_inplace(gate1 + blk, up_strip1, cnt);
        }
        barrier.wait();

        if (is_q4_) {
            quantize_vec_blk128(gate0, kInter, qx0_loc, xs0_loc, xm0_loc);
            quantize_vec_blk128(gate1, kInter, qx1_loc, xs1_loc, xm1_loc);
        } else {
            qa0_loc = quantize_vec_asym_i8(gate0, kInter, qx0_loc);
            qa1_loc = quantize_vec_asym_i8(gate1, kInter, qx1_loc);
        }
        run_gemv2(ff_down_, hid_r0, hid_r1, o0 + hid_r0, o1 + hid_r0);
        barrier.wait();

        if (tid == 0) {
            add_inplace(x0_loc, o0, kHidden);
            rms_norm(x0_loc, final_norm_w_, slot_hidden, kHidden, kEps);
        }
        add_inplace(x1_loc, o1, kHidden);
        rms_norm(x1_loc, final_norm_w_, step_hidden_loc, kHidden, kEps);
        hb_xscale_loc = head_bank.quantize_hidden(step_hidden_loc, hb_qx_loc);

        for (int ch = 0; ch < codebooks; ++ch) {
            const float ch_penalty = (tuned || ch == 0)
                ? penalty
                : ((ch < 4) ? (1.0f + 0.25f * (penalty - 1.0f)) : 1.0f);
            const float ch_temp = (tuned || ch == 0)
                ? temp
                : ((ch < 4) ? (temp * 0.90f) : ((ch < 8) ? (temp * 0.80f) : (temp * 0.68f)));
            const float ch_top_p = (tuned || ch < 4)
                ? top_p
                : ((ch < 8) ? std::min(top_p, 0.90f) : std::min(top_p, 0.85f));
            const float ch_min_p = (tuned || ch == 0)
                ? 0.0f
                : ((ch < 4) ? 0.03f : ((ch < 8) ? 0.05f : 0.07f));
            int32_t* hist = histories_flat + static_cast<size_t>(ch) * static_cast<size_t>(audio_vocab);
            head_bank.topk_audio_slice(ch, hb_qx_loc, hb_xscale_loc, hist, ch_penalty, hb_r0, hb_r1, k_cap, part_idx[tid], part_val[tid], part_cnt[tid]);
            barrier.wait();

            if (tid == 0) {
                const int* p_idx[8];
                const float* p_val[8];
                for (int t = 0; t < nthreads; ++t) {
                    p_idx[t] = part_idx[t];
                    p_val[t] = part_val[t];
                }
                const int token = head_bank.sample_merged_topk(p_idx, p_val, part_cnt, nthreads, draws[ch], ch_temp, top_k, ch_top_p, ch_min_p);
                out_codes[ch] = token;
            }
            if (ch + 1 >= codebooks) break;
            barrier.wait();

            const int token = out_codes[ch];
            const int kv_len = ch + 2;
            const int seq = kv_len + 1;
            const size_t emb_off = (static_cast<size_t>(ch) * static_cast<size_t>(audio_vocab) + static_cast<size_t>(token)) * kHidden;
            const float* emb = audio_emb_fp32 + emb_off;
            const float* pe = pos_emb_ + static_cast<size_t>(kv_len) * kHidden;
            for (int i = 0; i < kHidden; ++i) x0_loc[i] = emb[i] + pe[i];
            rms_norm(x0_loc, norm1_w_, h_loc, kHidden, kEps);
            if (is_q4_) quantize_vec_blk128(h_loc, kHidden, qx0_loc, xs0_loc, xm0_loc);
            else qa0_loc = quantize_vec_asym_i8(h_loc, kHidden, qx0_loc);

            if (hd_r0 < hd_r1) {
                const int c0 = hd_r0 * kHeadDim;
                const int c1 = hd_r1 * kHeadDim;
                run_gemv1(qkv_, c0, c1, qx0_loc, qa0_loc, xs0_loc, xm0_loc, q_loc);
                run_gemv1(qkv_, kHidden + c0, kHidden + c1, qx0_loc, qa0_loc, xs0_loc, xm0_loc, k0_loc);
                run_gemv1(qkv_, 2 * kHidden + c0, 2 * kHidden + c1, qx0_loc, qa0_loc, xs0_loc, xm0_loc, v0_loc);

                for (int hd = hd_r0; hd < hd_r1; ++hd) {
                    const int loff = (hd - hd_r0) * kHeadDim;
                    const size_t head_base = static_cast<size_t>(hd) * kMaxPos * kHeadDim;
                    float* kh_slot = k_cache + head_base + static_cast<size_t>(kv_len) * kHeadDim;
                    float* vh_slot = v_cache + head_base + static_cast<size_t>(kv_len) * kHeadDim;
                    rms_norm(k0_loc + loff, k_norm_w_, kh_slot, kHeadDim, kEps);
                    std::memcpy(vh_slot, v0_loc + loff, kHeadDim * sizeof(float));
                    rms_norm(q_loc + loff, q_norm_w_, q_normed, kHeadDim, kEps);

                    float scores[kMaxPos];
                    float max_s = -1e30f;
                    for (int t = 0; t < seq; ++t) {
                        float s = dot_f32(q_normed, k_cache + head_base + static_cast<size_t>(t) * kHeadDim, kHeadDim) * inv_sqrt_d;
                        scores[t] = s;
                        if (s > max_s) max_s = s;
                    }
                    float sum_p = 0.0f;
                    for (int t = 0; t < seq; ++t) {
                        scores[t] = std::exp(scores[t] - max_s);
                        sum_p += scores[t];
                    }
                    const float inv_p = 1.0f / sum_p;
                    float* ao = attn0 + hd * kHeadDim;
                    std::memset(ao, 0, kHeadDim * sizeof(float));
                    for (int t = 0; t < seq; ++t) {
                        const float w = scores[t] * inv_p;
                        const float* vt = v_cache + head_base + static_cast<size_t>(t) * kHeadDim;
                        int d = 0;
#ifdef VIENEU_AC_NEON
                        float32x4_t vw = vdupq_n_f32(w);
                        for (; d + 4 <= kHeadDim; d += 4) vst1q_f32(ao + d, vmlaq_f32(vld1q_f32(ao + d), vld1q_f32(vt + d), vw));
#endif
                        for (; d < kHeadDim; ++d) ao[d] += w * vt[d];
                    }
                }
            }
            barrier.wait();

            if (is_q4_) quantize_vec_blk128(attn0, kHidden, qx0_loc, xs0_loc, xm0_loc);
            else qa0_loc = quantize_vec_asym_i8(attn0, kHidden, qx0_loc);
            run_gemv1(o_proj_, hid_r0, hid_r1, qx0_loc, qa0_loc, xs0_loc, xm0_loc, o0 + hid_r0);
            barrier.wait();

            add_inplace(x0_loc, o0, kHidden);
            rms_norm(x0_loc, norm2_w_, h_loc, kHidden, kEps);
            if (is_q4_) quantize_vec_blk128(h_loc, kHidden, qx0_loc, xs0_loc, xm0_loc);
            else qa0_loc = quantize_vec_asym_i8(h_loc, kHidden, qx0_loc);

#if defined(__aarch64__)
            if (!ff_gate_.q4 && has_sdot_) {
                if (int_r0 < int_r1) {
                    const size_t off = static_cast<size_t>(int_r0) * kHidden;
                    gemv_i8_sdot_silu_dual(
                        ff_gate_.w + off, ff_gate_.scales + int_r0, ff_gate_.row_sums + int_r0,
                        ff_up_.w + off, ff_up_.scales + int_r0, ff_up_.row_sums + int_r0,
                        int_r1 - int_r0, kHidden, qx0_loc, qa0_loc, gate0 + int_r0);
                }
            } else
#endif
            {
                for (int blk = int_r0; blk < int_r1; blk += 64) {
                    const int end_r = std::min(blk + 64, int_r1);
                    run_gemv1(ff_gate_, blk, end_r, qx0_loc, qa0_loc, xs0_loc, xm0_loc, gate0 + blk);
                    run_gemv1(ff_up_, blk, end_r, qx0_loc, qa0_loc, xs0_loc, xm0_loc, up_strip0);
                    silu_mul_inplace(gate0 + blk, up_strip0, end_r - blk);
                }
            }
            barrier.wait();

            if (is_q4_) quantize_vec_blk128(gate0, kInter, qx0_loc, xs0_loc, xm0_loc);
            else qa0_loc = quantize_vec_asym_i8(gate0, kInter, qx0_loc);
            run_gemv1(ff_down_, hid_r0, hid_r1, qx0_loc, qa0_loc, xs0_loc, xm0_loc, o0 + hid_r0);
            barrier.wait();

            add_inplace(x0_loc, o0, kHidden);
            rms_norm(x0_loc, final_norm_w_, step_hidden_loc, kHidden, kEps);
            hb_xscale_loc = head_bank.quantize_hidden(step_hidden_loc, hb_qx_loc);
        }

        if (tid == 0) {
            for (int ch = 0; ch < codebooks; ++ch) {
                const int token = out_codes[ch];
                int32_t* hist = histories_flat + static_cast<size_t>(ch) * static_cast<size_t>(audio_vocab);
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
        }
    });

    *out_ended = head_bank.is_speech_end(slot_hidden, text_emb_fp32, speech_end_id);
    return true;
}

}
