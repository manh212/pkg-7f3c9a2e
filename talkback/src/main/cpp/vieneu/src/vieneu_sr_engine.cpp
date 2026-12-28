#include "vieneu_sr_engine.h"

#include <cstring>
#include <sstream>

#if defined(__linux__) || defined(__unix__) || defined(__APPLE__)
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#endif

namespace meridian_vieneu {

namespace {

int32_t read_u32_or(const gguf_context* g, const char* key, int32_t fallback) noexcept {
    if (!g) return fallback;
    const int64_t idx = gguf_find_key(g, key);
    if (idx < 0) return fallback;
    const enum gguf_type t = gguf_get_kv_type(g, idx);
    if (t == GGUF_TYPE_UINT32) return static_cast<int32_t>(gguf_get_val_u32(g, idx));
    if (t == GGUF_TYPE_INT32) return gguf_get_val_i32(g, idx);
    return fallback;
}

void quiet_ggml_log(enum ggml_log_level level, const char* text, void*) {
    if (level >= GGML_LOG_LEVEL_ERROR && text) {
        std::fputs(text, stderr);
    }
}

}

PrefixKvCache::PrefixKvCache(const SrModelConfig& cfg)
    : layers_(cfg.layers > 0 ? cfg.layers : 1),
      max_seq_(cfg.max_seq > 0 ? cfg.max_seq : 256),
      kv_dim_((cfg.n_kv_heads > 0 ? cfg.n_kv_heads : 1) * (cfg.head_dim > 0 ? cfg.head_dim : 64)) {
    const size_t total = static_cast<size_t>(layers_) * 2 * static_cast<size_t>(max_seq_) * static_cast<size_t>(kv_dim_);
    data_.assign(total, 0);
}

void PrefixKvCache::reset() noexcept {
    pinned_len_ = 0;
}

uint16_t* PrefixKvCache::key_ptr(int32_t layer, int32_t pos) noexcept {
    const size_t base = static_cast<size_t>(layer) * layer_stride_elements();
    return data_.data() + base + static_cast<size_t>(pos) * static_cast<size_t>(kv_dim_);
}

uint16_t* PrefixKvCache::val_ptr(int32_t layer, int32_t pos) noexcept {
    const size_t base = static_cast<size_t>(layer) * layer_stride_elements() +
        static_cast<size_t>(max_seq_) * static_cast<size_t>(kv_dim_);
    return data_.data() + base + static_cast<size_t>(pos) * static_cast<size_t>(kv_dim_);
}

bool PrefixKvCache::pin_prefix(int32_t seq_len) noexcept {
    if (seq_len <= 0 || seq_len > max_seq_) return false;
    const size_t per_plane = static_cast<size_t>(seq_len) * static_cast<size_t>(kv_dim_);
    const size_t total = static_cast<size_t>(layers_) * 2 * per_plane;
    snapshot_.resize(total);
    size_t dst = 0;
    for (int32_t l = 0; l < layers_; ++l) {
        std::memcpy(snapshot_.data() + dst, key_ptr(l, 0), per_plane * sizeof(uint16_t));
        dst += per_plane;
        std::memcpy(snapshot_.data() + dst, val_ptr(l, 0), per_plane * sizeof(uint16_t));
        dst += per_plane;
    }
    pinned_len_ = seq_len;
    return true;
}

int32_t PrefixKvCache::restore_prefix() noexcept {
    if (pinned_len_ <= 0) return 0;
    const size_t per_plane = static_cast<size_t>(pinned_len_) * static_cast<size_t>(kv_dim_);
    size_t src = 0;
    for (int32_t l = 0; l < layers_; ++l) {
        std::memcpy(key_ptr(l, 0), snapshot_.data() + src, per_plane * sizeof(uint16_t));
        src += per_plane;
        std::memcpy(val_ptr(l, 0), snapshot_.data() + src, per_plane * sizeof(uint16_t));
        src += per_plane;
    }
    return pinned_len_;
}

GgufWeights::~GgufWeights() {
    close();
}

void GgufWeights::close() noexcept {
#if defined(__linux__) || defined(__unix__) || defined(__APPLE__)
    if (map_base_ && map_size_ > 0) {
        munmap(map_base_, map_size_);
    }
    if (fd_ >= 0) {
        ::close(fd_);
    }
#endif
    map_base_ = nullptr;
    map_size_ = 0;
    data_offset_ = 0;
    fd_ = -1;
    if (gguf_) {
        gguf_free(gguf_);
        gguf_ = nullptr;
    }
    if (ctx_) {
        ggml_free(ctx_);
        ctx_ = nullptr;
    }
}

bool GgufWeights::open(const std::string& path, bool prefetch) {
    close();
    ggml_log_set(quiet_ggml_log, nullptr);
    gguf_init_params params{true, &ctx_};
    gguf_ = gguf_init_from_file(path.c_str(), params);
    if (!gguf_) {
        close();
        return false;
    }
    data_offset_ = gguf_get_data_offset(gguf_);
#if defined(__linux__) || defined(__unix__) || defined(__APPLE__)
    fd_ = ::open(path.c_str(), O_RDONLY);
    if (fd_ < 0) {
        close();
        return false;
    }
    struct stat st{};
    if (fstat(fd_, &st) != 0 || st.st_size <= 0) {
        close();
        return false;
    }
    map_size_ = static_cast<size_t>(st.st_size);
    void* ptr = mmap(nullptr, map_size_, PROT_READ, MAP_PRIVATE, fd_, 0);
    if (ptr == MAP_FAILED) {
        close();
        return false;
    }
    map_base_ = static_cast<uint8_t*>(ptr);
    if (prefetch) {
        madvise(map_base_, map_size_, MADV_WILLNEED);
    }
    return true;
#else
    (void)prefetch;
    close();
    return false;
#endif
}

int64_t GgufWeights::tensor_count() const noexcept {
    return gguf_ ? gguf_get_n_tensors(gguf_) : 0;
}

ggml_tensor* GgufWeights::find_tensor(const char* name) const noexcept {
    return (ctx_ && name) ? ggml_get_tensor(ctx_, name) : nullptr;
}

const void* GgufWeights::tensor_data(const char* name) const noexcept {
    if (!gguf_ || !map_base_ || !name) return nullptr;
    const int64_t id = gguf_find_tensor(gguf_, name);
    if (id < 0) return nullptr;
    const size_t offset = data_offset_ + gguf_get_tensor_offset(gguf_, id);
    if (offset >= map_size_) return nullptr;
    return map_base_ + offset;
}

SrModelConfig GgufWeights::read_config() const noexcept {
    SrModelConfig cfg;
    cfg.layers = read_u32_or(gguf_, "vieneu.num_hidden_layers", cfg.layers);
    cfg.hidden = read_u32_or(gguf_, "vieneu.hidden_size", cfg.hidden);
    cfg.n_kv_heads = read_u32_or(gguf_, "vieneu.num_key_value_heads", cfg.n_kv_heads);
    cfg.head_dim = read_u32_or(gguf_, "vieneu.head_dim", cfg.head_dim);
    cfg.codebooks = read_u32_or(gguf_, "vieneu.n_vq", cfg.codebooks);
    cfg.audio_vocab = read_u32_or(gguf_, "vieneu.audio_vocab_size", cfg.audio_vocab);
    return cfg;
}

std::string GgufWeights::summary() const {
    const SrModelConfig cfg = read_config();
    std::ostringstream oss;
    oss << "open=" << (is_open() ? 1 : 0)
        << " tensors=" << tensor_count()
        << " fileBytes=" << map_size_
        << " layers=" << cfg.layers
        << " hidden=" << cfg.hidden
        << " codebooks=" << cfg.codebooks;
    return oss.str();
}

SrEngineHandle::SrEngineHandle(const std::string& gguf_path, int max_threads)
    : max_threads_(max_threads < 1 ? 1 : (max_threads > 8 ? 8 : max_threads)) {
    if (weights_.open(gguf_path, false)) {
        cfg_ = weights_.read_config();
        kv_storage_.emplace_back(cfg_);
        kv_ = &kv_storage_.front();
    }
}

std::string SrEngineHandle::summary() const {
    std::ostringstream oss;
    oss << weights_.summary()
        << " threads=" << max_threads_
        << " kvBytes=" << (kv_ ? kv_->capacity_bytes() : 0)
        << " pinnedPrefix=" << (kv_ ? kv_->pinned_len() : 0);
    return oss.str();
}

}
