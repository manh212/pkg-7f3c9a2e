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

static inline int8x16_t dl_lanes(const int8_t * p) {
#if defined(__ARM_FEATURE_DOTPROD)
    return vld1q_s8(p);
#else
    const uint8x16_t order = {0,1,8,9,2,3,10,11,4,5,12,13,6,7,14,15};
    return vqtbl1q_s8(vld1q_s8(p), order);
#endif
}

__attribute__((target("dotprod")))
static float dl_dot(const block_q8_0 * x, const block_q8_0 * y, int k) {
    float32x4_t sums[2] = { vdupq_n_f32(0), vdupq_n_f32(0) };
    for (int i = 0; i < k; ++i) {
        int32x4_t v = vdotq_s32(vdupq_n_s32(0), dl_lanes(x[i].qs), dl_lanes(y[i].qs));
        v = vdotq_s32(v, dl_lanes(x[i].qs + 16), dl_lanes(y[i].qs + 16));
        sums[i & 1] = vmlaq_n_f32(sums[i & 1], vcvtq_f32_s32(v), dl_scale(x+i) * dl_scale(y+i));
    }
    return vaddvq_f32(sums[0]) + vaddvq_f32(sums[1]);
}

static inline int8x16x2_t dl_groups(const int8_t * p) {
    int8x16x2_t data = {{vld1q_s8(p), vld1q_s8(p + 16)}};
#if defined(__ARM_FEATURE_DOTPROD)
    const uint8x16_t order = {0,1,2,3,16,17,18,19,4,5,6,7,20,21,22,23};
    const uint8_t delta = 8;
#else
    const uint8x16_t order = {0,1,8,9,16,17,24,25,2,3,10,11,18,19,26,27};
    const uint8_t delta = 4;
#endif
    int8x16x2_t groups = {{vqtbl2q_s8(data, order), vqtbl2q_s8(data, vaddq_u8(order, vdupq_n_u8(delta)))}};
    return groups;
}

static inline int8x16_t dl_low(int8x16_t x, int8x16_t y) {
    return vcombine_s8(vget_low_s8(x), vget_low_s8(y));
}

static inline int8x16_t dl_high(int8x16_t x, int8x16_t y) {
    return vcombine_s8(vget_high_s8(x), vget_high_s8(y));
}

static inline float32x4_t dl_sum(const float32x4_t * lanes) {
    return vaddq_f32(vaddq_f32(lanes[0], lanes[1]), vaddq_f32(lanes[2], lanes[3]));
}

__attribute__((target("i8mm")))
static float32x4_t dl_tile(const block_q8_0 * a, const block_q8_0 * b,
                          const block_q8_0 * x, const block_q8_0 * y, int k) {
    float32x4_t sums[2][4] = {0};
    for (int i = 0; i < k; ++i) {
        int8x16x2_t wa = dl_groups(a[i].qs), wb = dl_groups(b[i].qs);
        int8x16x2_t ix = dl_groups(x[i].qs), iy = dl_groups(y[i].qs);
        const float sa = dl_scale(a+i), sb = dl_scale(b+i);
        const float sx = dl_scale(x+i), sy = dl_scale(y+i);
        float32x4_t scales = {sa*sx, sa*sy, sb*sx, sb*sy};
        for (int j = 0; j < 2; ++j) {
            int32x4_t lo = vmmlaq_s32(vdupq_n_s32(0), dl_low(wa.val[j], wb.val[j]), dl_low(ix.val[j], iy.val[j]));
            int32x4_t hi = vmmlaq_s32(vdupq_n_s32(0), dl_high(wa.val[j], wb.val[j]), dl_high(ix.val[j], iy.val[j]));
            float32x4_t * pair = sums[i & 1] + 2*j;
            pair[0] = vmlaq_f32(pair[0], vcvtq_f32_s32(lo), scales);
            pair[1] = vmlaq_f32(pair[1], vcvtq_f32_s32(hi), scales);
        }
    }
    return vaddq_f32(dl_sum(sums[0]), dl_sum(sums[1]));
}

