#pragma once

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <thread>
#include <vector>

namespace meridian_vieneu {

class MeridianThreadPool {
public:
    static MeridianThreadPool& shared() {
        static MeridianThreadPool pool(default_thread_count());
        return pool;
    }

    static int default_thread_count() {
        const unsigned int hw = std::thread::hardware_concurrency();
        if (hw >= 4) return 4;
        return hw > 0 ? static_cast<int>(hw) : 4;
    }

    explicit MeridianThreadPool(int num_threads)
        : num_threads_(num_threads < 1 ? 1 : (num_threads > 8 ? 8 : num_threads)) {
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
            const int blocks = (c->total + c->align - 1) / c->align;
            const int b_start = (blocks * tid) / c->nthreads;
            const int b_end = (blocks * (tid + 1)) / c->nthreads;
            const int r0 = b_start * c->align;
            const int r1 = std::min(c->total, b_end * c->align);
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
        while (done_count_.load(std::memory_order_acquire) < expected) {
            std::this_thread::yield();
        }
        task_fn_ = nullptr;
        task_ctx_ = nullptr;
    }

private:
    void worker_loop(int tid) {
        uint64_t my_gen = 0;
        for (;;) {
            uint64_t cur = gen_.load(std::memory_order_acquire);
            if (cur == my_gen) {
                const auto deadline = std::chrono::steady_clock::now() + std::chrono::microseconds(400);
                int spins = 0;
                while ((cur = gen_.load(std::memory_order_acquire)) == my_gen) {
                    if ((++spins & 63) == 0 && std::chrono::steady_clock::now() >= deadline) break;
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
    std::vector<std::thread> workers_;
    std::atomic<uint64_t> gen_{0};
    std::atomic<int> done_count_{0};
    std::atomic<int> sleeping_{0};
    void (*task_fn_)(void*, int) = nullptr;
    void* task_ctx_ = nullptr;
    std::mutex dispatch_mu_;
    std::mutex mu_;
    std::condition_variable cv_;
    bool stop_ = false;
};

}
