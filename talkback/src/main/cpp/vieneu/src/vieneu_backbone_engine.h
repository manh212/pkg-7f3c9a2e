#pragma once

#include <cstdint>
#include <string>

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
    static constexpr float kEps = 1e-6f;
    static constexpr float kRopeTheta = 10000.0f;

    struct QuantLinear {
        int out_dim = 0;
        int in_dim = 0;
        int8_t* w = nullptr;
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
    int kv_len_ = 0;

    Layer layers_[kLayers];
    float* final_norm_ = nullptr;

    float* rope_cos_ = nullptr;
    float* rope_sin_ = nullptr;

    float* k_cache_ = nullptr;
    float* v_cache_ = nullptr;

    static void free_linear(QuantLinear& ql);
    void init_rope();
};

}
