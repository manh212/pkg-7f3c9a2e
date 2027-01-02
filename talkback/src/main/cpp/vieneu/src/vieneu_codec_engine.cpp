#include "vieneu_codec_engine.h"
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
#define VIENEU_CODEC_NEON 1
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

constexpr int32_t kMaxQuantizers = 16;
constexpr int32_t kCodebookSize = 1024;
constexpr int32_t kCodeDim = 8;
constexpr int32_t kRvqHidden = 512;
constexpr int32_t kRvqOut = 768;
constexpr int32_t kModelDim = 256;
constexpr int32_t kNumHeads = 4;
constexpr int32_t kHeadDim = 64;
constexpr int32_t kFfnDim = 1024;
constexpr float kAttnScale = 0.125f;
constexpr float kLayerNormEps = 1e-5f;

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
    const unsigned long hwcap = getauxval(AT_HWCAP);
    constexpr unsigned long kFp16Mask = (1UL << 9) | (1UL << 10);
    return (hwcap & kFp16Mask) == kFp16Mask;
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
    std::vector<int32_t> idata;
    const uint8_t* raw_ptr = nullptr;
    size_t raw_len = 0;
    bool external = false;
    std::string ext_location;
    size_t ext_offset = 0;
    size_t ext_length = 0;
};

struct ParsedNode {
    std::string name;
    std::string op_type;
    std::vector<std::string> inputs;
};

