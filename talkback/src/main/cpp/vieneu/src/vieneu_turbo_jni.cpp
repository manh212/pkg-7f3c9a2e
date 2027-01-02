#include <jni.h>
#include "meridian_thread_pool.h"
#include "vieneu_acoustic_engine.h"
#include "vieneu_backbone_engine.h"
#include "vieneu_codec_engine.h"
#include "vieneu_head_bank.h"
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

#if defined(__aarch64__) || defined(__ARM_NEON)
#include <arm_neon.h>
#define VIENEU_HAS_NEON 1
#endif

#if defined(__linux__) && defined(__aarch64__)
#include <sys/auxv.h>
#ifndef AT_HWCAP
#define AT_HWCAP 16
#endif
#ifndef AT_HWCAP2
#define AT_HWCAP2 26
#endif
#ifndef HWCAP2_I8MM
#define HWCAP2_I8MM (1UL << 13)
#endif
#endif

namespace {

std::string detect_cpu_caps() {
#if defined(__linux__) && defined(__aarch64__)
    unsigned long hwcap = getauxval(AT_HWCAP);
    unsigned long hwcap2 = getauxval(AT_HWCAP2);
    std::string out = "NEON";
    if (hwcap & (1UL << 9)) out += "+FPHP";
    if (hwcap & (1UL << 20)) out += "+SDOT";
    if (hwcap2 & HWCAP2_I8MM) out += "+I8MM";
    return out;
#elif defined(VIENEU_HAS_NEON)
    return "NEON";
#else
    return "SCALAR";
#endif
}

inline void add_vec(float* dst, const float* src, int n) {
    int i = 0;
#ifdef VIENEU_HAS_NEON
    for (; i + 4 <= n; i += 4) {
        vst1q_f32(dst + i, vaddq_f32(vld1q_f32(dst + i), vld1q_f32(src + i)));
    }
#endif
    for (; i < n; ++i) {
        dst[i] += src[i];
    }
}

inline void add_pair(float* dst, const float* a, const float* b, int n) {
    int i = 0;
#ifdef VIENEU_HAS_NEON
    for (; i + 4 <= n; i += 4) {
        vst1q_f32(dst + i, vaddq_f32(vld1q_f32(a + i), vld1q_f32(b + i)));
    }
#endif
    for (; i < n; ++i) {
        dst[i] = a[i] + b[i];
    }
}

}

