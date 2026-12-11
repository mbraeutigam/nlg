#include "develop/denoise.h"
#include "util/parallel.h"

#include <chrono>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <new>
#include <sys/mman.h>
#include <functional>
#include <memory>
#include <utility>

namespace nlg::develop {
namespace {

constexpr float kKernel[5] = {1.0f / 16, 4.0f / 16, 6.0f / 16, 4.0f / 16, 1.0f / 16};  // float: vectorizable
constexpr double kSigma[7] = {0.8907963103, 0.2006638510, 0.0855075048, 0.0412174444, 0.0204249666, 0.0101897592,
                              0.0050920467};
constexpr int kLevels = 4;       // brightness
constexpr int kLevelsColor = 7;  // color at night (rule 5c): hole spacing up to 64, blotches up to about 128 px

// Work buffers: without zeros on creation (they are fully written before reading) and with all pages mapped at once
// (MAP_POPULATE). Otherwise the kernel maps each page individually on first access, and many
// threads obstruct each other in the process (Pixel, 12 MP: 7 threads slower than one).
template <class T>
struct Populated {
    using value_type = T;
    Populated() = default;
    template <class U>
    Populated(const Populated<U>&) noexcept {}
    T* allocate(size_t n) {
        const size_t bytes = std::max<size_t>(n * sizeof(T), 1);
        void* p = mmap(nullptr, bytes, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_POPULATE, -1, 0);
        if (p == MAP_FAILED) throw std::bad_alloc();
        return static_cast<T*>(p);
    }
    void deallocate(T* p, size_t n) noexcept { munmap(p, std::max<size_t>(n * sizeof(T), 1)); }
    template <class U>
    void construct(U* p) noexcept { ::new (static_cast<void*>(p)) U; }
    template <class U, class... A>
    void construct(U* p, A&&... a) { ::new (static_cast<void*>(p)) U(std::forward<A>(a)...); }
    template <class U>
    bool operator==(const Populated<U>&) const noexcept { return true; }
};
using Plane = std::vector<float, Populated<float>>;
constexpr double kStrength[3] = {1.0, 2.0, 2.0};       // Y, C1, C2
constexpr double kStrengthNight[3] = {1.0, 8.0, 8.0};  // at low SNR (rule 5c): only the color stronger
constexpr double kSnrNight[2] = {2.0, 8.0};            // median SNR at which the night weight becomes 1 or 0
constexpr size_t kMedianSamples = 262144;  // minimum number of values in the sample; below that q = 1, like MEDIAN_SAMPLES in the lab
constexpr double kNoiseCap = 1.0;  // upper limit of the noise measure from the median (spread after stabilization)
constexpr double kNoiseCapNight = 6.0;  // the same for the color at night weight 1 (rule 5c), crossfaded
constexpr float kEdge = 2.0f;  // edge measure of the brightness (rule 5a) at which the color gets only half the extra threshold

// Block size (elements per section) for parallel_elements
constexpr size_t kElementBlock = 1 << 16;

// Mirroring without edge duplication like numpy.pad(mode="reflect"), also over several periods
inline int reflect(int i, int n) {
    if (n == 1) return 0;
    const int period = 2 * (n - 1);
    i = std::abs(i) % period;
    return i >= n ? period - i : i;
}

// B3 kernel with hole spacing step: first vertical (src → dst), then horizontal in dst. post(y, row) runs afterwards
// on every finished row of dst (merged passes: one trip through memory instead of two).
template <class Post>
void smooth(const Plane& src, Plane& dst, int w, int h, int step, Post post) {
    const int pad = 2 * step;
    std::vector<int> edge(static_cast<size_t>(2 * pad));  // only the edges; inside reflect(x) = x
    for (int i = 0; i < pad; ++i) {
        edge[size_t(i)] = reflect(i - pad, w);
        edge[size_t(pad + i)] = reflect(w + i, w);
    }
    parallel_rows(h, [&](int y0, int y1) {
        std::vector<float> padded(static_cast<size_t>(w + 2 * pad));
        float* row = padded.data() + pad;
        for (int y = y0; y < y1; ++y) {
            const float* r[5];
            for (int k = 0; k < 5; ++k) r[k] = &src[size_t(reflect(y + (k - 2) * step, h)) * w];
            for (int x = 0; x < w; ++x)
                row[x] = kKernel[0] * r[0][x] + kKernel[1] * r[1][x] + kKernel[2] * r[2][x] + kKernel[3] * r[3][x] +
                         kKernel[4] * r[4][x];
            for (int i = 0; i < pad; ++i) {
                padded[size_t(i)] = row[edge[size_t(i)]];
                padded[size_t(pad + w + i)] = row[edge[size_t(pad + i)]];
            }
            float* out = &dst[size_t(y) * w];
            const float* p = padded.data();
            for (int x = 0; x < w; ++x)
                out[x] = float(kKernel[0] * p[x] + kKernel[1] * p[x + step] + kKernel[2] * p[x + 2 * step] +
                               kKernel[3] * p[x + 3 * step] + kKernel[4] * p[x + 4 * step]);
            post(y, out);
        }
    });
}

void smooth(const Plane& src, Plane& dst, int w, int h, int step) {
    smooth(src, dst, w, h, step, [](int, float*) {});
}

// Step q of the sample (every q-th row and column), like sample_step in the lab:
// large enough that at least kMedianSamples values remain, 1 for small images.
int sample_step(int w, int h) {
    const size_t n = size_t(w) * size_t(h);
    int q = 1;
    while (size_t(q + 1) * size_t(q + 1) * kMedianSamples <= n) ++q;
    return q;
}

// Median of the values value(j) over every q-th row and column (j = index in the image), like numpy.median on [::q, ::q];
// for an even count the mean of the two middle values (nth_element).
template <class Value>
double sampled_median(int w, int h, int q, Value value) {
    const size_t wq = size_t(w + q - 1) / size_t(q), n = wq * (size_t(h + q - 1) / size_t(q)), mid = n / 2;
    auto at = [&](size_t i) { return value(size_t(q) * (i / wq) * size_t(w) + size_t(q) * (i % wq)); };
    std::vector<float> v(n);
    parallel_elements(n, kElementBlock, [&](size_t a, size_t b) { for (size_t i = a; i < b; ++i) v[i] = at(i); });
    std::nth_element(v.begin(), v.begin() + std::ptrdiff_t(mid), v.end());
    const float hi = v[mid];
    const float lo = n % 2 ? hi : *std::max_element(v.begin(), v.begin() + std::ptrdiff_t(mid));
    return n % 2 ? double(hi) : 0.5 * (double(lo) + double(hi));
}

// MAD(d₁) / 0.6745 / σ₁ with d₁ = plane − smoothed (level 1 already smoothed)
double mad_sigma1_of(const Plane& plane, const Plane& smoothed, int w, int h) {
    const double med = sampled_median(w, h, sample_step(w, h),
                                      [&](size_t j) { return std::fabs(plane[j] - smoothed[j]); });
    return med / 0.6745 / kSigma[0];
}

// Median of |prev − next| over the sample with step q (lab: d[::q, ::q])
double median_abs_diff(const Plane& prev, const Plane& next, int w, int h, int q) {
    return sampled_median(w, h, q, [&](size_t j) { return std::fabs(prev[j] - next[j]); });
}

double mad_sigma1(const Plane& plane, Plane& next, int w, int h) {
    smooth(plane, next, w, h, 1);
    return mad_sigma1_of(plane, next, w, h);
}

// Soft threshold of the detail layer d = prev − next, accumulated into acc
// float instead of double: vectorizable (NEON 4-way); deviation from the lab stays within rounding
inline float shrink_add(float acc, float prev, float next, float t) {
    const float d = prev - next;
    const float m = std::max(std::fabs(d) - t, 0.0f);
    return acc + (d < 0 ? -m : m);
}

// Time since t in ms, t set to now
double lap_ms(std::chrono::steady_clock::time_point& t) {
    const auto now = std::chrono::steady_clock::now();
    const double ms = std::chrono::duration<double, std::milli>(now - t).count();
    t = now;
    return ms;
}

// One step a = 2^j of the edge measure of row y: e[x·3] = max(e[x·3], |Y(x + a) − Y(x − a)|, |Y(y + a) − Y(y − a)|),
// Y = rgb[·3] mirrored at the edges like numpy.pad "reflect"
void edge_step(const std::vector<float>& rgb, int w, int h, int y, int j, float* e) {
    const int st = 1 << j;
    const float* row = &rgb[size_t(y) * w * 3];
    const float* up = &rgb[size_t(reflect(y - st, h)) * w * 3];
    const float* dn = &rgb[size_t(reflect(y + st, h)) * w * 3];
    auto step = [&](int x, int xl, int xr) {
        const float gx = std::fabs(row[size_t(xr) * 3] - row[size_t(xl) * 3]);
        const float gy = std::fabs(dn[size_t(x) * 3] - up[size_t(x) * 3]);
        float& v = e[size_t(x) * 3];
        v = std::max(v, std::max(gx, gy));
    };
    const int lo = std::min(st, w), hi = std::max(lo, w - st);  // inside [lo, hi) without mirroring
    for (int x = 0; x < lo; ++x) step(x, reflect(x - st, w), reflect(x + st, w));
    for (int x = lo; x < hi; ++x) step(x, x - st, x + st);
    for (int x = hi; x < w; ++x) step(x, reflect(x - st, w), reflect(x + st, w));
}

// Denoise one plane (result back into rgb[·3 + c]); prev holds the plane, next and acc are work buffers.
// Color (c > 0), rule 5a: the color noise after demosaicing is coarse-grained (correlated over 2 … 8 px), the
// thresholds of the model (white noise) are too small for that on the coarse levels. Therefore from level 1 on the
// larger threshold from the median of the detail layer itself applies, the noise measure is limited to kNoiseCap = 1 (after
// stabilization the noise has a spread of 1, the rest is image content). An edge measure from the already
// denoised brightness (rgb[·3], channel 0 is done) takes it back to that of the model at edges, so the
// color is not pulled across edges (dark branches in front of a bright sky would otherwise turn cyan).
void denoise_plane(Plane& prev, Plane& next, Plane& acc, int w, int h, double k,
                   std::vector<float>& rgb, int c, double night) {
    DenoiseTimings& tm_all = last_denoise_timings();
    auto tp = std::chrono::steady_clock::now();
    smooth(prev, next, w, h, 1);  // level 0, also for the noise measure
    tm_all.smooth += lap_ms(tp);
    const double s = std::min(1.0, mad_sigma1_of(prev, next, w, h));
    // at least every second row and column as before, for large images the coarser sample
    const int q = std::max(2, sample_step(w, h));
    tm_all.measure += lap_ms(tp);
    const float t0 = float(k * kSigma[0] * s);
    parallel_elements(prev.size(), kElementBlock, [&](size_t a, size_t b) {
        for (size_t i = a; i < b; ++i) acc[i] = shrink_add(0.0f, prev[i], next[i], t0);
    });
    tm_all.threshold += lap_ms(tp);
    prev.swap(next);
    const int levels = c > 0 && night > 0.0 ? kLevelsColor : kLevels;  // by day (night weight 0) as before
    for (int lev = 1; lev < levels; ++lev) {
        const float t = float(k * kSigma[lev] * s);
        const bool last = lev == levels - 1;
        if (c > 0) {
            // Smooth the whole level first: the extra threshold needs the median of its detail layer
            tp = std::chrono::steady_clock::now();
            smooth(prev, next, w, h, 1 << lev);
            tm_all.smooth += lap_ms(tp);
            const double cap = kNoiseCap + (kNoiseCapNight - kNoiseCap) * night;
            const float tm = std::max(t, float(k * std::min(median_abs_diff(prev, next, w, h, q) / 0.6745, cap)));
            tm_all.measure += lap_ms(tp);
            // Levels 4 to 6 only at night (rule 5c, color only): threshold times night weight, by day 0 (detail is preserved)
            const float scale = lev >= kLevels ? float(night) : 1.0f;
            const float t_lev = t * scale;
            const float extra = (tm - t) * scale;
            const float inv_edge = 1.0f / kEdge;
            parallel_rows(h, [&](int y0, int y1) {
                for (int y = y0; y < y1; ++y) {
                    const size_t o = size_t(y) * w;
                    const float* pv = &prev[o];
                    const float* nx = &next[o];
                    float* a = &acc[o];
                    // Edge measure e: largest difference |Y(p + a) − Y(p − a)| horizontally and vertically, a = 1, 2, … 2^lev
                    // (lab: _edge), Y = rgb[·3] mirrored at the edges (numpy.pad "reflect"). Kept from the level before
                    // and only extended by a = 2^lev (same maxima in the same order). It lives in channel c of rgb:
                    // that one was copied to prev and is written only on the last level, row by row after its use here.
                    float* e = &rgb[o * 3 + size_t(c)];
                    if (lev == 1) {
                        for (int x = 0; x < w; ++x) e[size_t(x) * 3] = 0.0f;
                        edge_step(rgb, w, h, y, 0, e);
                    }
                    edge_step(rgb, w, h, y, lev, e);
                    // Threshold t + (t' − t) / (1 + (e / kEdge)²): in flat areas the new one, at edges that of the model
                    for (int x = 0; x < w; ++x) {
                        const float r = e[size_t(x) * 3] * inv_edge;
                        a[x] = shrink_add(a[x], pv[x], nx[x], t_lev + extra / (1.0f + r * r));
                    }
                    if (last)
                        for (int x = 0; x < w; ++x) rgb[(o + x) * 3 + c] = nx[x] + a[x];
                }
            });
            tm_all.threshold += lap_ms(tp);
            prev.swap(next);
            continue;
        }
        // Threshold directly after smoothing each row; on the last level also the sum into the image
        tp = std::chrono::steady_clock::now();
        smooth(prev, next, w, h, 1 << lev, [&](int y, float* out) {
            const size_t o = size_t(y) * w;
            const float* pv = &prev[o];
            float* a = &acc[o];
            for (int x = 0; x < w; ++x) a[x] = shrink_add(a[x], pv[x], out[x], t);
            if (last)
                for (int x = 0; x < w; ++x) rgb[(o + x) * 3 + c] = out[x] + a[x];
        });
        tm_all.fused += lap_ms(tp);
        prev.swap(next);
    }
}

// Rule 5c (lab: night_weight): night weight 0 … 1 from the median of m = (R + G + B)/3 and the noise model for
// green: SNR = m / √(S·m + O). Smoothstep in log SNR between kSnrNight[1] (weight 0) and kSnrNight[0] (weight 1)
double night_weight(const std::vector<float>& rgb, int w, int h, const NoiseModel& m) {
    const double med = sampled_median(w, h, sample_step(w, h), [&](size_t i) {
        return std::max((rgb[i * 3] + rgb[i * 3 + 1] + rgb[i * 3 + 2]) / 3.0f, 0.0f);
    });
    const double snr = med / std::sqrt(std::max(m.s[1] * med + m.o[1], 1e-30));
    const double u = std::clamp((std::log(kSnrNight[1]) - std::log(std::max(snr, 1e-12))) /
                                    (std::log(kSnrNight[1]) - std::log(kSnrNight[0])), 0.0, 1.0);
    return u * u * (3.0 - 2.0 * u);
}

}  // namespace

std::optional<NoiseModel> noise_model(const std::map<int, std::vector<double>>& tags, const int pattern[2][2]) {
    auto it = tags.find(51041);
    if (it == tags.end() || it->second.size() < 2) return std::nullopt;
    const auto& v = it->second;
    // Broken or foreign profiles (NaN, negative, huge) would give a division by zero and a NaN image: then no profile
    for (double x : v)
        if (!std::isfinite(x) || x < 0.0 || x > kMaxNoise) return std::nullopt;
    const size_t pairs = v.size() / 2;
    NoiseModel m;
    if (pairs == 1) {
        for (int c = 0; c < 3; ++c) m.s[c] = v[0], m.o[c] = v[1];
    } else if (pairs == 4) {  // per Bayer position in the order of the pattern
        for (int c = 0; c < 3; ++c) {
            double s = 0, o = 0;
            int n = 0;
            for (int i = 0; i < 4; ++i)
                if (pattern[i / 2][i % 2] == c) s += v[2 * i], o += v[2 * i + 1], ++n;
            if (n == 0) return std::nullopt;  // color is missing in the pattern
            m.s[c] = s / n;
            m.o[c] = o / n;
        }
    } else if (pairs >= 3) {
        for (int c = 0; c < 3; ++c) m.s[c] = v[2 * c], m.o[c] = v[2 * c + 1];
    } else {
        return std::nullopt;
    }
    // Variance (almost) 0 without S: division by zero, or x / √O overflows float
    for (int c = 0; c < 3; ++c)
        if (m.s[c] == 0.0 && m.o[c] < kMinOffset) return std::nullopt;
    return m;
}

void denoise(std::vector<float>& rgb, int w, int h, const std::optional<NoiseModel>& given,
             const std::array<double, 3>* neutral) {
    DenoiseTimings& tm = last_denoise_timings();
    tm = DenoiseTimings{};
    auto tp = std::chrono::steady_clock::now();
    const size_t n = size_t(w) * h;
    // Above the budget the OS would end the app (mmap with overcommit succeeds); reported like any other lack of memory
    if (!denoise_fits(w, h)) throw std::bad_alloc();
    Plane prev(n), next(n), acc(n);
    NoiseModel m;
    if (given) {
        m = *given;
    } else {  // Gauss with O from the image (lab: _mad_sigma1 of the channel)
        for (int c = 0; c < 3; ++c) {
            parallel_elements(n, kElementBlock,
                              [&](size_t a, size_t b) { for (size_t i = a; i < b; ++i) prev[i] = rgb[i * 3 + c]; });
            const double sg = std::max(mad_sigma1(prev, next, w, h), 1e-12);
            m.s[c] = 0.0;
            m.o[c] = sg * sg;
        }
    }
    const double night = night_weight(rgb, w, h, m);
    // Rule 5d (lab: balanced_model): opponent colors on x / n with a common noise model for all colors
    std::array<double, 3> nb{1.0, 1.0, 1.0};
    if (neutral) {
        nb = *neutral;
        double s = 0.0, o = 0.0;
        for (int c = 0; c < 3; ++c) s += m.s[c] / nb[c], o += m.o[c] / (nb[c] * nb[c]);
        for (int c = 0; c < 3; ++c) m.s[c] = s / 3.0, m.o[c] = o / 3.0;
    }
    for (int c = 0; c < 3; ++c)
        if (m.s[c] == 0.0) m.o[c] = std::max(m.o[c], kMinOffset);
    const double sq2 = std::sqrt(2.0), sq3 = std::sqrt(3.0), sq6 = std::sqrt(6.0);
    tm.setup = lap_ms(tp);
    // Stabilize and into opponent colors, in the image buffer
    parallel_rows(h, [&](int y0, int y1) {
        for (size_t i = size_t(y0) * w; i < size_t(y1) * w; ++i) {
            double z[3];
            for (int c = 0; c < 3; ++c) {
                const double x = rgb[i * 3 + c] / nb[c], s = m.s[c], o = m.o[c];
                z[c] = s > 0 ? 2.0 / s * std::sqrt(std::max(s * x + 0.375 * s * s + o, 0.0)) : x / std::sqrt(o);
            }
            rgb[i * 3 + 0] = float((z[0] + z[1] + z[2]) / sq3);
            rgb[i * 3 + 1] = float((z[0] - z[2]) / sq2);
            rgb[i * 3 + 2] = float((z[0] - 2.0 * z[1] + z[2]) / sq6);
        }
    });
    tm.forward = lap_ms(tp);
    for (int c = 0; c < 3; ++c) {
        parallel_elements(n, kElementBlock,
                          [&](size_t a, size_t b) { for (size_t i = a; i < b; ++i) prev[i] = rgb[i * 3 + c]; });
        denoise_plane(prev, next, acc, w, h, kStrength[c] + (kStrengthNight[c] - kStrength[c]) * night, rgb, c, night);
        tm.plane[c] = lap_ms(tp);
    }
    // Back: inverse opponent colors and stabilization
    parallel_rows(h, [&](int y0, int y1) {
        for (size_t i = size_t(y0) * w; i < size_t(y1) * w; ++i) {
            const double y = rgb[i * 3], c1 = rgb[i * 3 + 1], c2 = rgb[i * 3 + 2];
            const double z[3] = {y / sq3 + c1 / sq2 + c2 / sq6, y / sq3 - 2.0 * c2 / sq6, y / sq3 - c1 / sq2 + c2 / sq6};
            for (int c = 0; c < 3; ++c) {
                const double s = m.s[c], o = m.o[c];
                double x;
                if (s > 0) {
                    const double a = s * std::max(z[c], 0.0) / 2.0;
                    // Asymptotically unbiased inverse (Anscombe 1948, lab denoise.py): 1/8 instead of 3/8; the
                    // algebraic inverse of a smoothed z is too dark by about S/4 (docs/49 RAW-05)
                    x = (a * a - 0.125 * s * s - o) / s;
                } else {
                    x = z[c] * std::sqrt(o);
                }
                rgb[i * 3 + c] = float(std::max(x, 0.0) * nb[c]);
            }
        }
    });
    tm.inverse = lap_ms(tp);
}

DenoiseTimings& last_denoise_timings() {
    thread_local DenoiseTimings t;
    return t;
}

double median_sampled(int w, int h, const std::function<float(size_t)>& value) {
    return sampled_median(w, h, sample_step(w, h), value);
}

}  // namespace nlg::develop