bool parse_kv(const uint8_t* buf, size_t start, size_t end, std::string& key, std::string& val) {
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

bool parse_tensor(const uint8_t* buf, size_t start, size_t end, ParsedTensor& t) {
    size_t pos = start;
    while (pos < end) {
        uint64_t tag = 0;
        if (!read_varint(buf, end, pos, tag)) return false;
        uint32_t fn = static_cast<uint32_t>(tag >> 3);
        uint32_t wt = static_cast<uint32_t>(tag & 7u);
        if (fn == 1 && wt == 0) {
            uint64_t d = 0;
            if (!read_varint(buf, end, pos, d)) return false;
            t.dims.push_back(static_cast<int64_t>(d));
        } else if (fn == 1 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            size_t sub_end = pos + static_cast<size_t>(ln);
            while (pos < sub_end) {
                uint64_t d = 0;
                if (!read_varint(buf, sub_end, pos, d)) return false;
                t.dims.push_back(static_cast<int64_t>(d));
            }
        } else if (fn == 2 && wt == 0) {
            uint64_t dt = 0;
            if (!read_varint(buf, end, pos, dt)) return false;
            t.dtype = static_cast<int32_t>(dt);
        } else if (fn == 4 && wt == 5) {
            if (pos + 4 > end) return false;
            float f = 0.0f;
            std::memcpy(&f, buf + pos, 4);
            pos += 4;
            t.fdata.push_back(f);
        } else if (fn == 4 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            size_t cnt = static_cast<size_t>(ln) / 4;
            size_t base = t.fdata.size();
            t.fdata.resize(base + cnt);
            std::memcpy(t.fdata.data() + base, buf + pos, cnt * 4);
            pos += static_cast<size_t>(ln);
        } else if (fn == 5 && wt == 0) {
            uint64_t v = 0;
            if (!read_varint(buf, end, pos, v)) return false;
            t.idata.push_back(static_cast<int32_t>(v));
        } else if (fn == 5 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            size_t sub_end = pos + static_cast<size_t>(ln);
            while (pos < sub_end) {
                uint64_t v = 0;
                if (!read_varint(buf, sub_end, pos, v)) return false;
                t.idata.push_back(static_cast<int32_t>(v));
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
            if (!parse_kv(buf, pos, pos + static_cast<size_t>(ln), k, v)) return false;
            if (k == "location") t.ext_location = std::move(v);
            else if (k == "offset") t.ext_offset = static_cast<size_t>(std::stoull(v));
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

bool parse_node(const uint8_t* buf, size_t start, size_t end, ParsedNode& n) {
    size_t pos = start;
    while (pos < end) {
        uint64_t tag = 0;
        if (!read_varint(buf, end, pos, tag)) return false;
        uint32_t fn = static_cast<uint32_t>(tag >> 3);
        uint32_t wt = static_cast<uint32_t>(tag & 7u);
        if (fn == 1 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            n.inputs.emplace_back(reinterpret_cast<const char*>(buf + pos), static_cast<size_t>(ln));
            pos += static_cast<size_t>(ln);
        } else if (fn == 3 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            n.name.assign(reinterpret_cast<const char*>(buf + pos), static_cast<size_t>(ln));
            pos += static_cast<size_t>(ln);
        } else if (fn == 4 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            n.op_type.assign(reinterpret_cast<const char*>(buf + pos), static_cast<size_t>(ln));
            pos += static_cast<size_t>(ln);
        } else {
            if (!skip_field(buf, end, pos, wt)) return false;
        }
    }
    return true;
}

bool parse_graph(
    const uint8_t* buf,
    size_t start,
    size_t end,
    std::unordered_map<std::string, ParsedTensor>& tensors,
    std::unordered_map<std::string, ParsedNode>& nodes) {
    size_t pos = start;
    while (pos < end) {
        uint64_t tag = 0;
        if (!read_varint(buf, end, pos, tag)) return false;
        uint32_t fn = static_cast<uint32_t>(tag >> 3);
        uint32_t wt = static_cast<uint32_t>(tag & 7u);
        if (fn == 1 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            ParsedNode n;
            if (!parse_node(buf, pos, pos + static_cast<size_t>(ln), n)) return false;
            if (n.op_type == "Conv" || n.op_type == "MatMul" || n.op_type == "MatMulInteger") {
                nodes.emplace(n.name, std::move(n));
            }
            pos += static_cast<size_t>(ln);
        } else if (fn == 5 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, end, pos, ln) || pos + ln > end) return false;
            ParsedTensor t;
            if (!parse_tensor(buf, pos, pos + static_cast<size_t>(ln), t)) return false;
            if (!t.name.empty()) {
                tensors.emplace(t.name, std::move(t));
            }
            pos += static_cast<size_t>(ln);
        } else {
            if (!skip_field(buf, end, pos, wt)) return false;
        }
    }
    return true;
}

bool parse_onnx_model(
    const uint8_t* buf,
    size_t len,
    std::unordered_map<std::string, ParsedTensor>& tensors,
    std::unordered_map<std::string, ParsedNode>& nodes) {
    size_t pos = 0;
    while (pos < len) {
        uint64_t tag = 0;
        if (!read_varint(buf, len, pos, tag)) return false;
        uint32_t fn = static_cast<uint32_t>(tag >> 3);
        uint32_t wt = static_cast<uint32_t>(tag & 7u);
        if (fn == 7 && wt == 2) {
            uint64_t ln = 0;
            if (!read_varint(buf, len, pos, ln) || pos + ln > len) return false;
            if (!parse_graph(buf, pos, pos + static_cast<size_t>(ln), tensors, nodes)) return false;
            pos += static_cast<size_t>(ln);
        } else {
            if (!skip_field(buf, len, pos, wt)) return false;
        }
    }
    return !tensors.empty();
}

bool extract_fp32(const ParsedTensor& t, std::vector<float>& out, size_t expected) {
    if (t.dtype != 1) return false;
    if (!t.fdata.empty()) {
        if (t.fdata.size() != expected) return false;
        out = t.fdata;
        return true;
    }
    if (t.raw_ptr && t.raw_len == expected * sizeof(float)) {
        out.resize(expected);
        std::memcpy(out.data(), t.raw_ptr, expected * sizeof(float));
        return true;
    }
    return false;
}

bool extract_int_as_fp32(const ParsedTensor& t, std::vector<float>& out, size_t expected) {
    if (!t.idata.empty()) {
        if (t.idata.size() != expected) return false;
        out.resize(expected);
        for (size_t i = 0; i < expected; ++i) {
            if (t.dtype == 3) out[i] = static_cast<float>(static_cast<int8_t>(t.idata[i]));
            else out[i] = static_cast<float>(static_cast<uint8_t>(t.idata[i]));
        }
        return true;
    }
    if (!t.raw_ptr || t.raw_len != expected) return false;
    out.resize(expected);
    if (t.dtype == 3) {
        const int8_t* p = reinterpret_cast<const int8_t*>(t.raw_ptr);
        for (size_t i = 0; i < expected; ++i) out[i] = static_cast<float>(p[i]);
        return true;
    }
    if (t.dtype == 2) {
        const uint8_t* p = t.raw_ptr;
        for (size_t i = 0; i < expected; ++i) out[i] = static_cast<float>(p[i]);
        return true;
    }
    return false;
}

inline float fast_expf(float x) {
    if (x < -88.0f) return 0.0f;
    if (x > 88.0f) x = 88.0f;
    constexpr float kLog2e = 1.44269504088896341f;
    constexpr float kLn2Hi = 0.693359375f;
    constexpr float kLn2Lo = -2.12194440e-4f;
    float fx = std::floor(x * kLog2e + 0.5f);
    float r = (x - fx * kLn2Hi) - fx * kLn2Lo;
    float r2 = r * r;
    float p = 1.9875691500e-4f;
    p = p * r + 1.3981999507e-3f;
    p = p * r + 8.3334519073e-3f;
    p = p * r + 4.1665795894e-2f;
    p = p * r + 1.6666665459e-1f;
    p = p * r + 5.0000001201e-1f;
    float y = p * r2 + r + 1.0f;
    int32_t emm0 = static_cast<int32_t>(fx) + 127;
    uint32_t pow2n = static_cast<uint32_t>(emm0) << 23;
    float scale = 0.0f;
    std::memcpy(&scale, &pow2n, sizeof(float));
    return y * scale;
}

#if defined(VIENEU_CODEC_NEON)
inline float32x4_t fast_expq_f32(float32x4_t x) {
    const float32x4_t vmin = vdupq_n_f32(-88.0f);
    const float32x4_t vmax = vdupq_n_f32(88.0f);
    x = vmaxq_f32(vmin, vminq_f32(vmax, x));
    const float32x4_t log2e = vdupq_n_f32(1.44269504088896341f);
    const float32x4_t ln2hi = vdupq_n_f32(0.693359375f);
    const float32x4_t ln2lo = vdupq_n_f32(-2.12194440e-4f);
    float32x4_t fx = vrndmq_f32(vfmaq_f32(vdupq_n_f32(0.5f), x, log2e));
    float32x4_t r = vfmsq_f32(vfmsq_f32(x, fx, ln2hi), fx, ln2lo);
    float32x4_t r2 = vmulq_f32(r, r);
    float32x4_t p = vdupq_n_f32(1.9875691500e-4f);
    p = vfmaq_f32(vdupq_n_f32(1.3981999507e-3f), p, r);
    p = vfmaq_f32(vdupq_n_f32(8.3334519073e-3f), p, r);
    p = vfmaq_f32(vdupq_n_f32(4.1665795894e-2f), p, r);
    p = vfmaq_f32(vdupq_n_f32(1.6666665459e-1f), p, r);
    p = vfmaq_f32(vdupq_n_f32(5.0000001201e-1f), p, r);
    float32x4_t y = vfmaq_f32(vaddq_f32(r, vdupq_n_f32(1.0f)), p, r2);
    int32x4_t emm0 = vaddq_s32(vcvtq_s32_f32(fx), vdupq_n_s32(127));
    float32x4_t pow2n = vreinterpretq_f32_s32(vshlq_n_s32(emm0, 23));
    return vmulq_f32(y, pow2n);
}
#endif

void gelu_slice(float* data, int32_t begin, int32_t end) {
    constexpr float kInvSqrt2 = 0.7071067811865475244f;
    constexpr float kP = 0.3275911f;
    constexpr float kA1 = 0.254829592f;
    constexpr float kA2 = -0.284496736f;
    constexpr float kA3 = 1.421413741f;
    constexpr float kA4 = -1.453152027f;
    constexpr float kA5 = 1.061405429f;
    int32_t i = begin;
#if defined(VIENEU_CODEC_NEON)
    const float32x4_t vinv = vdupq_n_f32(kInvSqrt2);
    const float32x4_t vp = vdupq_n_f32(kP);
    const float32x4_t v1 = vdupq_n_f32(1.0f);
    const float32x4_t vhalf = vdupq_n_f32(0.5f);
    const float32x4_t va1 = vdupq_n_f32(kA1);
    const float32x4_t va2 = vdupq_n_f32(kA2);
    const float32x4_t va3 = vdupq_n_f32(kA3);
    const float32x4_t va4 = vdupq_n_f32(kA4);
    const float32x4_t va5 = vdupq_n_f32(kA5);
    const uint32x4_t sign_mask = vdupq_n_u32(0x80000000u);
    for (; i + 4 <= end; i += 4) {
        float32x4_t x = vld1q_f32(data + i);
        float32x4_t z = vmulq_f32(x, vinv);
        float32x4_t az = vabsq_f32(z);
        float32x4_t t = vdivq_f32(v1, vfmaq_f32(v1, vp, az));
        float32x4_t poly = vfmaq_f32(va4, va5, t);
        poly = vfmaq_f32(va3, poly, t);
        poly = vfmaq_f32(va2, poly, t);
        poly = vfmaq_f32(va1, poly, t);
        float32x4_t e = fast_expq_f32(vnegq_f32(vmulq_f32(az, az)));
        float32x4_t erf_abs = vfmsq_f32(v1, vmulq_f32(poly, t), e);
        uint32x4_t sign = vandq_u32(vreinterpretq_u32_f32(z), sign_mask);
        float32x4_t erf_val = vreinterpretq_f32_u32(vorrq_u32(vreinterpretq_u32_f32(erf_abs), sign));
        float32x4_t out = vmulq_f32(vmulq_f32(vhalf, x), vaddq_f32(v1, erf_val));
        vst1q_f32(data + i, out);
    }
#endif
    for (; i < end; ++i) {
        float x = data[i];
        float z = x * kInvSqrt2;
        float az = std::fabs(z);
        float t = 1.0f / (1.0f + kP * az);
        float poly = ((((kA5 * t + kA4) * t + kA3) * t + kA2) * t + kA1) * t;
        float erf_abs = 1.0f - poly * fast_expf(-az * az);
        float erf_val = z >= 0.0f ? erf_abs : -erf_abs;
        data[i] = 0.5f * x * (1.0f + erf_val);
    }
}

void layer_norm_rows_slice(
    const float* x,
    const float* w,
    const float* b,
    float* out,
    int32_t r0,
    int32_t r1,
    int32_t dim) {
    const float inv_dim = 1.0f / static_cast<float>(dim);
    for (int32_t r = r0; r < r1; ++r) {
        const float* xr = x + static_cast<size_t>(r) * dim;
        float* yr = out + static_cast<size_t>(r) * dim;
        float sum = 0.0f;
        float sum2 = 0.0f;
        int32_t j = 0;
#if defined(VIENEU_CODEC_NEON)
        float32x4_t vs0 = vdupq_n_f32(0.0f);
        float32x4_t vs1 = vdupq_n_f32(0.0f);
        float32x4_t vq0 = vdupq_n_f32(0.0f);
        float32x4_t vq1 = vdupq_n_f32(0.0f);
        for (; j + 8 <= dim; j += 8) {
            float32x4_t a0 = vld1q_f32(xr + j);
            float32x4_t a1 = vld1q_f32(xr + j + 4);
            vs0 = vaddq_f32(vs0, a0);
            vs1 = vaddq_f32(vs1, a1);
            vq0 = vfmaq_f32(vq0, a0, a0);
            vq1 = vfmaq_f32(vq1, a1, a1);
        }
        sum = vaddvq_f32(vaddq_f32(vs0, vs1));
        sum2 = vaddvq_f32(vaddq_f32(vq0, vq1));
#endif
        for (; j < dim; ++j) {
            sum += xr[j];
            sum2 += xr[j] * xr[j];
        }
        float mean = sum * inv_dim;
        float var = std::max(0.0f, sum2 * inv_dim - mean * mean);
        float inv_std = 1.0f / std::sqrt(var + kLayerNormEps);
        j = 0;
#if defined(VIENEU_CODEC_NEON)
        float32x4_t vmean = vdupq_n_f32(mean);
        float32x4_t vinv = vdupq_n_f32(inv_std);
        for (; j + 4 <= dim; j += 4) {
            float32x4_t xv = vld1q_f32(xr + j);
            float32x4_t wv = vld1q_f32(w + j);
            float32x4_t bv = vld1q_f32(b + j);
            float32x4_t nv = vmulq_f32(vsubq_f32(xv, vmean), vinv);
            vst1q_f32(yr + j, vfmaq_f32(bv, nv, wv));
        }
#endif
        for (; j < dim; ++j) {
            yr[j] = (xr[j] - mean) * inv_std * w[j] + b[j];
        }
    }
}

void residual_scale_add_slice(float* dst, const float* src, const float* scale, int32_t r0, int32_t r1, int32_t dim) {
    for (int32_t r = r0; r < r1; ++r) {
        float* d = dst + static_cast<size_t>(r) * dim;
        const float* s = src + static_cast<size_t>(r) * dim;
        int32_t j = 0;
#if defined(VIENEU_CODEC_NEON)
        for (; j + 8 <= dim; j += 8) {
            float32x4_t d0 = vld1q_f32(d + j);
            float32x4_t d1 = vld1q_f32(d + j + 4);
            float32x4_t s0 = vld1q_f32(s + j);
            float32x4_t s1 = vld1q_f32(s + j + 4);
            float32x4_t g0 = vld1q_f32(scale + j);
            float32x4_t g1 = vld1q_f32(scale + j + 4);
            vst1q_f32(d + j, vfmaq_f32(d0, s0, g0));
            vst1q_f32(d + j + 4, vfmaq_f32(d1, s1, g1));
        }
#endif
        for (; j < dim; ++j) d[j] += s[j] * scale[j];
    }
}

void gemm_fp32_slice(
    const float* a,
    const float* w,
    float* out,
    int32_t m0,
    int32_t m1,
    int32_t n_dim,
    int32_t k_dim) {
    int32_t m = m0;
#if defined(VIENEU_CODEC_NEON)
    for (; m + 4 <= m1; m += 4) {
        const float* a0 = a + static_cast<size_t>(m + 0) * k_dim;
        const float* a1 = a + static_cast<size_t>(m + 1) * k_dim;
        const float* a2 = a + static_cast<size_t>(m + 2) * k_dim;
        const float* a3 = a + static_cast<size_t>(m + 3) * k_dim;
        float* y0 = out + static_cast<size_t>(m + 0) * n_dim;
        float* y1 = out + static_cast<size_t>(m + 1) * n_dim;
        float* y2 = out + static_cast<size_t>(m + 2) * n_dim;
        float* y3 = out + static_cast<size_t>(m + 3) * n_dim;
        int32_t n = 0;
        for (; n + 4 <= n_dim; n += 4) {
            const float* w0 = w + static_cast<size_t>(n + 0) * k_dim;
            const float* w1 = w + static_cast<size_t>(n + 1) * k_dim;
            const float* w2 = w + static_cast<size_t>(n + 2) * k_dim;
            const float* w3 = w + static_cast<size_t>(n + 3) * k_dim;
            float32x4_t c00 = vdupq_n_f32(0.0f), c01 = vdupq_n_f32(0.0f), c02 = vdupq_n_f32(0.0f), c03 = vdupq_n_f32(0.0f);
            float32x4_t c10 = vdupq_n_f32(0.0f), c11 = vdupq_n_f32(0.0f), c12 = vdupq_n_f32(0.0f), c13 = vdupq_n_f32(0.0f);
            float32x4_t c20 = vdupq_n_f32(0.0f), c21 = vdupq_n_f32(0.0f), c22 = vdupq_n_f32(0.0f), c23 = vdupq_n_f32(0.0f);
            float32x4_t c30 = vdupq_n_f32(0.0f), c31 = vdupq_n_f32(0.0f), c32 = vdupq_n_f32(0.0f), c33 = vdupq_n_f32(0.0f);
            int32_t k = 0;
            for (; k + 4 <= k_dim; k += 4) {
                float32x4_t va0 = vld1q_f32(a0 + k);
                float32x4_t va1 = vld1q_f32(a1 + k);
                float32x4_t va2 = vld1q_f32(a2 + k);
                float32x4_t va3 = vld1q_f32(a3 + k);
                float32x4_t vw0 = vld1q_f32(w0 + k);
                c00 = vfmaq_f32(c00, va0, vw0);
                c10 = vfmaq_f32(c10, va1, vw0);
                c20 = vfmaq_f32(c20, va2, vw0);
                c30 = vfmaq_f32(c30, va3, vw0);
                float32x4_t vw1 = vld1q_f32(w1 + k);
                c01 = vfmaq_f32(c01, va0, vw1);
                c11 = vfmaq_f32(c11, va1, vw1);
                c21 = vfmaq_f32(c21, va2, vw1);
                c31 = vfmaq_f32(c31, va3, vw1);
                float32x4_t vw2 = vld1q_f32(w2 + k);
                c02 = vfmaq_f32(c02, va0, vw2);
                c12 = vfmaq_f32(c12, va1, vw2);
                c22 = vfmaq_f32(c22, va2, vw2);
                c32 = vfmaq_f32(c32, va3, vw2);
                float32x4_t vw3 = vld1q_f32(w3 + k);
                c03 = vfmaq_f32(c03, va0, vw3);
                c13 = vfmaq_f32(c13, va1, vw3);
                c23 = vfmaq_f32(c23, va2, vw3);
                c33 = vfmaq_f32(c33, va3, vw3);
            }
            float s00 = vaddvq_f32(c00), s01 = vaddvq_f32(c01), s02 = vaddvq_f32(c02), s03 = vaddvq_f32(c03);
            float s10 = vaddvq_f32(c10), s11 = vaddvq_f32(c11), s12 = vaddvq_f32(c12), s13 = vaddvq_f32(c13);
            float s20 = vaddvq_f32(c20), s21 = vaddvq_f32(c21), s22 = vaddvq_f32(c22), s23 = vaddvq_f32(c23);
            float s30 = vaddvq_f32(c30), s31 = vaddvq_f32(c31), s32 = vaddvq_f32(c32), s33 = vaddvq_f32(c33);
            for (; k < k_dim; ++k) {
                s00 += a0[k] * w0[k]; s01 += a0[k] * w1[k]; s02 += a0[k] * w2[k]; s03 += a0[k] * w3[k];
                s10 += a1[k] * w0[k]; s11 += a1[k] * w1[k]; s12 += a1[k] * w2[k]; s13 += a1[k] * w3[k];
                s20 += a2[k] * w0[k]; s21 += a2[k] * w1[k]; s22 += a2[k] * w2[k]; s23 += a2[k] * w3[k];
                s30 += a3[k] * w0[k]; s31 += a3[k] * w1[k]; s32 += a3[k] * w2[k]; s33 += a3[k] * w3[k];
            }
            y0[n + 0] = s00; y0[n + 1] = s01; y0[n + 2] = s02; y0[n + 3] = s03;
            y1[n + 0] = s10; y1[n + 1] = s11; y1[n + 2] = s12; y1[n + 3] = s13;
            y2[n + 0] = s20; y2[n + 1] = s21; y2[n + 2] = s22; y2[n + 3] = s23;
            y3[n + 0] = s30; y3[n + 1] = s31; y3[n + 2] = s32; y3[n + 3] = s33;
        }
        for (; n < n_dim; ++n) {
            const float* wn = w + static_cast<size_t>(n) * k_dim;
            float s0 = 0.0f, s1 = 0.0f, s2 = 0.0f, s3 = 0.0f;
            for (int32_t k = 0; k < k_dim; ++k) {
                s0 += a0[k] * wn[k];
                s1 += a1[k] * wn[k];
                s2 += a2[k] * wn[k];
                s3 += a3[k] * wn[k];
            }
            y0[n] = s0; y1[n] = s1; y2[n] = s2; y3[n] = s3;
        }
    }
#endif
    for (; m < m1; ++m) {
        const float* am = a + static_cast<size_t>(m) * k_dim;
        float* ym = out + static_cast<size_t>(m) * n_dim;
        for (int32_t n = 0; n < n_dim; ++n) {
            const float* wn = w + static_cast<size_t>(n) * k_dim;
            float s = 0.0f;
            for (int32_t k = 0; k < k_dim; ++k) s += am[k] * wn[k];
            ym[n] = s;
        }
    }
}

void quantize_rows_sym_i8(
    const float* x,
    int8_t* qx,
    float* x_scales,
    int32_t m0,
    int32_t m1,
    int32_t k_dim) {
    for (int32_t m = m0; m < m1; ++m) {
        const float* xm = x + static_cast<size_t>(m) * k_dim;
        int8_t* qm = qx + static_cast<size_t>(m) * k_dim;
        float amax = 0.0f;
        int32_t k = 0;
#if defined(VIENEU_CODEC_NEON)
        float32x4_t vmax0 = vdupq_n_f32(0.0f);
        float32x4_t vmax1 = vdupq_n_f32(0.0f);
        for (; k + 8 <= k_dim; k += 8) {
            vmax0 = vmaxq_f32(vmax0, vabsq_f32(vld1q_f32(xm + k)));
            vmax1 = vmaxq_f32(vmax1, vabsq_f32(vld1q_f32(xm + k + 4)));
        }
        amax = vmaxvq_f32(vmaxq_f32(vmax0, vmax1));
#endif
        for (; k < k_dim; ++k) {
            float v = std::fabs(xm[k]);
            if (v > amax) amax = v;
        }
        float scale = amax > 0.0f ? (amax / 127.0f) : 1.0f;
        float inv = amax > 0.0f ? (127.0f / amax) : 0.0f;
        x_scales[m] = scale;
        k = 0;
#if defined(VIENEU_CODEC_NEON)
        float32x4_t vinv = vdupq_n_f32(inv);
        for (; k + 16 <= k_dim; k += 16) {
            int32x4_t q0 = vcvtnq_s32_f32(vmulq_f32(vld1q_f32(xm + k + 0), vinv));
            int32x4_t q1 = vcvtnq_s32_f32(vmulq_f32(vld1q_f32(xm + k + 4), vinv));
            int32x4_t q2 = vcvtnq_s32_f32(vmulq_f32(vld1q_f32(xm + k + 8), vinv));
            int32x4_t q3 = vcvtnq_s32_f32(vmulq_f32(vld1q_f32(xm + k + 12), vinv));
            int16x8_t s01 = vcombine_s16(vqmovn_s32(q0), vqmovn_s32(q1));
            int16x8_t s23 = vcombine_s16(vqmovn_s32(q2), vqmovn_s32(q3));
            vst1q_s8(qm + k, vcombine_s8(vqmovn_s16(s01), vqmovn_s16(s23)));
        }
        for (; k + 8 <= k_dim; k += 8) {
            int32x4_t q0 = vcvtnq_s32_f32(vmulq_f32(vld1q_f32(xm + k), vinv));
            int32x4_t q1 = vcvtnq_s32_f32(vmulq_f32(vld1q_f32(xm + k + 4), vinv));
            int16x8_t q16 = vcombine_s16(vqmovn_s32(q0), vqmovn_s32(q1));
            vst1_s8(qm + k, vqmovn_s16(q16));
        }
#endif
        for (; k < k_dim; ++k) {
            int32_t q = static_cast<int32_t>(std::lrintf(xm[k] * inv));
            if (q > 127) q = 127;
            if (q < -127) q = -127;
            qm[k] = static_cast<int8_t>(q);
        }
    }
}

#if defined(__aarch64__)
inline void pack_pair_k8_neon(const int8_t* r0, const int8_t* r1, int32_t k_tiles, int8_t* dst) {
    int32_t kt = 0;
    for (; kt + 2 <= k_tiles; kt += 2) {
        int64x2_t v0 = vreinterpretq_s64_s8(vld1q_s8(r0 + kt * 8));
        int64x2_t v1 = vreinterpretq_s64_s8(vld1q_s8(r1 + kt * 8));
        vst1q_s8(dst + kt * 16, vreinterpretq_s8_s64(vtrn1q_s64(v0, v1)));
        vst1q_s8(dst + (kt + 1) * 16, vreinterpretq_s8_s64(vtrn2q_s64(v0, v1)));
    }
    for (; kt < k_tiles; ++kt) {
        std::memcpy(dst + kt * 16 + 0, r0 + kt * 8, 8);
        std::memcpy(dst + kt * 16 + 8, r1 + kt * 8, 8);
    }
}

__attribute__((target("i8mm")))
inline void store_i8mm_pair4(
    float* y_lo,
    float* y_hi,
    float xs_lo,
    float xs_hi,
    int32x4_t c0,
    int32x4_t c1,
    float32x4_t wsc
) {
    int32x4_t v_lo = vcombine_s32(vget_low_s32(c0), vget_low_s32(c1));
    int32x4_t v_hi = vcombine_s32(vget_high_s32(c0), vget_high_s32(c1));
    vst1q_f32(y_lo, vmulq_f32(vcvtq_f32_s32(v_lo), vmulq_n_f32(wsc, xs_lo)));
    vst1q_f32(y_hi, vmulq_f32(vcvtq_f32_s32(v_hi), vmulq_n_f32(wsc, xs_hi)));
}

__attribute__((target("i8mm")))
void gemm_i8_i8mm_slice(
    const int8_t* qx,
    const float* x_scales,
    const int8_t* w_packed,
    const float* w_scales,
    float* out,
    int32_t m0,
    int32_t m1,
    int32_t n_dim,
    int32_t k_dim) {
    const int32_t k_tiles = k_dim / 8;
    const int32_t n_tiles = n_dim / 2;
    const size_t w_tile_stride = static_cast<size_t>(k_tiles) * 16;
    alignas(64) int8_t a_pack0[1024 * 2];
    alignas(64) int8_t a_pack1[1024 * 2];
    alignas(64) int8_t a_pack2[1024 * 2];
    alignas(64) int8_t a_pack3[1024 * 2];
    int32_t m = m0;
    for (; m + 8 <= m1; m += 8) {
        const int8_t* r0 = qx + static_cast<size_t>(m + 0) * k_dim;
        const int8_t* r1 = qx + static_cast<size_t>(m + 1) * k_dim;
        const int8_t* r2 = qx + static_cast<size_t>(m + 2) * k_dim;
        const int8_t* r3 = qx + static_cast<size_t>(m + 3) * k_dim;
        const int8_t* r4 = qx + static_cast<size_t>(m + 4) * k_dim;
        const int8_t* r5 = qx + static_cast<size_t>(m + 5) * k_dim;
        const int8_t* r6 = qx + static_cast<size_t>(m + 6) * k_dim;
        const int8_t* r7 = qx + static_cast<size_t>(m + 7) * k_dim;
        pack_pair_k8_neon(r0, r1, k_tiles, a_pack0);
        pack_pair_k8_neon(r2, r3, k_tiles, a_pack1);
        pack_pair_k8_neon(r4, r5, k_tiles, a_pack2);
        pack_pair_k8_neon(r6, r7, k_tiles, a_pack3);
        float xs0 = x_scales[m + 0], xs1 = x_scales[m + 1], xs2 = x_scales[m + 2], xs3 = x_scales[m + 3];
        float xs4 = x_scales[m + 4], xs5 = x_scales[m + 5], xs6 = x_scales[m + 6], xs7 = x_scales[m + 7];
        float* y0 = out + static_cast<size_t>(m + 0) * n_dim;
        float* y1 = out + static_cast<size_t>(m + 1) * n_dim;
        float* y2 = out + static_cast<size_t>(m + 2) * n_dim;
        float* y3 = out + static_cast<size_t>(m + 3) * n_dim;
        float* y4 = out + static_cast<size_t>(m + 4) * n_dim;
        float* y5 = out + static_cast<size_t>(m + 5) * n_dim;
        float* y6 = out + static_cast<size_t>(m + 6) * n_dim;
        float* y7 = out + static_cast<size_t>(m + 7) * n_dim;
        int32_t nt = 0;
        for (; nt + 4 <= n_tiles; nt += 4) {
            const int8_t* wp0 = w_packed + static_cast<size_t>(nt + 0) * w_tile_stride;
            const int8_t* wp1 = w_packed + static_cast<size_t>(nt + 1) * w_tile_stride;
            const int8_t* wp2 = w_packed + static_cast<size_t>(nt + 2) * w_tile_stride;
            const int8_t* wp3 = w_packed + static_cast<size_t>(nt + 3) * w_tile_stride;
            int32x4_t c00 = vdupq_n_s32(0), c01 = vdupq_n_s32(0), c02 = vdupq_n_s32(0), c03 = vdupq_n_s32(0);
            int32x4_t c10 = vdupq_n_s32(0), c11 = vdupq_n_s32(0), c12 = vdupq_n_s32(0), c13 = vdupq_n_s32(0);
            int32x4_t c20 = vdupq_n_s32(0), c21 = vdupq_n_s32(0), c22 = vdupq_n_s32(0), c23 = vdupq_n_s32(0);
            int32x4_t c30 = vdupq_n_s32(0), c31 = vdupq_n_s32(0), c32 = vdupq_n_s32(0), c33 = vdupq_n_s32(0);
            int32_t kt = 0;
            for (; kt + 2 <= k_tiles; kt += 2) {
                int32_t off0 = kt * 16;
                int32_t off1 = off0 + 16;
                __builtin_prefetch(wp0 + off0 + 256, 0, 0);
                __builtin_prefetch(wp1 + off0 + 256, 0, 0);
                __builtin_prefetch(wp2 + off0 + 256, 0, 0);
                __builtin_prefetch(wp3 + off0 + 256, 0, 0);
                int8x16_t va0 = vld1q_s8(a_pack0 + off0);
                int8x16_t va1 = vld1q_s8(a_pack1 + off0);
                int8x16_t va2 = vld1q_s8(a_pack2 + off0);
                int8x16_t va3 = vld1q_s8(a_pack3 + off0);
                int8x16_t vw0 = vld1q_s8(wp0 + off0);
                c00 = vmmlaq_s32(c00, va0, vw0); c10 = vmmlaq_s32(c10, va1, vw0);
                c20 = vmmlaq_s32(c20, va2, vw0); c30 = vmmlaq_s32(c30, va3, vw0);
                int8x16_t vw1 = vld1q_s8(wp1 + off0);
                c01 = vmmlaq_s32(c01, va0, vw1); c11 = vmmlaq_s32(c11, va1, vw1);
                c21 = vmmlaq_s32(c21, va2, vw1); c31 = vmmlaq_s32(c31, va3, vw1);
                int8x16_t vw2 = vld1q_s8(wp2 + off0);
                c02 = vmmlaq_s32(c02, va0, vw2); c12 = vmmlaq_s32(c12, va1, vw2);
                c22 = vmmlaq_s32(c22, va2, vw2); c32 = vmmlaq_s32(c32, va3, vw2);
                int8x16_t vw3 = vld1q_s8(wp3 + off0);
                c03 = vmmlaq_s32(c03, va0, vw3); c13 = vmmlaq_s32(c13, va1, vw3);
                c23 = vmmlaq_s32(c23, va2, vw3); c33 = vmmlaq_s32(c33, va3, vw3);
                va0 = vld1q_s8(a_pack0 + off1);
                va1 = vld1q_s8(a_pack1 + off1);
                va2 = vld1q_s8(a_pack2 + off1);
                va3 = vld1q_s8(a_pack3 + off1);
                vw0 = vld1q_s8(wp0 + off1);
                c00 = vmmlaq_s32(c00, va0, vw0); c10 = vmmlaq_s32(c10, va1, vw0);
                c20 = vmmlaq_s32(c20, va2, vw0); c30 = vmmlaq_s32(c30, va3, vw0);
                vw1 = vld1q_s8(wp1 + off1);
                c01 = vmmlaq_s32(c01, va0, vw1); c11 = vmmlaq_s32(c11, va1, vw1);
                c21 = vmmlaq_s32(c21, va2, vw1); c31 = vmmlaq_s32(c31, va3, vw1);
                vw2 = vld1q_s8(wp2 + off1);
                c02 = vmmlaq_s32(c02, va0, vw2); c12 = vmmlaq_s32(c12, va1, vw2);
                c22 = vmmlaq_s32(c22, va2, vw2); c32 = vmmlaq_s32(c32, va3, vw2);
                vw3 = vld1q_s8(wp3 + off1);
                c03 = vmmlaq_s32(c03, va0, vw3); c13 = vmmlaq_s32(c13, va1, vw3);
                c23 = vmmlaq_s32(c23, va2, vw3); c33 = vmmlaq_s32(c33, va3, vw3);
            }
            for (; kt < k_tiles; ++kt) {
                int32_t off = kt * 16;
                int8x16_t va0 = vld1q_s8(a_pack0 + off);
                int8x16_t va1 = vld1q_s8(a_pack1 + off);
                int8x16_t va2 = vld1q_s8(a_pack2 + off);
                int8x16_t va3 = vld1q_s8(a_pack3 + off);
                int8x16_t vw0 = vld1q_s8(wp0 + off);
                c00 = vmmlaq_s32(c00, va0, vw0); c10 = vmmlaq_s32(c10, va1, vw0);
                c20 = vmmlaq_s32(c20, va2, vw0); c30 = vmmlaq_s32(c30, va3, vw0);
                int8x16_t vw1 = vld1q_s8(wp1 + off);
                c01 = vmmlaq_s32(c01, va0, vw1); c11 = vmmlaq_s32(c11, va1, vw1);
                c21 = vmmlaq_s32(c21, va2, vw1); c31 = vmmlaq_s32(c31, va3, vw1);
                int8x16_t vw2 = vld1q_s8(wp2 + off);
                c02 = vmmlaq_s32(c02, va0, vw2); c12 = vmmlaq_s32(c12, va1, vw2);
                c22 = vmmlaq_s32(c22, va2, vw2); c32 = vmmlaq_s32(c32, va3, vw2);
                int8x16_t vw3 = vld1q_s8(wp3 + off);
                c03 = vmmlaq_s32(c03, va0, vw3); c13 = vmmlaq_s32(c13, va1, vw3);
                c23 = vmmlaq_s32(c23, va2, vw3); c33 = vmmlaq_s32(c33, va3, vw3);
            }
            const int32_t n0 = nt * 2;
            float32x4_t wsc0 = vld1q_f32(w_scales + n0);
            float32x4_t wsc1 = vld1q_f32(w_scales + n0 + 4);
            store_i8mm_pair4(y0 + n0, y1 + n0, xs0, xs1, c00, c01, wsc0);
            store_i8mm_pair4(y0 + n0 + 4, y1 + n0 + 4, xs0, xs1, c02, c03, wsc1);
            store_i8mm_pair4(y2 + n0, y3 + n0, xs2, xs3, c10, c11, wsc0);
            store_i8mm_pair4(y2 + n0 + 4, y3 + n0 + 4, xs2, xs3, c12, c13, wsc1);
            store_i8mm_pair4(y4 + n0, y5 + n0, xs4, xs5, c20, c21, wsc0);
            store_i8mm_pair4(y4 + n0 + 4, y5 + n0 + 4, xs4, xs5, c22, c23, wsc1);
            store_i8mm_pair4(y6 + n0, y7 + n0, xs6, xs7, c30, c31, wsc0);
            store_i8mm_pair4(y6 + n0 + 4, y7 + n0 + 4, xs6, xs7, c32, c33, wsc1);
        }
        for (; nt < n_tiles; ++nt) {
            const int8_t* wp = w_packed + static_cast<size_t>(nt) * w_tile_stride;
            int32x4_t c0 = vdupq_n_s32(0), c1 = vdupq_n_s32(0), c2 = vdupq_n_s32(0), c3 = vdupq_n_s32(0);
            for (int32_t kt = 0; kt < k_tiles; ++kt) {
                int32_t off = kt * 16;
                int8x16_t vw = vld1q_s8(wp + off);
                c0 = vmmlaq_s32(c0, vld1q_s8(a_pack0 + off), vw);
                c1 = vmmlaq_s32(c1, vld1q_s8(a_pack1 + off), vw);
                c2 = vmmlaq_s32(c2, vld1q_s8(a_pack2 + off), vw);
                c3 = vmmlaq_s32(c3, vld1q_s8(a_pack3 + off), vw);
            }
            const int32_t n0 = nt * 2;
            const float* ws = w_scales + n0;
            int32_t t0[4], t1[4], t2[4], t3[4];
            vst1q_s32(t0, c0); vst1q_s32(t1, c1); vst1q_s32(t2, c2); vst1q_s32(t3, c3);
            y0[n0 + 0] = t0[0] * xs0 * ws[0]; y0[n0 + 1] = t0[1] * xs0 * ws[1];
            y1[n0 + 0] = t0[2] * xs1 * ws[0]; y1[n0 + 1] = t0[3] * xs1 * ws[1];
            y2[n0 + 0] = t1[0] * xs2 * ws[0]; y2[n0 + 1] = t1[1] * xs2 * ws[1];
            y3[n0 + 0] = t1[2] * xs3 * ws[0]; y3[n0 + 1] = t1[3] * xs3 * ws[1];
            y4[n0 + 0] = t2[0] * xs4 * ws[0]; y4[n0 + 1] = t2[1] * xs4 * ws[1];
            y5[n0 + 0] = t2[2] * xs5 * ws[0]; y5[n0 + 1] = t2[3] * xs5 * ws[1];
            y6[n0 + 0] = t3[0] * xs6 * ws[0]; y6[n0 + 1] = t3[1] * xs6 * ws[1];
            y7[n0 + 0] = t3[2] * xs7 * ws[0]; y7[n0 + 1] = t3[3] * xs7 * ws[1];
        }
    }
    for (; m + 4 <= m1; m += 4) {
        const int8_t* r0 = qx + static_cast<size_t>(m + 0) * k_dim;
        const int8_t* r1 = qx + static_cast<size_t>(m + 1) * k_dim;
        const int8_t* r2 = qx + static_cast<size_t>(m + 2) * k_dim;
        const int8_t* r3 = qx + static_cast<size_t>(m + 3) * k_dim;
        pack_pair_k8_neon(r0, r1, k_tiles, a_pack0);
        pack_pair_k8_neon(r2, r3, k_tiles, a_pack1);
        float xs0 = x_scales[m + 0], xs1 = x_scales[m + 1], xs2 = x_scales[m + 2], xs3 = x_scales[m + 3];
        float* y0 = out + static_cast<size_t>(m + 0) * n_dim;
        float* y1 = out + static_cast<size_t>(m + 1) * n_dim;
        float* y2 = out + static_cast<size_t>(m + 2) * n_dim;
        float* y3 = out + static_cast<size_t>(m + 3) * n_dim;
        int32_t nt = 0;
        for (; nt + 4 <= n_tiles; nt += 4) {
            const int8_t* wp0 = w_packed + static_cast<size_t>(nt + 0) * w_tile_stride;
            const int8_t* wp1 = w_packed + static_cast<size_t>(nt + 1) * w_tile_stride;
            const int8_t* wp2 = w_packed + static_cast<size_t>(nt + 2) * w_tile_stride;
            const int8_t* wp3 = w_packed + static_cast<size_t>(nt + 3) * w_tile_stride;
            int32x4_t c00 = vdupq_n_s32(0), c01 = vdupq_n_s32(0), c02 = vdupq_n_s32(0), c03 = vdupq_n_s32(0);
            int32x4_t c10 = vdupq_n_s32(0), c11 = vdupq_n_s32(0), c12 = vdupq_n_s32(0), c13 = vdupq_n_s32(0);
            for (int32_t kt = 0; kt < k_tiles; ++kt) {
                int32_t off = kt * 16;
                int8x16_t va0 = vld1q_s8(a_pack0 + off);
                int8x16_t va1 = vld1q_s8(a_pack1 + off);
                int8x16_t vw0 = vld1q_s8(wp0 + off);
                c00 = vmmlaq_s32(c00, va0, vw0); c10 = vmmlaq_s32(c10, va1, vw0);
                int8x16_t vw1 = vld1q_s8(wp1 + off);
                c01 = vmmlaq_s32(c01, va0, vw1); c11 = vmmlaq_s32(c11, va1, vw1);
                int8x16_t vw2 = vld1q_s8(wp2 + off);
                c02 = vmmlaq_s32(c02, va0, vw2); c12 = vmmlaq_s32(c12, va1, vw2);
                int8x16_t vw3 = vld1q_s8(wp3 + off);
                c03 = vmmlaq_s32(c03, va0, vw3); c13 = vmmlaq_s32(c13, va1, vw3);
            }
            const int32_t n0 = nt * 2;
            float32x4_t wsc0 = vld1q_f32(w_scales + n0);
            float32x4_t wsc1 = vld1q_f32(w_scales + n0 + 4);
            store_i8mm_pair4(y0 + n0, y1 + n0, xs0, xs1, c00, c01, wsc0);
            store_i8mm_pair4(y0 + n0 + 4, y1 + n0 + 4, xs0, xs1, c02, c03, wsc1);
            store_i8mm_pair4(y2 + n0, y3 + n0, xs2, xs3, c10, c11, wsc0);
            store_i8mm_pair4(y2 + n0 + 4, y3 + n0 + 4, xs2, xs3, c12, c13, wsc1);
        }
        for (; nt < n_tiles; ++nt) {
            const int8_t* wp = w_packed + static_cast<size_t>(nt) * w_tile_stride;
            int32x4_t c0 = vdupq_n_s32(0), c1 = vdupq_n_s32(0);
            for (int32_t kt = 0; kt < k_tiles; ++kt) {
                int32_t off = kt * 16;
                int8x16_t vw = vld1q_s8(wp + off);
                c0 = vmmlaq_s32(c0, vld1q_s8(a_pack0 + off), vw);
                c1 = vmmlaq_s32(c1, vld1q_s8(a_pack1 + off), vw);
            }
            const int32_t n0 = nt * 2;
            const float* ws = w_scales + n0;
            int32_t t0[4], t1[4];
            vst1q_s32(t0, c0); vst1q_s32(t1, c1);
            y0[n0 + 0] = t0[0] * xs0 * ws[0]; y0[n0 + 1] = t0[1] * xs0 * ws[1];
            y1[n0 + 0] = t0[2] * xs1 * ws[0]; y1[n0 + 1] = t0[3] * xs1 * ws[1];
            y2[n0 + 0] = t1[0] * xs2 * ws[0]; y2[n0 + 1] = t1[1] * xs2 * ws[1];
            y3[n0 + 0] = t1[2] * xs3 * ws[0]; y3[n0 + 1] = t1[3] * xs3 * ws[1];
        }
    }
    for (; m < m1; m += 2) {
        const bool has_second = (m + 1) < m1;
        const int8_t* r0 = qx + static_cast<size_t>(m) * k_dim;
        const int8_t* r1 = has_second ? (qx + static_cast<size_t>(m + 1) * k_dim) : r0;
        for (int32_t kt = 0; kt < k_tiles; ++kt) {
            std::memcpy(a_pack0 + kt * 16 + 0, r0 + kt * 8, 8);
            std::memcpy(a_pack0 + kt * 16 + 8, r1 + kt * 8, 8);
        }
        float xs0 = x_scales[m];
        float xs1 = has_second ? x_scales[m + 1] : 0.0f;
        float* y0 = out + static_cast<size_t>(m) * n_dim;
        float* y1 = has_second ? (out + static_cast<size_t>(m + 1) * n_dim) : nullptr;
        for (int32_t nt = 0; nt < n_tiles; ++nt) {
            const int8_t* wp = w_packed + static_cast<size_t>(nt) * w_tile_stride;
            int32x4_t c0 = vdupq_n_s32(0);
            for (int32_t kt = 0; kt < k_tiles; ++kt) {
                int32_t off = kt * 16;
                c0 = vmmlaq_s32(c0, vld1q_s8(a_pack0 + off), vld1q_s8(wp + off));
            }
            const int32_t n0 = nt * 2;
            const float* ws = w_scales + n0;
            int32_t t0[4];
            vst1q_s32(t0, c0);
            y0[n0 + 0] = t0[0] * xs0 * ws[0]; y0[n0 + 1] = t0[1] * xs0 * ws[1];
            if (y1) {
                y1[n0 + 0] = t0[2] * xs1 * ws[0]; y1[n0 + 1] = t0[3] * xs1 * ws[1];
            }
        }
    }
}

__attribute__((target("dotprod")))
void gemm_i8_sdot_slice(
    const int8_t* qx,
    const float* x_scales,
    const int8_t* w,
    const float* w_scales,
    float* out,
    int32_t m0,
    int32_t m1,
    int32_t n_dim,
    int32_t k_dim) {
    int32_t m = m0;
    for (; m + 4 <= m1; m += 4) {
        const int8_t* x0 = qx + static_cast<size_t>(m + 0) * k_dim;
        const int8_t* x1 = qx + static_cast<size_t>(m + 1) * k_dim;
        const int8_t* x2 = qx + static_cast<size_t>(m + 2) * k_dim;
        const int8_t* x3 = qx + static_cast<size_t>(m + 3) * k_dim;
        float xs0 = x_scales[m + 0], xs1 = x_scales[m + 1], xs2 = x_scales[m + 2], xs3 = x_scales[m + 3];
        float* y0 = out + static_cast<size_t>(m + 0) * n_dim;
        float* y1 = out + static_cast<size_t>(m + 1) * n_dim;
        float* y2 = out + static_cast<size_t>(m + 2) * n_dim;
        float* y3 = out + static_cast<size_t>(m + 3) * n_dim;
        int32_t n = 0;
        for (; n + 4 <= n_dim; n += 4) {
            const int8_t* w0 = w + static_cast<size_t>(n + 0) * k_dim;
            const int8_t* w1 = w + static_cast<size_t>(n + 1) * k_dim;
            const int8_t* w2 = w + static_cast<size_t>(n + 2) * k_dim;
            const int8_t* w3 = w + static_cast<size_t>(n + 3) * k_dim;
            int32x4_t c00 = vdupq_n_s32(0), c01 = vdupq_n_s32(0), c02 = vdupq_n_s32(0), c03 = vdupq_n_s32(0);
            int32x4_t c10 = vdupq_n_s32(0), c11 = vdupq_n_s32(0), c12 = vdupq_n_s32(0), c13 = vdupq_n_s32(0);
            int32x4_t c20 = vdupq_n_s32(0), c21 = vdupq_n_s32(0), c22 = vdupq_n_s32(0), c23 = vdupq_n_s32(0);
            int32x4_t c30 = vdupq_n_s32(0), c31 = vdupq_n_s32(0), c32 = vdupq_n_s32(0), c33 = vdupq_n_s32(0);
            for (int32_t k = 0; k < k_dim; k += 16) {
                int8x16_t vx0 = vld1q_s8(x0 + k);
                int8x16_t vx1 = vld1q_s8(x1 + k);
                int8x16_t vx2 = vld1q_s8(x2 + k);
                int8x16_t vx3 = vld1q_s8(x3 + k);
                int8x16_t vw0 = vld1q_s8(w0 + k);
                c00 = vdotq_s32(c00, vx0, vw0); c10 = vdotq_s32(c10, vx1, vw0);
                c20 = vdotq_s32(c20, vx2, vw0); c30 = vdotq_s32(c30, vx3, vw0);
                int8x16_t vw1 = vld1q_s8(w1 + k);
                c01 = vdotq_s32(c01, vx0, vw1); c11 = vdotq_s32(c11, vx1, vw1);
                c21 = vdotq_s32(c21, vx2, vw1); c31 = vdotq_s32(c31, vx3, vw1);
                int8x16_t vw2 = vld1q_s8(w2 + k);
                c02 = vdotq_s32(c02, vx0, vw2); c12 = vdotq_s32(c12, vx1, vw2);
                c22 = vdotq_s32(c22, vx2, vw2); c32 = vdotq_s32(c32, vx3, vw2);
                int8x16_t vw3 = vld1q_s8(w3 + k);
                c03 = vdotq_s32(c03, vx0, vw3); c13 = vdotq_s32(c13, vx1, vw3);
                c23 = vdotq_s32(c23, vx2, vw3); c33 = vdotq_s32(c33, vx3, vw3);
            }
            float ws0 = w_scales[n + 0], ws1 = w_scales[n + 1], ws2 = w_scales[n + 2], ws3 = w_scales[n + 3];
            y0[n + 0] = vaddvq_s32(c00) * xs0 * ws0; y0[n + 1] = vaddvq_s32(c01) * xs0 * ws1;
            y0[n + 2] = vaddvq_s32(c02) * xs0 * ws2; y0[n + 3] = vaddvq_s32(c03) * xs0 * ws3;
            y1[n + 0] = vaddvq_s32(c10) * xs1 * ws0; y1[n + 1] = vaddvq_s32(c11) * xs1 * ws1;
            y1[n + 2] = vaddvq_s32(c12) * xs1 * ws2; y1[n + 3] = vaddvq_s32(c13) * xs1 * ws3;
            y2[n + 0] = vaddvq_s32(c20) * xs2 * ws0; y2[n + 1] = vaddvq_s32(c21) * xs2 * ws1;
            y2[n + 2] = vaddvq_s32(c22) * xs2 * ws2; y2[n + 3] = vaddvq_s32(c23) * xs2 * ws3;
            y3[n + 0] = vaddvq_s32(c30) * xs3 * ws0; y3[n + 1] = vaddvq_s32(c31) * xs3 * ws1;
            y3[n + 2] = vaddvq_s32(c32) * xs3 * ws2; y3[n + 3] = vaddvq_s32(c33) * xs3 * ws3;
        }
        for (; n < n_dim; ++n) {
            const int8_t* wn = w + static_cast<size_t>(n) * k_dim;
            int32x4_t c0 = vdupq_n_s32(0), c1 = vdupq_n_s32(0), c2 = vdupq_n_s32(0), c3 = vdupq_n_s32(0);
            for (int32_t k = 0; k < k_dim; k += 16) {
                int8x16_t vw = vld1q_s8(wn + k);
                c0 = vdotq_s32(c0, vld1q_s8(x0 + k), vw);
                c1 = vdotq_s32(c1, vld1q_s8(x1 + k), vw);
                c2 = vdotq_s32(c2, vld1q_s8(x2 + k), vw);
                c3 = vdotq_s32(c3, vld1q_s8(x3 + k), vw);
            }
            float ws = w_scales[n];
            y0[n] = vaddvq_s32(c0) * xs0 * ws;
            y1[n] = vaddvq_s32(c1) * xs1 * ws;
            y2[n] = vaddvq_s32(c2) * xs2 * ws;
            y3[n] = vaddvq_s32(c3) * xs3 * ws;
        }
    }
    for (; m < m1; ++m) {
        const int8_t* xm = qx + static_cast<size_t>(m) * k_dim;
        float xs = x_scales[m];
        float* ym = out + static_cast<size_t>(m) * n_dim;
        for (int32_t n = 0; n < n_dim; ++n) {
            const int8_t* wn = w + static_cast<size_t>(n) * k_dim;
            int32x4_t acc = vdupq_n_s32(0);
            for (int32_t k = 0; k < k_dim; k += 16) {
                acc = vdotq_s32(acc, vld1q_s8(xm + k), vld1q_s8(wn + k));
            }
            ym[n] = vaddvq_s32(acc) * xs * w_scales[n];
        }
    }
}
#endif

void gemm_i8_scalar_slice(
    const int8_t* qx,
    const float* x_scales,
    const int8_t* w,
    const float* w_scales,
    float* out,
    int32_t m0,
    int32_t m1,
    int32_t n_dim,
    int32_t k_dim) {
    for (int32_t m = m0; m < m1; ++m) {
        const int8_t* xm = qx + static_cast<size_t>(m) * k_dim;
        float xs = x_scales[m];
        float* ym = out + static_cast<size_t>(m) * n_dim;
        for (int32_t n = 0; n < n_dim; ++n) {
            const int8_t* wn = w + static_cast<size_t>(n) * k_dim;
            int32_t acc = 0;
            for (int32_t k = 0; k < k_dim; ++k) {
                acc += static_cast<int32_t>(xm[k]) * static_cast<int32_t>(wn[k]);
            }
            ym[n] = static_cast<float>(acc) * xs * w_scales[n];
        }
    }
}

void unfold_tc(const float* in, float* out, int32_t t_in, int32_t c_in, int32_t factor) {
    const int32_t c_out = c_in / factor;
    for (int32_t t = 0; t < t_in; ++t) {
        const float* src = in + static_cast<size_t>(t) * c_in;
        for (int32_t f = 0; f < factor; ++f) {
            float* dst = out + static_cast<size_t>(t * factor + f) * c_out;
            for (int32_t c = 0; c < c_out; ++c) {
                dst[c] = src[c * factor + f];
            }
        }
    }
}

#if defined(__aarch64__)
__attribute__((target("fp16")))
inline void store_or_add_f16x8(float* dst, float16x8_t v, bool first_chunk) {
    float32x4_t lo = vcvt_f32_f16(vget_low_f16(v));
    float32x4_t hi = vcvt_f32_f16(vget_high_f16(v));
    if (first_chunk) {
        vst1q_f32(dst + 0, lo);
        vst1q_f32(dst + 4, hi);
    } else {
        vst1q_f32(dst + 0, vaddq_f32(vld1q_f32(dst + 0), lo));
        vst1q_f32(dst + 4, vaddq_f32(vld1q_f32(dst + 4), hi));
    }
}

__attribute__((target("fp16")))
void gemm_f16_asimdhp_slice(
    const float* x,
    uint16_t* x_h16_buf,
    const uint16_t* w_packed,
    float* out,
    int32_t m0,
    int32_t m1,
    int32_t n_dim,
    int32_t k_dim) {
    const int32_t rows = m1 - m0;
    if (rows <= 0) return;
    float16_t* xh = reinterpret_cast<float16_t*>(x_h16_buf);
    for (int32_t r = 0; r < rows; ++r) {
        const float* xr = x + static_cast<size_t>(m0 + r) * k_dim;
        float16_t* dst = xh + static_cast<size_t>(r) * k_dim;
        for (int32_t k = 0; k < k_dim; k += 8) {
            float16x4_t lo = vcvt_f16_f32(vld1q_f32(xr + k));
            float16x4_t hi = vcvt_f16_f32(vld1q_f32(xr + k + 4));
            vst1q_f16(dst + k, vcombine_f16(lo, hi));
        }
    }

    const float16_t* wp = reinterpret_cast<const float16_t*>(w_packed);
    const size_t tile_stride = static_cast<size_t>(k_dim) * 8;
    constexpr int32_t kChunkK = 256;

    int32_t r = 0;
    for (; r + 8 <= rows; r += 8) {
        const float16_t* x0 = xh + static_cast<size_t>(r + 0) * k_dim;
        const float16_t* x1 = xh + static_cast<size_t>(r + 1) * k_dim;
        const float16_t* x2 = xh + static_cast<size_t>(r + 2) * k_dim;
        const float16_t* x3 = xh + static_cast<size_t>(r + 3) * k_dim;
        const float16_t* x4 = xh + static_cast<size_t>(r + 4) * k_dim;
        const float16_t* x5 = xh + static_cast<size_t>(r + 5) * k_dim;
        const float16_t* x6 = xh + static_cast<size_t>(r + 6) * k_dim;
        const float16_t* x7 = xh + static_cast<size_t>(r + 7) * k_dim;
        float* y0 = out + static_cast<size_t>(m0 + r + 0) * n_dim;
        float* y1 = out + static_cast<size_t>(m0 + r + 1) * n_dim;
        float* y2 = out + static_cast<size_t>(m0 + r + 2) * n_dim;
        float* y3 = out + static_cast<size_t>(m0 + r + 3) * n_dim;
        float* y4 = out + static_cast<size_t>(m0 + r + 4) * n_dim;
        float* y5 = out + static_cast<size_t>(m0 + r + 5) * n_dim;
        float* y6 = out + static_cast<size_t>(m0 + r + 6) * n_dim;
        float* y7 = out + static_cast<size_t>(m0 + r + 7) * n_dim;

        int32_t n = 0;
        for (; n + 16 <= n_dim; n += 16) {
            const float16_t* wt0 = wp + static_cast<size_t>(n / 8) * tile_stride;
            const float16_t* wt1 = wt0 + tile_stride;
            for (int32_t kb = 0; kb < k_dim; kb += kChunkK) {
                const int32_t ke = std::min(k_dim, kb + kChunkK);
                const bool first = (kb == 0);
                float16x8_t c00 = vdupq_n_f16(0.0f), c01 = vdupq_n_f16(0.0f);
                float16x8_t c10 = vdupq_n_f16(0.0f), c11 = vdupq_n_f16(0.0f);
                float16x8_t c20 = vdupq_n_f16(0.0f), c21 = vdupq_n_f16(0.0f);
                float16x8_t c30 = vdupq_n_f16(0.0f), c31 = vdupq_n_f16(0.0f);
                float16x8_t c40 = vdupq_n_f16(0.0f), c41 = vdupq_n_f16(0.0f);
                float16x8_t c50 = vdupq_n_f16(0.0f), c51 = vdupq_n_f16(0.0f);
                float16x8_t c60 = vdupq_n_f16(0.0f), c61 = vdupq_n_f16(0.0f);
                float16x8_t c70 = vdupq_n_f16(0.0f), c71 = vdupq_n_f16(0.0f);
                for (int32_t k = kb; k < ke; k += 8) {
                    float16x8_t vx0 = vld1q_f16(x0 + k);
                    float16x8_t vx1 = vld1q_f16(x1 + k);
                    float16x8_t vx2 = vld1q_f16(x2 + k);
                    float16x8_t vx3 = vld1q_f16(x3 + k);
                    float16x8_t vx4 = vld1q_f16(x4 + k);
                    float16x8_t vx5 = vld1q_f16(x5 + k);
                    float16x8_t vx6 = vld1q_f16(x6 + k);
                    float16x8_t vx7 = vld1q_f16(x7 + k);
                    const float16_t* p0 = wt0 + static_cast<size_t>(k) * 8;
                    const float16_t* p1 = wt1 + static_cast<size_t>(k) * 8;
#define MERIDIAN_F16_STEP8(LANE) \
                    do { \
                        float16x8_t w0 = vld1q_f16(p0 + (LANE) * 8); \
                        float16x8_t w1 = vld1q_f16(p1 + (LANE) * 8); \
                        c00 = vfmaq_laneq_f16(c00, w0, vx0, LANE); c01 = vfmaq_laneq_f16(c01, w1, vx0, LANE); \
                        c10 = vfmaq_laneq_f16(c10, w0, vx1, LANE); c11 = vfmaq_laneq_f16(c11, w1, vx1, LANE); \
                        c20 = vfmaq_laneq_f16(c20, w0, vx2, LANE); c21 = vfmaq_laneq_f16(c21, w1, vx2, LANE); \
                        c30 = vfmaq_laneq_f16(c30, w0, vx3, LANE); c31 = vfmaq_laneq_f16(c31, w1, vx3, LANE); \
                        c40 = vfmaq_laneq_f16(c40, w0, vx4, LANE); c41 = vfmaq_laneq_f16(c41, w1, vx4, LANE); \
                        c50 = vfmaq_laneq_f16(c50, w0, vx5, LANE); c51 = vfmaq_laneq_f16(c51, w1, vx5, LANE); \
                        c60 = vfmaq_laneq_f16(c60, w0, vx6, LANE); c61 = vfmaq_laneq_f16(c61, w1, vx6, LANE); \
                        c70 = vfmaq_laneq_f16(c70, w0, vx7, LANE); c71 = vfmaq_laneq_f16(c71, w1, vx7, LANE); \
                    } while (0)
                    MERIDIAN_F16_STEP8(0); MERIDIAN_F16_STEP8(1);
                    MERIDIAN_F16_STEP8(2); MERIDIAN_F16_STEP8(3);
                    MERIDIAN_F16_STEP8(4); MERIDIAN_F16_STEP8(5);
                    MERIDIAN_F16_STEP8(6); MERIDIAN_F16_STEP8(7);
#undef MERIDIAN_F16_STEP8
                }
                store_or_add_f16x8(y0 + n + 0, c00, first); store_or_add_f16x8(y0 + n + 8, c01, first);
                store_or_add_f16x8(y1 + n + 0, c10, first); store_or_add_f16x8(y1 + n + 8, c11, first);
                store_or_add_f16x8(y2 + n + 0, c20, first); store_or_add_f16x8(y2 + n + 8, c21, first);
                store_or_add_f16x8(y3 + n + 0, c30, first); store_or_add_f16x8(y3 + n + 8, c31, first);
                store_or_add_f16x8(y4 + n + 0, c40, first); store_or_add_f16x8(y4 + n + 8, c41, first);
                store_or_add_f16x8(y5 + n + 0, c50, first); store_or_add_f16x8(y5 + n + 8, c51, first);
                store_or_add_f16x8(y6 + n + 0, c60, first); store_or_add_f16x8(y6 + n + 8, c61, first);
                store_or_add_f16x8(y7 + n + 0, c70, first); store_or_add_f16x8(y7 + n + 8, c71, first);
            }
        }
        for (; n + 8 <= n_dim; n += 8) {
            const float16_t* wt0 = wp + static_cast<size_t>(n / 8) * tile_stride;
            for (int32_t kb = 0; kb < k_dim; kb += kChunkK) {
                const int32_t ke = std::min(k_dim, kb + kChunkK);
                const bool first = (kb == 0);
                float16x8_t c0 = vdupq_n_f16(0.0f), c1 = vdupq_n_f16(0.0f);
                float16x8_t c2 = vdupq_n_f16(0.0f), c3 = vdupq_n_f16(0.0f);
                float16x8_t c4 = vdupq_n_f16(0.0f), c5 = vdupq_n_f16(0.0f);
                float16x8_t c6 = vdupq_n_f16(0.0f), c7 = vdupq_n_f16(0.0f);
                for (int32_t k = kb; k < ke; k += 8) {
                    float16x8_t vx0 = vld1q_f16(x0 + k), vx1 = vld1q_f16(x1 + k);
                    float16x8_t vx2 = vld1q_f16(x2 + k), vx3 = vld1q_f16(x3 + k);
                    float16x8_t vx4 = vld1q_f16(x4 + k), vx5 = vld1q_f16(x5 + k);
                    float16x8_t vx6 = vld1q_f16(x6 + k), vx7 = vld1q_f16(x7 + k);
                    const float16_t* p0 = wt0 + static_cast<size_t>(k) * 8;
#define MERIDIAN_F16_STEP8_1(LANE) \
                    do { \
                        float16x8_t w0 = vld1q_f16(p0 + (LANE) * 8); \
                        c0 = vfmaq_laneq_f16(c0, w0, vx0, LANE); c1 = vfmaq_laneq_f16(c1, w0, vx1, LANE); \
                        c2 = vfmaq_laneq_f16(c2, w0, vx2, LANE); c3 = vfmaq_laneq_f16(c3, w0, vx3, LANE); \
                        c4 = vfmaq_laneq_f16(c4, w0, vx4, LANE); c5 = vfmaq_laneq_f16(c5, w0, vx5, LANE); \
                        c6 = vfmaq_laneq_f16(c6, w0, vx6, LANE); c7 = vfmaq_laneq_f16(c7, w0, vx7, LANE); \
                    } while (0)
                    MERIDIAN_F16_STEP8_1(0); MERIDIAN_F16_STEP8_1(1);
                    MERIDIAN_F16_STEP8_1(2); MERIDIAN_F16_STEP8_1(3);
                    MERIDIAN_F16_STEP8_1(4); MERIDIAN_F16_STEP8_1(5);
                    MERIDIAN_F16_STEP8_1(6); MERIDIAN_F16_STEP8_1(7);
#undef MERIDIAN_F16_STEP8_1
                }
                store_or_add_f16x8(y0 + n, c0, first); store_or_add_f16x8(y1 + n, c1, first);
                store_or_add_f16x8(y2 + n, c2, first); store_or_add_f16x8(y3 + n, c3, first);
                store_or_add_f16x8(y4 + n, c4, first); store_or_add_f16x8(y5 + n, c5, first);
                store_or_add_f16x8(y6 + n, c6, first); store_or_add_f16x8(y7 + n, c7, first);
            }
        }
    }

    for (; r + 4 <= rows; r += 4) {
        const float16_t* x0 = xh + static_cast<size_t>(r + 0) * k_dim;
        const float16_t* x1 = xh + static_cast<size_t>(r + 1) * k_dim;
        const float16_t* x2 = xh + static_cast<size_t>(r + 2) * k_dim;
        const float16_t* x3 = xh + static_cast<size_t>(r + 3) * k_dim;
        float* y0 = out + static_cast<size_t>(m0 + r + 0) * n_dim;
        float* y1 = out + static_cast<size_t>(m0 + r + 1) * n_dim;
        float* y2 = out + static_cast<size_t>(m0 + r + 2) * n_dim;
        float* y3 = out + static_cast<size_t>(m0 + r + 3) * n_dim;

        int32_t n = 0;
        for (; n + 16 <= n_dim; n += 16) {
            const float16_t* wt0 = wp + static_cast<size_t>(n / 8) * tile_stride;
            const float16_t* wt1 = wt0 + tile_stride;
            for (int32_t kb = 0; kb < k_dim; kb += kChunkK) {
                const int32_t ke = std::min(k_dim, kb + kChunkK);
                const bool first = (kb == 0);
                float16x8_t c00 = vdupq_n_f16(0.0f), c01 = vdupq_n_f16(0.0f);
                float16x8_t c10 = vdupq_n_f16(0.0f), c11 = vdupq_n_f16(0.0f);
                float16x8_t c20 = vdupq_n_f16(0.0f), c21 = vdupq_n_f16(0.0f);
                float16x8_t c30 = vdupq_n_f16(0.0f), c31 = vdupq_n_f16(0.0f);
                for (int32_t k = kb; k < ke; k += 8) {
                    float16x8_t vx0 = vld1q_f16(x0 + k);
                    float16x8_t vx1 = vld1q_f16(x1 + k);
                    float16x8_t vx2 = vld1q_f16(x2 + k);
                    float16x8_t vx3 = vld1q_f16(x3 + k);
                    const float16_t* p0 = wt0 + static_cast<size_t>(k) * 8;
                    const float16_t* p1 = wt1 + static_cast<size_t>(k) * 8;
#define MERIDIAN_F16_STEP(LANE) \
                    do { \
                        float16x8_t w0 = vld1q_f16(p0 + (LANE) * 8); \
                        float16x8_t w1 = vld1q_f16(p1 + (LANE) * 8); \
                        c00 = vfmaq_laneq_f16(c00, w0, vx0, LANE); c01 = vfmaq_laneq_f16(c01, w1, vx0, LANE); \
                        c10 = vfmaq_laneq_f16(c10, w0, vx1, LANE); c11 = vfmaq_laneq_f16(c11, w1, vx1, LANE); \
                        c20 = vfmaq_laneq_f16(c20, w0, vx2, LANE); c21 = vfmaq_laneq_f16(c21, w1, vx2, LANE); \
                        c30 = vfmaq_laneq_f16(c30, w0, vx3, LANE); c31 = vfmaq_laneq_f16(c31, w1, vx3, LANE); \
                    } while (0)
                    MERIDIAN_F16_STEP(0); MERIDIAN_F16_STEP(1);
                    MERIDIAN_F16_STEP(2); MERIDIAN_F16_STEP(3);
                    MERIDIAN_F16_STEP(4); MERIDIAN_F16_STEP(5);
                    MERIDIAN_F16_STEP(6); MERIDIAN_F16_STEP(7);
#undef MERIDIAN_F16_STEP
                }
                store_or_add_f16x8(y0 + n + 0, c00, first); store_or_add_f16x8(y0 + n + 8, c01, first);
                store_or_add_f16x8(y1 + n + 0, c10, first); store_or_add_f16x8(y1 + n + 8, c11, first);
                store_or_add_f16x8(y2 + n + 0, c20, first); store_or_add_f16x8(y2 + n + 8, c21, first);
                store_or_add_f16x8(y3 + n + 0, c30, first); store_or_add_f16x8(y3 + n + 8, c31, first);
            }
        }
        for (; n + 8 <= n_dim; n += 8) {
            const float16_t* wt0 = wp + static_cast<size_t>(n / 8) * tile_stride;
            for (int32_t kb = 0; kb < k_dim; kb += kChunkK) {
                const int32_t ke = std::min(k_dim, kb + kChunkK);
                const bool first = (kb == 0);
                float16x8_t c0 = vdupq_n_f16(0.0f), c1 = vdupq_n_f16(0.0f);
                float16x8_t c2 = vdupq_n_f16(0.0f), c3 = vdupq_n_f16(0.0f);
                for (int32_t k = kb; k < ke; k += 8) {
                    float16x8_t vx0 = vld1q_f16(x0 + k), vx1 = vld1q_f16(x1 + k);
                    float16x8_t vx2 = vld1q_f16(x2 + k), vx3 = vld1q_f16(x3 + k);
                    const float16_t* p0 = wt0 + static_cast<size_t>(k) * 8;
#define MERIDIAN_F16_STEP1(LANE) \
                    do { \
                        float16x8_t w0 = vld1q_f16(p0 + (LANE) * 8); \
                        c0 = vfmaq_laneq_f16(c0, w0, vx0, LANE); c1 = vfmaq_laneq_f16(c1, w0, vx1, LANE); \
                        c2 = vfmaq_laneq_f16(c2, w0, vx2, LANE); c3 = vfmaq_laneq_f16(c3, w0, vx3, LANE); \
                    } while (0)
                    MERIDIAN_F16_STEP1(0); MERIDIAN_F16_STEP1(1);
                    MERIDIAN_F16_STEP1(2); MERIDIAN_F16_STEP1(3);
                    MERIDIAN_F16_STEP1(4); MERIDIAN_F16_STEP1(5);
                    MERIDIAN_F16_STEP1(6); MERIDIAN_F16_STEP1(7);
#undef MERIDIAN_F16_STEP1
                }
                store_or_add_f16x8(y0 + n, c0, first); store_or_add_f16x8(y1 + n, c1, first);
                store_or_add_f16x8(y2 + n, c2, first); store_or_add_f16x8(y3 + n, c3, first);
            }
        }
    }

    for (; r < rows; ++r) {
        const float16_t* xr = xh + static_cast<size_t>(r) * k_dim;
        float* yr = out + static_cast<size_t>(m0 + r) * n_dim;
        for (int32_t n = 0; n + 8 <= n_dim; n += 8) {
            const float16_t* wt0 = wp + static_cast<size_t>(n / 8) * tile_stride;
            for (int32_t kb = 0; kb < k_dim; kb += kChunkK) {
                const int32_t ke = std::min(k_dim, kb + kChunkK);
                float16x8_t c0 = vdupq_n_f16(0.0f);
                for (int32_t k = kb; k < ke; k += 8) {
                    float16x8_t vx = vld1q_f16(xr + k);
                    const float16_t* p0 = wt0 + static_cast<size_t>(k) * 8;
                    c0 = vfmaq_laneq_f16(c0, vld1q_f16(p0 + 0), vx, 0);
                    c0 = vfmaq_laneq_f16(c0, vld1q_f16(p0 + 8), vx, 1);
                    c0 = vfmaq_laneq_f16(c0, vld1q_f16(p0 + 16), vx, 2);
                    c0 = vfmaq_laneq_f16(c0, vld1q_f16(p0 + 24), vx, 3);
                    c0 = vfmaq_laneq_f16(c0, vld1q_f16(p0 + 32), vx, 4);
                    c0 = vfmaq_laneq_f16(c0, vld1q_f16(p0 + 40), vx, 5);
                    c0 = vfmaq_laneq_f16(c0, vld1q_f16(p0 + 48), vx, 6);
                    c0 = vfmaq_laneq_f16(c0, vld1q_f16(p0 + 56), vx, 7);
                }
                store_or_add_f16x8(yr + n, c0, kb == 0);
            }
        }
    }
}
#endif

inline uint16_t fp32_to_fp16_scalar(float f) {
    uint32_t x;
    std::memcpy(&x, &f, sizeof(x));
    uint32_t sign = (x >> 16) & 0x8000u;
    uint32_t abs_x = x & 0x7FFFFFFFu;
    if (abs_x >= 0x47800000u) {
        if (abs_x > 0x7F800000u) return static_cast<uint16_t>(sign | 0x7E00u);
        return static_cast<uint16_t>(sign | 0x7C00u);
    }
    if (abs_x < 0x38800000u) {
        if (abs_x < 0x33000000u) return static_cast<uint16_t>(sign);
        uint32_t exp = abs_x >> 23;
        uint32_t mant = (abs_x & 0x007FFFFFu) | 0x00800000u;
        int32_t shift = 113 - static_cast<int32_t>(exp);
        uint32_t round_bit = 1u << (shift + 12);
        uint32_t sub = (mant + round_bit - 1u + ((mant >> (shift + 13)) & 1u)) >> (shift + 13);
        return static_cast<uint16_t>(sign | sub);
    }
    uint32_t rounded = abs_x + 0x00000FFFu + ((abs_x >> 13) & 1u);
    uint32_t exp = ((rounded >> 23) - 112u) << 10;
    uint32_t mant = (rounded >> 13) & 0x03FFu;
    return static_cast<uint16_t>(sign | exp | mant);
}

#if !defined(__aarch64__)
inline float fp16_to_fp32_scalar(uint16_t h) {
    uint32_t sign = static_cast<uint32_t>(h & 0x8000u) << 16;
    uint32_t exp = (h >> 10) & 0x1Fu;
    uint32_t mant = h & 0x03FFu;
    uint32_t out;
    if (exp == 0) {
        if (mant == 0) {
            out = sign;
        } else {
            exp = 1;
            while ((mant & 0x0400u) == 0) {
                mant <<= 1;
                --exp;
            }
            mant &= 0x03FFu;
            out = sign | ((exp + 112u) << 23) | (mant << 13);
        }
    } else if (exp == 31) {
        out = sign | 0x7F800000u | (mant << 13);
    } else {
        out = sign | ((exp + 112u) << 23) | (mant << 13);
    }
    float f;
    std::memcpy(&f, &out, sizeof(f));
    return f;
}
#endif

inline void store_fp32_to_fp16_row(uint16_t* dst, const float* src, int32_t count) {
    int32_t d = 0;
#if defined(__aarch64__)
    for (; d + 8 <= count; d += 8) {
        float16x4_t lo = vcvt_f16_f32(vld1q_f32(src + d));
        float16x4_t hi = vcvt_f16_f32(vld1q_f32(src + d + 4));
        vst1q_u16(dst + d, vreinterpretq_u16_f16(vcombine_f16(lo, hi)));
    }
#endif
    for (; d < count; ++d) {
        dst[d] = fp32_to_fp16_scalar(src[d]);
    }
}

void flash_attn_head_fp16(
    const float* q_h,
    const uint16_t* k_h,
    const uint16_t* v_h,
    float* out_base,
    int32_t head_idx,
    int32_t seq_len,
    int32_t local_window,
    int32_t cache_offset) {
    constexpr int32_t kBlockK = 64;
    alignas(64) float scores[kBlockK];
#if !defined(__aarch64__)
    alignas(64) float acc[kHeadDim];
#endif
    for (int32_t i = 0; i < seq_len; ++i) {
        const float* qi = q_h + static_cast<size_t>(i) * kHeadDim;
        const int32_t pos = cache_offset + i;
        const int32_t j_start = std::max(0, pos - local_window);
        const int32_t j_end = pos + 1;
        float row_max = -1e30f;
        float row_sum = 0.0f;
#if defined(__aarch64__)
        float32x4_t a0 = vdupq_n_f32(0.0f), a1 = vdupq_n_f32(0.0f);
        float32x4_t a2 = vdupq_n_f32(0.0f), a3 = vdupq_n_f32(0.0f);
        float32x4_t a4 = vdupq_n_f32(0.0f), a5 = vdupq_n_f32(0.0f);
        float32x4_t a6 = vdupq_n_f32(0.0f), a7 = vdupq_n_f32(0.0f);
        float32x4_t a8 = vdupq_n_f32(0.0f), a9 = vdupq_n_f32(0.0f);
        float32x4_t a10 = vdupq_n_f32(0.0f), a11 = vdupq_n_f32(0.0f);
        float32x4_t a12 = vdupq_n_f32(0.0f), a13 = vdupq_n_f32(0.0f);
        float32x4_t a14 = vdupq_n_f32(0.0f), a15 = vdupq_n_f32(0.0f);
#else
        std::memset(acc, 0, sizeof(acc));
#endif
        for (int32_t jb = j_start; jb < j_end; jb += kBlockK) {
            const int32_t je = std::min(j_end, jb + kBlockK);
            const int32_t cnt = je - jb;
            float blk_max = -1e30f;
            int32_t j = 0;
#if defined(__aarch64__)
            for (; j + 4 <= cnt; j += 4) {
                const uint16_t* k0 = k_h + static_cast<size_t>(jb + j + 0) * kHeadDim;
                const uint16_t* k1 = k_h + static_cast<size_t>(jb + j + 1) * kHeadDim;
                const uint16_t* k2 = k_h + static_cast<size_t>(jb + j + 2) * kHeadDim;
                const uint16_t* k3 = k_h + static_cast<size_t>(jb + j + 3) * kHeadDim;
                float32x4_t d0 = vdupq_n_f32(0.0f);
                float32x4_t d1 = vdupq_n_f32(0.0f);
                float32x4_t d2 = vdupq_n_f32(0.0f);
                float32x4_t d3 = vdupq_n_f32(0.0f);
                for (int32_t d = 0; d < kHeadDim; d += 8) {
                    float32x4_t q0 = vld1q_f32(qi + d);
                    float32x4_t q1 = vld1q_f32(qi + d + 4);
                    float16x8_t h0 = vreinterpretq_f16_u16(vld1q_u16(k0 + d));
                    float16x8_t h1 = vreinterpretq_f16_u16(vld1q_u16(k1 + d));
                    float16x8_t h2 = vreinterpretq_f16_u16(vld1q_u16(k2 + d));
                    float16x8_t h3 = vreinterpretq_f16_u16(vld1q_u16(k3 + d));
                    d0 = vfmaq_f32(d0, q0, vcvt_f32_f16(vget_low_f16(h0)));
                    d0 = vfmaq_f32(d0, q1, vcvt_f32_f16(vget_high_f16(h0)));
                    d1 = vfmaq_f32(d1, q0, vcvt_f32_f16(vget_low_f16(h1)));
                    d1 = vfmaq_f32(d1, q1, vcvt_f32_f16(vget_high_f16(h1)));
                    d2 = vfmaq_f32(d2, q0, vcvt_f32_f16(vget_low_f16(h2)));
                    d2 = vfmaq_f32(d2, q1, vcvt_f32_f16(vget_high_f16(h2)));
                    d3 = vfmaq_f32(d3, q0, vcvt_f32_f16(vget_low_f16(h3)));
                    d3 = vfmaq_f32(d3, q1, vcvt_f32_f16(vget_high_f16(h3)));
                }
                float s0 = vaddvq_f32(d0);
                float s1 = vaddvq_f32(d1);
                float s2 = vaddvq_f32(d2);
                float s3 = vaddvq_f32(d3);
                scores[j + 0] = s0; if (s0 > blk_max) blk_max = s0;
                scores[j + 1] = s1; if (s1 > blk_max) blk_max = s1;
                scores[j + 2] = s2; if (s2 > blk_max) blk_max = s2;
                scores[j + 3] = s3; if (s3 > blk_max) blk_max = s3;
            }
#endif
            for (; j < cnt; ++j) {
                const uint16_t* kj = k_h + static_cast<size_t>(jb + j) * kHeadDim;
                float s = 0.0f;
#if defined(__aarch64__)
                float32x4_t ds = vdupq_n_f32(0.0f);
                for (int32_t d = 0; d < kHeadDim; d += 8) {
                    float16x8_t hk = vreinterpretq_f16_u16(vld1q_u16(kj + d));
                    ds = vfmaq_f32(ds, vld1q_f32(qi + d), vcvt_f32_f16(vget_low_f16(hk)));
                    ds = vfmaq_f32(ds, vld1q_f32(qi + d + 4), vcvt_f32_f16(vget_high_f16(hk)));
                }
                s = vaddvq_f32(ds);
#else
                for (int32_t d = 0; d < kHeadDim; ++d) s += qi[d] * fp16_to_fp32_scalar(kj[d]);
#endif
                scores[j] = s;
                if (s > blk_max) blk_max = s;
            }
            float new_max = std::max(row_max, blk_max);
            float corr = row_sum > 0.0f ? fast_expf(row_max - new_max) : 0.0f;
            if (corr != 1.0f && row_sum > 0.0f) {
                row_sum *= corr;
#if defined(__aarch64__)
                float32x4_t vc = vdupq_n_f32(corr);
                a0 = vmulq_f32(a0, vc); a1 = vmulq_f32(a1, vc);
                a2 = vmulq_f32(a2, vc); a3 = vmulq_f32(a3, vc);
                a4 = vmulq_f32(a4, vc); a5 = vmulq_f32(a5, vc);
                a6 = vmulq_f32(a6, vc); a7 = vmulq_f32(a7, vc);
                a8 = vmulq_f32(a8, vc); a9 = vmulq_f32(a9, vc);
                a10 = vmulq_f32(a10, vc); a11 = vmulq_f32(a11, vc);
                a12 = vmulq_f32(a12, vc); a13 = vmulq_f32(a13, vc);
                a14 = vmulq_f32(a14, vc); a15 = vmulq_f32(a15, vc);
#else
                for (int32_t d = 0; d < kHeadDim; ++d) acc[d] *= corr;
#endif
            }
            row_max = new_max;
            float blk_sum = 0.0f;
            j = 0;
#if defined(__aarch64__)
            float32x4_t vnm = vdupq_n_f32(new_max);
            for (; j + 4 <= cnt; j += 4) {
                float32x4_t pv = fast_expq_f32(vsubq_f32(vld1q_f32(scores + j), vnm));
                vst1q_f32(scores + j, pv);
                blk_sum += vaddvq_f32(pv);
            }
#endif
            for (; j < cnt; ++j) {
                float p = fast_expf(scores[j] - new_max);
                scores[j] = p;
                blk_sum += p;
            }
            row_sum += blk_sum;
#if defined(__aarch64__)
            for (int32_t jj = 0; jj < cnt; ++jj) {
                float32x4_t vp = vdupq_n_f32(scores[jj]);
                const uint16_t* vj = v_h + static_cast<size_t>(jb + jj) * kHeadDim;
                float16x8_t v01 = vreinterpretq_f16_u16(vld1q_u16(vj + 0));
                float16x8_t v23 = vreinterpretq_f16_u16(vld1q_u16(vj + 8));
                float16x8_t v45 = vreinterpretq_f16_u16(vld1q_u16(vj + 16));
                float16x8_t v67 = vreinterpretq_f16_u16(vld1q_u16(vj + 24));
                float16x8_t v89 = vreinterpretq_f16_u16(vld1q_u16(vj + 32));
                float16x8_t v1011 = vreinterpretq_f16_u16(vld1q_u16(vj + 40));
                float16x8_t v1213 = vreinterpretq_f16_u16(vld1q_u16(vj + 48));
                float16x8_t v1415 = vreinterpretq_f16_u16(vld1q_u16(vj + 56));
                a0 = vfmaq_f32(a0, vcvt_f32_f16(vget_low_f16(v01)), vp);
                a1 = vfmaq_f32(a1, vcvt_f32_f16(vget_high_f16(v01)), vp);
                a2 = vfmaq_f32(a2, vcvt_f32_f16(vget_low_f16(v23)), vp);
                a3 = vfmaq_f32(a3, vcvt_f32_f16(vget_high_f16(v23)), vp);
                a4 = vfmaq_f32(a4, vcvt_f32_f16(vget_low_f16(v45)), vp);
                a5 = vfmaq_f32(a5, vcvt_f32_f16(vget_high_f16(v45)), vp);
                a6 = vfmaq_f32(a6, vcvt_f32_f16(vget_low_f16(v67)), vp);
                a7 = vfmaq_f32(a7, vcvt_f32_f16(vget_high_f16(v67)), vp);
                a8 = vfmaq_f32(a8, vcvt_f32_f16(vget_low_f16(v89)), vp);
                a9 = vfmaq_f32(a9, vcvt_f32_f16(vget_high_f16(v89)), vp);
                a10 = vfmaq_f32(a10, vcvt_f32_f16(vget_low_f16(v1011)), vp);
                a11 = vfmaq_f32(a11, vcvt_f32_f16(vget_high_f16(v1011)), vp);
                a12 = vfmaq_f32(a12, vcvt_f32_f16(vget_low_f16(v1213)), vp);
                a13 = vfmaq_f32(a13, vcvt_f32_f16(vget_high_f16(v1213)), vp);
                a14 = vfmaq_f32(a14, vcvt_f32_f16(vget_low_f16(v1415)), vp);
                a15 = vfmaq_f32(a15, vcvt_f32_f16(vget_high_f16(v1415)), vp);
            }
#else
            for (int32_t jj = 0; jj < cnt; ++jj) {
                float p = scores[jj];
                const uint16_t* vj = v_h + static_cast<size_t>(jb + jj) * kHeadDim;
                for (int32_t d = 0; d < kHeadDim; ++d) acc[d] += p * fp16_to_fp32_scalar(vj[d]);
            }
#endif
        }
        float inv_sum = row_sum > 0.0f ? (1.0f / row_sum) : 0.0f;
        float* dst = out_base + static_cast<size_t>(i) * kModelDim + head_idx * kHeadDim;
#if defined(__aarch64__)
        float32x4_t vinv = vdupq_n_f32(inv_sum);
        vst1q_f32(dst + 0, vmulq_f32(a0, vinv)); vst1q_f32(dst + 4, vmulq_f32(a1, vinv));
        vst1q_f32(dst + 8, vmulq_f32(a2, vinv)); vst1q_f32(dst + 12, vmulq_f32(a3, vinv));
        vst1q_f32(dst + 16, vmulq_f32(a4, vinv)); vst1q_f32(dst + 20, vmulq_f32(a5, vinv));
        vst1q_f32(dst + 24, vmulq_f32(a6, vinv)); vst1q_f32(dst + 28, vmulq_f32(a7, vinv));
        vst1q_f32(dst + 32, vmulq_f32(a8, vinv)); vst1q_f32(dst + 36, vmulq_f32(a9, vinv));
        vst1q_f32(dst + 40, vmulq_f32(a10, vinv)); vst1q_f32(dst + 44, vmulq_f32(a11, vinv));
        vst1q_f32(dst + 48, vmulq_f32(a12, vinv)); vst1q_f32(dst + 52, vmulq_f32(a13, vinv));
        vst1q_f32(dst + 56, vmulq_f32(a14, vinv)); vst1q_f32(dst + 60, vmulq_f32(a15, vinv));
#else
        for (int32_t d = 0; d < kHeadDim; ++d) dst[d] = acc[d] * inv_sum;
#endif
    }
}

#if defined(__aarch64__)
__attribute__((target("fp16")))
inline float hsum_f16(float16x8_t v) {
    float32x4_t s = vaddq_f32(vcvt_f32_f16(vget_low_f16(v)), vcvt_f32_f16(vget_high_f16(v)));
    return vaddvq_f32(s);
}

__attribute__((target("fp16")))
inline float32x4_t hsum4_f16(float16x8_t d0, float16x8_t d1, float16x8_t d2, float16x8_t d3) {
    float16x8_t s = vpaddq_f16(vpaddq_f16(d0, d1), vpaddq_f16(d2, d3));
    return vpaddq_f32(vcvt_f32_f16(vget_low_f16(s)), vcvt_f32_f16(vget_high_f16(s)));
}

__attribute__((target("fp16")))
inline void add_h16_to_f32(float* dst, float16x8_t v) {
    vst1q_f32(dst + 0, vaddq_f32(vld1q_f32(dst + 0), vcvt_f32_f16(vget_low_f16(v))));
    vst1q_f32(dst + 4, vaddq_f32(vld1q_f32(dst + 4), vcvt_f32_f16(vget_high_f16(v))));
}

__attribute__((target("fp16")))
void flash_attn_head_fp16_asimdhp(
    const float* q_h,
    const uint16_t* k_h,
    const uint16_t* v_h,
    float* out_base,
    int32_t head_idx,
    int32_t seq_len,
    int32_t local_window,
    int32_t cache_offset) {
    constexpr int32_t kBlockK = 64;
    constexpr float kSkipMargin = 9.5f;
    alignas(64) float16_t q_tile[4][kHeadDim];
    alignas(64) float scores[4][kBlockK];
    alignas(64) float16_t p_h16[4][kBlockK];
    alignas(64) float row_acc[4][kHeadDim];

    int32_t i = 0;
    for (; i + 4 <= seq_len; i += 4) {
        for (int32_t q = 0; q < 4; ++q) {
            const float* qi = q_h + static_cast<size_t>(i + q) * kHeadDim;
            for (int32_t d = 0; d < kHeadDim; d += 8) {
                float16x4_t lo = vcvt_f16_f32(vld1q_f32(qi + d));
                float16x4_t hi = vcvt_f16_f32(vld1q_f32(qi + d + 4));
                vst1q_f16(q_tile[q] + d, vcombine_f16(lo, hi));
            }
        }
        const int32_t pos0 = cache_offset + i;
        const int32_t pos3 = pos0 + 3;
        const int32_t j_start_all = std::max(0, pos0 - local_window);
        const int32_t j_end_all = pos3 + 1;
        const int32_t nblk = (j_end_all - j_start_all + kBlockK - 1) / kBlockK;

        float row_max[4] = {-1e30f, -1e30f, -1e30f, -1e30f};
        float row_sum[4] = {0.0f, 0.0f, 0.0f, 0.0f};
        std::memset(row_acc, 0, sizeof(row_acc));

        for (int32_t bi = nblk - 1; bi >= 0; --bi) {
            const int32_t jb = j_start_all + bi * kBlockK;
            const int32_t je = std::min(j_end_all, jb + kBlockK);
            const int32_t cnt = je - jb;
            float blk_max[4] = {-1e30f, -1e30f, -1e30f, -1e30f};

            int32_t j = 0;
            for (; j + 4 <= cnt; j += 4) {
                const float16_t* k0 = reinterpret_cast<const float16_t*>(k_h + static_cast<size_t>(jb + j + 0) * kHeadDim);
                const float16_t* k1 = k0 + kHeadDim;
                const float16_t* k2 = k1 + kHeadDim;
                const float16_t* k3 = k2 + kHeadDim;
                __builtin_prefetch(k0 + 512, 0, 0);
                float16x8_t d00 = vdupq_n_f16(0.0f), d01 = vdupq_n_f16(0.0f), d02 = vdupq_n_f16(0.0f), d03 = vdupq_n_f16(0.0f);
                float16x8_t d10 = vdupq_n_f16(0.0f), d11 = vdupq_n_f16(0.0f), d12 = vdupq_n_f16(0.0f), d13 = vdupq_n_f16(0.0f);
                float16x8_t d20 = vdupq_n_f16(0.0f), d21 = vdupq_n_f16(0.0f), d22 = vdupq_n_f16(0.0f), d23 = vdupq_n_f16(0.0f);
                float16x8_t d30 = vdupq_n_f16(0.0f), d31 = vdupq_n_f16(0.0f), d32 = vdupq_n_f16(0.0f), d33 = vdupq_n_f16(0.0f);
                for (int32_t d = 0; d < kHeadDim; d += 8) {
                    float16x8_t kv0 = vld1q_f16(k0 + d);
                    float16x8_t kv1 = vld1q_f16(k1 + d);
                    float16x8_t kv2 = vld1q_f16(k2 + d);
                    float16x8_t kv3 = vld1q_f16(k3 + d);
                    float16x8_t qv = vld1q_f16(q_tile[0] + d);
                    d00 = vfmaq_f16(d00, qv, kv0); d01 = vfmaq_f16(d01, qv, kv1);
                    d02 = vfmaq_f16(d02, qv, kv2); d03 = vfmaq_f16(d03, qv, kv3);
                    qv = vld1q_f16(q_tile[1] + d);
                    d10 = vfmaq_f16(d10, qv, kv0); d11 = vfmaq_f16(d11, qv, kv1);
                    d12 = vfmaq_f16(d12, qv, kv2); d13 = vfmaq_f16(d13, qv, kv3);
                    qv = vld1q_f16(q_tile[2] + d);
                    d20 = vfmaq_f16(d20, qv, kv0); d21 = vfmaq_f16(d21, qv, kv1);
                    d22 = vfmaq_f16(d22, qv, kv2); d23 = vfmaq_f16(d23, qv, kv3);
                    qv = vld1q_f16(q_tile[3] + d);
                    d30 = vfmaq_f16(d30, qv, kv0); d31 = vfmaq_f16(d31, qv, kv1);
                    d32 = vfmaq_f16(d32, qv, kv2); d33 = vfmaq_f16(d33, qv, kv3);
                }
                vst1q_f32(scores[0] + j, hsum4_f16(d00, d01, d02, d03));
                vst1q_f32(scores[1] + j, hsum4_f16(d10, d11, d12, d13));
                vst1q_f32(scores[2] + j, hsum4_f16(d20, d21, d22, d23));
                vst1q_f32(scores[3] + j, hsum4_f16(d30, d31, d32, d33));
            }
            for (; j < cnt; ++j) {
                const float16_t* k0 = reinterpret_cast<const float16_t*>(k_h + static_cast<size_t>(jb + j) * kHeadDim);
                float16x8_t d0 = vdupq_n_f16(0.0f), d1 = vdupq_n_f16(0.0f);
                float16x8_t d2 = vdupq_n_f16(0.0f), d3 = vdupq_n_f16(0.0f);
                for (int32_t d = 0; d < kHeadDim; d += 8) {
                    float16x8_t kv0 = vld1q_f16(k0 + d);
                    d0 = vfmaq_f16(d0, vld1q_f16(q_tile[0] + d), kv0);
                    d1 = vfmaq_f16(d1, vld1q_f16(q_tile[1] + d), kv0);
                    d2 = vfmaq_f16(d2, vld1q_f16(q_tile[2] + d), kv0);
                    d3 = vfmaq_f16(d3, vld1q_f16(q_tile[3] + d), kv0);
                }
                scores[0][j] = hsum_f16(d0);
                scores[1][j] = hsum_f16(d1);
                scores[2][j] = hsum_f16(d2);
                scores[3][j] = hsum_f16(d3);
            }

            const bool edge_blk = (jb < pos3 - local_window) || (je > pos0 + 1);
            bool active[4] = {false, false, false, false};
            for (int32_t q = 0; q < 4; ++q) {
                const int32_t pq = pos0 + q;
                const int32_t qs = std::max(0, pq - local_window);
                const int32_t qe = pq + 1;
                if (edge_blk) {
                    for (int32_t jj = 0; jj < cnt; ++jj) {
                        int32_t kp = jb + jj;
                        if (kp < qs || kp >= qe) {
                            scores[q][jj] = -1e30f;
                        } else if (scores[q][jj] > blk_max[q]) {
                            blk_max[q] = scores[q][jj];
                        }
                    }
                } else {
                    float32x4_t vm0 = vdupq_n_f32(-1e30f);
                    float32x4_t vm1 = vdupq_n_f32(-1e30f);
                    int32_t jj = 0;
                    for (; jj + 8 <= cnt; jj += 8) {
                        vm0 = vmaxq_f32(vm0, vld1q_f32(scores[q] + jj));
                        vm1 = vmaxq_f32(vm1, vld1q_f32(scores[q] + jj + 4));
                    }
                    float m = vmaxvq_f32(vmaxq_f32(vm0, vm1));
                    for (; jj < cnt; ++jj) {
                        if (scores[q][jj] > m) m = scores[q][jj];
                    }
                    blk_max[q] = m;
                }
                if (blk_max[q] <= -1e29f || (row_sum[q] > 0.0f && blk_max[q] < row_max[q] - kSkipMargin)) {
                    continue;
                }
                active[q] = true;
                float new_max = std::max(row_max[q], blk_max[q]);
                if (new_max > row_max[q] && row_sum[q] > 0.0f) {
                    float corr = fast_expf(row_max[q] - new_max);
                    row_sum[q] *= corr;
                    float32x4_t vc = vdupq_n_f32(corr);
                    for (int32_t d = 0; d < kHeadDim; d += 4) {
                        vst1q_f32(row_acc[q] + d, vmulq_f32(vld1q_f32(row_acc[q] + d), vc));
                    }
                }
                row_max[q] = new_max;
                float blk_sum = 0.0f;
                float32x4_t vnm = vdupq_n_f32(new_max);
                int32_t jj = 0;
                for (; jj + 8 <= cnt; jj += 8) {
                    float32x4_t p0 = fast_expq_f32(vsubq_f32(vld1q_f32(scores[q] + jj), vnm));
                    float32x4_t p1 = fast_expq_f32(vsubq_f32(vld1q_f32(scores[q] + jj + 4), vnm));
                    blk_sum += vaddvq_f32(vaddq_f32(p0, p1));
                    vst1q_f16(p_h16[q] + jj, vcombine_f16(vcvt_f16_f32(p0), vcvt_f16_f32(p1)));
                }
                for (; jj < cnt; ++jj) {
                    float p = scores[q][jj] <= -1e29f ? 0.0f : fast_expf(scores[q][jj] - new_max);
                    blk_sum += p;
                    p_h16[q][jj] = static_cast<float16_t>(p);
                }
                row_sum[q] += blk_sum;
            }

            for (int32_t qb = 0; qb < 4; qb += 2) {
                const bool a0 = active[qb];
                const bool a1 = active[qb + 1];
                if (!a0 && !a1) continue;
                if (a0 && a1) {
                    float16x8_t a00 = vdupq_n_f16(0.0f), a01 = vdupq_n_f16(0.0f), a02 = vdupq_n_f16(0.0f), a03 = vdupq_n_f16(0.0f);
                    float16x8_t a04 = vdupq_n_f16(0.0f), a05 = vdupq_n_f16(0.0f), a06 = vdupq_n_f16(0.0f), a07 = vdupq_n_f16(0.0f);
                    float16x8_t a10 = vdupq_n_f16(0.0f), a11 = vdupq_n_f16(0.0f), a12 = vdupq_n_f16(0.0f), a13 = vdupq_n_f16(0.0f);
                    float16x8_t a14 = vdupq_n_f16(0.0f), a15 = vdupq_n_f16(0.0f), a16 = vdupq_n_f16(0.0f), a17 = vdupq_n_f16(0.0f);
                    const float16_t* pq0 = p_h16[qb];
                    const float16_t* pq1 = p_h16[qb + 1];
                    int32_t jj = 0;
                    for (; jj + 8 <= cnt; jj += 8) {
                        float16x8_t vp0 = vld1q_f16(pq0 + jj);
                        float16x8_t vp1 = vld1q_f16(pq1 + jj);
                        const float16_t* vb = reinterpret_cast<const float16_t*>(v_h + static_cast<size_t>(jb + jj) * kHeadDim);
#define MERIDIAN_PV2_STEP(LANE) \
                        do { \
                            const float16_t* vj = vb + (LANE) * kHeadDim; \
                            __builtin_prefetch(vj + 256, 0, 0); \
                            float16x8_t v0 = vld1q_f16(vj + 0); \
                            float16x8_t v1 = vld1q_f16(vj + 8); \
                            float16x8_t v2 = vld1q_f16(vj + 16); \
                            float16x8_t v3 = vld1q_f16(vj + 24); \
                            a00 = vfmaq_laneq_f16(a00, v0, vp0, LANE); a10 = vfmaq_laneq_f16(a10, v0, vp1, LANE); \
                            a01 = vfmaq_laneq_f16(a01, v1, vp0, LANE); a11 = vfmaq_laneq_f16(a11, v1, vp1, LANE); \
                            a02 = vfmaq_laneq_f16(a02, v2, vp0, LANE); a12 = vfmaq_laneq_f16(a12, v2, vp1, LANE); \
                            a03 = vfmaq_laneq_f16(a03, v3, vp0, LANE); a13 = vfmaq_laneq_f16(a13, v3, vp1, LANE); \
                            float16x8_t v4 = vld1q_f16(vj + 32); \
                            float16x8_t v5 = vld1q_f16(vj + 40); \
                            float16x8_t v6 = vld1q_f16(vj + 48); \
                            float16x8_t v7 = vld1q_f16(vj + 56); \
                            a04 = vfmaq_laneq_f16(a04, v4, vp0, LANE); a14 = vfmaq_laneq_f16(a14, v4, vp1, LANE); \
                            a05 = vfmaq_laneq_f16(a05, v5, vp0, LANE); a15 = vfmaq_laneq_f16(a15, v5, vp1, LANE); \
                            a06 = vfmaq_laneq_f16(a06, v6, vp0, LANE); a16 = vfmaq_laneq_f16(a16, v6, vp1, LANE); \
                            a07 = vfmaq_laneq_f16(a07, v7, vp0, LANE); a17 = vfmaq_laneq_f16(a17, v7, vp1, LANE); \
                        } while (0)
                        MERIDIAN_PV2_STEP(0); MERIDIAN_PV2_STEP(1);
                        MERIDIAN_PV2_STEP(2); MERIDIAN_PV2_STEP(3);
                        MERIDIAN_PV2_STEP(4); MERIDIAN_PV2_STEP(5);
                        MERIDIAN_PV2_STEP(6); MERIDIAN_PV2_STEP(7);
#undef MERIDIAN_PV2_STEP
                    }
                    for (; jj < cnt; ++jj) {
                        const float16_t* vj = reinterpret_cast<const float16_t*>(v_h + static_cast<size_t>(jb + jj) * kHeadDim);
                        float16x8_t p0 = vdupq_n_f16(pq0[jj]);
                        float16x8_t p1 = vdupq_n_f16(pq1[jj]);
                        float16x8_t v0 = vld1q_f16(vj + 0), v1 = vld1q_f16(vj + 8);
                        float16x8_t v2 = vld1q_f16(vj + 16), v3 = vld1q_f16(vj + 24);
                        a00 = vfmaq_f16(a00, v0, p0); a10 = vfmaq_f16(a10, v0, p1);
                        a01 = vfmaq_f16(a01, v1, p0); a11 = vfmaq_f16(a11, v1, p1);
                        a02 = vfmaq_f16(a02, v2, p0); a12 = vfmaq_f16(a12, v2, p1);
                        a03 = vfmaq_f16(a03, v3, p0); a13 = vfmaq_f16(a13, v3, p1);
                        float16x8_t v4 = vld1q_f16(vj + 32), v5 = vld1q_f16(vj + 40);
                        float16x8_t v6 = vld1q_f16(vj + 48), v7 = vld1q_f16(vj + 56);
                        a04 = vfmaq_f16(a04, v4, p0); a14 = vfmaq_f16(a14, v4, p1);
                        a05 = vfmaq_f16(a05, v5, p0); a15 = vfmaq_f16(a15, v5, p1);
                        a06 = vfmaq_f16(a06, v6, p0); a16 = vfmaq_f16(a16, v6, p1);
                        a07 = vfmaq_f16(a07, v7, p0); a17 = vfmaq_f16(a17, v7, p1);
                    }
                    add_h16_to_f32(row_acc[qb] + 0, a00); add_h16_to_f32(row_acc[qb] + 8, a01);
                    add_h16_to_f32(row_acc[qb] + 16, a02); add_h16_to_f32(row_acc[qb] + 24, a03);
                    add_h16_to_f32(row_acc[qb] + 32, a04); add_h16_to_f32(row_acc[qb] + 40, a05);
                    add_h16_to_f32(row_acc[qb] + 48, a06); add_h16_to_f32(row_acc[qb] + 56, a07);
                    add_h16_to_f32(row_acc[qb + 1] + 0, a10); add_h16_to_f32(row_acc[qb + 1] + 8, a11);
                    add_h16_to_f32(row_acc[qb + 1] + 16, a12); add_h16_to_f32(row_acc[qb + 1] + 24, a13);
                    add_h16_to_f32(row_acc[qb + 1] + 32, a14); add_h16_to_f32(row_acc[qb + 1] + 40, a15);
                    add_h16_to_f32(row_acc[qb + 1] + 48, a16); add_h16_to_f32(row_acc[qb + 1] + 56, a17);
                } else {
                    const int32_t qs = a0 ? qb : (qb + 1);
                    float16x8_t a00 = vdupq_n_f16(0.0f), a01 = vdupq_n_f16(0.0f), a02 = vdupq_n_f16(0.0f), a03 = vdupq_n_f16(0.0f);
                    float16x8_t a04 = vdupq_n_f16(0.0f), a05 = vdupq_n_f16(0.0f), a06 = vdupq_n_f16(0.0f), a07 = vdupq_n_f16(0.0f);
                    const float16_t* pq = p_h16[qs];
                    for (int32_t jj = 0; jj < cnt; ++jj) {
                        const float16_t* vj = reinterpret_cast<const float16_t*>(v_h + static_cast<size_t>(jb + jj) * kHeadDim);
                        float16x8_t p0 = vdupq_n_f16(pq[jj]);
                        a00 = vfmaq_f16(a00, vld1q_f16(vj + 0), p0);
                        a01 = vfmaq_f16(a01, vld1q_f16(vj + 8), p0);
                        a02 = vfmaq_f16(a02, vld1q_f16(vj + 16), p0);
                        a03 = vfmaq_f16(a03, vld1q_f16(vj + 24), p0);
                        a04 = vfmaq_f16(a04, vld1q_f16(vj + 32), p0);
                        a05 = vfmaq_f16(a05, vld1q_f16(vj + 40), p0);
                        a06 = vfmaq_f16(a06, vld1q_f16(vj + 48), p0);
                        a07 = vfmaq_f16(a07, vld1q_f16(vj + 56), p0);
                    }
                    add_h16_to_f32(row_acc[qs] + 0, a00); add_h16_to_f32(row_acc[qs] + 8, a01);
                    add_h16_to_f32(row_acc[qs] + 16, a02); add_h16_to_f32(row_acc[qs] + 24, a03);
                    add_h16_to_f32(row_acc[qs] + 32, a04); add_h16_to_f32(row_acc[qs] + 40, a05);
                    add_h16_to_f32(row_acc[qs] + 48, a06); add_h16_to_f32(row_acc[qs] + 56, a07);
                }
            }
        }

        for (int32_t q = 0; q < 4; ++q) {
            float inv_sum = row_sum[q] > 0.0f ? (1.0f / row_sum[q]) : 0.0f;
            float32x4_t vinv = vdupq_n_f32(inv_sum);
            float* dst = out_base + static_cast<size_t>(i + q) * kModelDim + head_idx * kHeadDim;
            for (int32_t d = 0; d < kHeadDim; d += 4) {
                vst1q_f32(dst + d, vmulq_f32(vld1q_f32(row_acc[q] + d), vinv));
            }
        }
    }

    if (i < seq_len) {
        flash_attn_head_fp16(
            q_h + static_cast<size_t>(i) * kHeadDim,
            k_h,
            v_h,
            out_base + static_cast<size_t>(i) * kModelDim,
            head_idx,
            seq_len - i,
            local_window,
            cache_offset + i);
    }
}
#endif

}

void NativeCodecEngine::free_linear(LinearWeight& lw) {
    std::free(lw.fp32); lw.fp32 = nullptr;
    std::free(lw.fp16); lw.fp16 = nullptr;
    std::free(lw.i8); lw.i8 = nullptr;
    std::free(lw.scales); lw.scales = nullptr;
}

NativeCodecEngine::~NativeCodecEngine() {
    for (auto& st : stages_) {
        free_linear(st.input_proj);
        free_linear(st.output_proj);
        for (auto& ly : st.layers) {
            free_linear(ly.in_proj);
            free_linear(ly.out_proj);
            free_linear(ly.ffn0);
            free_linear(ly.ffn2);
        }
    }
}

void NativeCodecEngine::ensure_rope_capacity(int32_t max_pos) {
    if (max_pos <= rope_cap_) return;
    int32_t new_cap = std::max(max_pos, rope_cap_ > 0 ? rope_cap_ * 2 : 8192);
    constexpr int32_t kHalf = kHeadDim / 2;
    rope_cos_lut_.resize(static_cast<size_t>(new_cap) * kHalf);
    rope_sin_lut_.resize(static_cast<size_t>(new_cap) * kHalf);
    float inv_freq[kHalf];
    const float kLogBase = -std::log(10000.0f) * 2.0f / static_cast<float>(kHeadDim);
    for (int32_t k = 0; k < kHalf; ++k) {
        inv_freq[k] = std::exp(static_cast<float>(k) * kLogBase);
    }
    for (int32_t pos = rope_cap_; pos < new_cap; ++pos) {
        float* cp = rope_cos_lut_.data() + static_cast<size_t>(pos) * kHalf;
        float* sp = rope_sin_lut_.data() + static_cast<size_t>(pos) * kHalf;
        float fp = static_cast<float>(pos);
        for (int32_t k = 0; k < kHalf; ++k) {
            float ang = fp * inv_freq[k];
            cp[k] = std::cos(ang);
            sp[k] = std::sin(ang);
        }
    }
    rope_cap_ = new_cap;
}

NativeCodecEngine::NativeCodecEngine(const std::string& onnx_path)
    : has_sdot_(detect_sdot()), has_i8mm_(detect_i8mm()), has_fphp_(detect_fphp()) {
    std::ifstream ifs(onnx_path, std::ios::binary | std::ios::ate);
    if (!ifs.is_open()) {
        error_ = "open failed";
        return;
    }
    std::streamsize sz = ifs.tellg();
    if (sz <= 0) {
        error_ = "empty file";
        return;
    }
    std::vector<uint8_t> raw(static_cast<size_t>(sz));
    ifs.seekg(0, std::ios::beg);
    if (!ifs.read(reinterpret_cast<char*>(raw.data()), sz)) {
        error_ = "read failed";
        return;
    }

    std::unordered_map<std::string, ParsedTensor> tensors;
    std::unordered_map<std::string, ParsedNode> nodes;
    if (!parse_onnx_model(raw.data(), raw.size(), tensors, nodes)) {
        error_ = "parse failed";
        return;
    }

    std::string base_dir;
    const size_t slash = onnx_path.find_last_of('/');
    if (slash != std::string::npos) {
        base_dir = onnx_path.substr(0, slash + 1);
    }
    std::unordered_map<std::string, std::vector<uint8_t>> ext_files;
    for (auto& kv : tensors) {
        ParsedTensor& t = kv.second;
        if (!t.external) continue;
        if (t.ext_location.empty() || t.ext_location.find("..") != std::string::npos || t.ext_location.find('/') != std::string::npos) {
            error_ = "bad external location";
            return;
        }
        auto it = ext_files.find(t.ext_location);
        if (it == ext_files.end()) {
            std::ifstream efs(base_dir + t.ext_location, std::ios::binary | std::ios::ate);
            if (!efs.is_open()) {
                error_ = "open external failed: " + t.ext_location;
                return;
            }
            const std::streamsize esz = efs.tellg();
            if (esz <= 0) {
                error_ = "empty external: " + t.ext_location;
                return;
            }
            std::vector<uint8_t> ebuf(static_cast<size_t>(esz));
            efs.seekg(0, std::ios::beg);
            if (!efs.read(reinterpret_cast<char*>(ebuf.data()), esz)) {
                error_ = "read external failed: " + t.ext_location;
                return;
            }
            it = ext_files.emplace(t.ext_location, std::move(ebuf)).first;
        }
        const std::vector<uint8_t>& ebuf = it->second;
        const size_t elen = t.ext_length > 0 ? t.ext_length : (t.ext_offset <= ebuf.size() ? ebuf.size() - t.ext_offset : 0);
        if (t.ext_offset > ebuf.size() || elen > ebuf.size() - t.ext_offset) {
            error_ = "external bounds: " + t.name;
            return;
        }
        t.raw_ptr = ebuf.data() + t.ext_offset;
        t.raw_len = elen;
    }

    auto get_fp32 = [&](const std::string& name, std::vector<float>& dst, size_t count) -> bool {
        auto it = tensors.find(name);
        if (it == tensors.end()) {
            error_ = "missing tensor: " + name;
            return false;
        }
        if (!extract_fp32(it->second, dst, count)) {
            error_ = "bad fp32 tensor: " + name;
            return false;
        }
        return true;
    };

    auto load_linear = [&](const std::string& node_substr, LinearWeight& lw, bool fuse_stereo_mono, bool allow_fp16_pack) -> bool {
        const ParsedNode* found = nullptr;
        for (const auto& kv : nodes) {
            if ((kv.second.op_type == "MatMul" || kv.second.op_type == "MatMulInteger") &&
                kv.first.find(node_substr) != std::string::npos) {
                found = &kv.second;
                break;
            }
        }
        if (!found || found->inputs.size() < 2) {
            error_ = "missing matmul node: " + node_substr;
            return false;
        }
        const std::string& wname = found->inputs[1];
        auto wit = tensors.find(wname);
        if (wit == tensors.end() || wit->second.dims.size() != 2) {
            error_ = "missing weight tensor: " + wname;
            return false;
        }
        int32_t k_dim = static_cast<int32_t>(wit->second.dims[0]);
        int32_t n_raw = static_cast<int32_t>(wit->second.dims[1]);
        int32_t n_dim = fuse_stereo_mono ? (n_raw / 2) : n_raw;
        std::vector<float> w_kn;
        bool is_quant = (found->op_type == "MatMulInteger");
        if (!is_quant) {
            if (!extract_fp32(wit->second, w_kn, static_cast<size_t>(k_dim) * n_raw)) {
                error_ = "bad fp32 matmul weight: " + wname;
                return false;
            }
        } else {
            const std::string suffix = "_quantized";
            if (wname.size() <= suffix.size() || wname.compare(wname.size() - suffix.size(), suffix.size(), suffix) != 0) {
                error_ = "unexpected quant weight name: " + wname;
                return false;
            }
            std::string prefix = wname.substr(0, wname.size() - suffix.size());
            std::vector<float> q_f, sc_f, zp_f;
            if (!extract_int_as_fp32(wit->second, q_f, static_cast<size_t>(k_dim) * n_raw)) {
                error_ = "bad int weight: " + wname;
                return false;
            }
            if (!get_fp32(prefix + "_scale", sc_f, static_cast<size_t>(n_raw))) return false;
            auto zpit = tensors.find(prefix + "_zero_point");
            if (zpit == tensors.end() || !extract_int_as_fp32(zpit->second, zp_f, static_cast<size_t>(n_raw))) {
                error_ = "bad zero_point: " + prefix;
                return false;
            }
            w_kn.resize(static_cast<size_t>(k_dim) * n_raw);
            for (int32_t k = 0; k < k_dim; ++k) {
                for (int32_t n = 0; n < n_raw; ++n) {
                    size_t idx = static_cast<size_t>(k) * n_raw + n;
                    w_kn[idx] = (q_f[idx] - zp_f[n]) * sc_f[n];
                }
            }
        }

        std::vector<float> w_nk(static_cast<size_t>(n_dim) * k_dim);
        if (fuse_stereo_mono) {
            for (int32_t n = 0; n < n_dim; ++n) {
                for (int32_t k = 0; k < k_dim; ++k) {
                    float v0 = w_kn[static_cast<size_t>(k) * n_raw + (2 * n + 0)];
                    float v1 = w_kn[static_cast<size_t>(k) * n_raw + (2 * n + 1)];
                    w_nk[static_cast<size_t>(n) * k_dim + k] = 0.5f * (v0 + v1);
                }
            }
        } else {
            for (int32_t n = 0; n < n_dim; ++n) {
                for (int32_t k = 0; k < k_dim; ++k) {
                    w_nk[static_cast<size_t>(n) * k_dim + k] = w_kn[static_cast<size_t>(k) * n_raw + n];
                }
            }
        }

        lw.in_dim = k_dim;
        lw.out_dim = n_dim;
        lw.quantized = is_quant;
        if (is_quant) has_quantized_ = true;
        lw.packed_fp16 = false;
        if (!is_quant) {
            if (allow_fp16_pack && has_fphp_ && (n_dim % 8 == 0) && (k_dim % 8 == 0)) {
                lw.packed_fp16 = true;
                lw.fp16 = static_cast<uint16_t*>(alloc64(static_cast<size_t>(n_dim) * k_dim * sizeof(uint16_t)));
                if (!lw.fp16) { error_ = "oom"; return false; }
                const int32_t n_tiles = n_dim / 8;
                const size_t tile_stride = static_cast<size_t>(k_dim) * 8;
                for (int32_t nt = 0; nt < n_tiles; ++nt) {
                    uint16_t* dst = lw.fp16 + static_cast<size_t>(nt) * tile_stride;
                    for (int32_t k = 0; k < k_dim; ++k) {
                        for (int32_t lane = 0; lane < 8; ++lane) {
                            dst[static_cast<size_t>(k) * 8 + lane] =
                                fp32_to_fp16_scalar(w_nk[static_cast<size_t>(nt * 8 + lane) * k_dim + k]);
                        }
                    }
                }
            } else {
                lw.fp32 = static_cast<float*>(alloc64(w_nk.size() * sizeof(float)));
                if (!lw.fp32) { error_ = "oom"; return false; }
                std::memcpy(lw.fp32, w_nk.data(), w_nk.size() * sizeof(float));
            }
        } else {
            lw.scales = static_cast<float*>(alloc64(static_cast<size_t>(n_dim) * sizeof(float)));
            if (!lw.scales) { error_ = "oom"; return false; }
            std::vector<int8_t> q_nk(static_cast<size_t>(n_dim) * k_dim);
            for (int32_t n = 0; n < n_dim; ++n) {
                const float* row = w_nk.data() + static_cast<size_t>(n) * k_dim;
                float amax = 0.0f;
                for (int32_t k = 0; k < k_dim; ++k) {
                    float v = std::fabs(row[k]);
                    if (v > amax) amax = v;
                }
                float sc = amax > 0.0f ? (amax / 127.0f) : 1.0f;
                float inv = amax > 0.0f ? (127.0f / amax) : 0.0f;
                lw.scales[n] = sc;
                int8_t* qrow = q_nk.data() + static_cast<size_t>(n) * k_dim;
                for (int32_t k = 0; k < k_dim; ++k) {
                    int32_t q = static_cast<int32_t>(std::lrintf(row[k] * inv));
                    if (q > 127) q = 127;
                    if (q < -127) q = -127;
                    qrow[k] = static_cast<int8_t>(q);
                }
            }
            lw.i8 = static_cast<int8_t*>(alloc64(q_nk.size()));
            if (!lw.i8) { error_ = "oom"; return false; }
            if (has_i8mm_ && (n_dim % 2 == 0) && (k_dim % 8 == 0) && (k_dim <= 1024)) {
                lw.packed_i8mm = true;
                int32_t n_tiles = n_dim / 2;
                int32_t k_tiles = k_dim / 8;
                size_t tile_stride = static_cast<size_t>(k_tiles) * 16;
                for (int32_t nt = 0; nt < n_tiles; ++nt) {
                    const int8_t* r0 = q_nk.data() + static_cast<size_t>(2 * nt + 0) * k_dim;
                    const int8_t* r1 = q_nk.data() + static_cast<size_t>(2 * nt + 1) * k_dim;
                    int8_t* dst = lw.i8 + static_cast<size_t>(nt) * tile_stride;
                    for (int32_t kt = 0; kt < k_tiles; ++kt) {
                        std::memcpy(dst + kt * 16 + 0, r0 + kt * 8, 8);
                        std::memcpy(dst + kt * 16 + 8, r1 + kt * 8, 8);
                    }
                }
            } else {
                lw.packed_i8mm = false;
                std::memcpy(lw.i8, q_nk.data(), q_nk.size());
            }
        }
        return true;
    };

    quantizers_.clear();
    std::vector<float> running_bias(kRvqHidden, 0.0f);
    rvq_bias_sum_.clear();
    for (int32_t q = 0; q < kMaxQuantizers; ++q) {
        std::string cb_name = "model.quantizer.quantizers." + std::to_string(q) + ".codebook.weight";
        if (tensors.find(cb_name) == tensors.end()) {
            break;
        }
        QuantizerWeights qw;
        if (!get_fp32(cb_name, qw.codebook, static_cast<size_t>(kCodebookSize) * kCodeDim)) return;
        std::string conv_name = (q == 0) ? "/out_proj/Conv" : ("/out_proj_" + std::to_string(q) + "/Conv");
        auto nit = nodes.find(conv_name);
        if (nit == nodes.end() || nit->second.inputs.size() < 3) {
            error_ = "missing conv: " + conv_name;
            return;
        }
        std::vector<float> out_proj_raw;
        if (!get_fp32(nit->second.inputs[1], out_proj_raw, static_cast<size_t>(kRvqHidden) * kCodeDim)) return;
        qw.out_proj_t.resize(static_cast<size_t>(kCodeDim) * kRvqHidden);
        for (int32_t o = 0; o < kRvqHidden; ++o) {
            for (int32_t c = 0; c < kCodeDim; ++c) {
                qw.out_proj_t[static_cast<size_t>(c) * kRvqHidden + o] =
                    out_proj_raw[static_cast<size_t>(o) * kCodeDim + c];
            }
        }
        std::vector<float> bias;
        if (!get_fp32(nit->second.inputs[2], bias, kRvqHidden)) return;
        for (int32_t i = 0; i < kRvqHidden; ++i) running_bias[i] += bias[i];
        rvq_bias_sum_.insert(rvq_bias_sum_.end(), running_bias.begin(), running_bias.end());
        quantizers_.push_back(std::move(qw));
    }
    if (quantizers_.empty()) {
        error_ = "no quantizers found";
        return;
    }

    auto out_conv_it = nodes.find("/output_proj/Conv");
    if (out_conv_it == nodes.end() || out_conv_it->second.inputs.size() < 3) {
        error_ = "missing /output_proj/Conv";
        return;
    }
    if (!get_fp32(out_conv_it->second.inputs[1], rvq_out_w_, static_cast<size_t>(kRvqOut) * kRvqHidden)) return;
    if (!get_fp32(out_conv_it->second.inputs[2], rvq_out_b_, kRvqOut)) return;

    struct StageSpec {
        const char* name;
        int32_t up_factor;
        int32_t num_layers;
        int32_t local_window;
        bool fuse_mono;
    };
    const StageSpec specs[4] = {
        {"decoder.1", 4, 4, 499, false},
        {"decoder.3", 2, 2, 799, false},
        {"decoder.5", 2, 2, 1199, false},
        {"decoder.7", 2, 4, 1599, true},
    };
    stages_.resize(4);
    for (int32_t s = 0; s < 4; ++s) {
        auto& st = stages_[s];
        st.up_factor = specs[s].up_factor;
        st.local_window = specs[s].local_window;
        std::string sname = specs[s].name;
        if (!load_linear("/" + sname + "/input_proj/", st.input_proj, false, false)) return;
        if (!load_linear("/" + sname + "/output_proj/", st.output_proj, specs[s].fuse_mono, false)) return;
        st.layers.resize(specs[s].num_layers);
        for (int32_t l = 0; l < specs[s].num_layers; ++l) {
            auto& ly = st.layers[l];
            std::string tp = "model." + sname + ".transformer.layers." + std::to_string(l);
            std::string np = "/" + sname + "/transformer/layers." + std::to_string(l);
            if (!get_fp32(tp + ".norm1.weight", ly.norm1_w, kModelDim)) return;
            if (!get_fp32(tp + ".norm1.bias", ly.norm1_b, kModelDim)) return;
            if (!get_fp32(tp + ".norm2.weight", ly.norm2_w, kModelDim)) return;
            if (!get_fp32(tp + ".norm2.bias", ly.norm2_b, kModelDim)) return;
            if (!get_fp32(tp + ".layer_scale_1.scale", ly.scale1, kModelDim)) return;
            if (!get_fp32(tp + ".layer_scale_2.scale", ly.scale2, kModelDim)) return;
            if (!load_linear(np + "/self_attn/in_proj/", ly.in_proj, false, true)) return;
            if (!load_linear(np + "/self_attn/out_proj/", ly.out_proj, false, true)) return;
            if (!load_linear(np + "/ffn/ffn.0/", ly.ffn0, false, true)) return;
            if (!load_linear(np + "/ffn/ffn.2/", ly.ffn2, false, true)) return;
        }
    }

    ensure_rope_capacity(8192);
    valid_ = true;
}

bool NativeCodecEngine::decode(
    const int32_t* codes,
    int32_t num_frames,
    int32_t codebooks,
    float* out_mono,
    int32_t out_capacity) {
    reset_stream();
    return decode_stream(codes, num_frames, codebooks, out_mono, out_capacity, true);
}

void NativeCodecEngine::reset_stream() {
    for (auto& st : stages_) {
        st.stream_pos = 0;
        st.cache_len = 0;
        if (st.kv_cap > st.local_window + 1024) {
            for (auto& ly : st.layers) {
                std::vector<uint16_t>().swap(ly.k_cache);
                std::vector<uint16_t>().swap(ly.v_cache);
            }
            st.kv_cap = 0;
        }
    }
    constexpr size_t kMaxScratch = 512 * 1024;
    if (buf_a_.capacity() > kMaxScratch) std::vector<float>().swap(buf_a_);
    if (buf_b_.capacity() > kMaxScratch) std::vector<float>().swap(buf_b_);
    if (buf_norm_.capacity() > kMaxScratch) std::vector<float>().swap(buf_norm_);
    if (buf_qkv_.capacity() > kMaxScratch) std::vector<float>().swap(buf_qkv_);
    if (buf_q_.capacity() > kMaxScratch) std::vector<float>().swap(buf_q_);
    if (buf_attn_.capacity() > kMaxScratch) std::vector<float>().swap(buf_attn_);
    if (buf_ffn_.capacity() > kMaxScratch) std::vector<float>().swap(buf_ffn_);
    if (buf_qi8_.capacity() > kMaxScratch) std::vector<int8_t>().swap(buf_qi8_);
    if (buf_f16_.capacity() > kMaxScratch) std::vector<uint16_t>().swap(buf_f16_);
}

bool NativeCodecEngine::decode_stream(
    const int32_t* codes,
    int32_t num_frames,
    int32_t codebooks,
    float* out_mono,
    int32_t out_capacity,
    bool use_fast_pool) {
    const int32_t max_q = static_cast<int32_t>(quantizers_.size());
    if (!valid_ || !codes || !out_mono || num_frames <= 0 || codebooks < 1 || max_q < 1) {
        return false;
    }
    const int32_t active_q = std::min(codebooks, max_q);
    const int32_t total_samples = num_frames * 3840;
    if (out_capacity < total_samples) {
        return false;
    }

    auto& pool = use_fast_pool ? MeridianThreadPool::shared() : MeridianThreadPool::codec_pool();
    const int32_t nt = std::max(1, pool.num_threads());

    buf_a_.resize(static_cast<size_t>(num_frames) * kRvqHidden);
    for (int32_t t = 0; t < num_frames; ++t) {
        float* dst = buf_a_.data() + static_cast<size_t>(t) * kRvqHidden;
        int32_t frame_q = 0;
        while (frame_q < active_q) {
            int32_t c0 = codes[static_cast<size_t>(t) * codebooks + frame_q];
            if (c0 < 0 || c0 >= kCodebookSize) break;
            ++frame_q;
        }
        if (frame_q <= 0) {
            std::memset(dst, 0, kRvqHidden * sizeof(float));
            continue;
        }
        const float* rvq_bias_ptr = rvq_bias_sum_.data() + static_cast<size_t>(frame_q - 1) * kRvqHidden;
        std::memcpy(dst, rvq_bias_ptr, kRvqHidden * sizeof(float));
        for (int32_t q = 0; q < frame_q; ++q) {
            int32_t code = codes[static_cast<size_t>(t) * codebooks + q];
            const float* emb = quantizers_[q].codebook.data() + static_cast<size_t>(code) * kCodeDim;
            const float* wt = quantizers_[q].out_proj_t.data();
            for (int32_t c = 0; c < kCodeDim; ++c) {
                const float e = emb[c];
                const float* wrow = wt + static_cast<size_t>(c) * kRvqHidden;
                int32_t o = 0;
#if defined(VIENEU_CODEC_NEON)
                float32x4_t ve = vdupq_n_f32(e);
                for (; o + 16 <= kRvqHidden; o += 16) {
                    vst1q_f32(dst + o + 0, vfmaq_f32(vld1q_f32(dst + o + 0), vld1q_f32(wrow + o + 0), ve));
                    vst1q_f32(dst + o + 4, vfmaq_f32(vld1q_f32(dst + o + 4), vld1q_f32(wrow + o + 4), ve));
                    vst1q_f32(dst + o + 8, vfmaq_f32(vld1q_f32(dst + o + 8), vld1q_f32(wrow + o + 8), ve));
                    vst1q_f32(dst + o + 12, vfmaq_f32(vld1q_f32(dst + o + 12), vld1q_f32(wrow + o + 12), ve));
                }
#endif
                for (; o < kRvqHidden; ++o) dst[o] += e * wrow[o];
            }
        }
    }

    buf_b_.resize(static_cast<size_t>(num_frames) * kRvqOut);
    gemm_fp32_slice(buf_a_.data(), rvq_out_w_.data(), buf_b_.data(), 0, num_frames, kRvqOut, kRvqHidden);
    for (int32_t t = 0; t < num_frames; ++t) {
        float* dst = buf_b_.data() + static_cast<size_t>(t) * kRvqOut;
        for (int32_t c = 0; c < kRvqOut; ++c) dst[c] += rvq_out_b_[c];
    }

    int32_t cur_t = num_frames;
    int32_t cur_c = kRvqOut;

    for (int32_t s = 0; s < 4; ++s) {
        auto& st = stages_[s];
        const int32_t next_t = cur_t * st.up_factor;
        const int32_t next_c = cur_c / st.up_factor;
        const int32_t out_c = st.output_proj.out_dim;
        buf_a_.resize(static_cast<size_t>(next_t) * std::max(next_c, out_c));
        unfold_tc(buf_b_.data(), buf_a_.data(), cur_t, cur_c, st.up_factor);
        cur_t = next_t;

        ensure_rope_capacity(st.stream_pos + cur_t);
        buf_b_.resize(static_cast<size_t>(cur_t) * kModelDim);
        buf_norm_.resize(static_cast<size_t>(cur_t) * kModelDim);
        buf_qkv_.resize(static_cast<size_t>(cur_t) * (3 * kModelDim));
        buf_q_.resize(static_cast<size_t>(kNumHeads) * cur_t * kHeadDim);
        buf_attn_.resize(static_cast<size_t>(cur_t) * kModelDim);
        buf_ffn_.resize(static_cast<size_t>(cur_t) * kFfnDim);

        const int32_t max_in_dim = std::max(kFfnDim, std::max(st.input_proj.in_dim, st.output_proj.in_dim));
        buf_qi8_.resize(static_cast<size_t>(cur_t) * max_in_dim);
        buf_qscale_.resize(static_cast<size_t>(cur_t) + static_cast<size_t>(nt) * 16);
        if (has_fphp_) {
            buf_f16_.resize(static_cast<size_t>(cur_t) * max_in_dim);
        }

        if (st.cache_len + cur_t > st.kv_cap) {
            if (st.cache_len > st.local_window) {
                const int32_t keep = st.local_window;
                const int32_t drop = st.cache_len - keep;
                for (auto& ly : st.layers) {
                    for (int32_t h = 0; h < kNumHeads; ++h) {
                        uint16_t* kh = ly.k_cache.data() + static_cast<size_t>(h) * st.kv_cap * kHeadDim;
                        uint16_t* vh = ly.v_cache.data() + static_cast<size_t>(h) * st.kv_cap * kHeadDim;
                        std::memmove(kh, kh + static_cast<size_t>(drop) * kHeadDim, static_cast<size_t>(keep) * kHeadDim * sizeof(uint16_t));
                        std::memmove(vh, vh + static_cast<size_t>(drop) * kHeadDim, static_cast<size_t>(keep) * kHeadDim * sizeof(uint16_t));
                    }
                }
                st.cache_len = keep;
            }
            if (st.cache_len + cur_t > st.kv_cap) {
                const int32_t new_cap = std::max(st.local_window + cur_t + 512, st.kv_cap * 2);
                const int32_t old_cap = st.kv_cap;
                for (auto& ly : st.layers) {
                    std::vector<uint16_t> nk(static_cast<size_t>(kNumHeads) * new_cap * kHeadDim);
                    std::vector<uint16_t> nv(static_cast<size_t>(kNumHeads) * new_cap * kHeadDim);
                    if (st.cache_len > 0 && old_cap > 0) {
                        for (int32_t h = 0; h < kNumHeads; ++h) {
                            std::memcpy(
                                nk.data() + static_cast<size_t>(h) * new_cap * kHeadDim,
                                ly.k_cache.data() + static_cast<size_t>(h) * old_cap * kHeadDim,
                                static_cast<size_t>(st.cache_len) * kHeadDim * sizeof(uint16_t));
                            std::memcpy(
                                nv.data() + static_cast<size_t>(h) * new_cap * kHeadDim,
                                ly.v_cache.data() + static_cast<size_t>(h) * old_cap * kHeadDim,
                                static_cast<size_t>(st.cache_len) * kHeadDim * sizeof(uint16_t));
                        }
                    }
                    ly.k_cache.swap(nk);
                    ly.v_cache.swap(nv);
                }
                st.kv_cap = new_cap;
            }
        }

        const int32_t cache_offset = st.cache_len;
        const int32_t kv_cap = st.kv_cap;
        const int32_t stream_pos = st.stream_pos;
        const int32_t num_layers = static_cast<int32_t>(st.layers.size());
        const float* rope_cos_stage = rope_cos_lut_.data() + static_cast<size_t>(stream_pos) * (kHeadDim / 2);
        const float* rope_sin_stage = rope_sin_lut_.data() + static_cast<size_t>(stream_pos) * (kHeadDim / 2);
        const bool use_fphp = has_fphp_;
        const bool use_sdot = has_sdot_;

        pool.run_persistent([&](int tid, int active_nt, SpinBarrier& barrier) {
            int r0 = 0;
            int r1 = 0;
            split_range(cur_t, (cur_t & 1) == 0 ? 2 : 1, tid, active_nt, r0, r1);
            const int rows = r1 - r0;
            int8_t* qx_t = buf_qi8_.data() + static_cast<size_t>(r0) * max_in_dim;
            float* qs_t = buf_qscale_.data() + static_cast<size_t>(r0) + static_cast<size_t>(tid) * 16;
#if defined(__aarch64__)
            uint16_t* f16_t = use_fphp ? (buf_f16_.data() + static_cast<size_t>(r0) * max_in_dim) : nullptr;
#endif

            auto run_linear_slice = [&](const float* in, const LinearWeight& lw, float* out) {
                if (rows <= 0) return;
                if (!lw.quantized) {
#if defined(__aarch64__)
                    if (lw.packed_fp16 && f16_t) {
                        gemm_f16_asimdhp_slice(in, f16_t, lw.fp16, out, r0, r1, lw.out_dim, lw.in_dim);
                        return;
                    }
#endif
                    gemm_fp32_slice(in, lw.fp32, out, r0, r1, lw.out_dim, lw.in_dim);
                    return;
                }
                const float* in_sub = in + static_cast<size_t>(r0) * lw.in_dim;
                float* out_sub = out + static_cast<size_t>(r0) * lw.out_dim;
                quantize_rows_sym_i8(in_sub, qx_t, qs_t, 0, rows, lw.in_dim);
#if defined(__aarch64__)
                if (lw.packed_i8mm) {
                    gemm_i8_i8mm_slice(qx_t, qs_t, lw.i8, lw.scales, out_sub, 0, rows, lw.out_dim, lw.in_dim);
                } else if (use_sdot) {
                    gemm_i8_sdot_slice(qx_t, qs_t, lw.i8, lw.scales, out_sub, 0, rows, lw.out_dim, lw.in_dim);
                } else {
                    gemm_i8_scalar_slice(qx_t, qs_t, lw.i8, lw.scales, out_sub, 0, rows, lw.out_dim, lw.in_dim);
                }
#else
                (void)use_sdot;
                gemm_i8_scalar_slice(qx_t, qs_t, lw.i8, lw.scales, out_sub, 0, rows, lw.out_dim, lw.in_dim);
#endif
            };

            run_linear_slice(buf_a_.data(), st.input_proj, buf_b_.data());

            int h0 = 0;
            int h1 = 0;
            split_range(kNumHeads, 1, tid, active_nt, h0, h1);
            constexpr int32_t kHalf = kHeadDim / 2;

            for (int32_t l = 0; l < num_layers; ++l) {
                auto& ly = st.layers[l];
                if (rows > 0) {
                    layer_norm_rows_slice(buf_b_.data(), ly.norm1_w.data(), ly.norm1_b.data(), buf_norm_.data(), r0, r1, kModelDim);
                    run_linear_slice(buf_norm_.data(), ly.in_proj, buf_qkv_.data());
                }
                barrier.wait();

                for (int32_t h = h0; h < h1; ++h) {
                    float* qh = buf_q_.data() + static_cast<size_t>(h) * cur_t * kHeadDim;
                    uint16_t* kh_base = ly.k_cache.data() + static_cast<size_t>(h) * kv_cap * kHeadDim;
                    uint16_t* vh_base = ly.v_cache.data() + static_cast<size_t>(h) * kv_cap * kHeadDim;
                    alignas(64) float k_rot[kHeadDim];
                    for (int32_t i = 0; i < cur_t; ++i) {
                        const float* src = buf_qkv_.data() + static_cast<size_t>(i) * (3 * kModelDim);
                        const float* qs = src + h * kHeadDim;
                        const float* ks = src + kModelDim + h * kHeadDim;
                        const float* vs = src + 2 * kModelDim + h * kHeadDim;
                        const float* cp = rope_cos_stage + static_cast<size_t>(i) * kHalf;
                        const float* sp = rope_sin_stage + static_cast<size_t>(i) * kHalf;
                        float* qd = qh + static_cast<size_t>(i) * kHeadDim;
                        uint16_t* kd = kh_base + static_cast<size_t>(cache_offset + i) * kHeadDim;
                        uint16_t* vd = vh_base + static_cast<size_t>(cache_offset + i) * kHeadDim;
                        int32_t k = 0;
#if defined(VIENEU_CODEC_NEON)
                        const float32x4_t vscale = vdupq_n_f32(kAttnScale);
                        for (; k + 4 <= kHalf; k += 4) {
                            float32x4_t vc = vld1q_f32(cp + k);
                            float32x4_t vs_r = vld1q_f32(sp + k);
                            float32x4x2_t qv = vld2q_f32(qs + 2 * k);
                            float32x4x2_t kv = vld2q_f32(ks + 2 * k);
                            float32x4x2_t qout;
                            qout.val[0] = vmulq_f32(vfmsq_f32(vmulq_f32(qv.val[0], vc), qv.val[1], vs_r), vscale);
                            qout.val[1] = vmulq_f32(vfmaq_f32(vmulq_f32(qv.val[0], vs_r), qv.val[1], vc), vscale);
                            vst2q_f32(qd + 2 * k, qout);
                            float32x4x2_t kout;
                            kout.val[0] = vfmsq_f32(vmulq_f32(kv.val[0], vc), kv.val[1], vs_r);
                            kout.val[1] = vfmaq_f32(vmulq_f32(kv.val[0], vs_r), kv.val[1], vc);
                            vst2q_f32(k_rot + 2 * k, kout);
                        }
#endif
                        for (; k < kHalf; ++k) {
                            float c = cp[k];
                            float sv = sp[k];
                            float q0 = qs[2 * k], q1 = qs[2 * k + 1];
                            qd[2 * k] = (q0 * c - q1 * sv) * kAttnScale;
                            qd[2 * k + 1] = (q0 * sv + q1 * c) * kAttnScale;
                            float k0 = ks[2 * k], k1 = ks[2 * k + 1];
                            k_rot[2 * k] = k0 * c - k1 * sv;
                            k_rot[2 * k + 1] = k0 * sv + k1 * c;
                        }
                        store_fp32_to_fp16_row(kd, k_rot, kHeadDim);
                        store_fp32_to_fp16_row(vd, vs, kHeadDim);
                    }
#if defined(__aarch64__)
                    if (use_fphp) {
                        flash_attn_head_fp16_asimdhp(qh, kh_base, vh_base, buf_attn_.data(), h, cur_t, st.local_window, cache_offset);
                    } else {
                        flash_attn_head_fp16(qh, kh_base, vh_base, buf_attn_.data(), h, cur_t, st.local_window, cache_offset);
                    }
#else
                    (void)use_fphp;
                    flash_attn_head_fp16(qh, kh_base, vh_base, buf_attn_.data(), h, cur_t, st.local_window, cache_offset);
#endif
                }
                barrier.wait();

                if (rows > 0) {
                    run_linear_slice(buf_attn_.data(), ly.out_proj, buf_norm_.data());
                    residual_scale_add_slice(buf_b_.data(), buf_norm_.data(), ly.scale1.data(), r0, r1, kModelDim);

                    layer_norm_rows_slice(buf_b_.data(), ly.norm2_w.data(), ly.norm2_b.data(), buf_norm_.data(), r0, r1, kModelDim);
                    run_linear_slice(buf_norm_.data(), ly.ffn0, buf_ffn_.data());
                    gelu_slice(buf_ffn_.data(), r0 * kFfnDim, r1 * kFfnDim);
                    run_linear_slice(buf_ffn_.data(), ly.ffn2, buf_norm_.data());
                    residual_scale_add_slice(buf_b_.data(), buf_norm_.data(), ly.scale2.data(), r0, r1, kModelDim);
                }
            }

            run_linear_slice(buf_b_.data(), st.output_proj, buf_a_.data());
        });

        st.stream_pos += cur_t;
        st.cache_len += cur_t;
        cur_c = out_c;
        buf_b_.swap(buf_a_);
    }

    std::memcpy(out_mono, buf_b_.data(), static_cast<size_t>(total_samples) * sizeof(float));
    return true;
}

}
