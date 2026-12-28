#include "vieneu_head_bank.h"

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
    float32x4_t vmax = vdupq_n_f32(0.0f);
    for (; j + 4 <= hidden; j += 4) {
        vmax = vmaxq_f32(vmax, vabsq_f32(vld1q_f32(src + j)));
    }
#if defined(__aarch64__)
    max_abs = vmaxvq_f32(vmax);
#else
    float tmp[4];
    vst1q_f32(tmp, vmax);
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
    while (slot > 0 && v > cand_val[slot - 1]) {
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
void gemv_topk_sdot(
    const int8_t* weights,
    const float* scales,
    int rows,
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
    int r = 0;
    const size_t stride = static_cast<size_t>(hidden_pad);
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
        float v0 = apply_penalty(static_cast<float>(vaddvq_s32(acc0)) * (scales[r + 0] * x_scale), history[r + 0], penalty);
        float v1 = apply_penalty(static_cast<float>(vaddvq_s32(acc1)) * (scales[r + 1] * x_scale), history[r + 1], penalty);
        float v2 = apply_penalty(static_cast<float>(vaddvq_s32(acc2)) * (scales[r + 2] * x_scale), history[r + 2], penalty);
        float v3 = apply_penalty(static_cast<float>(vaddvq_s32(acc3)) * (scales[r + 3] * x_scale), history[r + 3], penalty);
        insert_topk(r + 0, v0, k_cap, cand_idx, cand_val, cand_count);
        insert_topk(r + 1, v1, k_cap, cand_idx, cand_val, cand_count);
        insert_topk(r + 2, v2, k_cap, cand_idx, cand_val, cand_count);
        insert_topk(r + 3, v3, k_cap, cand_idx, cand_val, cand_count);
    }
    for (; r < rows; ++r) {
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
    const int8_t* we = weights + static_cast<size_t>(speech_end_id) * stride;
    int32x4_t acce = vdupq_n_s32(0);
    for (int j = 0; j < hidden_pad; j += 16) {
        acce = vdotq_s32(acce, vld1q_s8(we + j), vld1q_s8(qx + j));
    }
    const float end_approx = static_cast<float>(vaddvq_s32(acce)) * (scales[speech_end_id] * x_scale);
    const float margin = std::fabs(end_approx) * 0.03f + 0.15f;
    const float hi = end_approx + margin;
    const float lo = end_approx - margin;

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
        const float vals[4] = {
            static_cast<float>(vaddvq_s32(acc0)) * (scales[r + 0] * x_scale),
            static_cast<float>(vaddvq_s32(acc1)) * (scales[r + 1] * x_scale),
            static_cast<float>(vaddvq_s32(acc2)) * (scales[r + 2] * x_scale),
            static_cast<float>(vaddvq_s32(acc3)) * (scales[r + 3] * x_scale),
        };
        for (int k = 0; k < 4; ++k) {
            const int idx = r + k;
            if (idx == speech_end_id) continue;
            if (vals[k] > hi) return false;
            if (vals[k] > lo) {
                if (text_emb_fp32) {
                    const float exact = dot_fp32(text_emb_fp32 + static_cast<size_t>(idx) * static_cast<size_t>(hidden), slot_vec, hidden);
                    if (exact > end_fp32) return false;
                } else if (vals[k] > end_approx) {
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
        if (v > hi) return false;
        if (v > lo) {
            if (text_emb_fp32) {
                const float exact = dot_fp32(text_emb_fp32 + static_cast<size_t>(r) * static_cast<size_t>(hidden), slot_vec, hidden);
                if (exact > end_fp32) return false;
            } else if (v > end_approx) {
                return false;
            }
        }
    }
    return true;
}
#endif

int32_t dot_i8_fallback(const int8_t* w, const int8_t* qx, int hidden_pad) {
    int32_t sum = 0;
    int j = 0;
#ifdef VIENEU_HB_NEON
    int32x4_t acc = vdupq_n_s32(0);
    for (; j + 16 <= hidden_pad; j += 16) {
        int8x16_t vw = vld1q_s8(w + j);
        int8x16_t vx = vld1q_s8(qx + j);
        int16x8_t lo = vmull_s8(vget_low_s8(vw), vget_low_s8(vx));
        int16x8_t hi = vmull_s8(vget_high_s8(vw), vget_high_s8(vx));
        acc = vpadalq_s16(acc, lo);
        acc = vpadalq_s16(acc, hi);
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
    return sum;
}

void gemv_topk_fallback(
    const int8_t* weights,
    const float* scales,
    int rows,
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
    for (int r = 0; r < rows; ++r) {
        const int32_t d = dot_i8_fallback(weights + static_cast<size_t>(r) * stride, qx, hidden_pad);
        const float v = apply_penalty(static_cast<float>(d) * (scales[r] * x_scale), history[r], penalty);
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
    const float end_approx = static_cast<float>(dot_i8_fallback(
        weights + static_cast<size_t>(speech_end_id) * stride, qx, hidden_pad)) * (scales[speech_end_id] * x_scale);
    const float margin = std::fabs(end_approx) * 0.03f + 0.15f;
    const float hi = end_approx + margin;
    const float lo = end_approx - margin;

    for (int r = 0; r < rows; ++r) {
        if (r == speech_end_id) continue;
        const float v = static_cast<float>(dot_i8_fallback(
            weights + static_cast<size_t>(r) * stride, qx, hidden_pad)) * (scales[r] * x_scale);
        if (v > hi) return false;
        if (v > lo) {
            if (text_emb_fp32) {
                const float exact = dot_fp32(text_emb_fp32 + static_cast<size_t>(r) * static_cast<size_t>(hidden), slot_vec, hidden);
                if (exact > end_fp32) return false;
            } else if (v > end_approx) {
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
    if (!text_emb || !audio_emb || hidden <= 0 || text_vocab <= 0 || audio_vocab <= 0 || codebooks <= 0) {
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
    for (size_t r = 0; r < audio_rows; ++r) {
        audio_scales_[r] = quantize_row_int8(
            audio_emb + r * static_cast<size_t>(hidden),
            hidden,
            audio_q_ + r * stride,
            hidden_pad_
        );
    }

    valid_ = true;
}

NativeHeadBank::~NativeHeadBank() {
    std::free(text_q_);
    std::free(text_scales_);
    std::free(audio_q_);
    std::free(audio_scales_);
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
    const size_t head_row_offset = static_cast<size_t>(channel) * static_cast<size_t>(audio_vocab_);
    const int8_t* weights = audio_q_ + head_row_offset * static_cast<size_t>(hidden_pad_);
    const float* scales = audio_scales_ + head_row_offset;

    const int k = std::max(1, std::min(top_k, audio_vocab_));
    const int k_cap = std::min(k, 64);
    int cand_idx[64];
    float cand_val[64];
    int cand_count = 0;

#if defined(__aarch64__)
    if (has_sdot_) {
        gemv_topk_sdot(weights, scales, audio_vocab_, hidden_pad_, qx, x_scale, history, penalty, k_cap, cand_idx, cand_val, cand_count);
    } else {
        gemv_topk_fallback(weights, scales, audio_vocab_, hidden_pad_, qx, x_scale, history, penalty, k_cap, cand_idx, cand_val, cand_count);
    }
#else
    gemv_topk_fallback(weights, scales, audio_vocab_, hidden_pad_, qx, x_scale, history, penalty, k_cap, cand_idx, cand_val, cand_count);
#endif

    if (cand_count <= 0) return 0;

    const double inv_temp = (temp > 1e-6f) ? (1.0 / static_cast<double>(temp)) : 1.0;
    const double max_scaled = static_cast<double>(cand_val[0]) * inv_temp;
    double probs[64];
    double total = 0.0;
    for (int i = 0; i < cand_count; ++i) {
        probs[i] = std::exp(static_cast<double>(cand_val[i]) * inv_temp - max_scaled);
        total += probs[i];
    }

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