typedef struct {
    int8x16_t lanes[4];
    float32x4_t scale;
} dl_pair;

static inline dl_pair dl_pack(const block_q8_0 * a, const block_q8_0 * b, bool weight) {
    const int8x16x2_t x = dl_groups(a->qs), y = dl_groups(b->qs);
    const float sa = dl_scale(a), sb = dl_scale(b);
    dl_pair pair;
    for (int j = 0; j < 2; ++j) {
        pair.lanes[2*j] = dl_low(x.val[j], y.val[j]);
        pair.lanes[2*j+1] = dl_high(x.val[j], y.val[j]);
    }
    pair.scale = weight ? (float32x4_t){sa,sa,sb,sb} : (float32x4_t){sa,sb,sa,sb};
    return pair;
}

static inline void dl_store(float * out, int64_t stride, float32x4_t v) {
    vst1_f32(out, vuzp1_f32(vget_low_f32(v), vget_high_f32(v)));
    vst1_f32(out+stride, vuzp2_f32(vget_low_f32(v), vget_high_f32(v)));
}

__attribute__((target("i8mm")))
static void dl_tile_2x4(const dl_pair * w, const dl_pair * x, int k, float * out, int64_t stride) {
    float32x4_t first[2][4] = {0}, second[2][4] = {0};
    for (int i = 0; i < k; i += 2) {
        for (int p = 0; p < 2; ++p) {
            const dl_pair * a = w+i+p, * b = x+i+p, * c = b+k;
            const float32x4_t ab = vmulq_f32(a->scale, b->scale);
            const float32x4_t ac = vmulq_f32(a->scale, c->scale);
            for (int j = 0; j < 4; ++j) {
                const int32x4_t u = vmmlaq_s32(vdupq_n_s32(0), a->lanes[j], b->lanes[j]);
                const int32x4_t v = vmmlaq_s32(vdupq_n_s32(0), a->lanes[j], c->lanes[j]);
                first[p][j] = vmlaq_f32(first[p][j], vcvtq_f32_s32(u), ab);
                second[p][j] = vmlaq_f32(second[p][j], vcvtq_f32_s32(v), ac);
            }
        }
    }
    dl_store(out, stride, vaddq_f32(dl_sum(first[0]), dl_sum(first[1])));
    dl_store(out+2*stride, stride, vaddq_f32(dl_sum(second[0]), dl_sum(second[1])));
}

__attribute__((target("i8mm")))
static void dl_tile_4x4(const dl_pair * w, const dl_pair * x, int k, float * out, int64_t stride) {
    float32x4_t even[4];
    for (int p = 0; p < 2; ++p) {
        float32x4_t aa[4] = {0}, ab[4] = {0}, ba[4] = {0}, bb[4] = {0};
        for (int i = p; i < k; i += 2) {
            const dl_pair * a = w+i, * b = a+k, * c = x+i, * d = c+k;
            const float32x4_t ac = vmulq_f32(a->scale, c->scale);
            const float32x4_t ad = vmulq_f32(a->scale, d->scale);
            const float32x4_t bc = vmulq_f32(b->scale, c->scale);
            const float32x4_t bd = vmulq_f32(b->scale, d->scale);
            for (int j = 0; j < 4; ++j) {
                const int8x16_t u = a->lanes[j], v = b->lanes[j];
                const int8x16_t s = c->lanes[j], t = d->lanes[j];
                const int32x4_t zero = vdupq_n_s32(0);
                aa[j] = vmlaq_f32(aa[j], vcvtq_f32_s32(vmmlaq_s32(zero, u, s)), ac);
                ab[j] = vmlaq_f32(ab[j], vcvtq_f32_s32(vmmlaq_s32(zero, u, t)), ad);
                ba[j] = vmlaq_f32(ba[j], vcvtq_f32_s32(vmmlaq_s32(zero, v, s)), bc);
                bb[j] = vmlaq_f32(bb[j], vcvtq_f32_s32(vmmlaq_s32(zero, v, t)), bd);
            }
        }
        if (p == 0) {
            even[0] = dl_sum(aa);
            even[1] = dl_sum(ab);
            even[2] = dl_sum(ba);
            even[3] = dl_sum(bb);
        } else {
            dl_store(out, stride, vaddq_f32(even[0], dl_sum(aa)));
            dl_store(out+2*stride, stride, vaddq_f32(even[1], dl_sum(ab)));
            dl_store(out+2, stride, vaddq_f32(even[2], dl_sum(ba)));
            dl_store(out+2*stride+2, stride, vaddq_f32(even[3], dl_sum(bb)));
        }
    }
}

