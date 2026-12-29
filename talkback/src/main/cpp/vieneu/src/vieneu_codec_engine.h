#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace meridian_vieneu {

class NativeCodecEngine {
public:
    explicit NativeCodecEngine(const std::string& onnx_path);
    ~NativeCodecEngine();

    NativeCodecEngine(const NativeCodecEngine&) = delete;
    NativeCodecEngine& operator=(const NativeCodecEngine&) = delete;

    bool valid() const { return valid_; }
    bool has_sdot() const { return has_sdot_; }
    bool has_i8mm() const { return has_i8mm_; }
    bool has_fphp() const { return has_fphp_; }
    bool has_quantized() const { return has_quantized_; }
    int32_t num_quantizers() const { return static_cast<int32_t>(quantizers_.size()); }
    const std::string& error() const { return error_; }
    int32_t samples_per_frame() const { return 3840; }

    bool decode(
        const int32_t* codes,
        int32_t num_frames,
        int32_t codebooks,
        float* out_mono,
        int32_t out_capacity);

    void reset_stream();

    bool decode_stream(
        const int32_t* codes,
        int32_t num_frames,
        int32_t codebooks,
        float* out_mono,
        int32_t out_capacity,
        bool use_fast_pool = false);

private:
    struct LinearWeight {
        int32_t in_dim = 0;
        int32_t out_dim = 0;
        bool quantized = false;
        bool packed_i8mm = false;
        bool packed_fp16 = false;
        float* fp32 = nullptr;
        uint16_t* fp16 = nullptr;
        int8_t* i8 = nullptr;
        float* scales = nullptr;
    };

    struct LayerWeights {
        std::vector<float> norm1_w;
        std::vector<float> norm1_b;
        std::vector<float> norm2_w;
        std::vector<float> norm2_b;
        std::vector<float> scale1;
        std::vector<float> scale2;
        LinearWeight in_proj;
        LinearWeight out_proj;
        LinearWeight ffn0;
        LinearWeight ffn2;
        std::vector<uint16_t> k_cache;
        std::vector<uint16_t> v_cache;
    };

    struct StageWeights {
        int32_t up_factor = 1;
        int32_t local_window = 0;
        LinearWeight input_proj;
        LinearWeight output_proj;
        std::vector<LayerWeights> layers;
        int32_t stream_pos = 0;
        int32_t cache_len = 0;
        int32_t kv_cap = 0;
    };

    struct QuantizerWeights {
        std::vector<float> codebook;
        std::vector<float> out_proj_t;
    };

    void free_linear(LinearWeight& lw);
    void ensure_rope_capacity(int32_t max_pos);

    bool valid_ = false;
    bool has_sdot_ = false;
    bool has_i8mm_ = false;
    bool has_fphp_ = false;
    bool has_quantized_ = false;
    std::string error_;

    std::vector<QuantizerWeights> quantizers_;
    std::vector<float> rvq_bias_sum_;
    std::vector<float> rvq_out_w_;
    std::vector<float> rvq_out_b_;
    std::vector<StageWeights> stages_;

    int32_t rope_cap_ = 0;
    std::vector<float> rope_cos_lut_;
    std::vector<float> rope_sin_lut_;

    std::vector<float> buf_a_;
    std::vector<float> buf_b_;
    std::vector<float> buf_norm_;
    std::vector<float> buf_qkv_;
    std::vector<float> buf_q_;
    std::vector<float> buf_k_;
    std::vector<float> buf_v_;
    std::vector<float> buf_attn_;
    std::vector<float> buf_ffn_;
    std::vector<int8_t> buf_qi8_;
    std::vector<float> buf_qscale_;
    std::vector<uint16_t> buf_f16_;
};

}
