#include "film/creative.h"

#include <algorithm>
#include <cmath>
#include <limits>

namespace nlg::preview::creative {
namespace {

constexpr int kNW = 81;
constexpr double kPi = 3.14159265358979323846;

double wl(int i) { return 380.0 + 5.0 * i; }

double smoothstep(double t) {
    t = std::clamp(t, 0.0, 1.0);
    return t * t * (3.0 - 2.0 * t);
}

// Pixel centers in mm, origin image center, y up (masks.grid_mm)
struct Grid {
    int h, w;
    double s;
    double x(int j) const { return (j + 0.5 - w / 2.0) * s; }
    double y(int i) const { return (h / 2.0 - i - 0.5) * s; }
};

// Sum of soft bumps along a coordinate, normalized to the maximum over the image (masks._bumps)
std::vector<double> bumps(Rng& rng, const std::vector<double>& coord, double length, int n, double s0, double s1) {
    std::vector<double> out(coord.size(), 0.0);
    for (int k = 0; k < n; ++k) {
        const double c = rng.uniform(-0.5, 0.5) * length;
        const double s = rng.uniform(s0, s1);
        const double a = rng.uniform(0.4, 1.0);
        for (size_t i = 0; i < coord.size(); ++i) {
            const double z = (coord[i] - c) / s;
            out[i] += a * std::exp(-0.5 * z * z);
        }
    }
    double mx = 0.0;
    for (double v : out) mx = std::max(mx, v);
    mx = std::max(mx, 1e-9);
    for (double& v : out) v /= mx;
    return out;
}

}  // namespace

uint64_t Rng::next() {
    state_ += 0x9E3779B97F4A7C15ull;
    uint64_t z = state_;
    z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ull;
    z = (z ^ (z >> 27)) * 0x94D049BB133111EBull;
    return z ^ (z >> 31);
}

double Rng::uniform(double lo, double hi) { return lo + (hi - lo) * (double(next() >> 11) * 0x1.0p-53); }

int Rng::integers(int lo, int hi) { return lo + std::min(static_cast<int>(uniform() * (hi - lo)), hi - lo - 1); }

std::vector<double> light_leak(int h, int w, double um_per_px, const std::string& kind, const std::string& edge,
                               double size_mm, uint64_t seed) {
    Rng rng(seed);
    const Grid g{h, w, um_per_px / 1000.0};
    const double fw = w * um_per_px / 1000.0, fh = h * um_per_px / 1000.0;
    std::vector<double> m(size_t(h) * w, 0.0);
    if (!(size_mm > 0.0 && std::isfinite(size_mm))) return m;  // ranges are checked in Kotlin only: no leak, not 0/0
    if (kind == "front") {
        const int n = rng.integers(1, 3);
        for (int k = 0; k < n; ++k) {
            const double cx = rng.uniform(-0.4, 0.4) * fw;
            const double cy = rng.uniform(-0.4, 0.4) * fh;
            const double r = size_mm * rng.uniform(0.7, 1.4);
            const double a = rng.uniform(0.5, 1.0);
            for (int i = 0; i < h; ++i)
                for (int j = 0; j < w; ++j) {
                    const double dx = g.x(j) - cx, dy = g.y(i) - cy;
                    m[size_t(i) * w + j] += a * std::exp(-0.5 * (dx * dx + dy * dy) / (r * r));
                }
        }
        double mx = 0.0;
        for (double v : m) mx = std::max(mx, v);
        mx = std::max(mx, 1e-9);
        for (double& v : m) v = std::clamp(v / mx, 0.0, 1.0);
        return m;
    }
    // Distance d to the edge (into the image) and position s along the edge
    const bool horizontal = edge == "top" || edge == "bottom";
    const double length = horizontal ? fw : fh;
    auto dist = [&](int i, int j) {
        if (edge == "top") return fh / 2 - g.y(i);
        if (edge == "bottom") return g.y(i) + fh / 2;
        if (edge == "left") return g.x(j) + fw / 2;
        return fw / 2 - g.x(j);
    };
    // Position along the edge depends on one coordinate only: bumps per column or row
    std::vector<double> s_axis(size_t(horizontal ? w : h));
    for (size_t k = 0; k < s_axis.size(); ++k) s_axis[k] = horizontal ? g.x(int(k)) : g.y(int(k));
    auto s_index = [&](int i, int j) { return size_t(horizontal ? j : i); };
    if (kind == "leader") {
        const auto b = bumps(rng, s_axis, length, 3, 0.15 * length, 0.4 * length);
        for (int i = 0; i < h; ++i)
            for (int j = 0; j < w; ++j) {
                const double wobble = 1.0 + 0.25 * (b[s_index(i, j)] - 0.5);
                m[size_t(i) * w + j] = std::clamp(std::exp(-dist(i, j) / (size_mm * 3.0 * wobble)), 0.0, 1.0);
            }
        return m;
    }
    const int n = rng.integers(1, 4);
    const auto amp = bumps(rng, s_axis, length, n, 0.06 * length, 0.2 * length);
    const double period = rng.uniform(1.5, 4.0);
    const double phase = rng.uniform(0.0, 6.28);
    for (int i = 0; i < h; ++i)
        for (int j = 0; j < w; ++j) {
            const size_t k = s_index(i, j);
            const double depth = size_mm * (0.5 + amp[k]);
            const double streak = 1.0 + 0.15 * std::sin(2.0 * kPi * s_axis[k] / period + phase);  // track of the felt lip
            m[size_t(i) * w + j] = std::clamp(amp[k] * std::exp(-dist(i, j) / depth) * streak, 0.0, 1.0);
        }
    return m;
}

std::vector<double> edge_falloff(int h, int w, double um_per_px, double width_mm, const std::string& edges) {
    const Grid g{h, w, um_per_px / 1000.0};
    const double fw = w * um_per_px / 1000.0, fh = h * um_per_px / 1000.0;
    const bool top = edges == "all" || edges == "top-bottom" || edges == "top";
    const bool bottom = edges == "all" || edges == "top-bottom" || edges == "bottom";
    const bool left = edges == "all" || edges == "left-right" || edges == "left";
    const bool right = edges == "all" || edges == "left-right" || edges == "right";
    std::vector<double> m(size_t(h) * w);
    for (int i = 0; i < h; ++i)
        for (int j = 0; j < w; ++j) {
            double d = std::numeric_limits<double>::infinity();
            if (top) d = std::min(d, fh / 2 - g.y(i));
            if (bottom) d = std::min(d, g.y(i) + fh / 2);
            if (left) d = std::min(d, g.x(j) + fw / 2);
            if (right) d = std::min(d, fw / 2 - g.x(j));
            m[size_t(i) * w + j] = 1.0 - smoothstep(d / std::max(width_mm, 1e-3));
        }
    return m;
}

std::vector<double> stroke(int h, int w, double um_per_px, const std::vector<std::array<double, 2>>& points,
                           double radius_mm, double edge_mm) {
    const Grid g{h, w, um_per_px / 1000.0};
    std::vector<std::array<double, 2>> pts = points;
    if (pts.size() == 1) pts.push_back(pts[0]);
    std::vector<double> m(size_t(h) * w, 0.0);
    if (pts.empty()) return m;
    for (int i = 0; i < h; ++i)
        for (int j = 0; j < w; ++j) {
            const double x = g.x(j), y = g.y(i);
            double d = std::numeric_limits<double>::infinity();
            for (size_t k = 0; k + 1 < pts.size(); ++k) {
                const double x0 = pts[k][0], y0 = pts[k][1], dx = pts[k + 1][0] - x0, dy = pts[k + 1][1] - y0;
                const double l2 = dx * dx + dy * dy;
                const double t = l2 > 0 ? std::clamp(((x - x0) * dx + (y - y0) * dy) / l2, 0.0, 1.0) : 0.0;
                d = std::min(d, std::hypot(x - (x0 + t * dx), y - (y0 + t * dy)));
            }
            m[size_t(i) * w + j] = 1.0 - smoothstep((d - radius_mm) / std::max(edge_mm, 1e-3) + 0.5);
        }
    return m;
}

std::vector<double> tinted_density(double stops, const std::string& color, const std::vector<double>& v_bar) {
    std::vector<double> t(kNW, std::exp2(-stops));
    if (color == "neutral" || stops == 0.0) return t;
    std::vector<double> shape(kNW);
    for (int i = 0; i < kNW; ++i) {
        const double s = 1.0 / (1.0 + std::exp(-(wl(i) - 560.0) / 35.0));
        shape[i] = color == "tabak" ? 1.5 - s : 0.5 + s;
    }
    double vsum = 0.0;
    for (double v : v_bar) vsum += v;
    double lo = 0.0, hi = 10.0 * stops + 1.0;
    for (int it = 0; it < 60; ++it) {
        const double k = 0.5 * (lo + hi);
        double tv = 0.0;
        for (int i = 0; i < kNW; ++i) tv += std::exp2(-k * shape[i]) * v_bar[i];
        if (tv / vsum > std::exp2(-stops)) lo = k;
        else hi = k;
    }
    const double k = 0.5 * (lo + hi);
    for (int i = 0; i < kNW; ++i) t[i] = std::exp2(-k * shape[i]);
    return t;
}

std::vector<double> toner_spectrum(const std::string& toner) {
    std::vector<double> e(kNW);
    for (int i = 0; i < kNW; ++i) {
        const double l = wl(i);
        if (toner == "selen") {
            const double z = (l - 560.0) / 60.0;
            e[i] = 0.95 + 0.12 * std::exp(-z * z) + 0.08 * (550.0 - l) / 170.0;
        } else if (toner == "sepia") {
            e[i] = 0.45 + 1.4 * std::exp(-(l - 400.0) / 110.0);
        } else {
            const double z = (l - 640.0) / 115.0;
            e[i] = 0.12 + 1.2 * std::exp(-z * z);
        }
    }
    const double at550 = e[34];  // 380 + 5 · 34 = 550 nm
    for (double& v : e) v /= at550;
    return e;
}

std::array<double, 3> toning_components(const std::string& toner, double s, double bleach, double d) {
    double f = 0.0;
    if (s > 0) {
        if (toner == "selen") f = 1.0 - std::exp(-3.0 * s * std::max(d, 0.0));
        else if (toner == "sepia") {
            const double d0 = 0.08 + 4.0 * bleach * bleach;
            f = bleach < 1.0 ? s * std::exp(-std::max(d, 0.0) / d0) : s;
        } else f = s;
    }
    const double cover = toner == "selen" ? 1.15 : toner == "sepia" ? 0.9 : 1.3;
    return {d * (1.0 - f), d * f * cover, toner == "eisenblau" ? 0.02 * s : 0.0};
}

double develop_partial(double tau) { return (1.0 - std::exp(-3.0 * tau)) / (1.0 - std::exp(-3.0)); }

double paper_density(const double ex[4], double t00, double t5, double dm, double gamma_hard, double gamma_soft) {
    const double h_hard = ex[0] * t00 + ex[2] * t5, h_soft = ex[1] * t00 + ex[3] * t5;
    const double d_h = dm / (1.0 + std::pow(10.0, -gamma_hard * std::log10(std::max(h_hard, 1e-12))));
    const double d_s = dm / (1.0 + std::pow(10.0, -gamma_soft * std::log10(std::max(h_soft, 1e-12))));
    return dm * (1.0 - std::exp(-(d_h + d_s) / dm));
}

}  // namespace nlg::preview::creative
