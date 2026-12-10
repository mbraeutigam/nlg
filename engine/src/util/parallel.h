// Rows in parallel on all cores (development on the CPU). The rows are distributed in small blocks that
// each thread takes as soon as it is free: on devices with fast and slow cores (Pixel: 2 + 3 + 3) nobody waits
// for the slowest core, as with an even split (measured: docs/12 M3).
#pragma once

#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <cerrno>
#include <cstdint>
#include <cstdlib>
#include <exception>
#include <functional>
#include <mutex>
#include <system_error>
#include <thread>
#include <vector>

#if defined(__linux__)
#include <sys/resource.h>
#endif

#include "util/activity.h"

namespace nlg::develop {

// Threads: all cores (at most 8); NLG_THREADS sets the number for measurements.
inline int worker_count() {
    static const int n = [] {
        if (const char* e = std::getenv("NLG_THREADS"); e && std::atoi(e) > 0) return std::atoi(e);
        return std::max(1, std::min<int>(int(std::thread::hardware_concurrency()), 8));
    }();
    return n;
}

namespace detail {

// Viewfinder running (docs/38 §13): that many worker threads sit out so fast cores stay free for the viewfinder
// thread. The split into blocks stays the same (from worker_count); every block is processed exactly once,
// only by fewer threads, so the result does not change.
constexpr int kReserveForViewfinder = 2;
// Priority of the worker threads (nice, like THREAD_PRIORITY_BACKGROUND): under load the viewfinder and UI
// get precedence, without load the threads run as before.
constexpr int kNice = 10;

inline void lower_priority() {
#if defined(__linux__)
    setpriority(PRIO_PROCESS, 0, kNice);  // on Linux/Android 0 means the calling thread
#endif
}

}  // namespace detail

// Calling thread with the priority of the worker threads for the duration of the scope, then back to the old one.
// The development runs on an app thread with normal priority that works along in parallel_rows and runs the
// single-threaded parts (read the DNG, encode); without this it competes with the viewfinder and UI threads at the
// same priority. Threads started in the scope (merge readers, JPEG XL encoder) inherit the low priority.
class ScopedLowPriority {
public:
    ScopedLowPriority() {
#if defined(__linux__)
        errno = 0;
        const int old = getpriority(PRIO_PROCESS, 0);
        if (errno == 0 && old < detail::kNice && setpriority(PRIO_PROCESS, 0, detail::kNice) == 0) old_ = old;
#endif
    }
    ~ScopedLowPriority() {
#if defined(__linux__)
        if (old_ != kUnchanged) setpriority(PRIO_PROCESS, 0, old_);
#endif
    }
    ScopedLowPriority(const ScopedLowPriority&) = delete;
    ScopedLowPriority& operator=(const ScopedLowPriority&) = delete;

private:
    static constexpr int kUnchanged = 1000;
    int old_ = kUnchanged;
};

namespace detail {

// Fixed worker threads for parallel_rows. Previously every parallel section (about 70 per photo) started its own
// threads. That costs setup time, and new threads start without load history, so the scheduler may place them at first
// on slow low-clock cores. The fixed threads sleep between sections (no active
// waiting) and stay "warm" for the scheduler. The benefit on the phone has not been measured yet.
class RowPool {
public:
    static RowPool& get() {
        static RowPool* pool = new RowPool(worker_count() - 1);  // never destroyed: threads run until process end
        return *pool;
    }

    // Lets work run on all pool threads and the caller and waits until all are done. false (work has
    // then not run): the pool is busy (second caller at the same time) or the call comes from a
    // running section (would wait on itself); then the caller starts its own threads as before.
    bool run(const std::function<void()>& work) {
        if (inside()) return false;
        std::unique_lock<std::mutex> busy(busy_, std::try_to_lock);
        if (!busy.owns_lock()) return false;
        {
            std::lock_guard<std::mutex> l(mutex_);
            work_ = &work;
            pending_ = threads_;
            ++generation_;
        }
        wake_.notify_all();
        // remember the caller's exception; rethrow only after waiting for all pool threads
        std::exception_ptr error;
        inside() = true;
        try {
            work();
        } catch (...) {
            error = std::current_exception();
        }
        inside() = false;
        std::unique_lock<std::mutex> l(mutex_);
        done_.wait(l, [&] { return pending_ == 0; });
        work_ = nullptr;
        // the caller's exception takes precedence, otherwise the first one of a pool thread
        if (!error) error = error_;
        error_ = nullptr;
        // Throw only now: all threads are done, next and fn are still alive
        l.unlock();
        if (error) std::rethrow_exception(error);
        return true;
    }

private:
    explicit RowPool(int threads) : threads_(std::max(0, threads)) {
        for (int t = 0; t < threads_; ++t) std::thread([this, t] { loop(t); }).detach();
    }