__attribute__((target("i8mm")))
static float32x4_t dl_packed_tail(const dl_pair * w, const dl_pair * x, int k) {
    float32x4_t sums[2][4] = {0};
    for (int i = 0; i < k; ++i) {
        const float32x4_t scale = vmulq_f32(w[i].scale, x[i].scale);
        for (int j = 0; j < 4; ++j) {
            int32x4_t dot = vmmlaq_s32(vdupq_n_s32(0), w[i].lanes[j], x[i].lanes[j]);
            sums[i & 1][j] = vmlaq_f32(sums[i & 1][j], vcvtq_f32_s32(dot), scale);
        }
    }
    return vaddq_f32(dl_sum(sums[0]), dl_sum(sums[1]));
}

static void dl_wide_rows(const block_q8_0 * a, const dl_pair * input, int k, int rows,
                         int64_t m, int64_t n, float * out) {
    dl_pair weights[2 * (4096 / QK8_0)];
    for (int r = 0; r < rows; r += 2) {
        const block_q8_0 * row = a + r*k;
        for (int i = 0; i < k; ++i) weights[r/2*k+i] = dl_pack(row+i, row+i+k, true);
    }
    int64_t col = 0;
    for (; col+3 < n; col += 4) {
        const dl_pair * x = input + col/2*k;
        if (rows == 4) dl_tile_4x4(weights, x, k, out+col*m, m);
        else dl_tile_2x4(weights, x, k, out+col*m, m);
    }
    for (; col < n; col += 2) {
        for (int r = 0; r < rows; r += 2) {
            float32x4_t v = dl_packed_tail(weights+r/2*k, input+col/2*k, k);
            if (col+1 < n) dl_store(out+col*m+r, m, v);
            else vst1_f32(out+col*m+r, vuzp1_f32(vget_low_f32(v), vget_high_f32(v)));
        }
    }
}

static size_t dl_packed_size(const struct ggml_tensor * dst) {
    const struct ggml_tensor * w = dst->src[0], * x = dst->src[1];
    if (w->type != GGML_TYPE_Q8_0 || x->type != GGML_TYPE_F32 || dst->type != GGML_TYPE_F32 ||
        !ggml_is_matrix(w) || !ggml_is_matrix(x) || !ggml_is_contiguous(w) || !ggml_is_contiguous(dst) ||
        w->ne[0] % 64 || w->ne[1] % 2 || w->ne[0] > 4096 || x->ne[1] < 4 || x->ne[1] > 512) return 0;
    return (size_t)((x->ne[1] + 1) / 2) * (w->ne[0] / QK8_0) * sizeof(dl_pair);
}

static dl_pair * dl_inputs(const struct ggml_compute_params * params, const struct ggml_tensor * dst) {
    const size_t bytes = dl_packed_size(dst);
    if (!bytes || params->use_ref) return NULL;
    const struct ggml_tensor * x = dst->src[1];
    const size_t offset = ((size_t)x->ne[1] * (x->ne[0] / QK8_0) * sizeof(block_q8_0) + 63) & ~(size_t)63;
    if (offset + bytes > params->wsize) return NULL;
    return (dl_pair *)((char *)params->wdata + offset);
}

