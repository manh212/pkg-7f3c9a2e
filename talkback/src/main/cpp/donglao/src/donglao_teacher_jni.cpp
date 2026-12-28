#include "dtts.h"
#include "donglao_tuning.h"
#include "donglao_prefill.h"
#ifdef DONG_LAO_ARM_Q8
extern "C" int donglao_arm_mode(void);
extern "C" void donglao_trace(ggml_threadpool_t, int64_t*);
extern "C" void donglao_select_mode(ggml_threadpool_t, int);
#endif
#include <jni.h>
#if defined(__linux__)
#include <sched.h>
#endif
#include <algorithm>
#include <array>
#include <cstdio>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdint>
#include <cstring>
#include <deque>
#include <memory>
#include <mutex>
#include <random>
#include <functional>
#include <sstream>
#include <string>
#include <thread>
#include <vector>

namespace {

ggml_tensor* layer_norm(ggml_context* c, ggml_tensor* x, ggml_tensor* w, ggml_tensor* b, float eps) {
    ggml_tensor* y = ggml_norm(c, x, eps);
    if (w) y = ggml_mul(c, y, w);
    if (b) y = ggml_add(c, y, b);
    return y;
}

ggml_tensor* linear(ggml_context* c, ggml_tensor* w, ggml_tensor* b, ggml_tensor* x) {
    ggml_tensor* y = ggml_mul_mat(c, w, x);
    return b ? ggml_add(c, y, b) : y;
}

struct LayerW {
    ggml_tensor* an_w;
    ggml_tensor* an_b;
    ggml_tensor* qkv;
    ggml_tensor* out;
    ggml_tensor* fn_w;
    ggml_tensor* fn_b;
    ggml_tensor* up;
    ggml_tensor* down;
};

struct HeadW {
    ggml_tensor* ln_w;
    ggml_tensor* ln_b;
    ggml_tensor* m0_w;
    ggml_tensor* m0_b;
    ggml_tensor* m1_w;
    ggml_tensor* m1_b;
    ggml_tensor* ada_w;
    ggml_tensor* ada_b;
};

using PrefillTimes = std::array<int64_t, DL_METRICS>;

struct PrefillStats {
    PrefillTimes totals{};
    int samples = 0;

    void add(const PrefillTimes& times) {
        if (!times[DL_QKV]) return;
        ++samples;
        for (size_t i = 0; i < totals.size(); ++i) totals[i] += times[i];
    }

    std::string describe() const {
        std::string result = " n=" + std::to_string(samples);
        if (!samples) return result;
        result += " meanUs setup/qkv/out/up/down/attn/activation/other=";
        for (int i = 0; i < DL_PACKED_CALLS; ++i) {
            if (i) result += "/";
            result += std::to_string(totals[i] / samples);
        }
        result += " packedMatmuls=" + std::to_string(totals[DL_PACKED_CALLS]);
        if (totals[DL_PACK_PAIRS]) {
            result += " sampledWeightPairs=" + std::to_string(totals[DL_PACK_PAIRS]) +
                " meanPackNsPerPair=" + std::to_string(totals[DL_PACK_NS] / totals[DL_PACK_PAIRS]);
        }
        return result;
    }
};

struct SynthesisCancelled {};

class GraphCancellation {
    using Clock = std::chrono::steady_clock;
    ggml_backend_t backend;
    JNIEnv* env;
    jobject callback;
    jmethodID active;
    const std::thread::id caller = std::this_thread::get_id();
    Clock::time_point next = Clock::now() + std::chrono::milliseconds(3);

    static bool poll(void* data) {
        auto& self = *static_cast<GraphCancellation*>(data);
        if (std::this_thread::get_id() != self.caller) return false;
        auto now = Clock::now();
        if (now < self.next) return false;
        self.next = now + std::chrono::milliseconds(3);
        if (self.env->ExceptionCheck()) return true;
        jboolean ok = self.env->CallBooleanMethod(self.callback, self.active);
        return self.env->ExceptionCheck() || ok != JNI_TRUE;
    }

public:
    GraphCancellation(ggml_backend_t cpu, JNIEnv* env, jobject callback, jmethodID active)
        : backend(cpu), env(env), callback(callback), active(active) {
        ggml_backend_cpu_set_abort_callback(backend, poll, this);
    }

    ~GraphCancellation() {
        ggml_backend_cpu_set_abort_callback(backend, nullptr, nullptr);
    }
};

void allocate_checked(ggml_gallocr_t allocator, ggml_cgraph* graph, ggml_context* context) {
    if (ggml_gallocr_alloc_graph(allocator, graph)) return;
    ggml_free(context);
    throw std::runtime_error("Teacher graph allocation failed");
}

void compute_checked(ggml_backend_t backend, ggml_cgraph* graph, ggml_context* context) {
    auto status = ggml_backend_graph_compute(backend, graph);
    if (status == GGML_STATUS_SUCCESS) return;
    ggml_free(context);
    if (status == GGML_STATUS_ABORTED) throw SynthesisCancelled{};
    throw std::runtime_error("Teacher computation failed");
}

struct TeacherEngine {
    const dtts::Weights& W;
    dtts::HParams hp;
    int n_ctx = 512;
    float cfg_coef = 2.0f;

    ggml_backend_t backend = nullptr;
    ggml_context* kvctx = nullptr;
    ggml_backend_buffer_t kvbuf = nullptr;
    ggml_gallocr_t galloc_step = nullptr;
    ggml_gallocr_t galloc_pre = nullptr;
    ggml_gallocr_t galloc_head = nullptr;
    std::vector<uint8_t> arena;

    ggml_tensor* tok_embd = nullptr;
    ggml_tensor* voice_proj = nullptr;
    ggml_tensor* bos_before_voice = nullptr;
    ggml_tensor* bos_latent = nullptr;
    ggml_tensor* in_proj = nullptr;
    ggml_tensor* audio_cond = nullptr;
    ggml_tensor* out_norm_w = nullptr;
    ggml_tensor* out_norm_b = nullptr;
    ggml_tensor* eos_w = nullptr;
    ggml_tensor* eos_b = nullptr;
    ggml_tensor* h_tcond = nullptr;
    ggml_tensor* h_cond_w = nullptr;
    ggml_tensor* h_cond_b = nullptr;
    ggml_tensor* h_in_w = nullptr;
    ggml_tensor* h_in_b = nullptr;
    ggml_tensor* hf_ada_w = nullptr;
    ggml_tensor* hf_ada_b = nullptr;
    ggml_tensor* hf_lin_w = nullptr;
    ggml_tensor* hf_lin_b = nullptr;
    std::vector<LayerW> layers;
    std::vector<HeadW> heads;

    std::vector<ggml_tensor*> k_cache[2];
    std::vector<ggml_tensor*> v_cache[2];
    ggml_threadpool_t pool = nullptr;
    int cached_voice_len = 0;
    bool cached_null0 = false;
    std::vector<float> bos_lat_vec;

    TeacherEngine(const dtts::Weights& w, int threads)
        : W(w), hp(w.hp()), arena(6 * 1024 * 1024) {
        backend = ggml_backend_cpu_init();
        ggml_backend_cpu_set_n_threads(backend, threads);

        tok_embd = W.get("tok_embd.weight");
        voice_proj = W.get("voice_proj.weight");
        bos_before_voice = W.get("bos_before_voice");
        bos_latent = W.get("bos_latent");
        in_proj = W.get("in_proj.weight");
        audio_cond = W.get("audio_cond");
        out_norm_w = W.get("out_norm.weight");
        out_norm_b = W.get("out_norm.bias");
        eos_w = W.get("eos.weight");
        eos_b = W.get("eos.bias");
        h_tcond = W.get("head.tcond");
        h_cond_w = W.get("head.cond_embed.weight");
        h_cond_b = W.get("head.cond_embed.bias");
        h_in_w = W.get("head.in_proj.weight");
        h_in_b = W.get("head.in_proj.bias");
        hf_ada_w = W.get("head.final.ada.weight");
        hf_ada_b = W.get("head.final.ada.bias");
        hf_lin_w = W.get("head.final.linear.weight");
        hf_lin_b = W.get("head.final.linear.bias");

        layers.resize(hp.n_layers);
        for (int i = 0; i < hp.n_layers; i++) {
            std::string p = "blk." + std::to_string(i) + ".";
            layers[i] = {
                W.get(p + "attn_norm.weight"), W.get(p + "attn_norm.bias"),
                W.get(p + "attn_qkv.weight"),  W.get(p + "attn_out.weight"),
                W.get(p + "ffn_norm.weight"),  W.get(p + "ffn_norm.bias"),
                W.get(p + "ffn_up.weight"),    W.get(p + "ffn_down.weight")
            };
        }
        heads.resize(hp.head_blocks);
        for (int b = 0; b < hp.head_blocks; b++) {
            std::string p = "head.blk." + std::to_string(b) + ".";
            heads[b] = {
                W.get(p + "ln.weight"),   W.get(p + "ln.bias"),
                W.get(p + "mlp0.weight"), W.get(p + "mlp0.bias"),
                W.get(p + "mlp1.weight"), W.get(p + "mlp1.bias"),
                W.get(p + "ada.weight"),  W.get(p + "ada.bias")
            };
        }

        bos_lat_vec.resize(hp.latent_dim);
        std::memcpy(bos_lat_vec.data(), bos_latent->data, hp.latent_dim * sizeof(float));

        ggml_init_params kvp{ggml_tensor_overhead() * 4 * (size_t)hp.n_layers + 2048, nullptr, true};
        kvctx = ggml_init(kvp);
        for (int br = 0; br < 2; br++) {
            k_cache[br].resize(hp.n_layers);
            v_cache[br].resize(hp.n_layers);
            for (int i = 0; i < hp.n_layers; i++) {
                k_cache[br][i] = ggml_new_tensor_3d(kvctx, GGML_TYPE_F16, hp.head_dim, n_ctx, hp.n_heads);
                v_cache[br][i] = ggml_new_tensor_3d(kvctx, GGML_TYPE_F16, hp.head_dim, n_ctx, hp.n_heads);
            }
        }
        kvbuf = ggml_backend_alloc_ctx_tensors(kvctx, backend);
        ggml_backend_buffer_clear(kvbuf, 0);

        galloc_step = ggml_gallocr_new(ggml_backend_get_default_buffer_type(backend));
        galloc_pre = ggml_gallocr_new(ggml_backend_get_default_buffer_type(backend));
        galloc_head = ggml_gallocr_new(ggml_backend_get_default_buffer_type(backend));
        if (threads > 1) {
            auto params = ggml_threadpool_params_default(threads);
            params.poll = 0;
            pool = ggml_threadpool_new(&params);
            if (pool) ggml_backend_cpu_set_threadpool(backend, pool);
        }
    }

