// What the engine is doing on the side (docs/38 §13): phases of photo development, so the viewfinder can attribute a
// stutter and quality control does not switch during a development. Process-wide, without locks.
#pragma once

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <mutex>

#include "util/trace.h"

namespace nlg::activity {

// Development phases as bits (several photos may overlap)
enum Phase : uint32_t {
    kRaw = 1u,      // read DNG, raw stage, denoise (CPU)
    kMerge = 2u,    // merge burst (CPU)
    kFilmGpu = 4u,  // film pass on the GPU (light sources, halation, strips)
    kUpload = 8u,   // upload the full-size scene to the GPU (one copy job, before the film pass)
    kBokeh = 16u,   // bokeh of the photo (depth layers, mostly on the GPU)
};

namespace detail {
inline std::atomic<int> running[5]{};         // running sections per phase
inline std::atomic<uint32_t> seen{0};         // phases since the last take_seen (sticky until the viewfinder picks them up)
inline std::atomic<int> developing{0};        // running developments (whole job)
inline std::atomic<uint64_t> started{0};      // started developments since process start

inline int index(Phase p) { return p == kRaw ? 0 : p == kMerge ? 1 : p == kFilmGpu ? 2 : p == kUpload ? 3 : 4; }
}  // namespace detail

// Phases that are currently running
inline uint32_t phases_now() {
    uint32_t bits = 0;
    if (detail::running[0].load(std::memory_order_relaxed) > 0) bits |= kRaw;
    if (detail::running[1].load(std::memory_order_relaxed) > 0) bits |= kMerge;
    if (detail::running[2].load(std::memory_order_relaxed) > 0) bits |= kFilmGpu;
    if (detail::running[3].load(std::memory_order_relaxed) > 0) bits |= kUpload;
    if (detail::running[4].load(std::memory_order_relaxed) > 0) bits |= kBokeh;
    return bits;
}

// Phases that ran since the last call or are still running; afterwards collection starts anew
inline uint32_t take_seen() { return detail::seen.exchange(0, std::memory_order_relaxed) | phases_now(); }

// Running developments and those started since startup (for quality control)
inline int developing() { return detail::developing.load(std::memory_order_relaxed); }
inline uint64_t develop_started() { return detail::started.load(std::memory_order_relaxed); }

// Section of a phase for the duration of the scope, also as a trace section
class PhaseScope {
public:
    PhaseScope(Phase p, const char* trace_name) : phase_(p), trace_(trace_name) {
        detail::running[detail::index(p)].fetch_add(1, std::memory_order_relaxed);
        detail::seen.fetch_or(p, std::memory_order_relaxed);
    }
    ~PhaseScope() { detail::running[detail::index(phase_)].fetch_sub(1, std::memory_order_relaxed); }
    PhaseScope(const PhaseScope&) = delete;
    PhaseScope& operator=(const PhaseScope&) = delete;

private:
    Phase phase_;
    trace::Scope trace_;
};

// Whole development of a photo (or of a burst)
class DevelopScope {
public:
    DevelopScope() {
        detail::started.fetch_add(1, std::memory_order_relaxed);
        detail::developing.fetch_add(1, std::memory_order_relaxed);
    }
    ~DevelopScope() { detail::developing.fetch_sub(1, std::memory_order_relaxed); }
    DevelopScope(const DevelopScope&) = delete;
    DevelopScope& operator=(const DevelopScope&) = delete;
};

// --- Viewfinder active (docs/38 §13) ---------------------------------------------------------------------------------
// A simple signal for the development: the viewfinder reports every image it displays. Counts as active as long as the
// last one is at most kViewfinderActiveNs ago. The development then gives it priority (smaller GPU jobs,
// yielding between jobs, fewer CPU threads with low priority).

constexpr int64_t kViewfinderActiveNs = 250'000'000;

namespace detail {
inline int64_t steady_ns() {
    return std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now().time_since_epoch())
        .count();
}
inline std::atomic<int64_t> vf_present_ns{0};
inline std::atomic<uint64_t> vf_presents{0};
inline std::mutex vf_mutex;
inline std::condition_variable vf_cv;
}  // namespace detail

// Viewfinder has displayed an image (after vkQueuePresentKHR)
inline void viewfinder_presented() {
    detail::vf_present_ns.store(detail::steady_ns(), std::memory_order_relaxed);
    {
        std::lock_guard<std::mutex> l(detail::vf_mutex);
        detail::vf_presents.fetch_add(1, std::memory_order_relaxed);
    }
    detail::vf_cv.notify_all();
}

inline bool viewfinder_active() {
    const int64_t t = detail::vf_present_ns.load(std::memory_order_relaxed);
    return t > 0 && detail::steady_ns() - t < kViewfinderActiveNs;
}

// Viewfinder images displayed since startup
inline uint64_t viewfinder_presents() { return detail::vf_presents.load(std::memory_order_relaxed); }

// Before a GPU job of the development: if the viewfinder is running and has displayed no image since the last job
// (seen), wait for its next displayed image (at most max_wait_ns). The job then starts right after a viewfinder image.
// If the viewfinder already had its slot, the job goes immediately (Pixel, round 3: waiting for the image after next
// cost a whole interval per strip). seen is advanced; true if it waited.
inline bool yield_to_viewfinder(int64_t max_wait_ns, uint64_t& seen) {
    if (!viewfinder_active()) return false;
    std::unique_lock<std::mutex> l(detail::vf_mutex);
    const uint64_t now = detail::vf_presents.load(std::memory_order_relaxed);
    if (now != seen) {
        seen = now;
        return false;
    }
    detail::vf_cv.wait_for(l, std::chrono::nanoseconds(max_wait_ns),
                           [&] { return detail::vf_presents.load(std::memory_order_relaxed) != seen; });
    seen = detail::vf_presents.load(std::memory_order_relaxed);
    return true;
}

}  // namespace nlg::activity
