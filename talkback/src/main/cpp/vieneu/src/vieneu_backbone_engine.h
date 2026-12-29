#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace meridian_vieneu {

class NativeBackboneEngine {
public:
    NativeBackboneEngine(const std::string& decode_onnx_path, const std::string& shared_data_path);
    ~NativeBackboneEngine();

    NativeBackboneEngine(const NativeBackboneEngine&) = delete;
    NativeBackboneEngine& operator=(const NativeBackboneEngine&) = delete;

    bool valid() const { return valid_; }
    bool has_sdot() const { return has_sdot_; }
    bool has_i8mm() const { return has_i8mm_; }
    bool has_fphp() const { return has_fphp_; }
    bool is_q4() const { return is_q4_; }
    bool is_fp16() const { return is_fp16_; }

    bool prefill(const float* prompt_embeds, int prompt_len, float* out_last_hidden);
    bool decode_step(const float* token_embed, int pos, float* out_hidden);

private:
    static constexpr int kLayers = 12;
    static constexpr int kHidden = 768;
    static constexpr int kHeads = 12;
    static constexpr int kKvHeads = 4;
    static constexpr int kHeadDim = 64;
    static constexpr int kKvDim = kKvHeads * kHeadDim;
    static constexpr int kQkvDim = kHidden + 2 * kKvDim;
    static constexpr int kGqaGroup = kHeads / kKvHeads;
    static constexpr int kInter = 3072;
    static constexpr int kMaxSeq = 1024;
    static constexpr int kQ4Block = 128;
    static constexpr float kEps = 1e-6f;
    static constexpr float kRopeTheta = 10000.0f;

    struct QuantLinear {
        int out_dim = 0;
        int in_dim = 0;
        bool q4 = false;
        bool fp16 = false;
        int8_t* w = nullptr;
        int8_t* w_i8mm = nullptr;
        uint8_t* w_q4 = nullptr;
        uint16_t* w_f16 = nullptr;
        float* scales = nullptr;
        int32_t* row_sums = nullptr;
    };

    struct Layer {
        float* in_norm = nullptr;
        float* q_norm = nullptr;
        float* k_norm = nullptr;
        float* post_norm = nullptr;
        QuantLinear qkv_proj;
        QuantLinear o_proj;
        QuantLinear gate_proj;
        QuantLinear up_proj;
        QuantLinear down_proj;
    };

    bool valid_ = false;
    bool has_sdot_ = false;
    bool has_i8mm_ = false;
    bool has_fphp_ = false;
    bool is_q4_ = false;
    bool is_fp16_ = false;
    int kv_len_ = 0;

    Layer layers_[kLayers];
    float* final_norm_ = nullptr;

    float* rope_cos_ = nullptr;
    float* rope_sin_ = nullptr;

    uint16_t* k_cache_ = nullptr;
    uint16_t* v_cache_ = nullptr;

    std::vector<float> scr_x_;
    std::vector<float> scr_norm_;
    std::vector<int8_t> scr_qx_h_;
    std::vector<int8_t> scr_qx_i_;
    std::vector<uint16_t> scr_xh_h_;
    std::vector<uint16_t> scr_xh_i_;
    std::vector<int8_t> scr_xpack_;
    std::vector<float> scr_xscales_;
    std::vector<int32_t> scr_xsums_;
    std::vector<float> scr_qkv_;
    std::vector<float> scr_attn_;
    std::vector<float> scr_proj_;
    std::vector<float> scr_gate_;
    std::vector<float> scr_up_;

    static void free_linear(QuantLinear& ql);
    void init_rope();
};

}