    ~TeacherEngine() {
        ggml_gallocr_free(galloc_step);
        ggml_gallocr_free(galloc_pre);
        ggml_gallocr_free(galloc_head);
        ggml_backend_buffer_free(kvbuf);
        ggml_free(kvctx);
        ggml_backend_free(backend);
        if (pool) ggml_threadpool_free(pool);
    }

    void configure(dtts::Schedule config) {
#ifdef DONG_LAO_ARM_Q8
        donglao_select_mode(pool, config.mode);
#endif
        ggml_backend_cpu_set_n_threads(backend, config.threads);
    }

    static void fill_causal_mask(ggml_tensor* t_mask, int pos0, int T, int n_kv) {
        int rows = GGML_PAD(T, 16);
        std::vector<ggml_fp16_t> m((size_t)n_kv * rows, ggml_fp32_to_fp16(-INFINITY));
        ggml_fp16_t zero = ggml_fp32_to_fp16(0.0f);
        for (int r = 0; r < T; r++) {
            int max_k = pos0 + r;
            for (int k = 0; k <= max_k && k < n_kv; k++) {
                m[(size_t)r * n_kv + k] = zero;
            }
        }
        ggml_backend_tensor_set(t_mask, m.data(), 0, m.size() * sizeof(ggml_fp16_t));
    }

    void build_head(ggml_context* c, ggml_tensor* z, ggml_tensor* t_noise, ggml_tensor*& lat_out, ggml_tensor*& eos_out) {
        const int d = hp.d_model;
        const size_t fs = sizeof(float);
        eos_out = linear(c, ggml_reshape_2d(c, eos_w, d, 1), eos_b, z);
        ggml_tensor* y = ggml_silu(c, ggml_add(c, linear(c, h_cond_w, h_cond_b, z), h_tcond));
        ggml_tensor* hh = linear(c, h_in_w, h_in_b, t_noise);
        for (int b = 0; b < hp.head_blocks; b++) {
            const HeadW& HW = heads[b];
            ggml_tensor* mod = linear(c, HW.ada_w, HW.ada_b, y);
            ggml_tensor* shift = ggml_view_1d(c, mod, d, 0);
            ggml_tensor* scale = ggml_view_1d(c, mod, d, d * fs);
            ggml_tensor* gate = ggml_view_1d(c, mod, d, 2 * d * fs);
            ggml_tensor* n = layer_norm(c, hh, HW.ln_w, HW.ln_b, 1e-6f);
            n = ggml_add(c, ggml_add(c, n, ggml_mul(c, n, scale)), shift);
            n = linear(c, HW.m0_w, HW.m0_b, n);
            n = ggml_silu(c, n);
            n = linear(c, HW.m1_w, HW.m1_b, n);
            hh = ggml_add(c, hh, ggml_mul(c, gate, n));
        }
        ggml_tensor* fmod = linear(c, hf_ada_w, hf_ada_b, y);
        ggml_tensor* fshift = ggml_view_1d(c, fmod, d, 0);
        ggml_tensor* fscale = ggml_view_1d(c, fmod, d, d * fs);
        ggml_tensor* fn = ggml_norm(c, hh, 1e-6f);
        fn = ggml_add(c, ggml_add(c, fn, ggml_mul(c, fn, fscale)), fshift);
        ggml_tensor* v = linear(c, hf_lin_w, hf_lin_b, fn);
        lat_out = ggml_add(c, t_noise, v);
    }

    void cache_voice_prefix(const float* voice, int nv) {
        const int d = hp.d_model, H = hp.n_heads, D = hp.head_dim, L = hp.n_layers, ld = hp.latent_dim;
        {
            int T = 1 + nv;
            ggml_init_params ip{arena.size(), arena.data(), true};
            ggml_context* c = ggml_init(ip);
            ggml_cgraph* gf = ggml_new_graph_custom(c, 4096, false);
            ggml_tensor* t_voice = ggml_new_tensor_2d(c, GGML_TYPE_F32, ld, nv);
            ggml_set_input(t_voice);
            ggml_tensor* t_pos = ggml_new_tensor_1d(c, GGML_TYPE_I32, T);
            ggml_set_input(t_pos);
            ggml_tensor* t_mask = ggml_new_tensor_2d(c, GGML_TYPE_F16, T, GGML_PAD(T, 16));
            ggml_set_input(t_mask);

            ggml_tensor* x = ggml_concat(c, ggml_reshape_2d(c, bos_before_voice, d, 1), ggml_mul_mat(c, voice_proj, t_voice), 1);
            for (int il = 0; il < L; il++) {
                const LayerW& LW = layers[il];
                ggml_tensor* h = layer_norm(c, x, LW.an_w, LW.an_b, 1e-5f);
                ggml_tensor* qkv = ggml_mul_mat(c, LW.qkv, h);
                const size_t es = ggml_element_size(qkv);
                ggml_tensor* q = ggml_view_3d(c, qkv, D, H, T, D * es, qkv->nb[1], 0);
                ggml_tensor* k = ggml_view_3d(c, qkv, D, H, T, D * es, qkv->nb[1], d * es);
                ggml_tensor* v = ggml_view_3d(c, qkv, D, H, T, D * es, qkv->nb[1], 2 * d * es);
                q = ggml_rope_ext(c, q, t_pos, nullptr, D, GGML_ROPE_TYPE_NORMAL, 0, hp.rope_max_period, 1.f, 0.f, 1.f, 32.f, 1.f);
                k = ggml_rope_ext(c, k, t_pos, nullptr, D, GGML_ROPE_TYPE_NORMAL, 0, hp.rope_max_period, 1.f, 0.f, 1.f, 32.f, 1.f);
                ggml_tensor* kc = k_cache[0][il];
                ggml_tensor* vc = v_cache[0][il];
                ggml_tensor* k_dst = ggml_view_3d(c, kc, D, T, H, kc->nb[1], kc->nb[2], 0);
                ggml_tensor* v_dst = ggml_view_3d(c, vc, D, T, H, vc->nb[1], vc->nb[2], 0);
                ggml_build_forward_expand(gf, ggml_cpy(c, ggml_permute(c, k, 0, 2, 1, 3), k_dst));
                ggml_build_forward_expand(gf, ggml_cpy(c, ggml_permute(c, v, 0, 2, 1, 3), v_dst));
                if (il < L - 1) {
                    ggml_tensor* K = ggml_view_3d(c, kc, D, T, H, kc->nb[1], kc->nb[2], 0);
                    ggml_tensor* V = ggml_view_3d(c, vc, D, T, H, vc->nb[1], vc->nb[2], 0);
                    ggml_tensor* att = ggml_flash_attn_ext(c, ggml_permute(c, q, 0, 2, 1, 3), K, V, t_mask, 1.0f, 0.0f, 0.0f);
                    x = ggml_add(c, x, ggml_mul_mat(c, LW.out, ggml_reshape_2d(c, att, d, T)));
                    h = layer_norm(c, x, LW.fn_w, LW.fn_b, 1e-5f);
                    x = ggml_add(c, x, ggml_mul_mat(c, LW.down, ggml_gelu_erf(c, ggml_mul_mat(c, LW.up, h))));
                }
            }
            allocate_checked(galloc_pre, gf, c);
            ggml_backend_tensor_set(t_voice, voice, 0, (size_t)nv * ld * sizeof(float));
            std::vector<int32_t> pos(T);
            for (int i = 0; i < T; i++) pos[i] = i;
            ggml_backend_tensor_set(t_pos, pos.data(), 0, T * sizeof(int32_t));
            fill_causal_mask(t_mask, 0, T, T);
            compute_checked(backend, gf, c);
            ggml_free(c);
            cached_voice_len = T;
        }
        if (!cached_null0) {
            ggml_init_params ip{arena.size(), arena.data(), true};
            ggml_context* c = ggml_init(ip);
            ggml_cgraph* gf = ggml_new_graph_custom(c, 4096, false);
            ggml_tensor* t_pos = ggml_new_tensor_1d(c, GGML_TYPE_I32, 1);
            ggml_set_input(t_pos);
            ggml_tensor* x = ggml_reshape_2d(c, bos_before_voice, d, 1);
            for (int il = 0; il < L; il++) {
                const LayerW& LW = layers[il];
                ggml_tensor* h = layer_norm(c, x, LW.an_w, LW.an_b, 1e-5f);
                ggml_tensor* qkv = ggml_mul_mat(c, LW.qkv, h);
                const size_t es = ggml_element_size(qkv);
                ggml_tensor* q = ggml_view_3d(c, qkv, D, H, 1, D * es, qkv->nb[1], 0);
                ggml_tensor* k = ggml_view_3d(c, qkv, D, H, 1, D * es, qkv->nb[1], d * es);
                ggml_tensor* v = ggml_view_3d(c, qkv, D, H, 1, D * es, qkv->nb[1], 2 * d * es);
                q = ggml_rope_ext(c, q, t_pos, nullptr, D, GGML_ROPE_TYPE_NORMAL, 0, hp.rope_max_period, 1.f, 0.f, 1.f, 32.f, 1.f);
                k = ggml_rope_ext(c, k, t_pos, nullptr, D, GGML_ROPE_TYPE_NORMAL, 0, hp.rope_max_period, 1.f, 0.f, 1.f, 32.f, 1.f);
                ggml_tensor* kc = k_cache[1][il];
                ggml_tensor* vc = v_cache[1][il];
                ggml_tensor* k_dst = ggml_view_3d(c, kc, D, 1, H, kc->nb[1], kc->nb[2], 0);
                ggml_tensor* v_dst = ggml_view_3d(c, vc, D, 1, H, vc->nb[1], vc->nb[2], 0);
                ggml_build_forward_expand(gf, ggml_cpy(c, ggml_permute(c, k, 0, 2, 1, 3), k_dst));
                ggml_build_forward_expand(gf, ggml_cpy(c, ggml_permute(c, v, 0, 2, 1, 3), v_dst));
                if (il < L - 1) {
                    ggml_tensor* K = ggml_view_3d(c, kc, D, 1, H, kc->nb[1], kc->nb[2], 0);
                    ggml_tensor* V = ggml_view_3d(c, vc, D, 1, H, vc->nb[1], vc->nb[2], 0);
                    ggml_tensor* att = ggml_flash_attn_ext(c, ggml_permute(c, q, 0, 2, 1, 3), K, V, nullptr, 1.0f, 0.0f, 0.0f);
                    x = ggml_add(c, x, ggml_mul_mat(c, LW.out, ggml_reshape_2d(c, att, d, 1)));
                    h = layer_norm(c, x, LW.fn_w, LW.fn_b, 1e-5f);
                    x = ggml_add(c, x, ggml_mul_mat(c, LW.down, ggml_gelu_erf(c, ggml_mul_mat(c, LW.up, h))));
                }
            }
            allocate_checked(galloc_pre, gf, c);
            int32_t p0 = 0;
            ggml_backend_tensor_set(t_pos, &p0, 0, sizeof(int32_t));
            compute_checked(backend, gf, c);
            ggml_free(c);
            cached_null0 = true;
        }
    }

