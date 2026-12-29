#pragma once

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <thread>
#include <vector>

#if defined(__linux__)
#include <sys/resource.h>
#include <sys/time.h>
#endif

namespace meridian_vieneu {

inline void cpu_pause() noexcept {
#if defined(__aarch64__)
    asm volatile("yield" ::: "memory");
#elif defined(__x86_64__) || defined(__i386__)
    __builtin_ia32_pause();
#else
    std::this_thread::yield();
#endif
}

struct SpinBarrier {
    int nthreads;
    int spin_limit;
    alignas(64) std::atomic<int> arrived{0};
    alignas(64) std::atomic<int> phase{0};

    explicit SpinBarrier(int n, int limit = 4096) : nthreads(n), spin_limit(limit) {}

    void wait() noexcept {
        if (nthreads <= 1) return;
        const int p = phase.load(std::memory_order_relaxed);
        if (arrived.fetch_add(1, std::memory_order_acq_rel) + 1 == nthreads) {
            arrived.store(0, std::memory_order_relaxed);
            phase.store(p + 1, std::memory_order_release);
        } else {
            int spins = 0;
            while (phase.load(std::memory_order_acquire) == p) {
                if (++spins < spin_limit) {
                    cpu_pause();
                } else {
                    std::this_thread::yield();
                }
            }
        }
    }
};

inline void split_range(int total, int align, int tid, int nthreads, int& r0, int& r1) noexcept {
    const int blocks = (total + align - 1) / align;
    const int b_start = (blocks * tid) / nthreads;
    const int b_end = (blocks * (tid + 1)) / nthreads;
    r0 = b_start * align;
    r1 = std::min(total, b_end * align);
}

class MeridianThreadPool {
public:
    static MeridianThreadPool& shared() {
        static MeridianThreadPool pool(default_thread_count(), 200, 0, 4096);
        return pool;
    }

    static MeridianThreadPool& codec_pool() {
        const unsigned int hw = std::thread::hardware_concurrency();
        if (hw >= 6) {
            static MeridianThreadPool pool(hw >= 8 ? 4 : 2, 0, 1, 1024);
            return pool;
        }
        return shared();
    }

    static bool has_independent_codec_pool() {
        return std::thread::hardware_concurrency() >= 6;
    }

    static int default_thread_count() {
        const unsigned int hw = std::thread::hardware_concurrency();
        if (hw >= 4) return 4;
        return hw > 0 ? static_cast<int>(hw) : 4;
    }

    explicit MeridianThreadPool(int num_threads, int spin_us = 400, int nice_offset = 0, int barrier_spins = 4096)
        : num_threads_(num_threads < 1 ? 1 : (num_threads > 8 ? 8 : num_threads)),
          spin_us_(spin_us < 0 ? 0 : spin_us),
          nice_offset_(nice_offset),
          barrier_spins_(barrier_spins < 64 ? 64 : barrier_spins) {
        workers_.reserve(static_cast<size_t>(num_threads_ - 1));
        for (int t = 1; t < num_threads_; ++t) {
            workers_.emplace_back([this, t]() { worker_loop(t); });
        }
    }

    ~MeridianThreadPool() {
        {
            std::lock_guard<std::mutex> lk(mu_);
            stop_ = true;
            gen_.fetch_add(1, std::memory_order_seq_cst);
        }
        cv_.notify_all();
        for (auto& w : workers_) {
            if (w.joinable()) w.join();
        }
    }

    MeridianThreadPool(const MeridianThreadPool&) = delete;
    MeridianThreadPool& operator=(const MeridianThreadPool&) = delete;

    int num_threads() const { return num_threads_; }

    template <typename Fn>
    void run_persistent(Fn&& fn) {
        const int nthreads = num_threads_;
        if (nthreads <= 1) {
            SpinBarrier single(1, barrier_spins_);
            fn(0, 1, single);
            return;
        }
        std::lock_guard<std::mutex> call_lk(dispatch_mu_);
        SpinBarrier barrier(nthreads, barrier_spins_);
        struct PersistentCtx {
            Fn* f;
            int nthreads;
            SpinBarrier* barrier;
        } ctx{&fn, nthreads, &barrier};

        task_fn_ = [](void* raw, int tid) {
            auto* c = static_cast<PersistentCtx*>(raw);
            (*(c->f))(tid, c->nthreads, *(c->barrier));
        };
        task_ctx_ = &ctx;
        done_count_.store(0, std::memory_order_relaxed);
        const uint64_t next_gen = gen_.load(std::memory_order_relaxed) + 1;
        gen_.store(next_gen, std::memory_order_seq_cst);
        if (sleeping_.load(std::memory_order_seq_cst) > 0) {
            std::lock_guard<std::mutex> lk(mu_);
            cv_.notify_all();
        }

        task_fn_(task_ctx_, 0);

        const int expected = nthreads - 1;
        const int done_limit = barrier_spins_ * 2;
        int spins = 0;
        while (done_count_.load(std::memory_order_acquire) < expected) {
            if (++spins < done_limit) {
                cpu_pause();
            } else {
                std::this_thread::yield();
            }
        }
        task_fn_ = nullptr;
        task_ctx_ = nullptr;
    }

