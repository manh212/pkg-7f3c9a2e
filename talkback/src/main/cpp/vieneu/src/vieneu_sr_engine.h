#ifndef MERIDIAN_VIENEU_SR_ENGINE_H
#define MERIDIAN_VIENEU_SR_ENGINE_H

#include "ggml.h"
#include "gguf.h"

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace meridian_vieneu {

struct SrModelConfig {
    int32_t layers = 24;
    int32_t hidden = 768;
    int32_t n_kv_heads = 4;
    int32_t head_dim = 64;
    int32_t codebooks = 16;
    int32_t audio_vocab = 1025;
    int32_t max_seq = 512;
};

class CancelToken {
public:
    void cancel() noexcept { flag_.store(true, std::memory_order_release); }
    void reset() noexcept { flag_.store(false, std::memory_order_release); }
    bool cancelled() const noexcept { return flag_.load(std::memory_order_acquire); }

private:
    std::atomic<bool> flag_{false};
};

class PrefixKvCache {
public:
    explicit PrefixKvCache(const SrModelConfig& cfg);

    void reset() noexcept;
    bool pin_prefix(int32_t seq_len) noexcept;
    int32_t restore_prefix() noexcept;

    int32_t max_seq() const noexcept { return max_seq_; }
    int32_t pinned_len() const noexcept { return pinned_len_; }
    size_t capacity_bytes() const noexcept { return data_.size() * sizeof(uint16_t); }
    size_t layer_stride_elements() const noexcept { return static_cast<size_t>(2) * max_seq_ * kv_dim_; }
    uint16_t* key_ptr(int32_t layer, int32_t pos) noexcept;
    uint16_t* val_ptr(int32_t layer, int32_t pos) noexcept;

private:
    int32_t layers_;
    int32_t max_seq_;
    int32_t kv_dim_;
    int32_t pinned_len_ = 0;
    std::vector<uint16_t> data_;
    std::vector<uint16_t> snapshot_;
};

class GgufWeights {
public:
    GgufWeights() = default;
    ~GgufWeights();

    GgufWeights(const GgufWeights&) = delete;
    GgufWeights& operator=(const GgufWeights&) = delete;

    bool open(const std::string& path, bool prefetch = false);
    void close() noexcept;

    bool is_open() const noexcept { return gguf_ != nullptr; }
    int64_t tensor_count() const noexcept;
    size_t file_bytes() const noexcept { return map_size_; }
    const void* tensor_data(const char* name) const noexcept;
    ggml_tensor* find_tensor(const char* name) const noexcept;
    SrModelConfig read_config() const noexcept;
    std::string summary() const;

private:
    ggml_context* ctx_ = nullptr;
    gguf_context* gguf_ = nullptr;
    uint8_t* map_base_ = nullptr;
    size_t map_size_ = 0;
    size_t data_offset_ = 0;
    int fd_ = -1;
};

class SrEngineHandle {
public:
    explicit SrEngineHandle(const std::string& gguf_path, int max_threads);

    bool valid() const noexcept { return weights_.is_open(); }
    CancelToken& cancel_token() noexcept { return cancel_; }
    PrefixKvCache& kv_cache() noexcept { return *kv_; }
    std::string summary() const;

private:
    int max_threads_;
    GgufWeights weights_;
    SrModelConfig cfg_;
    std::vector<uint8_t> scratch_;
    CancelToken cancel_;
    PrefixKvCache* kv_ = nullptr;
    std::vector<PrefixKvCache> kv_storage_;
};

}

#endif