    void run_branch_z(int br, int pos0, const int32_t* tokens, int nt, const float* latent, std::vector<float>& z_out, bool is_prefill, int layersToRun = 24, int64_t* metrics = nullptr) {
        const auto setup = metrics ? ggml_time_us() : 0;
        const int d = hp.d_model, H = hp.n_heads, D = hp.head_dim, L = std::min((int)hp.n_layers, layersToRun), ld = hp.latent_dim;
        const int T = nt + 1;
        const int n_kv = pos0 + T;

        ggml_init_params ip{arena.size(), arena.data(), true};
        ggml_context* c = ggml_init(ip);
        ggml_cgraph* gf = ggml_new_graph_custom(c, 4096, false);

        ggml_tensor* t_lat = ggml_new_tensor_2d(c, GGML_TYPE_F32, ld, 1);
        ggml_set_input(t_lat);
        ggml_tensor* t_pos = ggml_new_tensor_1d(c, GGML_TYPE_I32, T);
        ggml_set_input(t_pos);
        ggml_tensor* t_tok = nullptr;
        ggml_tensor* t_mask = nullptr;

        ggml_tensor* x_lat = ggml_add(c, linear(c, in_proj, nullptr, t_lat), audio_cond);
        ggml_tensor* x = x_lat;
        if (nt > 0) {
            t_tok = ggml_new_tensor_1d(c, GGML_TYPE_I32, nt);
            ggml_set_input(t_tok);
            ggml_tensor* te = ggml_get_rows(c, tok_embd, t_tok);
            x = ggml_concat(c, te, x_lat, 1);
        }
        if (T > 1) {
            t_mask = ggml_new_tensor_2d(c, GGML_TYPE_F16, n_kv, GGML_PAD(T, 16));
            ggml_set_input(t_mask);
        }

        for (int il = 0; il < L; il++) {
            const LayerW& LW = layers[il];
            ggml_tensor* h = layer_norm(c, x, LW.an_w, LW.an_b, 1e-5f);
            ggml_tensor* qkv = ggml_mul_mat(c, LW.qkv, h);
            const size_t es = ggml_element_size(qkv);
            ggml_tensor* q = ggml_view_3d(c, qkv, D, H, T, D * es, qkv->nb[1], 0);
            ggml_tensor* k = ggml_view_3d(c, qkv, D, H, T, D * es, qkv->nb[1], d * es);
            ggml_tensor* v = ggml_view_3d(c, qkv, D, H, T, D * es, qkv->nb[1], 2 * d * es);
            q = ggml_rope_ext(c, q, t_pos, nullptr, D, GGML_ROPE_TYPE_NORMAL, 0, hp.rope_max_period, 1.f, 0.f, 1.f, 32.f, 1.f);
            k = ggml_rope_ext(c, k, t_pos, nullptr, D, GGML_ROPE_TYPE_NORMAL, 0, hp.rope_max_period, 1.f, 0.f, 1.f, 32.f, 1.f);
            ggml_tensor* kc = k_cache[br][il];
            ggml_tensor* vc = v_cache[br][il];
            ggml_tensor* k_dst = ggml_view_3d(c, kc, D, T, H, kc->nb[1], kc->nb[2], (size_t)pos0 * kc->nb[1]);
            ggml_tensor* v_dst = ggml_view_3d(c, vc, D, T, H, vc->nb[1], vc->nb[2], (size_t)pos0 * vc->nb[1]);
            ggml_build_forward_expand(gf, ggml_cpy(c, ggml_permute(c, k, 0, 2, 1, 3), k_dst));
            ggml_build_forward_expand(gf, ggml_cpy(c, ggml_permute(c, v, 0, 2, 1, 3), v_dst));

            ggml_tensor* K = ggml_view_3d(c, kc, D, n_kv, H, kc->nb[1], kc->nb[2], 0);
            ggml_tensor* V = ggml_view_3d(c, vc, D, n_kv, H, vc->nb[1], vc->nb[2], 0);
            const bool last = il == L - 1 && T > 1;
            if (last) {
                q = ggml_view_3d(c, q, D, H, 1, q->nb[1], q->nb[2], (size_t)(T - 1) * q->nb[2]);
                x = ggml_view_2d(c, x, d, 1, x->nb[1], (size_t)(T - 1) * x->nb[1]);
            }
            ggml_tensor* att = ggml_flash_attn_ext(c, ggml_permute(c, q, 0, 2, 1, 3), K, V,
                                                   last ? nullptr : t_mask, 1.0f, 0.0f, 0.0f);
            ggml_tensor* rows = ggml_reshape_2d(c, att, d, last ? 1 : T);
            x = ggml_add(c, x, ggml_mul_mat(c, LW.out, rows));
            h = layer_norm(c, x, LW.fn_w, LW.fn_b, 1e-5f);
            x = ggml_add(c, x, ggml_mul_mat(c, LW.down, ggml_gelu_erf(c, ggml_mul_mat(c, LW.up, h))));
        }
        ggml_tensor* z = layer_norm(c, x, out_norm_w, out_norm_b, 1e-5f);
        ggml_build_forward_expand(gf, z);

        allocate_checked(is_prefill ? galloc_pre : galloc_step, gf, c);
        ggml_backend_tensor_set(t_lat, latent, 0, ld * sizeof(float));
        std::vector<int32_t> pos(T);
        for (int i = 0; i < T; i++) pos[i] = pos0 + i;
        ggml_backend_tensor_set(t_pos, pos.data(), 0, T * sizeof(int32_t));
        if (t_tok) ggml_backend_tensor_set(t_tok, tokens, 0, nt * sizeof(int32_t));
        if (t_mask) fill_causal_mask(t_mask, pos0, T, n_kv);
        if (metrics) metrics[DL_SETUP] = ggml_time_us() - setup;
#ifdef DONG_LAO_ARM_Q8
        struct TraceGuard {
            ggml_threadpool_t pool;
            ~TraceGuard() { if (pool) donglao_trace(pool, nullptr); }
        } trace{metrics ? pool : nullptr};
        if (trace.pool) donglao_trace(trace.pool, metrics);
#endif
        compute_checked(backend, gf, c);

        z_out.resize(d);
        ggml_backend_tensor_get(z, z_out.data(), 0, d * sizeof(float));
        ggml_free(c);
    }

    void run_guided_head(const float* zc, const float* zn, const float* noise, float* lat_out, float* eos_out) {
        const int d = hp.d_model, ld = hp.latent_dim;
        ggml_init_params ip{arena.size(), arena.data(), true};
        ggml_context* c = ggml_init(ip);
        ggml_cgraph* gf = ggml_new_graph_custom(c, 512, false);

        ggml_tensor* t_zc = ggml_new_tensor_2d(c, GGML_TYPE_F32, d, 1);
        ggml_set_input(t_zc);
        ggml_tensor* t_zn = ggml_new_tensor_2d(c, GGML_TYPE_F32, d, 1);
        ggml_set_input(t_zn);
        ggml_tensor* t_noise = ggml_new_tensor_2d(c, GGML_TYPE_F32, ld, 1);
        ggml_set_input(t_noise);
        ggml_tensor* z = ggml_add(c, t_zn, ggml_scale(c, ggml_sub(c, t_zc, t_zn), cfg_coef));

        ggml_tensor* lo = nullptr;
        ggml_tensor* eo = nullptr;
        build_head(c, z, t_noise, lo, eo);
        ggml_build_forward_expand(gf, lo);
        ggml_build_forward_expand(gf, eo);

        allocate_checked(galloc_head, gf, c);
        ggml_backend_tensor_set(t_zc, zc, 0, d * sizeof(float));
        ggml_backend_tensor_set(t_zn, zn, 0, d * sizeof(float));
        ggml_backend_tensor_set(t_noise, noise, 0, ld * sizeof(float));
        compute_checked(backend, gf, c);
        ggml_backend_tensor_get(lo, lat_out, 0, ld * sizeof(float));
        ggml_backend_tensor_get(eo, eos_out, 0, sizeof(float));
        ggml_free(c);
    }

