#pragma once

#include "vieneu_head_bank.h"
#include <cstdint>
#include <string>

namespace meridian_vieneu {

class NativeAcousticEngine {
public:
    explicit NativeAcousticEngine(const std::string& onnx_path);
    ~NativeAcousticEngine();

    NativeAcousticEngine(const NativeAcousticEngine&) = delete;
    NativeAcousticEngine& operator=(const NativeAcousticEngine&) = delete;

    bool valid() const { return valid_; }
    bool has_sdot() const { return has_sdot_; }
    bool is_q4() const { return is_q4_; }
    int max_codebooks() const { return max_pos_ > 1 ? (max_pos_ - 1) : 0; }

    void step_token(
        const float* token_emb,
        int pos,
        int kv_len,
        float* k_cache,
        float* v_cache,
        float* out_hidden
    ) const;

    bool generate_frame(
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
    ) const;

private:
    static constexpr int kHidden = 768;
    static constexpr int kHeads = 8;
    static constexpr int kHeadDim = 96;
    static constexpr int kInter = 2048;
    static constexpr int kMaxPos = 17;
    static constexpr int kQ4Block = 128;
    static constexpr float kEps = 1e-6f;

    struct QuantLinear {
        int out_dim = 0;
        int in_dim = 0;
        bool q4 = false;
        int8_t* w = nullptr;
        uint8_t* w_q4 = nullptr;
        float* scales = nullptr;
        int32_t* row_sums = nullptr;
    };

    bool valid_ = false;
    bool has_sdot_ = false;
    bool is_q4_ = false;
    int max_pos_ = kMaxPos;

    float* pos_emb_ = nullptr;
    float* norm1_w_ = nullptr;
    float* q_norm_w_ = nullptr;
    float* k_norm_w_ = nullptr;
    float* norm2_w_ = nullptr;
    float* final_norm_w_ = nullptr;

    QuantLinear qkv_;
    QuantLinear o_proj_;
    QuantLinear ff_gate_;
    QuantLinear ff_up_;
    QuantLinear ff_down_;

    static void free_linear(QuantLinear& ql);
};

}