    static bool& inside() {
        thread_local bool in = false;
        return in;
    }

    void loop(int index) {
        inside() = true;
        lower_priority();
        const bool reserve = index >= threads_ - kReserveForViewfinder;
        uint64_t seen = 0;
        for (;;) {
            const std::function<void()>* work = nullptr;
            {
                std::unique_lock<std::mutex> l(mutex_);
                wake_.wait(l, [&] { return generation_ != seen; });
                seen = generation_;
                work = work_;
            }
            if (!reserve || !activity::viewfinder_active()) {
                // An exception must not end the thread (terminate); it goes to the caller of run
                try {
                    (*work)();
                } catch (...) {
                    std::lock_guard<std::mutex> l(mutex_);
                    if (!error_) error_ = std::current_exception();
                }
            }
            {
                std::lock_guard<std::mutex> l(mutex_);
                if (--pending_ == 0) done_.notify_one();
            }
        }
    }

    const int threads_;
    std::mutex busy_;   // one section at a time; try_lock so a second caller does not wait
    std::mutex mutex_;  // protects work_, pending_, generation_, error_
    std::condition_variable wake_, done_;
    const std::function<void()>* work_ = nullptr;
    int pending_ = 0;
    uint64_t generation_ = 0;
    std::exception_ptr error_;  // first exception of a pool thread in the running section
};

// Set on helper threads (NoSpawnScope): parallel_rows does not start threads of its own there
inline bool& no_spawn() {
    static thread_local bool flag = false;
    return flag;
}

}  // namespace detail

// Helper threads that run next to a parallel caller (frame readers of the merge, docs/49 RAW-15): while the pool is busy,
// their parallel_rows sections run on the helper thread alone instead of starting worker_count() − 1 threads each time.
class NoSpawnScope {
public:
    NoSpawnScope() : prev_(detail::no_spawn()) { detail::no_spawn() = true; }
    ~NoSpawnScope() { detail::no_spawn() = prev_; }
    NoSpawnScope(const NoSpawnScope&) = delete;
    NoSpawnScope& operator=(const NoSpawnScope&) = delete;

private:
    bool prev_;
};

// fn(a, b) processes rows a … b−1; blocks in any order, each row exactly once.
inline void parallel_rows(int rows, const std::function<void(int, int)>& fn, int min_rows = 64) {
    const int threads = worker_count();
    if (threads == 1 || rows < min_rows) return fn(0, rows);
    const int chunk = std::max(1, rows / (threads * 16));
    std::atomic<int> next{0};
    const std::function<void()> work = [&] {
        for (int a; (a = next.fetch_add(chunk)) < rows;) fn(a, std::min(rows, a + chunk));
    };
    if (detail::RowPool::get().run(work)) return;
    if (detail::no_spawn()) return work();  // helper thread: alone, the pool caller keeps the cores
    // Fallback path: here too collect the first exception and throw it in the caller only after the join
    std::exception_ptr error;
    std::mutex error_mutex;
    const std::function<void()> guarded = [&] {
        try {
            work();
        } catch (...) {
            std::lock_guard<std::mutex> l(error_mutex);
            if (!error) error = std::current_exception();
        }
    };
    // Pool busy or nested call: own threads, with the priority and viewfinder reserve of the pool threads
    const int extra = std::max(0, threads - 1 - (activity::viewfinder_active() ? detail::kReserveForViewfinder : 0));
    std::vector<std::thread> pool;
    pool.reserve(size_t(extra));
    for (int t = 0; t < extra; ++t) {
        try {
            pool.emplace_back([&guarded] {
                detail::lower_priority();
                guarded();
            });
        } catch (...) {
            // No more threads can be created (system_error, bad_alloc): continue with fewer, the blocks are
            // distributed dynamically
            break;
        }
    }
    guarded();  // the calling thread works along
    for (auto& th : pool) th.join();
    if (error) std::rethrow_exception(error);
}

// Element-wise over n elements: fn(a, b) processes elements a … b−1; the work is distributed in blocks of block
// elements each. With fewer than min_n elements everything runs in one call in the calling thread.
inline void parallel_elements(size_t n, size_t block, const std::function<void(size_t, size_t)>& fn, size_t min_n = 0) {
    if (n < min_n) return fn(0, n);
    const int blocks = int((n + block - 1) / block);
    parallel_rows(blocks, [&](int b0, int b1) { fn(size_t(b0) * block, std::min(n, size_t(b1) * block)); }, 2);
}

}  // namespace nlg::develop