    void run_batched_cfg_step(int pos_c, int pos_n, const float* latent, const float* noise, float* lat_out, float* eos_out) {
        const int d = hp.d_model, H = hp.n_heads, D = hp.head_dim, L = hp.n_layers, ld = hp.latent_dim;
        ggml_init_params ip{arena.size(), arena.data(), true};
        ggml_context* c = ggml_init(ip);
        ggml_cgraph* gf = ggml_new_graph_custom(c, 6144, false);

        ggml_tensor* t_lat = ggml_new_tensor_2d(c, GGML_TYPE_F32, ld, 1);
        ggml_set_input(t_lat);
        ggml_tensor* t_noise = ggml_new_tensor_2d(c, GGML_TYPE_F32, ld, 1);
        ggml_set_input(t_noise);
        ggml_tensor* t_pos_c = ggml_new_tensor_1d(c, GGML_TYPE_I32, 1);
        ggml_set_input(t_pos_c);
        ggml_tensor* t_pos_n = ggml_new_tensor_1d(c, GGML_TYPE_I32, 1);
        ggml_set_input(t_pos_n);

        ggml_tensor* x1 = ggml_add(c, linear(c, in_proj, nullptr, t_lat), audio_cond);
        ggml_tensor* x = ggml_concat(c, x1, x1, 1);

        int pos_arr[2] = {pos_c, pos_n};
        ggml_tensor* tpos_arr[2] = {t_pos_c, t_pos_n};
        for (int il = 0; il < L; il++) {
            const LayerW& LW = layers[il];
            ggml_tensor* h = layer_norm(c, x, LW.an_w, LW.an_b, 1e-5f);
            ggml_tensor* qkv = ggml_mul_mat(c, LW.qkv, h);
            const size_t es = ggml_element_size(qkv);
            ggml_tensor* att_br[2];
            for (int br = 0; br < 2; br++) {
                size_t col_off = (size_t)br * qkv->nb[1];
                ggml_tensor* q = ggml_view_3d(c, qkv, D, H, 1, D * es, qkv->nb[1], col_off);
                ggml_tensor* k = ggml_view_3d(c, qkv, D, H, 1, D * es, qkv->nb[1], col_off + d * es);
                ggml_tensor* v = ggml_view_3d(c, qkv, D, H, 1, D * es, qkv->nb[1], col_off + 2 * d * es);
                q = ggml_rope_ext(c, q, tpos_arr[br], nullptr, D, GGML_ROPE_TYPE_NORMAL, 0, hp.rope_max_period, 1.f, 0.f, 1.f, 32.f, 1.f);
                k = ggml_rope_ext(c, k, tpos_arr[br], nullptr, D, GGML_ROPE_TYPE_NORMAL, 0, hp.rope_max_period, 1.f, 0.f, 1.f, 32.f, 1.f);
                ggml_tensor* kc = k_cache[br][il];
                ggml_tensor* vc = v_cache[br][il];
                ggml_tensor* k_dst = ggml_view_3d(c, kc, D, 1, H, kc->nb[1], kc->nb[2], (size_t)pos_arr[br] * kc->nb[1]);
                ggml_tensor* v_dst = ggml_view_3d(c, vc, D, 1, H, vc->nb[1], vc->nb[2], (size_t)pos_arr[br] * vc->nb[1]);
                ggml_build_forward_expand(gf, ggml_cpy(c, ggml_permute(c, k, 0, 2, 1, 3), k_dst));
                ggml_build_forward_expand(gf, ggml_cpy(c, ggml_permute(c, v, 0, 2, 1, 3), v_dst));
                int nkv = pos_arr[br] + 1;
                ggml_tensor* K = ggml_view_3d(c, kc, D, nkv, H, kc->nb[1], kc->nb[2], 0);
                ggml_tensor* V = ggml_view_3d(c, vc, D, nkv, H, vc->nb[1], vc->nb[2], 0);
                ggml_tensor* a = ggml_flash_attn_ext(c, ggml_permute(c, q, 0, 2, 1, 3), K, V, nullptr, 1.0f, 0.0f, 0.0f);
                att_br[br] = ggml_reshape_2d(c, a, d, 1);
            }
            ggml_tensor* att = ggml_concat(c, att_br[0], att_br[1], 1);
            x = ggml_add(c, x, ggml_mul_mat(c, LW.out, att));
            h = layer_norm(c, x, LW.fn_w, LW.fn_b, 1e-5f);
            x = ggml_add(c, x, ggml_mul_mat(c, LW.down, ggml_gelu_erf(c, ggml_mul_mat(c, LW.up, h))));
        }

        ggml_tensor* z2 = layer_norm(c, x, out_norm_w, out_norm_b, 1e-5f);
        ggml_tensor* zc = ggml_view_2d(c, z2, d, 1, z2->nb[1], 0);
        ggml_tensor* zn = ggml_view_2d(c, z2, d, 1, z2->nb[1], z2->nb[1]);
        ggml_tensor* z = ggml_add(c, zn, ggml_scale(c, ggml_sub(c, zc, zn), cfg_coef));

        ggml_tensor* lo = nullptr;
        ggml_tensor* eo = nullptr;
        build_head(c, z, t_noise, lo, eo);
        ggml_build_forward_expand(gf, lo);
        ggml_build_forward_expand(gf, eo);

        allocate_checked(galloc_step, gf, c);
        ggml_backend_tensor_set(t_lat, latent, 0, ld * sizeof(float));
        ggml_backend_tensor_set(t_noise, noise, 0, ld * sizeof(float));
        ggml_backend_tensor_set(t_pos_c, &pos_c, 0, sizeof(int32_t));
        ggml_backend_tensor_set(t_pos_n, &pos_n, 0, sizeof(int32_t));
        compute_checked(backend, gf, c);

        ggml_backend_tensor_get(lo, lat_out, 0, ld * sizeof(float));
        ggml_backend_tensor_get(eo, eos_out, 0, sizeof(float));
        ggml_free(c);
    }
};

using Timer = std::chrono::steady_clock;

static int64_t microsSince(Timer::time_point start) {
    return std::chrono::duration_cast<std::chrono::microseconds>(Timer::now() - start).count();
}

struct Timing {
    std::atomic<int64_t> selectedInputUs{0}, selectedInputs{0};
    std::atomic<int64_t> selectedStepUs{0}, selectedSteps{0};
    std::atomic<int64_t> inputUs{0}, firstUs{0}, firstCount{0}, stepUs{0}, steps{0};
};

Timing timing;

using dtts::Probe;
using dtts::Schedule;

const char* kernelName(int mode) {
    if (mode == 4) return "I8MM-4x4";
    return mode == 3 ? "I8MM-2x4" : mode == 2 ? "I8MM" : mode == 1 ? "DotProd" : "GGML";
}

enum Phase { ShortInput, LongInput, Step };

struct InputSample {
    int tokens = 0, prefix = 0;
    int64_t setup = 0, graph = 0, first = 0;
};

struct RecentInputs {
    std::array<InputSample, 48> data{};
    size_t next = 0;

    void add(InputSample sample) {
        data[next] = sample;
        next = (next + 1) % data.size();
    }

    std::string describe(int low, int high, int prefix) const {
        std::vector<int64_t> setup, graph, first;
        for (const auto& sample : data) {
            if (sample.tokens < low || sample.tokens > high || sample.prefix != prefix) continue;
            setup.push_back(sample.setup);
            graph.push_back(sample.graph);
            first.push_back(sample.first);
        }
        std::string result = " tokens=" + std::to_string(low);
        if (low != high) result += "-" + std::to_string(high);
        result += " prefix=" + std::to_string(prefix) + " n=" + std::to_string(graph.size());
        if (graph.empty()) return low == high ? result : "";
        auto stats = [](std::vector<int64_t>& values) {
            std::sort(values.begin(), values.end());
            const auto n = values.size();
            return std::to_string((values[(n-1)/2] + values[n/2])/2) + "/" +
                std::to_string(values[(9*n-1)/10]);
        };
        return result + " us p50/p90 setup=" + stats(setup) + " graph=" + stats(graph) +
            " firstPCM=" + stats(first);
    }
};

struct Tuning {
    Schedule selected;
    int tokens = 0;
    int64_t baseline = 0, cost = 0;
    std::vector<Probe> candidates;
    dtts::LatencyWindow live;
    PrefillStats prefill;
    RecentInputs recent;
    int prefix = 0;

    void accept(const std::vector<Probe>& group, size_t winner, int count, int position = 0) {
        if (!selected.same(group[winner].config) || position != prefix) {
            prefill = {};
            recent = {};
        }
        prefix = position;
        selected = group[winner].config;
        tokens = count;
        baseline = group.front().median();
        cost = group[winner].median();
        candidates = count ? dtts::inputCandidates(group, selected) : dtts::shortlist(group, selected);
    }
};

struct Profile {
    std::array<Tuning, 3> tuning;
    int pending() const {
        for (int i = 0; i < 3; ++i) if (tuning[i].live.pending) return i;
        return -1;
    }
    int cores = 0;
    int slices = 0, completed = 0, interrupted = 0, restored = 0;
    std::string stage = "waiting";
    bool done = false;
    std::string trials;
};

std::mutex profileLock;
Profile measured;

struct Trials {
    std::vector<Probe> group;
    std::vector<float> reference;
    size_t cursor = 0;

