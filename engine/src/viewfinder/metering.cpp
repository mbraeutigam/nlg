#include "viewfinder/metering.h"

#include <algorithm>
#include <cmath>

namespace nlg::viewfinder {

void ExposureLog::add(const FrameExposure& e) {
    if (!(e.exposure > 0.0)) return;
    for (auto& f : log_)
        if (f.ts == e.ts) {
            f = e;
            return;
        }
    log_.push_back(e);
    if (log_.size() > kSize) log_.erase(log_.begin());
}

FrameExposure ExposureLog::find(int64_t ts, bool& exact) const {
    exact = false;
    const FrameExposure* best = nullptr;
    for (const auto& f : log_) {
        if (f.ts == ts) {
            exact = true;
            return f;
        }
        if (f.ts < ts && (!best || f.ts >= best->ts)) best = &f;
    }
    if (best) return *best;
    return log_.empty() ? FrameExposure{} : log_.back();
}

double DisplayLift::update(double meter, double dt) {
    if (!(meter > 0.0) || !std::isfinite(meter)) return ev_;
    need_ = std::log2(kTarget / meter);
    const double goal = std::clamp(need_, 0.0, kMaxEv);
    if (!started_) {
        ev_ = goal;
        started_ = true;
        return ev_;
    }
    const double t = std::clamp(std::isfinite(dt) ? dt : 0.0, 0.0, 0.5);
    ev_ += (goal - ev_) * (1.0 - std::exp(-t / kTauS));
    return ev_;
}

double PlateDim::light_ev(double comp_ev, double need) {
    return std::clamp(need, 0.0, DisplayLift::kMaxEv) - (std::isfinite(comp_ev) ? comp_ev : 0.0);
}

double PlateDim::update(double goal, double dt) {
    if (!std::isfinite(goal)) return ev_;
    if (!started_) {
        ev_ = goal;
        started_ = true;
        return ev_;
    }
    const double t = std::clamp(std::isfinite(dt) ? dt : 0.0, 0.0, 0.5);
    ev_ += (goal - ev_) * (1.0 - std::exp(-t / kTauS));
    return ev_;
}

double DisplayLift::shown(double comp_ev) const {
    const double c = std::isfinite(comp_ev) ? comp_ev : 0.0;
    return std::clamp(ev_, 0.0, kMaxShownEv + std::max(c, 0.0));
}

}  // namespace nlg::viewfinder