    template <typename Fn>
    void parallel_for_chunks(int total, int align, Fn&& fn) {
        if (total <= 0) return;
        const int nthreads = num_threads_;
        if (nthreads <= 1 || total <= align * 2) {
            fn(0, total);
            return;
        }
        std::lock_guard<std::mutex> call_lk(dispatch_mu_);
        struct TaskCtx {
            Fn* f;
            int total;
            int align;
            int nthreads;
        } ctx{&fn, total, align, nthreads};

        task_fn_ = [](void* raw, int tid) {
            auto* c = static_cast<TaskCtx*>(raw);
            int r0 = 0;
            int r1 = 0;
            split_range(c->total, c->align, tid, c->nthreads, r0, r1);
            if (r0 < r1) (*(c->f))(r0, r1);
        };
        task_ctx_ = &ctx;
        done_count_.store(0, std::memory_order_relaxed);
        const uint64_t next_gen = gen_.load(std::memory_order_relaxed) + 1;
        gen_.store(next_gen, std::memory_order_seq_cst);
        if (sleeping_.load(std::memory_order_seq_cst) > 0) {
            std::lock_guard<std::mutex> lk(mu_);
            cv_.notify_all();
        }

        task_fn_(task_ctx_, 0);

        const int expected = nthreads - 1;
        const int done_limit = barrier_spins_ * 2;
        int spins = 0;
        while (done_count_.load(std::memory_order_acquire) < expected) {
            if (++spins < done_limit) {
                cpu_pause();
            } else {
                std::this_thread::yield();
            }
        }
        task_fn_ = nullptr;
        task_ctx_ = nullptr;
    }

private:
    void worker_loop(int tid) {
#if defined(__linux__)
        if (nice_offset_ > 0) {
            setpriority(PRIO_PROCESS, 0, nice_offset_);
        }
#endif
        uint64_t my_gen = 0;
        for (;;) {
            uint64_t cur = gen_.load(std::memory_order_acquire);
            if (cur == my_gen) {
                if (spin_us_ > 0) {
                    const auto deadline = std::chrono::steady_clock::now() + std::chrono::microseconds(spin_us_);
                    int spins = 0;
                    while ((cur = gen_.load(std::memory_order_acquire)) == my_gen) {
                        cpu_pause();
                        if ((++spins & 127) == 0 && std::chrono::steady_clock::now() >= deadline) break;
                    }
                }
                if (cur == my_gen) {
                    sleeping_.fetch_add(1, std::memory_order_seq_cst);
                    std::unique_lock<std::mutex> lk(mu_);
                    cv_.wait(lk, [&]() {
                        return stop_ || gen_.load(std::memory_order_seq_cst) != my_gen;
                    });
                    sleeping_.fetch_sub(1, std::memory_order_seq_cst);
                    if (stop_) return;
                    cur = gen_.load(std::memory_order_acquire);
                }
            }
            if (stop_) return;
            my_gen = cur;
            void (*fn)(void*, int) = task_fn_;
            void* ctx = task_ctx_;
            if (fn) fn(ctx, tid);
            done_count_.fetch_add(1, std::memory_order_release);
        }
    }

    int num_threads_;
    int spin_us_;
    int nice_offset_;
    int barrier_spins_;
    std::vector<std::thread> workers_;
    alignas(64) std::atomic<uint64_t> gen_{0};
    alignas(64) std::atomic<int> done_count_{0};
    alignas(64) std::atomic<int> sleeping_{0};
    void (*task_fn_)(void*, int) = nullptr;
    void* task_ctx_ = nullptr;
    std::mutex dispatch_mu_;
    std::mutex mu_;
    std::condition_variable cv_;
    bool stop_ = false;
};

}