    void restrictShortInput(Schedule selected) {
        group.erase(std::remove_if(group.begin(), group.end(), [selected](const Probe& probe) {
            return probe.config.mode == 4 && !probe.config.same(selected);
        }), group.end());
    }

    template <class Run>
    bool next(Run run) {
        const size_t n = group.size();
        if (!n) throw std::runtime_error("Missing CPU candidates");
        if (reference.empty()) {
            std::vector<float> output;
            run(group.front().config, output);
            if (!dtts::comparable(output, output)) throw std::runtime_error("Invalid reference");
            reference = std::move(output);
            return false;
        }
        size_t round = cursor / n;
        size_t index = round == 1 ? n - 1 - cursor % n : (cursor + round) % n;
        auto& probe = group[index];
        if (probe.valid) {
            std::vector<float> output;
            output.reserve(reference.size());
            auto start = Timer::now();
            run(probe.config, output);
            probe.times[round] = microsSince(start);
            probe.valid = dtts::comparable(reference, output, &probe.maxRelativeError);
            if (!group.front().valid) throw std::runtime_error("Unstable reference");
        }
        return ++cursor == 3 * n;
    }
};

struct Observation {
    InputSample input;
    int64_t step = 0;
    PrefillTimes prefill{};
};

struct Placement {
    std::array<std::atomic<int>, 32> counts{};
    std::atomic<int> other{0};

    void sample() {
#if defined(__linux__)
        const int cpu = sched_getcpu();
        if (cpu >= 0 && cpu < (int)counts.size()) {
            ++counts[cpu];
            return;
        }
#endif
        ++other;
    }
};

Placement inputCores, stepCores, decoderCores;

struct TeacherHandle {
    std::unique_ptr<dtts::Weights> weights;
    std::unique_ptr<TeacherEngine> engine;
    std::unique_ptr<dtts::Decoder> decoder;
    std::mutex mu;
    std::string cached_voice_id;
    Profile profile;
    Observation observation;
    int reviewing = -1;
    Trials trials;
    uint64_t trialKey = 0;
    std::vector<float> neutral;
};

int availableMode(const TeacherEngine& engine) {
#ifdef DONG_LAO_ARM_Q8
    if (engine.pool) return donglao_arm_mode();
#else
    (void)engine;
#endif
    return 0;
}

uint64_t voiceKey(const TeacherHandle& h) {
    return std::hash<std::string>{}(h.cached_voice_id + "/" + std::to_string(h.engine->cached_voice_len));
}

std::string saveTuning(const TeacherHandle& h) {
    const auto& p = h.profile;
    if (!p.completed || p.stage == "error") return {};
    std::ostringstream out;
    out << p.cores << ' ' << availableMode(*h.engine) << ' ' << p.stage << ' '
        << p.completed << ' ' << h.reviewing;
    auto schedule = [&](Schedule s) { out << ' ' << s.mode << ' ' << s.threads; };
    for (const auto& t : p.tuning) {
        out << ' ' << t.cost;
        if (!t.cost) continue;
        schedule(t.selected);
        out << ' ' << t.tokens << ' ' << t.prefix << ' ' << t.baseline << ' ' << t.live.pending
            << ' ' << t.candidates.size();
        for (const auto& c : t.candidates) schedule(c.config);
    }
    out << ' ' << h.trials.group.size();
    if (!h.trials.group.empty()) {
        out << ' ' << h.trialKey << ' ' << h.trials.cursor;
        for (const auto& c : h.trials.group) {
            schedule(c.config);
            out << ' ' << c.valid << ' ' << c.maxRelativeError;
            for (auto elapsed : c.times) out << ' ' << elapsed;
        }
    }
    return out.str();
}

bool restoreTuning(TeacherHandle& h, const std::string& data) {
    if (h.profile.completed || h.profile.done || h.engine->cached_voice_len) return false;
    std::istringstream in(data);
    Profile p;
    Trials trials;
    int mode, review;
    uint64_t key = 0;
    if (!(in >> p.cores >> mode >> p.stage >> p.completed >> review) ||
        p.cores != h.profile.cores || mode != availableMode(*h.engine) ||
        p.completed <= 0 || p.completed > 10000000 || review < -1 || review > Step) return false;
    p.tuning[ShortInput].selected.threads = std::min(p.cores, 2);
    auto schedule = [&](Schedule& s, bool step) {
        return (in >> s.mode >> s.threads) && s.mode >= 0 && s.mode <= (step ? std::min(mode, 2) : mode) &&
            s.threads >= 1 && s.threads <= (step ? (p.cores >= 3 ? 2 : 1) : std::min(4, p.cores));
    };
    auto baseline = [&](bool step) { return Schedule{0, step ? 1 : std::min(2, p.cores)}; };
    constexpr int64_t limit = 60000000;
    for (int i = 0; i <= Step; ++i) {
        auto& t = p.tuning[i];
        const bool step = i == Step;
        if (!(in >> t.cost) || t.cost < 0 || t.cost > limit) return false;
        if (!t.cost) continue;
        int count;
        if (!schedule(t.selected, step) ||
            !(in >> t.tokens >> t.prefix >> t.baseline >> t.live.pending >> count) ||
            count < 1 || count > 20 || t.baseline <= 0 || t.baseline > limit) return false;
        auto validLength = [&](int n) {
            return i == ShortInput ? n >= 1 && n <= dtts::shortLimit : n > dtts::shortLimit && n <= 64;
        };
        if (step ? (t.tokens || t.prefix || t.live.pending < 0 || t.live.pending > 1)
                 : (!validLength(t.tokens) || t.prefix < 1 || t.prefix >= h.engine->n_ctx ||
                    (t.live.pending && !validLength(t.live.pending)))) return false;
        bool found = false;
        t.candidates.resize(count);
        for (auto& c : t.candidates) {
            if (!schedule(c.config, step)) return false;
            found |= c.config.same(t.selected);
        }
        if (!found || !t.candidates.front().config.same(baseline(step))) return false;
    }
    const bool hasStep = p.tuning[Step].cost > 0;
    const bool hasShort = p.tuning[ShortInput].cost > 0;
    p.done = p.tuning[LongInput].cost > 0;
    if ((hasShort && !hasStep) || (p.done && !hasShort)) return false;
    const bool step = review >= 0 ? review == Step : !hasStep;
    const auto& stage = p.stage;
    int count;
    if (!(in >> count) || count < 0 || count > 20) return false;
    if (review >= 0) {
        if (!p.done || !p.tuning[review].live.pending || !count ||
            stage != (step ? "review-step" : review == ShortInput ? "review-short" : "review-long")) return false;
    } else if (p.done) {
        if (stage != "done" || count) return false;
    } else {
        if (p.pending() >= 0) return false;
        if (step) {
            if (!count || (stage != "step" && stage != "confirm")) return false;
        } else if (stage != (hasShort ? "long-screen" : "screen") &&
                   (!count || (stage != (hasShort ? "long-validation" : "validation") &&
                               stage != (hasShort ? "long-confirm" : "input-confirm")))) return false;
    }
    if (count) {
        if (!(in >> key >> trials.cursor) || trials.cursor >= 3u * count) return false;
        trials.group.resize(count);
        bool found = false;
        for (auto& c : trials.group) {
            if (!schedule(c.config, step) || !(in >> c.valid >> c.maxRelativeError) ||
                !std::isfinite(c.maxRelativeError) || c.maxRelativeError < 0) return false;
            if (review >= 0 && c.config.same(p.tuning[review].selected)) found = true;
            for (auto& elapsed : c.times)
                if (!(in >> elapsed) || elapsed < 0 || elapsed > limit) return false;
        }
        if ((review >= 0 && !found) || !trials.group.front().valid ||
            !trials.group.front().config.same(baseline(step))) return false;
    }
    in >> std::ws;
    if (!in.eof()) return false;
    p.restored = p.completed;
    h.profile = std::move(p);
    h.trials = std::move(trials);
    h.reviewing = review;
    h.trialKey = key;
    return true;
}

void publishProfile(const Profile& profile) {
    std::lock_guard<std::mutex> lock(profileLock);
    measured = profile;
}

void describe(Profile& profile, const std::vector<Probe>& tests) {
    for (const auto& test : tests) {
        profile.trials += " ";
        profile.trials += kernelName(test.config.mode);
        profile.trials += "/" + std::to_string(test.config.threads) + "=";
        profile.trials += test.valid
            ? std::to_string(test.median()) + "/" + std::to_string(test.worst()) : "rejected";
        if (test.maxRelativeError > 0) {
            profile.trials += "(rms=" + std::to_string(test.maxRelativeError) + ")";
        } else if (!test.valid) {
            profile.trials += "(nonfinite-or-size)";
        }
    }
}

int calibrate(TeacherHandle& h, const std::vector<int32_t>& tokens,
              JNIEnv* env, jobject callback, jmethodID active) {
    auto& eng = *h.engine;
    auto& profile = h.profile;
    auto& trials = h.trials;
    auto started = Timer::now();
    GraphCancellation cancel(eng.backend, env, callback, active);
    const int hardware = availableMode(eng);
    const Schedule baseline{0, std::min(2, profile.cores)};
    auto& stepTuning = profile.tuning[Step];
    auto& shortTuning = profile.tuning[ShortInput];
    const auto key = voiceKey(h);
    if (h.trialKey != key) {
        h.trialKey = key;
        trials = Trials{};
        if (!stepTuning.cost) {
            profile.completed = 0;
            profile.trials.clear();
        }
        if (!profile.done) {
            auto previous = profile.trials.find(shortTuning.cost ? "\nLong screen" : "\nInput screen");
            if (previous != std::string::npos) profile.trials.resize(previous);
        }
    }
    if (profile.done && h.reviewing < 0) h.reviewing = profile.pending();
    const bool review = h.reviewing >= 0;
    const bool step = review ? h.reviewing == Step : !stepTuning.cost;
    const bool longer = review ? h.reviewing == LongInput : shortTuning.cost && !step;
    auto& tuning = profile.tuning[step ? Step : longer ? LongInput : ShortInput];
    const bool shortInput = !step && !longer;
    if (trials.group.empty()) {
        if (review) {
            profile.stage = step ? "review-step" : longer ? "review-long" : "review-short";
            trials.group = tuning.candidates;
        } else if (step) {
            profile.stage = "step";
            for (int mode = 0; mode <= std::min(hardware, 2); ++mode) {
                for (int threads = 1; threads <= (profile.cores >= 3 ? 2 : 1); ++threads)
                    trials.group.push_back({Schedule{mode, threads}});
            }
        } else {
            profile.stage = longer ? "long-screen" : "screen";
            trials.group.push_back({baseline});
            for (int mode = 0; mode <= hardware; ++mode) {
                for (int threads = 1; threads <= std::min(4, profile.cores); ++threads) {
                    Schedule config{mode, threads};
                    if (!baseline.same(config)) trials.group.push_back({config});
                }
            }
        }
        if (shortInput) trials.restrictShortInput(tuning.selected);
    }
    ++profile.slices;
    const int pos = eng.cached_voice_len;
    const int nt = step ? 0 : review ? tuning.live.pending : longer ? dtts::longTokens : dtts::shortTokens;
    std::vector<int32_t> sample(nt);
    for (int i = 0; i < nt; ++i) sample[i] = tokens[i % tokens.size()];
    const bool confirming = profile.stage == "confirm";
    const bool screen = profile.stage == "screen" || profile.stage == "long-screen";
    std::array<float, 64> latent{}, noise{};
    for (int i = 0; i < 64; ++i) {
        latent[i] = (float)((i * 37) % 43 - 21) / 32;
        noise[i] = (float)((i * 17) % 53 - 26) / 32;
    }
    for (;;) {
        if (env->ExceptionCheck() || env->CallBooleanMethod(callback, active) != JNI_TRUE ||
            env->ExceptionCheck()) throw SynthesisCancelled{};
        bool finished = trials.next([&](Schedule config, std::vector<float>& output) {
            eng.configure(config);
            if (step) {
                output.resize(65);
                eng.run_batched_cfg_step(pos, 2, latent.data(), noise.data(), output.data(), &output[64]);
            } else {
                eng.run_branch_z(0, pos, sample.data(), nt, eng.bos_lat_vec.data(), output,
                                 true, screen ? 4 : eng.hp.n_layers);
            }
        });
        ++profile.completed;
        if (finished) break;
        if (microsSince(started) >= 450000) return 2;
    }
    if (shortInput && profile.restored) trials.restrictShortInput(tuning.selected);
    auto& group = trials.group;
    const size_t selected = step ? dtts::fastest(group) : dtts::inputWinner(group);
    const auto winner = group[selected];
    if (review) {
        size_t current = 0;
        while (current < group.size() && !group[current].config.same(tuning.selected)) ++current;
        if (current == group.size()) throw std::runtime_error("Missing validated CPU choice");
        size_t best = step ? dtts::reviewWinner(group, current) : dtts::inputWinner(group, current);
        profile.trials += "\n" + profile.stage + " tokens=" + std::to_string(nt);
        describe(profile, group);
        if (!step) {
            profile.trials += "\nBefore review " + std::string(kernelName(tuning.selected.mode)) + "/" +
                std::to_string(tuning.selected.threads) + tuning.recent.describe(nt, nt, pos);
        }
        tuning.accept(group, best, nt, step ? 0 : pos);
        tuning.live.complete(best != current);
        h.reviewing = -1;
        trials = Trials{};
        profile.stage = "done";
        return profile.pending() < 0 ? 0 : 2;
    }
    if (step) {
        profile.trials += confirming ? "\nStep confirmation (median/max us):" : "Step validation (median/max us):";
        describe(profile, group);
        size_t contender = dtts::challenger(group, selected);
        if (!confirming && contender != selected) {
            Trials retry;
            retry.group.push_back({group.front().config});
            retry.group.push_back({group[contender].config});
            if (selected) retry.group.push_back({winner.config});
            trials = std::move(retry);
            profile.stage = "confirm";
            return 2;
        }
        tuning.accept(group, selected, nt);
        profile.stage = "screen";
        trials = Trials{};
    } else if (screen) {
        profile.trials += longer ? "\nLong screen (4 layers, median/max us):"
                                 : "\nInput screen (4 layers, median/max us):";
        describe(profile, group);
        Trials validation;
        validation.group = dtts::inputCandidates(group, longer ? shortTuning.selected : baseline);
        trials = std::move(validation);
        profile.stage = longer ? "long-validation" : "validation";
    } else {
        const bool recheck = profile.stage == "input-confirm" || profile.stage == "long-confirm";
        profile.trials += longer ? "\nLong" : "\nInput";
        profile.trials += recheck ? " confirmation" : " validation";
        profile.trials += " (all layers, median/max us):";
        describe(profile, group);
        if (!recheck && !selected && dtts::challenger(group, selected) != selected) {
            Trials retry;
            retry.group.push_back({baseline});
            for (const auto& candidate : group) {
                if (candidate.valid && (candidate.config.mode == 3 || candidate.fasterMedian(group.front())))
                    retry.group.push_back({candidate.config});
            }
            trials = std::move(retry);
            profile.stage = longer ? "long-confirm" : "input-confirm";
            return 2;
        }
        tuning.accept(group, selected, nt, pos);
        profile.stage = longer ? "done" : "long-screen";
        profile.done = longer;
        trials = Trials{};
        if (longer) h.trialKey = 0;
    }
    return profile.done ? 0 : 2;
}

bool finite_vec(const float* p, size_t n) {
    for (size_t i = 0; i < n; i++) {
        if (!std::isfinite(p[i])) return false;
    }
    return true;
}

}

