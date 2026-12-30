#include "vieneu_head_bank.h"
#include "meridian_thread_pool.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>

#if defined(__aarch64__) || defined(__ARM_NEON)
#include <arm_neon.h>
#define VIENEU_HB_NEON 1
#endif

#if defined(__linux__) && defined(__aarch64__)
#include <sys/auxv.h>
#ifndef AT_HWCAP
#define AT_HWCAP 16
#endif
#endif

namespace meridian_vieneu {

namespace {

bool detect_sdot_hwcap() {
#if defined(__linux__) && defined(__aarch64__)
    return (getauxval(AT_HWCAP) & (1UL << 20)) != 0;
#else
    return false;
#endif
}

void* alloc_aligned(size_t alignment, size_t size) {
    if (size == 0) return nullptr;
    void* ptr = nullptr;
    if (posix_memalign(&ptr, alignment, size) != 0) return nullptr;
    return ptr;
}

float quantize_row_int8(const float* src, int hidden, int8_t* dst, int hidden_pad) {
    float max_abs = 0.0f;
    int j = 0;
#ifdef VIENEU_HB_NEON
    float32x4_t vmax0 = vdupq_n_f32(0.0f);
    float32x4_t vmax1 = vdupq_n_f32(0.0f);
    for (; j + 8 <= hidden; j += 8) {
        vmax0 = vmaxq_f32(vmax0, vabsq_f32(vld1q_f32(src + j)));
        vmax1 = vmaxq_f32(vmax1, vabsq_f32(vld1q_f32(src + j + 4)));
    }
    vmax0 = vmaxq_f32(vmax0, vmax1);
#if defined(__aarch64__)
    max_abs = vmaxvq_f32(vmax0);
#else
    float tmp[4];
    vst1q_f32(tmp, vmax0);
    max_abs = std::max(std::max(tmp[0], tmp[1]), std::max(tmp[2], tmp[3]));
#endif
#endif
    for (; j < hidden; ++j) {
        float a = std::fabs(src[j]);
        if (a > max_abs) max_abs = a;
    }

    if (max_abs < 1e-12f) {
        std::memset(dst, 0, static_cast<size_t>(hidden_pad));
        return 0.0f;
    }

    const float scale = max_abs / 127.0f;
    const float inv = 127.0f / max_abs;
    j = 0;
#if defined(__aarch64__)
    const float32x4_t vinv = vdupq_n_f32(inv);
    for (; j + 16 <= hidden; j += 16) {
        int32x4_t i0 = vcvtnq_s32_f32(vmulq_f32(vld1q_f32(src + j + 0), vinv));
        int32x4_t i1 = vcvtnq_s32_f32(vmulq_f32(vld1q_f32(src + j + 4), vinv));
        int32x4_t i2 = vcvtnq_s32_f32(vmulq_f32(vld1q_f32(src + j + 8), vinv));
        int32x4_t i3 = vcvtnq_s32_f32(vmulq_f32(vld1q_f32(src + j + 12), vinv));
        int16x8_t s01 = vcombine_s16(vqmovn_s32(i0), vqmovn_s32(i1));
        int16x8_t s23 = vcombine_s16(vqmovn_s32(i2), vqmovn_s32(i3));
        int8x16_t b = vcombine_s8(vqmovn_s16(s01), vqmovn_s16(s23));
        vst1q_s8(dst + j, b);
    }
#endif
    for (; j < hidden; ++j) {
        int q = static_cast<int>(std::lrintf(src[j] * inv));
        if (q > 127) q = 127;
        else if (q < -127) q = -127;
        dst[j] = static_cast<int8_t>(q);
    }
    for (; j < hidden_pad; ++j) {
        dst[j] = 0;
    }
    return scale;
}

float dot_fp32(const float* a, const float* b, int n) {
    float sum = 0.0f;
    int j = 0;
#ifdef VIENEU_HB_NEON
    float32x4_t acc0 = vdupq_n_f32(0.0f);
    float32x4_t acc1 = vdupq_n_f32(0.0f);
    for (; j + 8 <= n; j += 8) {
        acc0 = vmlaq_f32(acc0, vld1q_f32(a + j), vld1q_f32(b + j));
        acc1 = vmlaq_f32(acc1, vld1q_f32(a + j + 4), vld1q_f32(b + j + 4));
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
    for (; j < n; ++j) {
        sum += a[j] * b[j];
    }
    return sum;
}

inline void insert_topk(
    int idx,
    float v,
    int k_cap,
    int* cand_idx,
    float* cand_val,
    int& cand_count
) {
    if (cand_count == k_cap && v <= cand_val[cand_count - 1]) {
        return;
    }
    int slot = cand_count;
    while (slot > 0 && (v > cand_val[slot - 1] || (v == cand_val[slot - 1] && idx < cand_idx[slot - 1]))) {
        --slot;
    }
    if (slot < k_cap) {
        const int end = std::min(cand_count, k_cap - 1);
        for (int pos = end; pos > slot; --pos) {
            cand_idx[pos] = cand_idx[pos - 1];
            cand_val[pos] = cand_val[pos - 1];
        }
        cand_idx[slot] = idx;
        cand_val[slot] = v;
        if (cand_count < k_cap) ++cand_count;
    }
}

inline float apply_penalty(float v, int32_t hist, float penalty) {
    if (hist <= 0) return v;
    return (v < 0.0f) ? (v * penalty) : (v / penalty);
}

#if defined(__aarch64__)
__attribute__((target("dotprod")))
void gemv_topk_sdot_range(
    const int8_t* weights,
    const float* scales,
    int r0,
    int r1,
    int hidden_pad,
    const int8_t* qx,
    float x_scale,
    const int32_t* history,
    float penalty,
    int k_cap,
    int* cand_idx,
    float* cand_val,
    int& cand_count
) {
    const bool no_penalty = (penalty <= 1.0f);
    const bool monotone_penalty = (penalty >= 1.0f);
    const size_t stride = static_cast<size_t>(hidden_pad);
    const size_t grp_stride = static_cast<size_t>(4) * stride;

    auto process_quad = [&](int base_r, float32x4_t fvals) {
        if (monotone_penalty && cand_count == k_cap && vmaxvq_f32(fvals) <= cand_val[k_cap - 1]) {
            return;
        }
        float v[4];
        vst1q_f32(v, fvals);
        if (no_penalty) {
            insert_topk(base_r + 0, v[0], k_cap, cand_idx, cand_val, cand_count);
            insert_topk(base_r + 1, v[1], k_cap, cand_idx, cand_val, cand_count);
            insert_topk(base_r + 2, v[2], k_cap, cand_idx, cand_val, cand_count);
            insert_topk(base_r + 3, v[3], k_cap, cand_idx, cand_val, cand_count);
        } else {
            insert_topk(base_r + 0, apply_penalty(v[0], history[base_r + 0], penalty), k_cap, cand_idx, cand_val, cand_count);
            insert_topk(base_r + 1, apply_penalty(v[1], history[base_r + 1], penalty), k_cap, cand_idx, cand_val, cand_count);
            insert_topk(base_r + 2, apply_penalty(v[2], history[base_r + 2], penalty), k_cap, cand_idx, cand_val, cand_count);
            insert_topk(base_r + 3, apply_penalty(v[3], history[base_r + 3], penalty), k_cap, cand_idx, cand_val, cand_count);
        }
    };

    int r = r0;
    for (; r + 8 <= r1; r += 8) {
        const int8_t* p0 = weights + static_cast<size_t>(r) * stride;
        const int8_t* p1 = p0 + grp_stride;
        int32x4_t a0 = vdupq_n_s32(0), a1 = vdupq_n_s32(0), a2 = vdupq_n_s32(0), a3 = vdupq_n_s32(0);
        int32x4_t a4 = vdupq_n_s32(0), a5 = vdupq_n_s32(0), a6 = vdupq_n_s32(0), a7 = vdupq_n_s32(0);
        int j = 0;
        for (; j + 32 <= hidden_pad; j += 32, p0 += 128, p1 += 128) {
            __builtin_prefetch(p0 + 512, 0, 0);
            __builtin_prefetch(p1 + 512, 0, 0);
            const int8x16_t vx0 = vld1q_s8(qx + j);
            const int8x16_t vx1 = vld1q_s8(qx + j + 16);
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
        for (; j < hidden_pad; j += 16, p0 += 64, p1 += 64) {
            const int8x16_t vx = vld1q_s8(qx + j);
            a0 = vdotq_s32(a0, vld1q_s8(p0 + 0), vx);
            a1 = vdotq_s32(a1, vld1q_s8(p0 + 16), vx);
            a2 = vdotq_s32(a2, vld1q_s8(p0 + 32), vx);
            a3 = vdotq_s32(a3, vld1q_s8(p0 + 48), vx);
            a4 = vdotq_s32(a4, vld1q_s8(p1 + 0), vx);
            a5 = vdotq_s32(a5, vld1q_s8(p1 + 16), vx);
            a6 = vdotq_s32(a6, vld1q_s8(p1 + 32), vx);
            a7 = vdotq_s32(a7, vld1q_s8(p1 + 48), vx);
        }
        int32x4_t dots0 = vpaddq_s32(vpaddq_s32(a0, a1), vpaddq_s32(a2, a3));
        int32x4_t dots1 = vpaddq_s32(vpaddq_s32(a4, a5), vpaddq_s32(a6, a7));
        float32x4_t fvals0 = vmulq_f32(vcvtq_f32_s32(dots0), vmulq_n_f32(vld1q_f32(scales + r + 0), x_scale));
        float32x4_t fvals1 = vmulq_f32(vcvtq_f32_s32(dots1), vmulq_n_f32(vld1q_f32(scales + r + 4), x_scale));
        process_quad(r + 0, fvals0);
        process_quad(r + 4, fvals1);
    }
    for (; r + 4 <= r1; r += 4) {
        const int8_t* p = weights + static_cast<size_t>(r) * stride;
        int32x4_t acc0 = vdupq_n_s32(0);
        int32x4_t acc1 = vdupq_n_s32(0);
        int32x4_t acc2 = vdupq_n_s32(0);
        int32x4_t acc3 = vdupq_n_s32(0);
        for (int j = 0; j < hidden_pad; j += 16, p += 64) {
            __builtin_prefetch(p + 256, 0, 0);
            const int8x16_t vx = vld1q_s8(qx + j);
            acc0 = vdotq_s32(acc0, vld1q_s8(p + 0), vx);
            acc1 = vdotq_s32(acc1, vld1q_s8(p + 16), vx);
            acc2 = vdotq_s32(acc2, vld1q_s8(p + 32), vx);
            acc3 = vdotq_s32(acc3, vld1q_s8(p + 48), vx);
        }
        int32x4_t dots = vpaddq_s32(vpaddq_s32(acc0, acc1), vpaddq_s32(acc2, acc3));
        float32x4_t fvals = vmulq_f32(vcvtq_f32_s32(dots), vmulq_n_f32(vld1q_f32(scales + r), x_scale));
        process_quad(r, fvals);
    }
    for (; r < r1; ++r) {
        const int8_t* w = weights + static_cast<size_t>(r) * stride;
        int32x4_t acc = vdupq_n_s32(0);
        for (int j = 0; j < hidden_pad; j += 16) {
            acc = vdotq_s32(acc, vld1q_s8(w + j), vld1q_s8(qx + j));
        }
        float v = apply_penalty(static_cast<float>(vaddvq_s32(acc)) * (scales[r] * x_scale), history[r], penalty);
        insert_topk(r, v, k_cap, cand_idx, cand_val, cand_count);
    }
}

__attribute__((target("dotprod")))
bool is_speech_end_sdot(
    const int8_t* weights,
    const float* scales,
    int rows,
    int hidden,
    int hidden_pad,
    const int8_t* qx,
    float x_scale,
    const float* slot_vec,
    const float* text_emb_fp32,
    int speech_end_id,
    float end_fp32
) {
    const size_t stride = static_cast<size_t>(hidden_pad);
    const int8_t* w_end = weights + static_cast<size_t>(speech_end_id) * stride;
    int32x4_t end_acc = vdupq_n_s32(0);
    for (int j = 0; j < hidden_pad; j += 16) {
        end_acc = vdotq_s32(end_acc, vld1q_s8(w_end + j), vld1q_s8(qx + j));
    }
    const float end_approx = static_cast<float>(vaddvq_s32(end_acc)) * (scales[speech_end_id] * x_scale);
    const float margin = std::max(0.25f, std::fabs(end_approx) * 0.04f);
    const float threshold = end_approx - margin;

    int r = 0;
    for (; r + 4 <= rows; r += 4) {
        const int8_t* w0 = weights + static_cast<size_t>(r + 0) * stride;
        const int8_t* w1 = weights + static_cast<size_t>(r + 1) * stride;
        const int8_t* w2 = weights + static_cast<size_t>(r + 2) * stride;
        const int8_t* w3 = weights + static_cast<size_t>(r + 3) * stride;
        int32x4_t acc0 = vdupq_n_s32(0);
        int32x4_t acc1 = vdupq_n_s32(0);
        int32x4_t acc2 = vdupq_n_s32(0);
        int32x4_t acc3 = vdupq_n_s32(0);
        for (int j = 0; j < hidden_pad; j += 16) {
            const int8x16_t vx = vld1q_s8(qx + j);
            acc0 = vdotq_s32(acc0, vld1q_s8(w0 + j), vx);
            acc1 = vdotq_s32(acc1, vld1q_s8(w1 + j), vx);
            acc2 = vdotq_s32(acc2, vld1q_s8(w2 + j), vx);
            acc3 = vdotq_s32(acc3, vld1q_s8(w3 + j), vx);
        }
        int32x4_t dots = vpaddq_s32(vpaddq_s32(acc0, acc1), vpaddq_s32(acc2, acc3));
        float32x4_t fvals = vmulq_f32(vcvtq_f32_s32(dots), vmulq_n_f32(vld1q_f32(scales + r), x_scale));
        if (vmaxvq_f32(fvals) < threshold) continue;
        float vals[4];
        vst1q_f32(vals, fvals);
        for (int k = 0; k < 4; ++k) {
            const int idx = r + k;
            if (idx == speech_end_id) continue;
            if (vals[k] >= threshold) {
                if (text_emb_fp32) {
                    const float exact = dot_fp32(text_emb_fp32 + static_cast<size_t>(idx) * static_cast<size_t>(hidden), slot_vec, hidden);
                    if (exact > end_fp32 || (exact == end_fp32 && idx < speech_end_id)) {
                        return false;
                    }
                } else if (vals[k] > end_approx || (vals[k] == end_approx && idx < speech_end_id)) {
                    return false;
                }
            }
        }
    }
    for (; r < rows; ++r) {
        if (r == speech_end_id) continue;
        const int8_t* w = weights + static_cast<size_t>(r) * stride;
        int32x4_t acc = vdupq_n_s32(0);
        for (int j = 0; j < hidden_pad; j += 16) {
            acc = vdotq_s32(acc, vld1q_s8(w + j), vld1q_s8(qx + j));
        }
        const float v = static_cast<float>(vaddvq_s32(acc)) * (scales[r] * x_scale);
        if (v >= end_approx - margin) {
            if (text_emb_fp32) {
                const float exact = dot_fp32(text_emb_fp32 + static_cast<size_t>(r) * static_cast<size_t>(hidden), slot_vec, hidden);
                if (exact > end_fp32 || (exact == end_fp32 && r < speech_end_id)) {
                    return false;
                }
            } else if (v > end_approx || (v == end_approx && r < speech_end_id)) {
                return false;
            }
        }
    }
    return true;
}
#endif

void gemv_topk_fallback_range(
    const int8_t* weights,
    const float* scales,
    int r0,
    int r1,
    int hidden_pad,
    const int8_t* qx,
    float x_scale,
    const int32_t* history,
    float penalty,
    int k_cap,
    int* cand_idx,
    float* cand_val,
    int& cand_count
) {
    const size_t stride = static_cast<size_t>(hidden_pad);
    int r = r0;
    for (; r + 4 <= r1; r += 4) {
        const int8_t* p = weights + static_cast<size_t>(r) * stride;
        int32_t sums[4] = {0, 0, 0, 0};
#ifdef VIENEU_HB_NEON
        int32x4_t a0 = vdupq_n_s32(0), a1 = vdupq_n_s32(0), a2 = vdupq_n_s32(0), a3 = vdupq_n_s32(0);
        for (int j = 0; j < hidden_pad; j += 16, p += 64) {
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
        for (int j = 0; j < hidden_pad; j += 16, p += 64) {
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
            float v = apply_penalty(static_cast<float>(sums[lane]) * (scales[r + lane] * x_scale), history[r + lane], penalty);
            insert_topk(r + lane, v, k_cap, cand_idx, cand_val, cand_count);
        }
    }
    for (; r < r1; ++r) {
        const int8_t* w = weights + static_cast<size_t>(r) * stride;
        int32_t sum = 0;
        int j = 0;
#ifdef VIENEU_HB_NEON
        int32x4_t acc = vdupq_n_s32(0);
        for (; j + 16 <= hidden_pad; j += 16) {
            int8x16_t vw = vld1q_s8(w + j);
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
        for (; j < hidden_pad; ++j) {
            sum += static_cast<int32_t>(w[j]) * static_cast<int32_t>(qx[j]);
        }
        float v = apply_penalty(static_cast<float>(sum) * (scales[r] * x_scale), history[r], penalty);
        insert_topk(r, v, k_cap, cand_idx, cand_val, cand_count);
    }
}

bool is_speech_end_fallback(
    const int8_t* weights,
    const float* scales,
    int rows,
    int hidden,
    int hidden_pad,
    const int8_t* qx,
    float x_scale,
    const float* slot_vec,
    const float* text_emb_fp32,
    int speech_end_id,
    float end_fp32
) {
    const size_t stride = static_cast<size_t>(hidden_pad);
    auto row_dot = [&](int row) -> float {
        const int8_t* w = weights + static_cast<size_t>(row) * stride;
        int32_t sum = 0;
        int j = 0;
#ifdef VIENEU_HB_NEON
        int32x4_t acc = vdupq_n_s32(0);
        for (; j + 16 <= hidden_pad; j += 16) {
            int8x16_t vw = vld1q_s8(w + j);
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
        for (; j < hidden_pad; ++j) sum += static_cast<int32_t>(w[j]) * static_cast<int32_t>(qx[j]);
        return static_cast<float>(sum) * (scales[row] * x_scale);
    };

    const float end_approx = row_dot(speech_end_id);
    const float margin = std::max(0.25f, std::fabs(end_approx) * 0.04f);
    for (int r = 0; r < rows; ++r) {
        if (r == speech_end_id) continue;
        const float v = row_dot(r);
        if (v >= end_approx - margin) {
            if (text_emb_fp32) {
                const float exact = dot_fp32(text_emb_fp32 + static_cast<size_t>(r) * static_cast<size_t>(hidden), slot_vec, hidden);
                if (exact > end_fp32 || (exact == end_fp32 && r < speech_end_id)) {
                    return false;
                }
            } else if (v > end_approx || (v == end_approx && r < speech_end_id)) {
                return false;
            }
        }
    }
    return true;
}

}

NativeHeadBank::NativeHeadBank(
    const float* text_emb,
    const float* audio_emb,
    int text_vocab,
    int audio_vocab,
    int codebooks,
    int hidden
) : hidden_(hidden),
    hidden_pad_((hidden + 15) & ~15),
    text_vocab_(text_vocab),
    audio_vocab_(audio_vocab),
    codebooks_(codebooks),
    has_sdot_(detect_sdot_hwcap()) {
    if (!text_emb || !audio_emb || text_vocab <= 0 || audio_vocab <= 0 || codebooks <= 0 || hidden <= 0) {
        return;
    }

    const size_t text_rows = static_cast<size_t>(text_vocab);
    const size_t audio_rows = static_cast<size_t>(codebooks) * static_cast<size_t>(audio_vocab);
    const size_t stride = static_cast<size_t>(hidden_pad_);

    text_q_ = static_cast<int8_t*>(alloc_aligned(64, text_rows * stride));
    text_scales_ = static_cast<float*>(alloc_aligned(64, text_rows * sizeof(float)));
    audio_q_ = static_cast<int8_t*>(alloc_aligned(64, audio_rows * stride));
    audio_scales_ = static_cast<float*>(alloc_aligned(64, audio_rows * sizeof(float)));

    if (!text_q_ || !text_scales_ || !audio_q_ || !audio_scales_) {
        std::free(text_q_); text_q_ = nullptr;
        std::free(text_scales_); text_scales_ = nullptr;
        std::free(audio_q_); audio_q_ = nullptr;
        std::free(audio_scales_); audio_scales_ = nullptr;
        return;
    }

    for (size_t r = 0; r < text_rows; ++r) {
        text_scales_[r] = quantize_row_int8(
            text_emb + r * static_cast<size_t>(hidden),
            hidden,
            text_q_ + r * stride,
            hidden_pad_
        );
    }
    std::vector<int8_t> tmp_rows(4 * stride);
    for (int ch = 0; ch < codebooks; ++ch) {
        const size_t head_base = static_cast<size_t>(ch) * static_cast<size_t>(audio_vocab);
        int r = 0;
        for (; r + 4 <= audio_vocab; r += 4) {
            for (int lane = 0; lane < 4; ++lane) {
                const size_t gr = head_base + static_cast<size_t>(r + lane);
                audio_scales_[gr] = quantize_row_int8(
                    audio_emb + gr * static_cast<size_t>(hidden),
                    hidden,
                    tmp_rows.data() + static_cast<size_t>(lane) * stride,
                    hidden_pad_
                );
            }
            int8_t* dst = audio_q_ + (head_base + static_cast<size_t>(r)) * stride;
            for (int j = 0; j < hidden_pad_; j += 16) {
                int8_t* blk = dst + static_cast<size_t>(j) * 4;
                for (int lane = 0; lane < 4; ++lane) {
                    std::memcpy(blk + lane * 16, tmp_rows.data() + static_cast<size_t>(lane) * stride + j, 16);
                }
            }
        }
        for (; r < audio_vocab; ++r) {
            const size_t gr = head_base + static_cast<size_t>(r);
            audio_scales_[gr] = quantize_row_int8(
                audio_emb + gr * static_cast<size_t>(hidden),
                hidden,
                audio_q_ + gr * stride,
                hidden_pad_
            );
        }
    }

    valid_ = true;
}

NativeHeadBank::~NativeHeadBank() {
    std::free(text_q_);
    std::free(text_scales_);
    std::free(audio_q_);
    std::free(audio_scales_);
}

float NativeHeadBank::quantize_hidden(const float* hidden_vec, int8_t* qx) const {
    return quantize_row_int8(hidden_vec, hidden_, qx, hidden_pad_);
}

void NativeHeadBank::topk_audio_slice(
    int channel,
    const int8_t* qx,
    float x_scale,
    const int32_t* history,
    float penalty,
    int r0,
    int r1,
    int k_cap,
    int* cand_idx,
    float* cand_val,
    int& cand_count
) const {
    cand_count = 0;
    if (!valid_ || r0 >= r1 || channel < 0 || channel >= codebooks_) return;
    const size_t head_row_offset = static_cast<size_t>(channel) * static_cast<size_t>(audio_vocab_);
    const int8_t* weights = audio_q_ + head_row_offset * static_cast<size_t>(hidden_pad_);
    const float* scales = audio_scales_ + head_row_offset;
#if defined(__aarch64__)
    if (has_sdot_) {
        gemv_topk_sdot_range(weights, scales, r0, r1, hidden_pad_, qx, x_scale, history, penalty, k_cap, cand_idx, cand_val, cand_count);
        return;
    }
#endif
    gemv_topk_fallback_range(weights, scales, r0, r1, hidden_pad_, qx, x_scale, history, penalty, k_cap, cand_idx, cand_val, cand_count);
}

int NativeHeadBank::sample_merged_topk(
    const int* const* part_idx,
    const float* const* part_val,
    const int* part_cnt,
    int num_parts,
    double draw,
    float temp,
    int top_k,
    float top_p,
    float min_p
) const {
    const int k_cap = std::min(std::max(1, std::min(top_k, audio_vocab_)), 64);
    int cand_idx[64];
    float cand_val[64];
    int cand_count = 0;
    for (int p = 0; p < num_parts; ++p) {
        const int cnt = part_cnt[p];
        const int* idxs = part_idx[p];
        const float* vals = part_val[p];
        for (int i = 0; i < cnt; ++i) {
            insert_topk(idxs[i], vals[i], k_cap, cand_idx, cand_val, cand_count);
        }
    }
    if (cand_count <= 0) return 0;

    const double inv_temp = (temp > 1e-6f) ? (1.0 / static_cast<double>(temp)) : 1.0;
    const double max_scaled = static_cast<double>(cand_val[0]) * inv_temp;
    const double min_p_thresh = (min_p > 0.0f && min_p < 1.0f) ? static_cast<double>(min_p) : 0.0;
    double probs[64];
    double total = 0.0;
    int valid_count = cand_count;
    for (int i = 0; i < cand_count; ++i) {
        const double p = std::exp(static_cast<double>(cand_val[i]) * inv_temp - max_scaled);
        if (i > 0 && min_p_thresh > 0.0 && p < min_p_thresh) {
            valid_count = i;
            break;
        }
        probs[i] = p;
        total += p;
    }
    cand_count = valid_count;

    double cumulative = 0.0;
    int keep = 0;
    double kept_sum = 0.0;
    while (keep < cand_count && cumulative < static_cast<double>(top_p)) {
        cumulative += probs[keep] / total;
        kept_sum += probs[keep];
        ++keep;
    }
    if (keep <= 0) keep = 1;

    double target = draw * kept_sum;
    for (int i = 0; i < keep; ++i) {
        target -= probs[i];
        if (target <= 0.0) return cand_idx[i];
    }
    return cand_idx[keep - 1];
}

int NativeHeadBank::project_and_sample_audio(
    int channel,
    const float* hidden_vec,
    const int32_t* history,
    double draw,
    float penalty,
    float temp,
    int top_k,
    float top_p
) const {
    if (!valid_ || !hidden_vec || !history || channel < 0 || channel >= codebooks_) {
        return 0;
    }

    alignas(64) int8_t qx_stack[2048];
    std::vector<int8_t> qx_heap;
    int8_t* qx = qx_stack;
    if (hidden_pad_ > static_cast<int>(sizeof(qx_stack))) {
        qx_heap.resize(static_cast<size_t>(hidden_pad_));
        qx = qx_heap.data();
    }

    const float x_scale = quantize_row_int8(hidden_vec, hidden_, qx, hidden_pad_);
    const int k_cap = std::min(std::max(1, std::min(top_k, audio_vocab_)), 64);

    int part_idx_buf[8][64];
    float part_val_buf[8][64];
    int part_cnt[8] = {};
    int used_parts = 1;

    MeridianThreadPool::shared().run_persistent([&](int tid, int nthreads, SpinBarrier&) {
        if (tid == 0) used_parts = nthreads;
        int r0 = 0, r1 = 0;
        split_range(audio_vocab_, 16, tid, nthreads, r0, r1);
        topk_audio_slice(channel, qx, x_scale, history, penalty, r0, r1, k_cap, part_idx_buf[tid], part_val_buf[tid], part_cnt[tid]);
    });

    const int* p_idx[8];
    const float* p_val[8];
    for (int i = 0; i < used_parts; ++i) {
        p_idx[i] = part_idx_buf[i];
        p_val[i] = part_val_buf[i];
    }
    return sample_merged_topk(p_idx, p_val, part_cnt, used_parts, draw, temp, top_k, top_p);
}

bool NativeHeadBank::is_speech_end(
    const float* slot_vec,
    const float* text_emb_fp32,
    int speech_end_id
) const {
    if (!valid_ || !slot_vec || speech_end_id < 0 || speech_end_id >= text_vocab_) {
        return false;
    }

    alignas(64) int8_t qx_stack[2048];
    std::vector<int8_t> qx_heap;
    int8_t* qx = qx_stack;
    if (hidden_pad_ > static_cast<int>(sizeof(qx_stack))) {
        qx_heap.resize(static_cast<size_t>(hidden_pad_));
        qx = qx_heap.data();
    }

    const float x_scale = quantize_row_int8(slot_vec, hidden_, qx, hidden_pad_);
    const float end_fp32 = text_emb_fp32
        ? dot_fp32(text_emb_fp32 + static_cast<size_t>(speech_end_id) * static_cast<size_t>(hidden_), slot_vec, hidden_)
        : 0.0f;

#if defined(__aarch64__)
    if (has_sdot_) {
        return is_speech_end_sdot(text_q_, text_scales_, text_vocab_, hidden_, hidden_pad_, qx, x_scale, slot_vec, text_emb_fp32, speech_end_id, end_fp32);
    }
#endif
    return is_speech_end_fallback(text_q_, text_scales_, text_vocab_, hidden_, hidden_pad_, qx, x_scale, slot_vec, text_emb_fp32, speech_end_id, end_fp32);
}

}
