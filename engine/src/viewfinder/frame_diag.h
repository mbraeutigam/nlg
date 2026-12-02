// Diagnostics of stutter in the viewfinder (docs/38 §13): if more than kGapLogMs lie between two displayed images,
// the viewfinder writes a line with everything that happened in that time. Pure logic without Vulkan and Android (tests on the Mac).
#pragma once

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

#include "util/activity.h"

namespace nlg::viewfinder {

constexpr double kGapLogMs = 50.0;  // gap between two presents from which a line is written
constexpr int kGapLogPerS = 4;      // at most this many lines per second

// Events in the viewfinder since the last displayed image (bits)
enum FrameEvent : uint32_t {
    kEvSwapchain = 1u,    // swapchain rebuilt (size, OUT_OF_DATE)
    kEvNewExtras = 2u,    // new prepasses (FilmExtras) of a new film: resources are created in the frame
    kEvPipeline = 4u,     // pipeline of a format created or film pipeline started in the background
    kEvCrossfade = 8u,    // crossfade from the previous film (prepasses and film doubled)
    kEvFilmWait = 16u,    // image skipped because the film pipeline is still being compiled
    kEvFailed = 32u,      // image discarded (GPU busy, error, no surface)
};

struct GapInfo {
    double gap_ms = 0.0;         // gap to the previous displayed image
    double frame_ms = 0.0;       // duration of this frame() call
    double camera_gap_ms = 0.0;  // gap of the camera timestamps (0 = unknown)
    uint32_t develop = 0;        // activity::Phase bits: development ran during this time
    uint32_t events = 0;         // FrameEvent-Bits
    uint64_t requests = 0;       // changes of the camera's repeating request during this time
    uint64_t dropped = 0;        // camera images discarded by acquireLatestImage during this time
    int suppressed = 0;          // lines before it omitted due to throttling
};

inline std::string describe_gap(const GapInfo& g) {
    char buf[160];
    std::snprintf(buf, sizeof buf, "Stutter: gap %.0f ms (frame %.1f ms, camera %.0f ms)", g.gap_ms, g.frame_ms,
                  g.camera_gap_ms);
    std::string s = buf;
    if (g.develop) {
        s += "; development";
        if (g.develop & activity::kRaw) s += " RAW";
        if (g.develop & activity::kMerge) s += " Merge";
        if (g.develop & activity::kUpload) s += " upload";
        if (g.develop & activity::kFilmGpu) s += " film GPU";
        if (g.develop & activity::kBokeh) s += " bokeh";
    } else {
        s += "; no development";
    }
    if (g.events & kEvSwapchain) s += "; swapchain rebuilt";
    if (g.events & kEvNewExtras) s += "; prepasses rebuilt";
    if (g.events & kEvPipeline) s += "; pipeline rebuilt";
    if (g.events & kEvCrossfade) s += "; crossfade";
    if (g.events & kEvFilmWait) s += "; film waits for pipeline";
    if (g.events & kEvFailed) s += "; frame dropped";
    if (g.requests) s += "; repeating request swapped ×" + std::to_string(g.requests);
    s += "; camera images dropped " + std::to_string(g.dropped);
    if (g.suppressed) s += " (+" + std::to_string(g.suppressed) + " lines suppressed)";
    return s;
}

// Throttling: at most kGapLogPerS lines per second; counts the omitted ones up to the next line
class GapThrottle {
public:
    bool allow(int64_t now_ns) {
        if (now_ns - window_ns_ >= 1'000'000'000) {
            window_ns_ = now_ns;
            lines_ = 0;
        }
        if (lines_ < kGapLogPerS) {
            ++lines_;
            return true;
        }
        ++suppressed_;
        return false;
    }
    int take_suppressed() {
        const int n = suppressed_;
        suppressed_ = 0;
        return n;
    }

private:
    int64_t window_ns_ = INT64_MIN / 2;
    int lines_ = 0;
    int suppressed_ = 0;
};

// Pace of the viewfinder against the pace of the camera (quality control, docs/38 §13), per window of kPaceWindowNs:
// camera interval = 25% quantile of the gaps of the sensor timestamps in the window (the smallest regular gap),
// viewfinder interval = time span of the presents / presents in it. Too slow if the viewfinder on average needs more than
// kPaceSlowRatio × camera interval. On the Pixel (L1, 30 fps): 37–40 ms per image at 33.3 ms interval.
// Not the mean of the gaps: if the viewfinder holds its buffers too long, the camera itself drops sensor images
// (gaps 33/67/100 ms, acquireLatestImage discards nothing); the mean is then equal to the viewfinder interval, the
// ratio ≈ 1 (Pixel, round 3). In low light (uniformly 66.7 ms) the quantile is 66.7 ms.
// Swap of the repeating request (frame rate 30 ↔ 15 fps after operation, bright/dark): the camera changes its pace only a few
// images later. A window across the change (emulator, 2026-11-21: gaps 5 × 33.3 ms, then 66.7 ms) still has
// 33.3 ms as the quantile, but the viewfinder already shows at the 66.7 ms pace; the window counted as too slow, every image
// in it as late ("quality level L1 … late 100%" at 21 ms per image). Therefore after a swap, for
// kPaceSettleNs no gaps are collected and until the end of the next window no image counts as late.
constexpr int64_t kPaceWindowNs = 1'000'000'000;
constexpr int64_t kPaceSettleNs = 500'000'000;
constexpr double kPaceSlowRatio = 1.08;
// The viewfinder can only be the bottleneck if it computes on average at least kPaceBusyRatio × camera interval
// per frame() in the window (including waiting for the GPU). On the Pixel 33–40 ms at 33.3 ms. Emulator (2026-11-21) at
// 15 fps: sensor gaps 66.7 ms with single 80/98 ms, arrival of the images fluctuates 22–144 ms, frame() 21 ms; the
// viewfinder interval was 72.1 ms, i.e. just above 1.08 × 66.7 ms, and gaps over 100 ms counted as late.
constexpr double kPaceBusyRatio = 0.8;
constexpr size_t kPaceMinSamples = 8;  // fewer gaps in the window: no verdict

class PaceMeter {
public:
    // Every frame() call with the sensor timestamp of the image and the counter of the camera's repeating requests
    void camera_frame(int64_t ts_ns, uint64_t requests = 0) {
        if (requests != requests_) {  // new repeating request: old verdict and interval no longer apply
            requests_ = requests;
            settle_until_ = ts_ns + kPaceSettleNs;
            settling_ = true;
            slow_ = false;
            camera_ms_ = present_ms_ = 0.0;
        }
        if (ts_ns < settle_until_) {
            last_ts_ = ts_ns;
            start(ts_ns);
            return;
        }
        if (last_ts_ > 0 && ts_ns > last_ts_) deltas_.push_back(ts_ns - last_ts_);
        last_ts_ = ts_ns;
        if (win_ts_ == 0 || ts_ns < win_ts_) {
            start(ts_ns);
            return;
        }
        if (ts_ns - win_ts_ < kPaceWindowNs) return;
        if (deltas_.size() >= kPaceMinSamples) {
            std::vector<int64_t> d = deltas_;
            std::nth_element(d.begin(), d.begin() + d.size() / 4, d.end());
            camera_ms_ = double(d[d.size() / 4]) * 1e-6;
            present_ms_ = presents_ > 0 ? double(last_present_ns_ - win_present_ns_) * 1e-6 / double(presents_) : 0.0;
            busy_ = work_n_ == 0 || work_sum_ms_ / double(work_n_) >= kPaceBusyRatio * camera_ms_;
            slow_ = busy_ && presents_ > 0 && present_ms_ > kPaceSlowRatio * camera_ms_;
        }
        settling_ = false;
        start(ts_ns);
    }
    // Late: gap to the previous image over 1.5 camera intervals (without a measured interval: fallback_ms) or
    // the last window was too slow. Never after a swap of the repeating request until the end of the next window
    // and never if the viewfinder had hardly anything to do in the last window (then a large gap is due to the camera).
    bool late(double gap_ms, double fallback_ms) const {
        if (settling_ || !busy_) return false;
        const double cam_ms = camera_ms_ > 0.0 ? camera_ms_ : fallback_ms;
        return cam_ms > 0.0 && (gap_ms > 1.5 * cam_ms || slow_);
    }
    // Every displayed image (steady_clock) with the duration of the frame() call (negative = unknown, counts as fully loaded)
    void presented(int64_t now_ns, double frame_ms = -1.0) {
        if (frame_ms >= 0.0) {
            work_sum_ms_ += frame_ms;
            ++work_n_;
        }
        if (win_present_ns_ == 0) win_present_ns_ = now_ns;
        else ++presents_;
        last_present_ns_ = now_ns;
    }
    bool slow() const { return slow_; }
    double camera_ms() const { return camera_ms_; }    // 0 = no window yet
    double present_ms() const { return present_ms_; }

private:
    void start(int64_t ts_ns) {
        win_ts_ = ts_ns;
        deltas_.clear();
        win_present_ns_ = last_present_ns_;  // span of the presents starts at the last one before the window
        presents_ = 0;
        work_sum_ms_ = 0.0;
        work_n_ = 0;
    }
    int64_t win_ts_ = 0, last_ts_ = 0, win_present_ns_ = 0, last_present_ns_ = 0, settle_until_ = 0;
    uint64_t presents_ = 0, requests_ = 0;
    bool settling_ = false, busy_ = true;
    double work_sum_ms_ = 0.0;
    uint64_t work_n_ = 0;
    std::vector<int64_t> deltas_;
    double camera_ms_ = 0.0, present_ms_ = 0.0;
    bool slow_ = false;
};

}  // namespace nlg::viewfinder