extern "C" JNIEXPORT jlong JNICALL
Java_com_google_android_accessibility_talkback_aitts_DongLaoGgufRuntime_nativeCreate(
    JNIEnv* env, jobject, jstring modelPath, jint maxThreads) {
    if (!modelPath) return 0;
    const char* path = env->GetStringUTFChars(modelPath, nullptr);
    if (!path) return 0;
    std::string path_str(path);
    env->ReleaseStringUTFChars(modelPath, path);

    try {
        auto h = std::make_unique<TeacherHandle>();
        int mt = std::max(1, std::min(8, (int)maxThreads));
        h->profile.cores = mt;
        h->profile.tuning[ShortInput].selected.threads = std::min(mt, 2);
        const int dec_threads = 1;
        h->weights = std::make_unique<dtts::Weights>(path_str, true);
        if (h->weights->hp().n_layers != 24 || h->weights->hp().latent_dim != 64) {
            return 0;
        }
        h->engine = std::make_unique<TeacherEngine>(*h->weights, std::min(4, mt));
        h->decoder = std::make_unique<dtts::Decoder>(*h->weights, dec_threads);
        publishProfile(h->profile);
        return reinterpret_cast<jlong>(h.release());
    } catch (...) {
        return 0;
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_google_android_accessibility_talkback_aitts_DongLaoGgufRuntime_nativeCheckpoint(
    JNIEnv* env, jobject, jlong handle) {
    if (!handle) return nullptr;
    auto& h = *reinterpret_cast<TeacherHandle*>(handle);
    try {
        std::lock_guard<std::mutex> lock(h.mu);
        auto state = saveTuning(h);
        return state.empty() ? nullptr : env->NewStringUTF(state.c_str());
    } catch (...) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_google_android_accessibility_talkback_aitts_DongLaoGgufRuntime_nativeRestore(
    JNIEnv* env, jobject, jlong handle, jstring state) {
    if (!handle || !state || env->GetStringUTFLength(state) > 8192) return JNI_FALSE;
    auto& h = *reinterpret_cast<TeacherHandle*>(handle);
    const char* data = env->GetStringUTFChars(state, nullptr);
    if (!data) return JNI_FALSE;
    bool restored = false;
    try {
        std::lock_guard<std::mutex> lock(h.mu);
        restored = restoreTuning(h, data);
        if (restored) publishProfile(h.profile);
    } catch (...) {
        restored = false;
    }
    env->ReleaseStringUTFChars(state, data);
    return restored ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_google_android_accessibility_talkback_aitts_DongLaoGgufRuntime_nativeDestroy(
    JNIEnv*, jobject, jlong handle) {
    if (!handle) return;
    delete reinterpret_cast<TeacherHandle*>(handle);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_google_android_accessibility_talkback_aitts_DongLaoGgufRuntime_nativeSynthesize(
    JNIEnv* env, jobject, jlong handle, jintArray jTokens, jstring jVoiceId,
    jfloatArray jVoicePrompt, jint voiceFrames, jint maxFrames,
    jfloat temperature, jfloat guidance, jboolean trial, jfloat eosThreshold, jint eosCountdown, jint holdbackSamples,
    jobject callback) {
    if (!handle || !jTokens || !jVoiceId || !jVoicePrompt || !callback) return -1;
    auto* h = reinterpret_cast<TeacherHandle*>(handle);
    std::lock_guard<std::mutex> run_lock(h->mu);

    h->observation = {};
    jclass cbClass = env->GetObjectClass(callback);
    jmethodID isActiveMid = env->GetMethodID(cbClass, "isActive", "()Z");
    jmethodID onAudioMid = env->GetMethodID(cbClass, "onAudio", "([S)V");
    if (!isActiveMid || !onAudioMid) return -1;

    auto check_active = [&]() -> bool {
        if (env->ExceptionCheck()) return false;
        jboolean ok = env->CallBooleanMethod(callback, isActiveMid);
        return !env->ExceptionCheck() && ok == JNI_TRUE;
    };

    if (!check_active()) return 1;

    jsize nt = env->GetArrayLength(jTokens);
    jsize vlen = env->GetArrayLength(jVoicePrompt);
    if (nt <= 0 || voiceFrames <= 0 || vlen != voiceFrames * 64) return -1;

    std::vector<int32_t> toks((size_t)nt);
    env->GetIntArrayRegion(jTokens, 0, nt, toks.data());

    const char* vid_c = env->GetStringUTFChars(jVoiceId, nullptr);
    if (!vid_c) return -1;
    std::string voice_id(vid_c);
    env->ReleaseStringUTFChars(jVoiceId, vid_c);

    try {
        TeacherEngine& eng = *h->engine;
        dtts::Decoder& dec = *h->decoder;

        if (!(guidance >= 1.0f && guidance <= 3.0f)) return -1;
        eng.cfg_coef = guidance;
        int max_allowed = eng.n_ctx - (1 + voiceFrames + nt + 2);
        if (max_allowed <= 0) return -1;
        int limit_frames = std::min((int)maxFrames, max_allowed);
        int holdback = std::max(0, (int)holdbackSamples);

        std::atomic<bool> cancelled{false};
        GraphCancellation cancellation(eng.backend, env, callback, isActiveMid);
        const bool measure = !trial && limit_frames > 2;
        const auto& longer = h->profile.tuning[LongInput];
        const auto& input = nt > dtts::shortLimit && longer.cost ? longer : h->profile.tuning[ShortInput];
        const auto& steps = h->profile.tuning[Step];
        if (h->cached_voice_id != voice_id || eng.cached_voice_len != 1 + voiceFrames || !eng.cached_null0) {
            std::vector<float> voice((size_t)vlen);
            env->GetFloatArrayRegion(jVoicePrompt, 0, vlen, voice.data());
            if (env->ExceptionCheck()) return -1;
            h->cached_voice_id.clear();
            eng.cached_voice_len = 0;
            eng.configure({std::min(input.selected.mode, 2), input.selected.threads});
            eng.cache_voice_prefix(voice.data(), voiceFrames);
            h->cached_voice_id = voice_id;
        }
        if (!check_active()) return 1;

        eng.configure(input.selected);
        const auto started = Timer::now();
        int64_t inputUs = 0, stepUs = 0, firstUs = 0;
        int stepCount = 0;
        std::mutex qmu;
        std::condition_variable cv_in_p, cv_in_c, cv_out;
        std::deque<std::vector<int16_t>> out_q;
        bool output_done = false;
        bool first = true;
        std::deque<std::vector<float>> in_q;
        bool input_done = false;
        std::atomic<bool> decode_error{false};

        std::thread dec_th([&]() {
            std::vector<int16_t> tail;
            std::vector<float> wave;
            std::vector<int16_t> combined;
            try {
                dec.reset();
                bool firstDecode = true;
                while (true) {
                    std::vector<float> chunk;
                    {
                        std::unique_lock<std::mutex> lk(qmu);
                        cv_in_c.wait(lk, [&]() { return !in_q.empty() || input_done || cancelled.load(); });
                        if (cancelled.load()) break;
                        if (in_q.empty() && input_done) break;
                        chunk = std::move(in_q.front());
                        in_q.pop_front();
                        cv_in_p.notify_one();
                    }
                    int nf = (int)chunk.size() / 64;
                    wave.resize((size_t)nf * 1920);
                    if (!dec.decode(chunk.data(), nf, wave.data(), &cancelled)) break;
                    if (measure && firstDecode) {
                        decoderCores.sample();
                        firstDecode = false;
                    }
                    if (!finite_vec(wave.data(), wave.size())) {
                        decode_error = true;
                        break;
                    }
                    combined.clear();
                    combined.reserve(tail.size() + wave.size());
                    combined.insert(combined.end(), tail.begin(), tail.end());
                    for (size_t i = 0; i < wave.size(); i++) {
                        float s = std::max(-1.0f, std::min(1.0f, wave[i])) * 32767.0f;
                        combined.push_back((int16_t)(int)s);
                    }
                    size_t emit_count = (combined.size() > (size_t)holdback) ? (combined.size() - (size_t)holdback) : 0;
                    tail.assign(combined.begin() + emit_count, combined.end());
                    if (emit_count > 0) {
                        combined.resize(emit_count);
                        if (cancelled.load()) break;
                        std::lock_guard<std::mutex> lk(qmu);
                        out_q.push_back(std::move(combined));
                        cv_out.notify_one();
                    }
                }
                if (!cancelled.load() && !decode_error && !tail.empty()) {
                    size_t n = tail.size();
                    for (size_t i = 0; i < n; i++) {
                        tail[i] = (int16_t)(int)(tail[i] * ((float)(n - i) - 1.0f) / (float)n);
                    }
                    std::lock_guard<std::mutex> lk(qmu);
                    out_q.push_back(std::move(tail));
                    cv_out.notify_one();
                }
            } catch (...) {
                decode_error = true;
            }
            std::lock_guard<std::mutex> lk(qmu);
            output_done = true;
            cv_out.notify_one();
            cv_in_p.notify_one();
        });

        struct WorkerGuard {
            std::thread& worker;
            std::atomic<bool>& cancelled;
            std::mutex& mutex;
            std::condition_variable& wake;
            ~WorkerGuard() {
                if (!worker.joinable()) return;
                {
                    std::lock_guard<std::mutex> lk(mutex);
                    cancelled.store(true);
                }
                wake.notify_one();
                worker.join();
            }
        } guard{dec_th, cancelled, qmu, cv_in_c};

        auto drain_audio = [&]() -> bool {
            while (true) {
                std::vector<int16_t> pcm;
                {
                    std::unique_lock<std::mutex> lk(qmu);
                    if (!cv_out.wait_for(lk, std::chrono::milliseconds(3),
                            [&]() { return !out_q.empty() || output_done || cancelled.load(); })) {
                        lk.unlock();
                        if (!check_active()) { cancelled.store(true); return false; }
                        continue;
                    }
                    if (cancelled.load() || out_q.empty()) break;
                    pcm = std::move(out_q.front());
                    out_q.pop_front();
                    cv_in_p.notify_one();
                }
                if (!check_active()) {
                    cancelled.store(true);
                    return false;
                }
                jshortArray arr = env->NewShortArray((jsize)pcm.size());
                if (!arr) {
                    cancelled.store(true);
                    return false;
                }
                env->SetShortArrayRegion(arr, 0, (jsize)pcm.size(), pcm.data());
                if (first && measure) {
                    if (h->profile.done) {
                        timing.selectedInputUs += inputUs;
                        ++timing.selectedInputs;
                    }
                    timing.inputUs += inputUs;
                    firstUs = microsSince(started);
                    timing.firstUs += firstUs;
                    ++timing.firstCount;
                }
                first = false;
                if (!env->ExceptionCheck()) env->CallVoidMethod(callback, onAudioMid, arr);
                env->DeleteLocalRef(arr);
                if (env->ExceptionCheck()) {
                    cancelled.store(true);
                    return false;
                }
            }
            return true;
        };

        auto push_dec = [&](std::vector<float>&& chunk) -> bool {
            std::unique_lock<std::mutex> lk(qmu);
            while ((in_q.size() >= 2 || out_q.size() >= 3) && !cancelled.load() && !decode_error) {
                cv_in_p.wait_for(lk, std::chrono::milliseconds(3));
            }
            if (cancelled.load() || decode_error) return false;
            in_q.push_back(std::move(chunk));
            cv_in_c.notify_one();
            return true;
        };

        std::random_device rd;
        std::mt19937_64 rng(trial ? 303ULL : (((uint64_t)rd() << 32) ^ (uint64_t)rd()));
        std::normal_distribution<float> nd(0.0f, std::sqrt(std::max(1e-6f, (float)temperature)));
        auto next_noise = [&]() {
            std::array<float, 64> z;
            for (int i = 0; i < 64; i++) z[i] = nd(rng);
            return z;
        };

        std::vector<float> zc, zn, cur_lat(64);
        float eos = -10.0f;
        PrefillTimes prefill{};
        const bool trace = measure && h->profile.done && (input.prefill.samples == 0 || input.live.observations % 4 == 0);
        const int64_t setupUs = measure ? microsSince(started) : 0;
        eng.run_branch_z(0, eng.cached_voice_len, toks.data(), nt, eng.bos_lat_vec.data(), zc,
                         true, eng.hp.n_layers, trace ? prefill.data() : nullptr);
        inputUs = microsSince(started);
        if (measure) inputCores.sample();
        int pos_c = eng.cached_voice_len + nt + 1;
        if (!check_active()) {
            return 1;
        }
        if (h->neutral.empty()) {
            eng.run_branch_z(1, 1, nullptr, 0, eng.bos_lat_vec.data(), zn, false);
            h->neutral = std::move(zn);
        }
        int pos_n = 2;

        auto noise0 = next_noise();
        eng.run_guided_head(zc.data(), h->neutral.data(), noise0.data(), cur_lat.data(), &eos);
        if (!finite_vec(cur_lat.data(), 64) || !std::isfinite(eos)) {
            return -1;
        }

        int remaining = (eos > eosThreshold) ? (int)eosCountdown : -1;
        int generated = 0;
        std::vector<float> pending;
        if (remaining > 0) remaining--;
        if (remaining != 0) {
            generated = 1;
            if (!push_dec(std::vector<float>(cur_lat))) {
                return decode_error ? -1 : 1;
            }
        }

        if (generated == 0) return -1;
        ggml_backend_cpu_set_abort_callback(eng.backend, [](void* data) {
            return static_cast<std::atomic<bool>*>(data)->load(std::memory_order_relaxed);
        }, &cancelled);
        std::thread producer([&] {
            try {
                eng.configure(steps.selected);
                for (int step = 1; step < limit_frames && remaining != 0; step++) {
                    if (decode_error || cancelled.load()) break;
                    auto nvec = next_noise();
                    const auto stepStart = Timer::now();
                    eng.run_batched_cfg_step(pos_c, pos_n, cur_lat.data(), nvec.data(), cur_lat.data(), &eos);
                    if (!finite_vec(cur_lat.data(), 64) || !std::isfinite(eos)) {
                        decode_error = true;
                        cancelled.store(true);
                        break;
                    }
                    if (decode_error || cancelled.load()) break;
                    const auto cost = microsSince(stepStart);
                    if (measure) {
                        if (stepCount < 8) {
                            if (!stepCount) stepCores.sample();
                            stepUs += cost;
                            ++stepCount;
                        }
                        timing.stepUs += cost;
                        ++timing.steps;
                        if (steps.cost) {
                            timing.selectedStepUs += cost;
                            ++timing.selectedSteps;
                        }
                    }
                    pos_c++;
                    pos_n++;
                    if (eos > eosThreshold && remaining < 0) remaining = (int)eosCountdown;
                    if (remaining > 0) remaining--;
                    if (remaining == 0) break;
                    generated++;
                    if (generated <= 4) {
                        if (!push_dec(std::vector<float>(cur_lat))) break;
                    } else {
                        pending.insert(pending.end(), cur_lat.begin(), cur_lat.end());
                        if (pending.size() >= (generated <= 8 ? 2u : 4u) * 64) {
                            if (!push_dec(std::move(pending))) break;
                            pending.clear();
                        }
                    }
                }

                if (!cancelled.load() && !decode_error && !pending.empty()) {
                    push_dec(std::move(pending));
                }
            } catch (const SynthesisCancelled&) {
                cancelled.store(true);
            } catch (...) {
                decode_error = true;
                cancelled.store(true);
            }
            std::lock_guard<std::mutex> lk(qmu);
            input_done = true;
            cv_in_c.notify_one();
            cv_out.notify_one();
        });
        WorkerGuard producerGuard{producer, cancelled, qmu, cv_in_p};
        drain_audio();
        cv_in_p.notify_one();
        producer.join();
        dec_th.join();

        if (cancelled.load()) return decode_error ? -1 : 1;
        if (decode_error) return -1;
        if (!check_active()) return 1;
        if (measure && h->profile.done) {
            h->observation = {{nt, eng.cached_voice_len, setupUs, inputUs - setupUs, firstUs},
                              stepCount >= 4 ? stepUs / stepCount : 0, prefill};
        }
        return 0;
    } catch (const SynthesisCancelled&) {
        return 1;
    } catch (...) {
        return -1;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_google_android_accessibility_talkback_aitts_DongLaoGgufRuntime_nativeObserve(
    JNIEnv*, jobject, jlong handle) {
    if (!handle) return JNI_FALSE;
    auto* h = reinterpret_cast<TeacherHandle*>(handle);
    std::lock_guard<std::mutex> lock(h->mu);
    const auto sample = h->observation;
    h->observation = {};
    if (!sample.input.first || !h->profile.done) return JNI_FALSE;
    auto& input = h->profile.tuning[sample.input.tokens <= dtts::shortLimit ? ShortInput : LongInput];
    auto& step = h->profile.tuning[Step];
    input.prefill.add(sample.prefill);
    input.recent.add(sample.input);
    input.live.observe(sample.input.tokens, sample.input.graph, input.tokens, input.cost);
    step.live.observe(1, sample.step, 0, step.cost);
    {
        std::lock_guard<std::mutex> guard(profileLock);
        measured.tuning[sample.input.tokens <= dtts::shortLimit ? ShortInput : LongInput].recent = input.recent;
        for (int i = 0; i < 3; ++i) {
            measured.tuning[i].live = h->profile.tuning[i].live;
            measured.tuning[i].prefill = h->profile.tuning[i].prefill;
        }
    }
    return h->profile.pending() >= 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_google_android_accessibility_talkback_aitts_DongLaoGgufRuntime_nativeTune(
    JNIEnv* env, jobject, jlong handle, jintArray input, jobject check) {
    if (!handle || !input || !check) return -1;
    auto* h = reinterpret_cast<TeacherHandle*>(handle);
    std::lock_guard<std::mutex> lock(h->mu);
    if (h->profile.done && h->profile.pending() < 0) return 0;
    if (h->neutral.empty() || h->engine->cached_voice_len == 0) return 1;
    const int count = env->GetArrayLength(input);
    if (count <= 0 || count > 64) return -1;
    auto klass = env->GetObjectClass(check);
    if (!klass) return -1;
    auto active = env->GetMethodID(klass, "getAsBoolean", "()Z");
    env->DeleteLocalRef(klass);
    if (!active) return -1;
    try {
        std::vector<int32_t> tokens(count);
        env->GetIntArrayRegion(input, 0, count, tokens.data());
        if (env->ExceptionCheck()) return -1;
        int result = calibrate(*h, tokens, env, check, active);
        publishProfile(h->profile);
        return result;
    } catch (const SynthesisCancelled&) {
        ++h->profile.interrupted;
        publishProfile(h->profile);
        return 1;
    } catch (...) {
        h->profile.stage = "error";
        publishProfile(h->profile);
        return -1;
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_google_android_accessibility_talkback_aitts_DongLaoGgufRuntime_nativeDiagnostics(
    JNIEnv* env, jclass) {
    char line[1024];
    const auto selected = timing.selectedSteps.load();
    const auto inputs = timing.selectedInputs.load();
    const auto n = timing.firstCount.load(), steps = timing.steps.load();
    Profile snapshot;
    {
        std::lock_guard<std::mutex> lock(profileLock);
        snapshot = measured;
    }
    const auto& input = snapshot.tuning[ShortInput];
    const auto& longer = snapshot.tuning[LongInput];
    const auto& step = snapshot.tuning[Step];
    std::snprintf(line, sizeof(line),
        "GGUF Q8 tune=%s input=%s/%d step=%s/%d decoder=1, validation us input=%lld->%lld step=%lld->%lld\n"
        "Native means (us) n=%lld input=%lld firstPCM=%lld steps=%lld step=%lld\n"
        "CPU slices=%d probes=%d interrupted=%d selectedSteps=%lld meanStepUs=%lld selectedInputs=%lld meanInputUs=%lld\n",
        snapshot.stage.c_str(), kernelName(input.selected.mode),
        input.selected.threads, kernelName(step.selected.mode), step.selected.threads,
        (long long)input.baseline, (long long)input.cost, (long long)step.baseline, (long long)step.cost,
        (long long)n, (long long)(n ? timing.inputUs.load()/n : 0),
        (long long)(n ? timing.firstUs.load()/n : 0),
        (long long)steps, (long long)(steps ? timing.stepUs.load()/steps : 0),
        snapshot.slices, snapshot.completed, snapshot.interrupted, (long long)selected,
        (long long)(selected ? timing.selectedStepUs.load()/selected : 0),
        (long long)inputs, (long long)(inputs ? timing.selectedInputUs.load()/inputs : 0));
    std::string report(line);
    report += "CPU restoredProbes=" + std::to_string(snapshot.restored) + "\n";
    std::snprintf(line, sizeof(line), "Input split=%d tokens short=%d long=%s/%d tokens=%d us=%lld->%lld",
        dtts::shortLimit, input.tokens, kernelName(longer.selected.mode), longer.selected.threads,
        longer.tokens, (long long)longer.baseline, (long long)longer.cost);
    report += line;
    report += "\nLive n/meanUs/pending/reviews/changes (short,long,step)";
    for (const auto& t : snapshot.tuning) {
        const auto& live = t.live;
        std::snprintf(line, sizeof(line), " %d/%lld/%d/%d/%d", live.observations,
            (long long)(live.observations ? live.elapsedUs / live.observations : 0),
            live.pending, live.reviews, live.changes);
        report += line;
    }
    for (const auto* t : {&input, &longer}) {
        if (!t->tokens) continue;
        report += "\nMatched " + std::string(kernelName(t->selected.mode)) + "/" +
            std::to_string(t->selected.threads) + " validationUs=" + std::to_string(t->cost) +
            t->recent.describe(t->tokens, t->tokens, t->prefix);
        int low = t == &input ? 1 : dtts::shortLimit + 1;
        for (int high : {12, dtts::shortLimit, 40, 64, 512}) {
            if (high < low || (t == &input && high > dtts::shortLimit)) continue;
            const auto bucket = t->recent.describe(low, high, t->prefix);
            if (!bucket.empty()) report += "\nRecent" + bucket;
            low = high + 1;
        }
    }
    report += "\nPrefill short" + input.prefill.describe();
    report += "\nPrefill long" + longer.prefill.describe();
    report += "\nCaller CPU input/firstStep/firstDecode capacity/maxKHz (0=unknown)";
    for (int i = 0; i < (int)inputCores.counts.size(); ++i) {
        int a = inputCores.counts[i], b = stepCores.counts[i], c = decoderCores.counts[i];
        if (!a && !b && !c) continue;
        auto readAttribute = [&](const char* name) {
            std::snprintf(line, sizeof(line), "/sys/devices/system/cpu/cpu%d/%s", i, name);
            FILE* f = std::fopen(line, "r");
            if (!f) return 0;
            int value = 0;
            if (std::fscanf(f, "%d", &value) != 1) value = 0;
            std::fclose(f);
            return value;
        };
        const int capacity = readAttribute("cpu_capacity");
        const int frequency = readAttribute("cpufreq/cpuinfo_max_freq");
        std::snprintf(line, sizeof(line), " cpu%d=%d/%d/%d@%d/%d", i, a, b, c, capacity, frequency);
        report += line;
    }
    std::snprintf(line, sizeof(line), " other=%d/%d/%d", inputCores.other.load(),
        stepCores.other.load(), decoderCores.other.load());
    return env->NewStringUTF((report + line + "\n" + snapshot.trials).c_str());
}