extern "C" {

JNIEXPORT jstring JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeCpuCaps(JNIEnv* env, jclass) {
    std::string caps = detect_cpu_caps();
    return env->NewStringUTF(caps.c_str());
}

JNIEXPORT jboolean JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeHasIndependentCodecPool(JNIEnv*, jclass) {
    return meridian_vieneu::MeridianThreadPool::has_independent_codec_pool() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeEmbedInto(
    JNIEnv* env,
    jclass,
    jobject text_emb_buf,
    jobject audio_emb_buf,
    jint text_id,
    jintArray codes_arr,
    jint audio_pad,
    jint audio_vocab,
    jint hidden,
    jfloatArray anchor_arr,
    jfloatArray out_arr,
    jint out_offset
) {
    if (!text_emb_buf || !anchor_arr || !out_arr || hidden <= 0 || out_offset < 0 || text_id < 0) {
        return JNI_FALSE;
    }
    const auto* text_emb = static_cast<const float*>(env->GetDirectBufferAddress(text_emb_buf));
    if (!text_emb) return JNI_FALSE;
    const jlong text_cap = env->GetDirectBufferCapacity(text_emb_buf);
    const jlong text_end = (static_cast<jlong>(text_id) + 1) * static_cast<jlong>(hidden) * static_cast<jlong>(sizeof(float));
    if (text_cap < text_end) return JNI_FALSE;

    const float* audio_emb = nullptr;
    jlong audio_cap = 0;
    if (codes_arr && audio_emb_buf) {
        audio_emb = static_cast<const float*>(env->GetDirectBufferAddress(audio_emb_buf));
        audio_cap = env->GetDirectBufferCapacity(audio_emb_buf);
    }

    jfloat* anchor = env->GetFloatArrayElements(anchor_arr, nullptr);
    jfloat* out = env->GetFloatArrayElements(out_arr, nullptr);
    if (!anchor || !out) {
        if (anchor) env->ReleaseFloatArrayElements(anchor_arr, anchor, JNI_ABORT);
        if (out) env->ReleaseFloatArrayElements(out_arr, out, JNI_ABORT);
        return JNI_FALSE;
    }

    float* dst = out + out_offset;
    add_pair(dst, text_emb + static_cast<size_t>(text_id) * static_cast<size_t>(hidden), anchor, hidden);

    if (codes_arr && audio_emb) {
        const jsize code_count = env->GetArrayLength(codes_arr);
        jint* codes = env->GetIntArrayElements(codes_arr, nullptr);
        if (codes) {
            const jlong audio_floats = audio_cap / static_cast<jlong>(sizeof(float));
            for (jsize ch = 0; ch < code_count; ++ch) {
                const jint code = codes[ch];
                if (code == audio_pad || code < 0 || code >= audio_vocab) continue;
                const jlong off = (static_cast<jlong>(ch) * static_cast<jlong>(audio_vocab) + static_cast<jlong>(code)) * static_cast<jlong>(hidden);
                if (off + hidden <= audio_floats) {
                    add_vec(dst, audio_emb + off, hidden);
                }
            }
            env->ReleaseIntArrayElements(codes_arr, codes, JNI_ABORT);
        }
    }

    env->ReleaseFloatArrayElements(anchor_arr, anchor, JNI_ABORT);
    env->ReleaseFloatArrayElements(out_arr, out, 0);
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeSampleTopKP(
    JNIEnv* env,
    jclass,
    jfloatArray logits_arr,
    jintArray history_arr,
    jdouble draw,
    jfloat penalty,
    jfloat temp,
    jint top_k,
    jfloat top_p
) {
    if (!logits_arr || !history_arr) return 0;
    const jsize n = env->GetArrayLength(logits_arr);
    if (n <= 0) return 0;
    jfloat* logits = env->GetFloatArrayElements(logits_arr, nullptr);
    jint* history = env->GetIntArrayElements(history_arr, nullptr);
    if (!logits || !history) {
        if (logits) env->ReleaseFloatArrayElements(logits_arr, logits, JNI_ABORT);
        if (history) env->ReleaseIntArrayElements(history_arr, history, JNI_ABORT);
        return 0;
    }

    const int k = std::max(1, std::min(static_cast<int>(top_k), static_cast<int>(n)));
    const int k_cap = std::min(k, 64);
    int cand_idx[64];
    float cand_val[64];
    int cand_count = 0;

    for (jsize i = 0; i < n; ++i) {
        float v = logits[i];
        if (history[i] > 0) {
            v = (v < 0.0f) ? (v * penalty) : (v / penalty);
            logits[i] = v;
        }
        if (cand_count == k_cap && v <= cand_val[cand_count - 1]) {
            continue;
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
            cand_idx[slot] = static_cast<int>(i);
            cand_val[slot] = v;
            if (cand_count < k_cap) ++cand_count;
        }
    }

    env->ReleaseIntArrayElements(history_arr, history, JNI_ABORT);
    env->ReleaseFloatArrayElements(logits_arr, logits, 0);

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

JNIEXPORT jboolean JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativePlanarToMono(
    JNIEnv* env,
    jclass,
    jobject src_buf,
    jint channels,
    jint stride,
    jint length,
    jfloatArray out_arr
) {
    if (!src_buf || !out_arr || channels <= 0 || length <= 0 || stride < length) {
        return JNI_FALSE;
    }
    const auto* src = static_cast<const float*>(env->GetDirectBufferAddress(src_buf));
    if (!src) return JNI_FALSE;
    const jlong cap_floats = env->GetDirectBufferCapacity(src_buf) / static_cast<jlong>(sizeof(float));
    const jlong needed = static_cast<jlong>(channels - 1) * static_cast<jlong>(stride) + static_cast<jlong>(length);
    if (cap_floats < needed) return JNI_FALSE;

    jfloat* out = env->GetFloatArrayElements(out_arr, nullptr);
    if (!out) return JNI_FALSE;

    if (channels == 1) {
        std::memcpy(out, src, static_cast<size_t>(length) * sizeof(float));
    } else {
        const float inv = 1.0f / static_cast<float>(channels);
        std::memcpy(out, src, static_cast<size_t>(length) * sizeof(float));
        for (int c = 1; c < channels; ++c) {
            add_vec(out, src + static_cast<size_t>(c) * static_cast<size_t>(stride), length);
        }
        int i = 0;
#ifdef VIENEU_HAS_NEON
        const float32x4_t vinv = vdupq_n_f32(inv);
        for (; i + 4 <= length; i += 4) {
            vst1q_f32(out + i, vmulq_f32(vld1q_f32(out + i), vinv));
        }
#endif
        for (; i < length; ++i) {
            out[i] *= inv;
        }
    }

    env->ReleaseFloatArrayElements(out_arr, out, 0);
    return JNI_TRUE;
}

JNIEXPORT jlong JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeCreateHeadBank(
    JNIEnv* env,
    jclass,
    jobject text_emb_buf,
    jobject audio_emb_buf,
    jint text_vocab,
    jint audio_vocab,
    jint codebooks,
    jint hidden
) {
    if (!text_emb_buf || !audio_emb_buf || text_vocab <= 0 || audio_vocab <= 0 || codebooks <= 0 || hidden <= 0) {
        return 0;
    }
    const auto* text_emb = static_cast<const float*>(env->GetDirectBufferAddress(text_emb_buf));
    const auto* audio_emb = static_cast<const float*>(env->GetDirectBufferAddress(audio_emb_buf));
    if (!text_emb || !audio_emb) return 0;

    const jlong text_need = static_cast<jlong>(text_vocab) * static_cast<jlong>(hidden) * static_cast<jlong>(sizeof(float));
    const jlong audio_need = static_cast<jlong>(codebooks) * static_cast<jlong>(audio_vocab) * static_cast<jlong>(hidden) * static_cast<jlong>(sizeof(float));
    if (env->GetDirectBufferCapacity(text_emb_buf) < text_need) return 0;
    if (env->GetDirectBufferCapacity(audio_emb_buf) < audio_need) return 0;

    auto* bank = [&]() -> meridian_vieneu::NativeHeadBank* {
        try {
            return new meridian_vieneu::NativeHeadBank(text_emb, audio_emb, text_vocab, audio_vocab, codebooks, hidden);
        } catch (...) {
            return nullptr;
        }
    }();
    if (!bank || !bank->valid()) {
        delete bank;
        return 0;
    }
    return reinterpret_cast<jlong>(bank);
}

JNIEXPORT void JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeDestroyHeadBank(
    JNIEnv*,
    jclass,
    jlong handle
) {
    if (handle != 0) {
        delete reinterpret_cast<meridian_vieneu::NativeHeadBank*>(handle);
    }
}

JNIEXPORT jint JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeProjectAndSampleAudio(
    JNIEnv* env,
    jclass,
    jlong handle,
    jint channel,
    jfloatArray hidden_arr,
    jintArray history_arr,
    jdouble draw,
    jfloat penalty,
    jfloat temp,
    jint top_k,
    jfloat top_p
) {
    if (handle == 0 || !hidden_arr || !history_arr) return -1;
    auto* bank = reinterpret_cast<meridian_vieneu::NativeHeadBank*>(handle);
    if (env->GetArrayLength(hidden_arr) < bank->hidden() || env->GetArrayLength(history_arr) < bank->audio_vocab()) {
        return -1;
    }
    jfloat* hidden = env->GetFloatArrayElements(hidden_arr, nullptr);
    jint* history = env->GetIntArrayElements(history_arr, nullptr);
    if (!hidden || !history) {
        if (hidden) env->ReleaseFloatArrayElements(hidden_arr, hidden, JNI_ABORT);
        if (history) env->ReleaseIntArrayElements(history_arr, history, JNI_ABORT);
        return -1;
    }
    int token = -1;
    try {
        token = bank->project_and_sample_audio(channel, hidden, history, draw, penalty, temp, top_k, top_p);
    } catch (...) {
        token = -1;
    }
    env->ReleaseIntArrayElements(history_arr, history, JNI_ABORT);
    env->ReleaseFloatArrayElements(hidden_arr, hidden, JNI_ABORT);
    return token;
}

JNIEXPORT jboolean JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeIsSpeechEnd(
    JNIEnv* env,
    jclass,
    jlong handle,
    jfloatArray slot_arr,
    jobject text_emb_buf,
    jint speech_end_id
) {
    if (handle == 0 || !slot_arr) return JNI_FALSE;
    auto* bank = reinterpret_cast<meridian_vieneu::NativeHeadBank*>(handle);
    if (env->GetArrayLength(slot_arr) < bank->hidden()) return JNI_FALSE;

    const float* text_emb_fp32 = nullptr;
    if (text_emb_buf) {
        const jlong need = static_cast<jlong>(bank->text_vocab()) * static_cast<jlong>(bank->hidden()) * static_cast<jlong>(sizeof(float));
        if (env->GetDirectBufferCapacity(text_emb_buf) >= need) {
            text_emb_fp32 = static_cast<const float*>(env->GetDirectBufferAddress(text_emb_buf));
        }
    }

    jfloat* slot = env->GetFloatArrayElements(slot_arr, nullptr);
    if (!slot) return JNI_FALSE;
    bool ended = false;
    try {
        ended = bank->is_speech_end(slot, text_emb_fp32, speech_end_id);
    } catch (...) {
        ended = false;
    }
    env->ReleaseFloatArrayElements(slot_arr, slot, JNI_ABORT);
    return ended ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeCreateAcousticEngine(
    JNIEnv* env,
    jclass,
    jstring onnx_path_jstr
) {
    if (!onnx_path_jstr) return 0;
    const char* raw = env->GetStringUTFChars(onnx_path_jstr, nullptr);
    if (!raw) return 0;
    std::string path(raw);
    env->ReleaseStringUTFChars(onnx_path_jstr, raw);
    meridian_vieneu::NativeAcousticEngine* engine = nullptr;
    try {
        engine = new meridian_vieneu::NativeAcousticEngine(path);
    } catch (...) {
        engine = nullptr;
    }
    if (!engine || !engine->valid()) {
        delete engine;
        return 0;
    }
    return reinterpret_cast<jlong>(engine);
}

JNIEXPORT void JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeDestroyAcousticEngine(
    JNIEnv*,
    jclass,
    jlong handle
) {
    if (handle != 0) {
        delete reinterpret_cast<meridian_vieneu::NativeAcousticEngine*>(handle);
    }
}

JNIEXPORT jint JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeGenerateFrame(
    JNIEnv* env,
    jclass,
    jlong acoustic_handle,
    jlong head_bank_handle,
    jfloatArray global_hidden_arr,
    jfloatArray speech_start_arr,
    jobject audio_emb_buf,
    jobject text_emb_buf,
    jint speech_end_id,
    jint audio_vocab,
    jint codebooks,
    jdoubleArray draws_arr,
    jintArray histories_flat_arr,
    jintArray ring_buf_flat_arr,
    jintArray ring_pos_arr,
    jintArray ring_size_arr,
    jfloat penalty,
    jfloat temp,
    jint top_k,
    jfloat top_p,
    jboolean tuned,
    jintArray out_codes_arr
) {
    if (acoustic_handle == 0 || head_bank_handle == 0 || !global_hidden_arr || !speech_start_arr ||
        !audio_emb_buf || !draws_arr || !histories_flat_arr || !ring_buf_flat_arr ||
        !ring_pos_arr || !ring_size_arr || !out_codes_arr || codebooks <= 0 || audio_vocab <= 0) {
        return -1;
    }
    auto* acoustic = reinterpret_cast<meridian_vieneu::NativeAcousticEngine*>(acoustic_handle);
    auto* bank = reinterpret_cast<meridian_vieneu::NativeHeadBank*>(head_bank_handle);
    const int hidden = bank->hidden();
    if (env->GetArrayLength(global_hidden_arr) < hidden ||
        env->GetArrayLength(speech_start_arr) < hidden ||
        env->GetArrayLength(draws_arr) < codebooks ||
        env->GetArrayLength(histories_flat_arr) < codebooks * audio_vocab ||
        env->GetArrayLength(ring_buf_flat_arr) < codebooks * 64 ||
        env->GetArrayLength(ring_pos_arr) < codebooks ||
        env->GetArrayLength(ring_size_arr) < codebooks ||
        env->GetArrayLength(out_codes_arr) < codebooks) {
        return -1;
    }

    const auto* audio_emb = static_cast<const float*>(env->GetDirectBufferAddress(audio_emb_buf));
    const jlong audio_need = static_cast<jlong>(codebooks) * static_cast<jlong>(audio_vocab) * static_cast<jlong>(hidden) * static_cast<jlong>(sizeof(float));
    if (!audio_emb || env->GetDirectBufferCapacity(audio_emb_buf) < audio_need) {
        return -1;
    }

    const float* text_emb = nullptr;
    if (text_emb_buf) {
        const jlong text_need = static_cast<jlong>(bank->text_vocab()) * static_cast<jlong>(hidden) * static_cast<jlong>(sizeof(float));
        if (env->GetDirectBufferCapacity(text_emb_buf) >= text_need) {
            text_emb = static_cast<const float*>(env->GetDirectBufferAddress(text_emb_buf));
        }
    }

    jfloat* global_hidden = env->GetFloatArrayElements(global_hidden_arr, nullptr);
    jfloat* speech_start = env->GetFloatArrayElements(speech_start_arr, nullptr);
    jdouble* draws = env->GetDoubleArrayElements(draws_arr, nullptr);
    jint* histories_flat = env->GetIntArrayElements(histories_flat_arr, nullptr);
    jint* ring_buf_flat = env->GetIntArrayElements(ring_buf_flat_arr, nullptr);
    jint* ring_pos = env->GetIntArrayElements(ring_pos_arr, nullptr);
    jint* ring_size = env->GetIntArrayElements(ring_size_arr, nullptr);
    jint* out_codes = env->GetIntArrayElements(out_codes_arr, nullptr);

    jint result = -1;
    if (global_hidden && speech_start && draws && histories_flat && ring_buf_flat && ring_pos && ring_size && out_codes) {
        bool ended = false;
        bool ok = false;
        try {
            ok = acoustic->generate_frame(
                *bank,
                global_hidden,
                speech_start,
                audio_emb,
                text_emb,
                speech_end_id,
                audio_vocab,
                codebooks,
                draws,
                histories_flat,
                ring_buf_flat,
                ring_pos,
                ring_size,
                penalty,
                temp,
                top_k,
                top_p,
                tuned == JNI_TRUE,
                out_codes,
                &ended
            );
        } catch (...) {
            ok = false;
        }
        if (ok) result = ended ? 1 : 0;
    }

    if (out_codes) env->ReleaseIntArrayElements(out_codes_arr, out_codes, result >= 0 ? 0 : JNI_ABORT);
    if (ring_size) env->ReleaseIntArrayElements(ring_size_arr, ring_size, result >= 0 ? 0 : JNI_ABORT);
    if (ring_pos) env->ReleaseIntArrayElements(ring_pos_arr, ring_pos, result >= 0 ? 0 : JNI_ABORT);
    if (ring_buf_flat) env->ReleaseIntArrayElements(ring_buf_flat_arr, ring_buf_flat, result >= 0 ? 0 : JNI_ABORT);
    if (histories_flat) env->ReleaseIntArrayElements(histories_flat_arr, histories_flat, result >= 0 ? 0 : JNI_ABORT);
    if (draws) env->ReleaseDoubleArrayElements(draws_arr, draws, JNI_ABORT);
    if (speech_start) env->ReleaseFloatArrayElements(speech_start_arr, speech_start, JNI_ABORT);
    if (global_hidden) env->ReleaseFloatArrayElements(global_hidden_arr, global_hidden, JNI_ABORT);
    return result;
}

JNIEXPORT jint JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeAcousticMaxCodebooks(
    JNIEnv*,
    jclass,
    jlong handle
) {
    if (handle == 0) return 0;
    return reinterpret_cast<meridian_vieneu::NativeAcousticEngine*>(handle)->max_codebooks();
}

JNIEXPORT jstring JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeAcousticEngineMode(
    JNIEnv* env,
    jclass,
    jlong handle
) {
    if (handle == 0) return env->NewStringUTF("onnx");
    auto* eng = reinterpret_cast<meridian_vieneu::NativeAcousticEngine*>(handle);
    const char* mode = eng->is_q4()
        ? (eng->has_sdot() ? "int4_sdot" : "int4_scalar")
        : (eng->has_sdot() ? "int8_sdot" : "neon_scalar");
    return env->NewStringUTF(mode);
}

JNIEXPORT jlong JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeCreateBackboneEngine(
    JNIEnv* env,
    jclass,
    jstring decode_onnx_jstr,
    jstring shared_data_jstr
) {
    if (!decode_onnx_jstr) return 0;
    const char* raw_onnx = env->GetStringUTFChars(decode_onnx_jstr, nullptr);
    if (!raw_onnx) return 0;
    std::string onnx_path(raw_onnx);
    env->ReleaseStringUTFChars(decode_onnx_jstr, raw_onnx);
    std::string data_path;
    if (shared_data_jstr) {
        const char* raw_data = env->GetStringUTFChars(shared_data_jstr, nullptr);
        if (raw_data) {
            data_path.assign(raw_data);
            env->ReleaseStringUTFChars(shared_data_jstr, raw_data);
        }
    }
    meridian_vieneu::NativeBackboneEngine* engine = nullptr;
    try {
        engine = new meridian_vieneu::NativeBackboneEngine(onnx_path, data_path);
    } catch (...) {
        engine = nullptr;
    }
    if (!engine || !engine->valid()) {
        delete engine;
        return 0;
    }
    return reinterpret_cast<jlong>(engine);
}

JNIEXPORT void JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeDestroyBackboneEngine(
    JNIEnv*,
    jclass,
    jlong handle
) {
    if (handle != 0) {
        delete reinterpret_cast<meridian_vieneu::NativeBackboneEngine*>(handle);
    }
}

JNIEXPORT jstring JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeBackboneEngineMode(
    JNIEnv* env,
    jclass,
    jlong handle
) {
    if (handle == 0) return env->NewStringUTF("onnx");
    auto* eng = reinterpret_cast<meridian_vieneu::NativeBackboneEngine*>(handle);
    const char* mode = eng->is_fp16()
        ? (eng->has_fphp() ? "fp16_asimdhp" : "fp16_neon")
        : (eng->is_q4()
            ? (eng->has_i8mm() ? "int4_i8mm" : (eng->has_sdot() ? "int4_sdot" : "int4_scalar"))
            : (eng->has_i8mm() ? "int8_i8mm" : (eng->has_sdot() ? "int8_sdot" : "neon_scalar")));
    return env->NewStringUTF(mode);
}

JNIEXPORT jboolean JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeBackbonePrefill(
    JNIEnv* env,
    jclass,
    jlong handle,
    jfloatArray prompt_arr,
    jint prompt_len,
    jfloatArray out_hidden_arr
) {
    if (handle == 0 || !prompt_arr || !out_hidden_arr || prompt_len <= 0) return JNI_FALSE;
    if (env->GetArrayLength(prompt_arr) < prompt_len * 768 || env->GetArrayLength(out_hidden_arr) < 768) {
        return JNI_FALSE;
    }
    auto* engine = reinterpret_cast<meridian_vieneu::NativeBackboneEngine*>(handle);
    jfloat* prompt = env->GetFloatArrayElements(prompt_arr, nullptr);
    jfloat* out = env->GetFloatArrayElements(out_hidden_arr, nullptr);
    bool ok = false;
    if (prompt && out) {
        try {
            ok = engine->prefill(prompt, prompt_len, out);
        } catch (...) {
            ok = false;
        }
    }
    if (out) env->ReleaseFloatArrayElements(out_hidden_arr, out, ok ? 0 : JNI_ABORT);
    if (prompt) env->ReleaseFloatArrayElements(prompt_arr, prompt, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeBackboneDecodeStep(
    JNIEnv* env,
    jclass,
    jlong handle,
    jfloatArray token_arr,
    jint pos,
    jfloatArray out_hidden_arr
) {
    if (handle == 0 || !token_arr || !out_hidden_arr || pos < 0) return JNI_FALSE;
    if (env->GetArrayLength(token_arr) < 768 || env->GetArrayLength(out_hidden_arr) < 768) {
        return JNI_FALSE;
    }
    auto* engine = reinterpret_cast<meridian_vieneu::NativeBackboneEngine*>(handle);
    jfloat* tok = env->GetFloatArrayElements(token_arr, nullptr);
    jfloat* out = env->GetFloatArrayElements(out_hidden_arr, nullptr);
    bool ok = false;
    if (tok && out) {
        try {
            ok = engine->decode_step(tok, pos, out);
        } catch (...) {
            ok = false;
        }
    }
    if (out) env->ReleaseFloatArrayElements(out_hidden_arr, out, ok ? 0 : JNI_ABORT);
    if (tok) env->ReleaseFloatArrayElements(token_arr, tok, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeOpenGguf(
    JNIEnv*,
    jclass,
    jstring,
    jint
) {
    return 0;
}

JNIEXPORT void JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeCloseGguf(
    JNIEnv*,
    jclass,
    jlong
) {
}

JNIEXPORT jstring JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeGgufSummary(
    JNIEnv* env,
    jclass,
    jlong
) {
    return env->NewStringUTF("open=0");
}

JNIEXPORT void JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeRequestCancel(
    JNIEnv*,
    jclass,
    jlong
) {
}

JNIEXPORT void JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeClearCancel(
    JNIEnv*,
    jclass,
    jlong
) {
}

JNIEXPORT jboolean JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeIsCancelled(
    JNIEnv*,
    jclass,
    jlong
) {
    return JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeCreateCodecEngine(
    JNIEnv* env,
    jclass,
    jstring onnx_path
) {
    if (!onnx_path) return 0;
    const char* raw = env->GetStringUTFChars(onnx_path, nullptr);
    if (!raw) return 0;
    std::string path(raw);
    env->ReleaseStringUTFChars(onnx_path, raw);
    meridian_vieneu::NativeCodecEngine* eng = nullptr;
    try {
        eng = new meridian_vieneu::NativeCodecEngine(path);
    } catch (...) {
        eng = nullptr;
    }
    if (!eng || !eng->valid()) {
        delete eng;
        return 0;
    }
    return reinterpret_cast<jlong>(eng);
}

JNIEXPORT void JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeDestroyCodecEngine(
    JNIEnv*,
    jclass,
    jlong handle
) {
    if (handle != 0) {
        delete reinterpret_cast<meridian_vieneu::NativeCodecEngine*>(handle);
    }
}

JNIEXPORT jstring JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeCodecEngineMode(
    JNIEnv* env,
    jclass,
    jlong handle
) {
    if (handle == 0) return env->NewStringUTF("onnx");
    auto* eng = reinterpret_cast<meridian_vieneu::NativeCodecEngine*>(handle);
    const char* mode = !eng->has_quantized()
        ? (eng->has_fphp() ? "fp16_asimdhp" : "fp32_neon")
        : (eng->has_i8mm()
            ? (eng->has_fphp() ? "int8_i8mm_fp16" : "int8_i8mm")
            : (eng->has_sdot() ? (eng->has_fphp() ? "int8_sdot_fp16" : "int8_sdot") : "neon_scalar"));
    return env->NewStringUTF(mode);
}

JNIEXPORT jboolean JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeCodecDecode(
    JNIEnv* env,
    jclass,
    jlong handle,
    jintArray codes,
    jint num_frames,
    jint codebooks,
    jfloatArray out_mono
) {
    if (handle == 0 || !codes || !out_mono || num_frames <= 0 || codebooks <= 0) return JNI_FALSE;
    auto* eng = reinterpret_cast<meridian_vieneu::NativeCodecEngine*>(handle);
    jint out_len = env->GetArrayLength(out_mono);
    jint* c_ptr = env->GetIntArrayElements(codes, nullptr);
    jfloat* o_ptr = env->GetFloatArrayElements(out_mono, nullptr);
    if (!c_ptr || !o_ptr) {
        if (c_ptr) env->ReleaseIntArrayElements(codes, c_ptr, JNI_ABORT);
        if (o_ptr) env->ReleaseFloatArrayElements(out_mono, o_ptr, JNI_ABORT);
        return JNI_FALSE;
    }
    bool ok = false;
    try {
        ok = eng->decode(
            reinterpret_cast<const int32_t*>(c_ptr),
            static_cast<int32_t>(num_frames),
            static_cast<int32_t>(codebooks),
            o_ptr,
            static_cast<int32_t>(out_len));
    } catch (...) {
        ok = false;
    }
    env->ReleaseIntArrayElements(codes, c_ptr, JNI_ABORT);
    env->ReleaseFloatArrayElements(out_mono, o_ptr, ok ? 0 : JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeCodecResetStream(
    JNIEnv*,
    jclass,
    jlong handle
) {
    if (handle != 0) {
        reinterpret_cast<meridian_vieneu::NativeCodecEngine*>(handle)->reset_stream();
    }
}

JNIEXPORT jboolean JNICALL
Java_vn_nghetruyen_app_audio_localtts_VieNeuNativeOps_nativeCodecDecodeStream(
    JNIEnv* env,
    jclass,
    jlong handle,
    jintArray codes,
    jint num_frames,
    jint codebooks,
    jfloatArray out_mono,
    jboolean use_fast_pool
) {
    if (handle == 0 || !codes || !out_mono || num_frames <= 0 || codebooks <= 0) return JNI_FALSE;
    auto* eng = reinterpret_cast<meridian_vieneu::NativeCodecEngine*>(handle);
    jint out_len = env->GetArrayLength(out_mono);
    jint* c_ptr = env->GetIntArrayElements(codes, nullptr);
    jfloat* o_ptr = env->GetFloatArrayElements(out_mono, nullptr);
    if (!c_ptr || !o_ptr) {
        if (c_ptr) env->ReleaseIntArrayElements(codes, c_ptr, JNI_ABORT);
        if (o_ptr) env->ReleaseFloatArrayElements(out_mono, o_ptr, JNI_ABORT);
        return JNI_FALSE;
    }
    bool ok = false;
    try {
        ok = eng->decode_stream(
            reinterpret_cast<const int32_t*>(c_ptr),
            static_cast<int32_t>(num_frames),
            static_cast<int32_t>(codebooks),
            o_ptr,
            static_cast<int32_t>(out_len),
            use_fast_pool == JNI_TRUE);
    } catch (...) {
        ok = false;
    }
    env->ReleaseIntArrayElements(codes, c_ptr, JNI_ABORT);
    env->ReleaseFloatArrayElements(out_mono, o_ptr, ok ? 0 : JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}
}
