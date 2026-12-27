#pragma once

#include <arm_neon.h>
#include <sys/auxv.h>
#include <asm/hwcap.h>
#include <pthread.h>

static inline float dl_scale(const block_q8_0 * b) {
    __fp16 value;
    memcpy(&value, &b->d, sizeof(value));
    return (float)value;
}

__attribute__((target("dotprod")))
static float dl_dot(const block_q8_0 * x, const block_q8_0 * y, int k) {
    float32x4_t sums[2] = { vdupq_n_f32(0), vdupq_n_f32(0) };
    for (int i = 0; i < k; ++i) {
        int32x4_t v = vdotq_s32(vdupq_n_s32(0), vld1q_s8(x[i].qs), vld1q_s8(y[i].qs));
        v = vdotq_s32(v, vld1q_s8(x[i].qs + 16), vld1q_s8(y[i].qs + 16));
        sums[i & 1] = vmlaq_n_f32(sums[i & 1], vcvtq_f32_s32(v), dl_scale(x+i) * dl_scale(y+i));
    }
    return vaddvq_f32(sums[0]) + vaddvq_f32(sums[1]);
}

static inline int8x16_t dl_pair(const int8_t * a, const int8_t * b) {
    return vcombine_s8(vld1_s8(a), vld1_s8(b));
}

__attribute__((target("i8mm")))
static float32x4_t dl_tile(const block_q8_0 * a, const block_q8_0 * b,
                          const block_q8_0 * x, const block_q8_0 * y, int k) {
    float32x4_t sums = vdupq_n_f32(0);
    for (int i = 0; i < k; ++i) {
        int32x4_t v = vdupq_n_s32(0);
        for (int j = 0; j < 32; j += 8) {
            v = vmmlaq_s32(v, dl_pair(a[i].qs+j, b[i].qs+j), dl_pair(x[i].qs+j, y[i].qs+j));
        }
        const float sa = dl_scale(a+i), sb = dl_scale(b+i);
        const float sx = dl_scale(x+i), sy = dl_scale(y+i);
        float32x4_t scales = {sa*sx, sa*sy, sb*sx, sb*sy};
        sums = vmlaq_f32(sums, vcvtq_f32_s32(v), scales);
    }
    return sums;
}

static int dl_mode;
static pthread_once_t dl_init = PTHREAD_ONCE_INIT;

static void dl_probe(void) {
    if (!(getauxval(AT_HWCAP) & HWCAP_ASIMDDP)) return;
    block_q8_0 data[8];
    for (int i = 0; i < 8; ++i) {
        data[i].d = 0x3800 + i * 128;
        for (int j = 0; j < 32; ++j) data[i].qs[j] = (int8_t)((i*67+j*31)%253-126);
    }
    float expected[4];
    for (int i = 0; i < 4; ++i) {
        const block_q8_0 * a = data + (i / 2) * 2;
        const block_q8_0 * b = data + 4 + (i % 2) * 2;
        expected[i] = 0;
        for (int k = 0; k < 2; ++k) {
            int dot = 0;
            for (int j = 0; j < 32; ++j) dot += a[k].qs[j] * b[k].qs[j];
            expected[i] += dot * (dl_scale(a+k)*dl_scale(b+k));
        }
        if (fabsf(dl_dot(a,b,2) - expected[i]) > 0.03125f) return;
    }
    dl_mode = 1;
#if defined(HWCAP2_I8MM)
    if (!(getauxval(AT_HWCAP2) & HWCAP2_I8MM)) return;
    float actual[4];
    vst1q_f32(actual, dl_tile(data, data+2, data+4, data+6, 2));
    for (int i = 0; i < 4; ++i) if (fabsf(actual[i] - expected[i]) > 0.03125f) return;
    dl_mode = 2;
#endif
}

int donglao_arm_mode(void);
int donglao_arm_mode(void) {
    pthread_once(&dl_init, dl_probe);
    return dl_mode;
}

static bool dl_matmul(const struct ggml_compute_params * params, struct ggml_tensor * dst, int mode) {
    const struct ggml_tensor * w = dst->src[0], * x = dst->src[1];
    if (params->use_ref || w->type != GGML_TYPE_Q8_0 || x->type != GGML_TYPE_F32 ||
        dst->type != GGML_TYPE_F32 || !ggml_is_matrix(w) || !ggml_is_matrix(x) ||
        !ggml_is_contiguous(w) || !ggml_is_contiguous(dst) ||
        w->ne[0] % 64 || w->ne[1] % 2 || w->ne[0] > 8192) return false;
    if (mode < 1 || mode > donglao_arm_mode()) return false;
    const int k = (int)(w->ne[0] / QK8_0);
    const int64_t m = w->ne[1], n = x->ne[1];
    const block_q8_0 * weights = w->data, * input = params->wdata;
    float * output = dst->data;
    const int64_t start = (m / 2 * params->ith / params->nth) * 2;
    const int64_t end = (m / 2 * (params->ith + 1) / params->nth) * 2;
    for (int64_t r = start; r < end; r += 2) {
        const block_q8_0 * a = weights + r*k;
        int64_t col = 0;
        if (mode == 2 && n >= 2) {
            for (; col+1 < n; col += 2) {
                const block_q8_0 * b = input + col*k;
                float32x4_t v = dl_tile(a, a+k, b, b+k, k);
                float * out = output + col*m + r;
                vst1_f32(out, vuzp1_f32(vget_low_f32(v), vget_high_f32(v)));
                vst1_f32(out+m, vuzp2_f32(vget_low_f32(v), vget_high_f32(v)));
            }
        }
        for (; col < n; ++col) {
            const block_q8_0 * b = input + col*k;
            output[col*m+r] = dl_dot(a, b, k);
            output[col*m+r+1] = dl_dot(a+k, b, k);
        }
    }
    return true;
}
