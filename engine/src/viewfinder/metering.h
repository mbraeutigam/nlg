// Exposure of the camera frames in the viewfinder: assignment per sensor timestamp (docs/22 §6). The viewfinder uses it
// to back-calculate the exposure compensation of the camera auto mode (HDR underexposure) and lifts the image globally (DisplayLift).
#pragma once

#include <cstdint>
#include <vector>

namespace nlg::viewfinder {

// Exposure of a camera frame: exposure is the real exposure (time in s × ISO/100 × boost/100), comp_ev the
// exposure compensation of the camera auto mode in this frame (HDR underexposure, negative = tighter).
struct FrameExposure {
    int64_t ts = 0;
    double exposure = 0.0;
    double comp_ev = 0.0;
};

// The most recent exposures per sensor timestamp (not thread-safe; the viewfinder protects it with its own lock).
// If a timestamp comes again (early notice, then the complete result), the new value replaces the old one.
class ExposureLog {
public:
    void add(const FrameExposure& e);
    // Exposure for the timestamp; if it is missing (result comes after the image), the newest older one or the newest.
    // exact = true only for exactly this timestamp. Empty: exposure = 0.
    FrameExposure find(int64_t ts, bool& exact) const;
    void clear() { log_.clear(); }
    size_t size() const { return log_.size(); }

    static constexpr size_t kSize = 16;

private:
    std::vector<FrameExposure> log_;  // newest at the back
};

// Global lift of the viewfinder (docs/22 §6, restart 2026-11-24). The Pixel auto mode exposes tightly in case of contrast
// and relies on its own tone curve to brighten the shadows; the viewfinder, however, applies a fixed curve
// (the film needs the image without it). The lift is a single value for the whole image: it brings the
// meter value of the scene (grid_meter, back-calculated to the camera without correction) to kTarget, only brightening,
// at most kMaxEv, smoothed with time constant kTauS. The first meter value counts immediately. need() is the
// unsmoothed need; the app uses it to brighten first via the exposure compensation of the camera (less noise
// than the lift in the 8-bit image).
// The viewfinder lifts the scene at most by kMaxShownEv, plus a brightening by the camera (shown()), otherwise
// the 8-bit image shows noise and blotches in the shadows. The limit deliberately does not depend on the HDR
// underexposure: that is always fully back-calculated (gain up to kMaxShownEv + 3 EV) so HDR changes do not alter the
// brightness; a limit for the gain per camera image made the viewfinder jump by 2–3 EV at every change
// (2026-11-24). The photo gets the full lift ev().
class DisplayLift {
public:
    // Target of the meter value (linear, center-weighted geometric mean): middle gray like the development's own metering
    // (meter_scale); 0.10 left viewfinder and photo about 0.85 EV too dark (2026-11-24)
    static constexpr double kTarget = 0.18;
    static constexpr double kMaxEv = 5.0;
    static constexpr double kMaxShownEv = 3.0;
    static constexpr double kTauS = 0.3;

    // meter: meter value of the frame, back-calculated to the camera without correction; dt: seconds since the last
    // meter value. Returns the smoothed lift in EV (0 … kMaxEv). Without a valid meter value it stays.
    double update(double meter, double dt);
    double ev() const { return ev_; }
    // Lift that the viewfinder shows at the compensation comp_ev (EV, positive = exposed brighter): at most
    // kMaxShownEv plus a positive compensation; a negative one (HDR) does not change it.
    double shown(double comp_ev) const;
    // Unsmoothed need in EV (log2 kTarget / meter value, also negative); 0 without a meter value.
    double need() const { return need_; }
    void reset() {
        ev_ = 0.0;
        need_ = 0.0;
        started_ = false;
    }

private:
    double ev_ = 0.0;
    double need_ = 0.0;
    bool started_ = false;
};

// Light that the plate is missing (develop::plate_dim_ev) for the viewfinder image, in EV, smoothed like the lift. It is
// measured with the goal of the lift, not with the lift of the moment: otherwise the exposure of the plate would first rise
// and then fall again when the scene gets darker. Only read: it does not change the meter value, the lift or the camera.
class PlateDim {
public:
    static constexpr double kTauS = 0.3;
    // Shift from the grid of the camera image to the light of the photo: without the compensation of the camera, with the
    // full lift for need (DisplayLift::need)
    static double light_ev(double comp_ev, double need);
    // goal: missing light in EV; dt: seconds since the last call. The first value counts immediately.
    double update(double goal, double dt);
    double ev() const { return ev_; }
    void reset() {
        ev_ = 0.0;
        started_ = false;
    }

private:
    double ev_ = 0.0;
    bool started_ = false;
};

// Retry after an error (exposure meter, swapchain): the next try at most every interval_ns; reset() allows it at once.
class Retry {
public:
    explicit Retry(int64_t interval_ns) : interval_ns_(interval_ns) {}
    bool due(int64_t now_ns) const { return !waiting_ || now_ns - since_ns_ >= interval_ns_; }
    void failed(int64_t now_ns) {
        waiting_ = true;
        since_ns_ = now_ns;
    }
    void reset() { waiting_ = false; }

private:
    int64_t interval_ns_;
    int64_t since_ns_ = 0;
    bool waiting_ = false;
};

}  // namespace nlg::viewfinder
