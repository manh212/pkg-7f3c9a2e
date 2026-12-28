#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

namespace meridian_vieneu {

class NativeHeadBank {
public:
    NativeHeadBank(
        const float* text_emb,
        const float* audio_emb,
        int text_vocab,
        int audio_vocab,
        int codebooks,
        int hidden
    );
    ~NativeHeadBank();

    NativeHeadBank(const NativeHeadBank&) = delete;
    NativeHeadBank& operator=(const NativeHeadBank&) = delete;

    bool valid() const { return valid_; }
    bool has_sdot() const { return has_sdot_; }
    int hidden() const { return hidden_; }
    int text_vocab() const { return text_vocab_; }
    int audio_vocab() const { return audio_vocab_; }
    int codebooks() const { return codebooks_; }

    int project_and_sample_audio(
        int channel,
        const float* hidden_vec,
        const int32_t* history,
        double draw,
        float penalty,
        float temp,
        int top_k,
        float top_p
    ) const;

    bool is_speech_end(
        const float* slot_vec,
        const float* text_emb_fp32,
        int speech_end_id
    ) const;

private:
    int hidden_ = 0;
    int hidden_pad_ = 0;
    int text_vocab_ = 0;
    int audio_vocab_ = 0;
    int codebooks_ = 0;
    bool has_sdot_ = false;
    bool valid_ = false;

    int8_t* text_q_ = nullptr;
    float* text_scales_ = nullptr;
    int8_t* audio_q_ = nullptr;
    float* audio_scales_ = nullptr;
};

}