static void dl_pack_inputs(const struct ggml_compute_params * params, const struct ggml_tensor * dst) {
    dl_pair * packed = dl_inputs(params, dst);
    if (!packed) return;
    const int k = (int)(dst->src[0]->ne[0] / QK8_0);
    const int first = params->ith * k / params->nth;
    const int last = (params->ith + 1) * k / params->nth;
    const block_q8_0 * input = params->wdata;
    const int n = (int)dst->src[1]->ne[1];
    for (int col = 0; col < n; col += 2) {
        for (int i = first; i < last; ++i) {
            const block_q8_0 * a = input + col*k + i;
            packed[col/2*k + i] = dl_pack(a, col+1 < n ? a+k : a, false);
        }
    }
}

static void dl_packed_row(const block_q8_0 * a, const dl_pair * input, int k,
                          int64_t m, int64_t n, float * out) {
    dl_pair weights[4096 / QK8_0];
    for (int i = 0; i < k; ++i) weights[i] = dl_pack(a+i, a+i+k, true);
    for (int64_t col = 0; col+3 < n; col += 4) {
        dl_tile_2x4(weights, input+col/2*k, k, out+col*m, m);
    }
}

static bool dl_check_packed(void) {
    block_q8_0 data[24];
    for (int i = 0; i < 24; ++i) {
        data[i].d = 0x2800 + i * 71;
        for (int j = 0; j < 32; ++j) data[i].qs[j] = (int8_t)((i*29+j*43)%251-125);
    }
    dl_pair inputs[8];
    float actual[8], expected[8];
    for (int col = 0; col < 4; col += 2) {
        const block_q8_0 * b = data + 8 + col*4;
        for (int i = 0; i < 4; ++i) inputs[col*2+i] = dl_pack(b+i, b+i+4, false);
        dl_store(expected+2*col, 2, dl_tile(data, data+4, b, b+4, 4));
    }
    dl_packed_row(data, inputs, 4, 2, 4, actual);
    return memcmp(actual, expected, sizeof(actual)) == 0;
}

static bool dl_check_wide(void) {
    block_q8_0 data[72];
    for (int i = 0; i < 72; ++i) {
        data[i].d = 0x2100 + i * 37;
        for (int j = 0; j < 32; ++j) data[i].qs[j] = (int8_t)((i*19+j*47)%251-125);
    }
    dl_pair inputs[24];
    float actual[28], expected[28];
    for (int col = 0; col < 7; col += 2) {
        const block_q8_0 * x = data + 24 + col*6;
        for (int i = 0; i < 6; ++i) inputs[col*3+i] = dl_pack(x+i, col == 6 ? x+i : x+i+6, false);
        for (int r = 0; r < 4; r += 2) {
            const block_q8_0 * w = data + r*6;
            if (col == 6) {
                expected[col*4+r] = dl_dot(w, x, 6);
                expected[col*4+r+1] = dl_dot(w+6, x, 6);
            } else dl_store(expected+col*4+r, 4, dl_tile(w, w+6, x, x+6, 6));
        }
    }
    dl_wide_rows(data, inputs, 6, 4, 4, 7, actual);
    return memcmp(actual, expected, sizeof(actual)) == 0;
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
    if (!dl_check_packed()) return;
    dl_mode = dl_check_wide() ? 4 : 3;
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
    const dl_pair * packed = mode >= 3 ? dl_inputs(params, dst) : NULL;
    if (packed && mode == 4) {
        for (int64_t r = start; r < end; r += 4) {
            dl_wide_rows(weights+r*k, packed, k, r+4 <= end ? 4 : 2, m, n, output+r);
        }
        return true;
    }
    for (int64_t r = start; r < end; r += 2) {
        const block_q8_0 * a = weights + r*k;
        int64_t col = 0;
        if (packed) {
            dl_packed_row(a, packed, k, m, n, output+r);
            col = n / 4 * 4;
        }
        if (mode >= 2) {
            for (; col+1 < n; col += 2) {
                const block_q8_0 * b = input + col*k;
                float32x4_t v = dl_tile(a, a+k, b, b+k, k);
                dl_store(output + col*m + r, m, v);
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
