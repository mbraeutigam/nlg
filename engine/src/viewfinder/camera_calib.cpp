#include "viewfinder/camera_calib.h"
#include "util/mat3.h"

#include <algorithm>
#include <cmath>
#include <limits>

namespace nlg::viewfinder {

namespace {

// Luminance weights of sRGB (linear)
constexpr double kLum[3] = {0.2126, 0.7152, 0.0722};

// Median (modifies v)
double median(std::vector<double>& v) {
    const size_t mid = v.size() / 2;
    std::nth_element(v.begin(), v.begin() + mid, v.end());
    return v[mid];
}

// log2 of the brightness per cell; NaN for brightness ≤ 0 or not finite
std::vector<double> log_luma(const std::vector<float>& g, size_t n) {
    std::vector<double> out(n, std::numeric_limits<double>::quiet_NaN());
    for (size_t i = 0; i < n; ++i) {
        const double y = kLum[0] * g[i * 3] + kLum[1] * g[i * 3 + 1] + kLum[2] * g[i * 3 + 2];
        if (y > 0.0 && std::isfinite(y)) out[i] = std::log2(y);
    }
    return out;
}

// Calm cell: valid, and no neighbor (4-neighborhood) deviates by more than limit EV (no edges)
bool smooth_cell(const std::vector<double>& ly, int w, int h, int x, int y, double limit) {
    const double c = ly[size_t(y) * w + x];
    if (!std::isfinite(c)) return false;
    const int nx[4] = {x - 1, x + 1, x, x}, ny[4] = {y, y, y - 1, y + 1};
    for (int k = 0; k < 4; ++k) {
        if (nx[k] < 0 || ny[k] < 0 || nx[k] >= w || ny[k] >= h) continue;
        const double o = ly[size_t(ny[k]) * w + nx[k]];
        if (!std::isfinite(o) || std::abs(o - c) > limit) return false;
    }
    return true;
}

using Mat3 = CameraCalib::Mat3;
using develop::inverse;
using develop::kCat16;
using develop::kD65;
using develop::kSrgbFromXyz;
using develop::mul;

}  // namespace

Mat3 CameraCalib::camera_to_srgb(const Mat3& to_xyz, const std::array<double, 3>& neutral) {
    // Camera white (neutral point) to XYZ, at Y = 1; shift to D65 via CAT16, then to sRGB
    std::array<double, 3> white = mul(to_xyz, neutral);
    for (double& v : white) v /= white[1];
    const auto src = mul(kCat16, white), dst = mul(kCat16, kD65);
    Mat3 diag{};
    for (int i = 0; i < 3; ++i) diag[i][i] = dst[i] / src[i];
    return mul(kSrgbFromXyz, mul(mul(inverse(kCat16), mul(diag, kCat16)), to_xyz));
}

void CameraCalib::reset() {
    est_ = {};
    seen_ = {};
    any_ = false;
    applied_ = {};
}

bool CameraCalib::add(const std::vector<float>& view, const std::vector<float>& raw, int w, int h) {
    const size_t n = size_t(w) * h;
    if (w <= 0 || h <= 0 || view.size() != n * 3 || raw.size() != n * 3) return false;
    const std::vector<double> lv = log_luma(view, n), lr = log_luma(raw, n);
    std::vector<size_t> cells;
    std::vector<double> diff;
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) {
            if (!smooth_cell(lv, w, h, x, y, kEdgeEv) || !smooth_cell(lr, w, h, x, y, kEdgeEv)) continue;
            const size_t i = size_t(y) * w + x;
            cells.push_back(i);
            diff.push_back(lr[i] - lv[i]);
        }
    if (int(cells.size()) < kMinPairCells) return false;
    // Overall brightness k: median of the RAW/viewfinder ratios; it is a matter of the own exposure, not of the curve
    const double k = median(diff);
    std::array<std::array<double, 3>, kBins> sum_raw{}, sum_view{};
    std::array<int, kBins> count{};
    for (size_t i : cells) {
        const int b = int(std::lround((lv[i] - kLo) / kStep));
        if (b < 0 || b >= kBins) continue;
        for (int c = 0; c < 3; ++c) {
            sum_raw[b][c] += raw[i * 3 + c];
            sum_view[b][c] += view[i * 3 + c];
        }
        ++count[b];
    }
    // Per step the ratio of the sums RAW/viewfinder per channel. Sums instead of the median of the logarithms: the median
    // discarded noisy cells with channel ≤ 0 and raised blue by 0.3–0.5 EV too much in the dark (verified on the pairs in the lab).
    bool updated = false;
    for (int b = 0; b < kBins; ++b) {
        if (count[b] < kMinCells) continue;
        bool ok = true;
        for (int c = 0; c < 3; ++c) ok = ok && sum_raw[b][c] > 0.0 && sum_view[b][c] > 0.0;
        if (!ok) continue;
        for (int c = 0; c < 3; ++c) {
            const double m = std::clamp(std::log2(sum_raw[b][c] / sum_view[b][c]) - k, -kMaxEv, kMaxEv);
            // first measurement counts immediately, then moving
            est_[b][c] = seen_[b] ? est_[b][c] + kUpdate * (m - est_[b][c]) : m;
        }
        seen_[b] = true;
        updated = true;
    }
    if (updated) any_ = true;
    return updated;
}

CameraCalib::Lut CameraCalib::target() const {
    Lut out{};
    if (!any_) return out;
    for (int b = 0; b < kBins; ++b) {
        int src = -1;  // nearest measured step, on a tie the darker one
        for (int d = 0; d < kBins && src < 0; ++d) {
            if (b - d >= 0 && seen_[b - d]) src = b - d;
            else if (b + d < kBins && seen_[b + d]) src = b + d;
        }
        for (int c = 0; c < 3; ++c) out[b][c] = float(est_[src][c]);
    }
    // Below the darkest measured step let the correction fade out instead of continuing it into pure noise
    int lo = 0;
    while (lo < kBins && !seen_[lo]) ++lo;
    for (int b = 0; b < lo; ++b) {
        const float w = std::max(0.0f, 1.0f - float(lo - b) / float(kFadeBins));
        for (int c = 0; c < 3; ++c) out[b][c] *= w;
    }
    // Color only: subtract the brightness part of each step so the correction never changes the brightness
    for (int b = 0; b < kBins; ++b) {
        const double y = 0.2126 * std::exp2(out[b][0]) + 0.7152 * std::exp2(out[b][1]) + 0.0722 * std::exp2(out[b][2]);
        const float l = float(std::log2(y));
        for (int c = 0; c < 3; ++c) out[b][c] -= l;
    }
    return out;
}

void CameraCalib::step(double dt) {
    if (!any_ || !(dt > 0.0)) return;
    const Lut t = target();
    const float a = float(1.0 - std::exp(-dt / kApplyTauS));
    for (int b = 0; b < kBins; ++b)
        for (int c = 0; c < 3; ++c) applied_[b][c] += (t[b][c] - applied_[b][c]) * a;
}

}  // namespace nlg::viewfinder
