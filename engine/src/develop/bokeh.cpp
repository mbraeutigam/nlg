#include "develop/bokeh.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <functional>
#include <limits>
#include <android/log.h>

#include "develop/bokeh_gpu.h"
#include "develop/output.h"
#include "util/parallel.h"
#include "util/json.h"

namespace nlg::develop {
namespace {

constexpr int kSupersample = 4;   // subsampling per kernel pixel (smooth edges of the shape)
constexpr size_t kBokehCpuFallbackMaxPx = 24'000'000;  // above this the CPU path is not tried after a GPU allocation failure
constexpr float kPi = 3.14159265358979f;
constexpr float kCoreSigma = 0.25f;           // width of the bright core (core_amount) in pupil radii, as in the lab
constexpr float kGoldenAngle = 2.39996323f;   // angle between two points of the sunflower arrangement (rad)

struct Plane {
    int w = 0, h = 0;
    std::vector<float> v;
    Plane() = default;
    Plane(int w_, int h_, float fill = 0.0f) : w(w_), h(h_), v(size_t(w_) * h_, fill) {}
    float& at(int x, int y) { return v[size_t(y) * w + x]; }
    float at(int x, int y) const { return v[size_t(y) * w + x]; }
};

float half_to_float(uint16_t h) {
    const uint32_t e = (h >> 10) & 0x1F, m = h & 0x3FF;
    if (e == 0) return 0.0f;  // like DepthMap.fromHalf: subnormal as 0
    const uint32_t bits = (uint32_t(h & 0x8000) << 16) | ((e - 15 + 127) << 23) | (m << 13);
    float f;
    std::memcpy(&f, &bits, sizeof(f));
    return f;
}

// Angle t in the sector around the nearest axis: −sector/2 … sector/2 (like numpy.mod in the lab)
float sector_angle(float phi, float sector) {
    float t = std::fmod(phi + sector / 2, sector);
    if (t < 0) t += sector;
    return t - sector / 2;
}

// Pupil in the unit circle: circle or polygon with n blades, rounding 0 (angular) … 1 (circle). curvature < 0: the
// edges are curved inward (concavely ground blades), the corners stay; a star results.
// skew > 0: sawtooth; the radius of each edge falls linearly over its sector by the share skew (circular saw blade).
bool inside_aperture(float x, float y, int blades, float roundness, float rotation, float curvature, float skew) {
    const float r = std::hypot(x, y);
    if (blades < 3 || (roundness >= 1.0f && curvature >= 0.0f && skew <= 0.0f)) return r <= 1.0f;
    const float sector = 2.0f * kPi / float(blades);
    const float t = sector_angle(std::atan2(y, x) - rotation, sector);
    const float poly = std::cos(sector / 2) / std::cos(t);
    float limit = roundness + (1.0f - roundness) * poly;
    if (curvature < 0.0f) {
        const float c = std::cos(kPi * t / sector);
        limit += curvature * std::cos(sector / 2) * c * c;
    }
    if (skew > 0.0f) limit *= 1.0f - skew * (0.5f - t / sector);
    return r <= limit;
}

// Sieve aperture: radius of the holes, radius of their ring and radius of the central opening (like lab sieve_geometry).
// The holes fill 60% of the ring circumference and touch the pupil edge; share is the light share of the ring.
void sieve_geometry(int holes, float share, float& rh, float& ring, float& rc) {
    holes = std::max(3, holes);
    share = std::clamp(share, 0.05f, 0.95f);
    rh = 0.6f * kPi / (float(holes) + 0.6f * kPi);
    ring = 1.0f - rh;
    rc = std::min(std::sqrt(float(holes) * rh * rh * (1.0f - share) / share), ring - 1.5f * rh);
}

// Fixed pupil mask (BokehMask in bokeh.h, like lab pupil_mask); u, w: position in the pupil (−1 … 1)
bool inside_mask(float u, float w, const BokehOptions& o, int channel) {
    const float ang = o.mask_angle_deg * kPi / 180.0f, ca = std::cos(ang), sa = std::sin(ang);
    const float p = u * ca + w * sa, q = -u * sa + w * ca, r = std::hypot(u, w), a = o.mask_a, b = o.mask_b, c = o.mask_c;
    switch (o.mask) {
        case BokehMask::Disc: return true;
        case BokehMask::Annulus: return r >= a;
        case BokehMask::Sieve: {
            const int n = std::max(3, int(a));
            float rh, ring, rc;
            sieve_geometry(n, b, rh, ring, rc);
            if (r <= rc) return true;
            const float t = sector_angle(std::atan2(q, p), 2.0f * kPi / float(n));
            return r * r + ring * ring - 2.0f * r * ring * std::cos(t) <= rh * rh;
        }
        case BokehMask::Twin: return (p - b) * (p - b) + q * q <= a * a || (p + b) * (p + b) + q * q <= a * a;
        case BokehMask::Slit: return std::fabs(q) <= a;
        case BokehMask::Crescent: return (p - a) * (p - a) + q * q > b * b;
        case BokehMask::Chroma: return channel == 0 ? p < 0.0f : p >= 0.0f;
        case BokehMask::Mesh: {
            const float n = std::max(1.0f, a), cp = (p + 1.0f) * n / 2.0f, cq = (q + 1.0f) * n / 2.0f;
            const float open_half = (1.0f - b) / 2.0f;
            return std::fabs(cp - std::floor(cp) - 0.5f) <= open_half && std::fabs(cq - std::floor(cq) - 0.5f) <= open_half;
        }
        case BokehMask::Spider: {
            if (r < a) return false;
            const int n = int(b);
            if (n < 1) return true;
            const float t = sector_angle(std::atan2(q, p), 2.0f * kPi / float(n));
            return !(std::cos(t) > 0.0f && r * std::fabs(std::sin(t)) <= c / 2.0f);
        }
        case BokehMask::Trichroma: {
            const float th = 2.0f * kPi * float(channel) / 3.0f - kPi / 2.0f;
            const float dx = p - b * std::cos(th), dy = q - b * std::sin(th);
            return dx * dx + dy * dy <= a * a;
        }
        case BokehMask::ChromaRings:
            if (channel == 0) return r >= b - c;
            if (channel == 1) return r >= a - c && r <= b + c;
            return r <= a + c;
        case BokehMask::Spiral: {
            const float x = a * r - float(std::max(1, int(c))) * std::atan2(q, p) / (2.0f * kPi);
            return x - std::floor(x) < b;
        }
        case BokehMask::Checker: {
            const float n = std::max(1.0f, a);
            const float cell = std::floor((p + 1.0f) * n / 2.0f) + std::floor((q + 1.0f) * n / 2.0f);
            return std::fmod(std::fabs(cell), 2.0f) == 0.0f;
        }
        case BokehMask::Rings: {
            const float x = a * r + c;
            return x - std::floor(x) < b;
        }
        case BokehMask::Spokes: {
            const float t = sector_angle(std::atan2(q, p), kPi / float(std::max(1, int(b))));
            return r * std::fabs(std::sin(t)) <= a;
        }
        case BokehMask::Phyllo: {
            const int n = std::clamp(int(a), 3, 64);
            for (int k = 0; k < n; ++k) {
                const float rk = std::sqrt((float(k) + 0.5f) / float(n)) * (1.0f - b), th = float(k) * kGoldenAngle;
                const float dx = p - rk * std::cos(th), dy = q - rk * std::sin(th);
                if (dx * dx + dy * dy <= b * b) return true;
            }
            return false;
        }
        case BokehMask::Stripes: {
            const float x = (q + c * std::sin(2.0f * kPi * p)) * a / 2.0f + b / 2.0f;
            return x - std::floor(x) < b;
        }
        case BokehMask::Carpet: {
            const float half = std::max(b, 1e-3f);
            float x = (p / half + 1.0f) / 2.0f, y = (q / half + 1.0f) / 2.0f;
            if (x < 0.0f || x >= 1.0f || y < 0.0f || y >= 1.0f) return false;
            for (int level = std::clamp(int(a), 1, 4); level > 0; --level) {
                const float ix = std::floor(x * 3.0f), iy = std::floor(y * 3.0f);
                if (ix == 1.0f && iy == 1.0f) return true;
                x = x * 3.0f - ix;
                y = y * 3.0f - iy;
            }
            return false;
        }
    }
    return true;
}

// Convolve color and coverage in one pass (convolution "same" with zero border like scipy.signal.fftconvolve(mode="same"):
// out(y, x) = Σ K(i, j) · in(y + h − i, x + h − j)); one row at a time per kernel value, so the compiler vectorizes
void convolve2(Plane& a, Plane& b, const std::vector<float>& k, int size) {
    Plane oa(a.w, a.h), ob(b.w, b.h);
    const int half = size / 2, w = a.w;
    parallel_rows(a.h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            float* da = &oa.v[size_t(y) * w];
            float* db = &ob.v[size_t(y) * w];
            for (int i = 0; i < size; ++i) {
                const int sy = y + half - i;
                if (sy < 0 || sy >= a.h) continue;
                const float* ra = &a.v[size_t(sy) * w];
                const float* rb = &b.v[size_t(sy) * w];
                for (int j = 0; j < size; ++j) {
                    const float kv = k[size_t(i) * size + j];
                    if (kv == 0.0f) continue;
                    const int shift = half - j;  // sx = x + shift
                    const int x0 = std::max(0, -shift), x1 = std::min(w, w - shift);
                    for (int x = x0; x < x1; ++x) {
                        da[x] += kv * ra[x + shift];
                        db[x] += kv * rb[x + shift];
                    }
                }
            }
        }
    }, 8);
    a = std::move(oa);
    b = std::move(ob);
}

// Gauss like scipy.ndimage.gaussian_filter (truncate 4, border "nearest"), separated by axes; computes only the
// rectangle [x0, x1) × [y0, y1) (the rest stays 0), reading the surroundings from the whole image for that
Plane gaussian(const Plane& in, float sigma, int x0, int y0, int x1, int y1) {
    const int r = int(4.0f * sigma + 0.5f);
    std::vector<float> wt(size_t(2 * r + 1));
    float sum = 0.0f;
    for (int i = -r; i <= r; ++i) sum += (wt[size_t(i + r)] = std::exp(-0.5f * float(i * i) / (sigma * sigma)));
    for (float& x : wt) x /= sum;
    const int rw = x1 - x0;
    const int ty0 = std::max(0, y0 - r), ty1 = std::min(in.h, y1 + r);
    Plane tmp(rw, ty1 - ty0), out(in.w, in.h);
    parallel_rows(ty1 - ty0, [&](int r0, int r1) {
        std::vector<float> pad(size_t(rw + 2 * r));
        for (int t = r0; t < r1; ++t) {
            const float* row = &in.v[size_t(t + ty0) * in.w];
            for (int x = 0; x < rw + 2 * r; ++x) pad[size_t(x)] = row[std::clamp(x0 + x - r, 0, in.w - 1)];
            float* d = &tmp.v[size_t(t) * rw];
            for (int i = 0; i <= 2 * r; ++i) {
                const float kv = wt[size_t(i)];
                const float* src = &pad[size_t(i)];
                for (int x = 0; x < rw; ++x) d[x] += kv * src[x];
            }
        }
    });
    parallel_rows(y1 - y0, [&](int r0, int r1) {
        for (int t = r0; t < r1; ++t) {
            const int y = t + y0;
            float* d = &out.v[size_t(y) * in.w + x0];
            for (int i = -r; i <= r; ++i) {
                const float kv = wt[size_t(i + r)];
                const float* src = &tmp.v[size_t(std::clamp(y + i, 0, in.h - 1) - ty0) * rw];
                for (int x = 0; x < rw; ++x) d[x] += kv * src[x];
            }
        }
    });
    return out;
}

// Euclidean distance to the nearest pixel with seed = true (Felzenszwalb and Huttenlocher 2012, exact): lower
// envelope of the parabolas f(p) + (q − p)², first per column, then per row
void edt_1d(const double* f, int n, double* d, std::vector<int>& v, std::vector<double>& z) {
    const double inf = std::numeric_limits<double>::infinity();
    int k = 0;
    v[0] = 0;
    z[0] = -inf;
    z[1] = inf;
    auto meet = [&](int q, int p) { return ((f[q] + double(q) * q) - (f[p] + double(p) * p)) / (2.0 * (q - p)); };
    for (int q = 1; q < n; ++q) {
        double s = meet(q, v[size_t(k)]);
        while (k > 0 && s <= z[size_t(k)]) {
            --k;
            s = meet(q, v[size_t(k)]);
        }
        ++k;
        v[size_t(k)] = q;
        z[size_t(k)] = s;
        z[size_t(k) + 1] = inf;
    }
    k = 0;
    for (int q = 0; q < n; ++q) {
        while (z[size_t(k) + 1] < double(q)) ++k;
        const int p = v[size_t(k)];
        d[q] = double(q - p) * double(q - p) + f[p];
    }
}

Plane distance_to(const std::vector<uint8_t>& seed, int w, int h) {
    const double far = 1e20;  // no seed point: very far (accurate enough in double)
    std::vector<double> g(size_t(w) * h);
    for (size_t i = 0; i < g.size(); ++i) g[i] = seed[i] ? 0.0 : far;
    parallel_rows(w, [&](int x0, int x1) {  // columns
        std::vector<double> f(static_cast<size_t>(h)), d(static_cast<size_t>(h)), z(static_cast<size_t>(h) + 1);
        std::vector<int> v(static_cast<size_t>(h));
        for (int x = x0; x < x1; ++x) {
            for (int y = 0; y < h; ++y) f[size_t(y)] = g[size_t(y) * w + x];
            edt_1d(f.data(), h, d.data(), v, z);
            for (int y = 0; y < h; ++y) g[size_t(y) * w + x] = d[size_t(y)];
        }
    });
    Plane out(w, h);
    parallel_rows(h, [&](int y0, int y1) {  // rows
        std::vector<double> d(static_cast<size_t>(w)), z(static_cast<size_t>(w) + 1);
        std::vector<int> v(static_cast<size_t>(w));
        for (int y = y0; y < y1; ++y) {
            edt_1d(&g[size_t(y) * w], w, d.data(), v, z);
            for (int x = 0; x < w; ++x) out.at(x, y) = float(std::sqrt(d[size_t(x)]));
        }
    });
    return out;
}

// Supplement the occluded background under pixels that lie further in front, in the edge strip of the width of the blur
// circle (docs/03 §4.1, point 2); otherwise the background would turn dark at the edge of a subject. Three color
// channels with shared coverage (like lab extend_behind_joint).
void extend_behind(Plane (&colour)[3], Plane& alpha, const std::vector<uint8_t>& nearer, float radius) {
    if (radius < 0.5f || std::none_of(nearer.begin(), nearer.end(), [](uint8_t n) { return n != 0; })) return;
    const int w = alpha.w, h = alpha.h;
    std::vector<uint8_t> present(alpha.v.size());
    std::atomic<bool> any{false};
    parallel_rows(h, [&](int y0, int y1) {
        bool a = false;
        for (size_t i = size_t(y0) * w; i < size_t(y1) * w; ++i) a |= (present[i] = alpha.v[i] > 0.5f) != 0;
        if (a) any = true;
    });
    if (!any) return;
    const Plane dist = distance_to(present, w, h);
    std::vector<uint8_t> region(present.size());
    std::vector<int> rx0(static_cast<size_t>(h)), rx1(static_cast<size_t>(h));
    parallel_rows(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            int a = w, b = -1;
            for (int x = 0; x < w; ++x) {
                const size_t i = size_t(y) * w + x;
                if ((region[i] = nearer[i] && !present[i] && dist.v[i] <= radius + 1.0f) != 0) {
                    a = std::min(a, x);
                    b = x;
                }
            }
            rx0[size_t(y)] = a;
            rx1[size_t(y)] = b;
        }
    });
    int bx0 = w, by0 = h, bx1 = -1, by1 = -1;
    for (int y = 0; y < h; ++y)
        if (rx1[size_t(y)] >= 0) {
            bx0 = std::min(bx0, rx0[size_t(y)]);
            bx1 = std::max(bx1, rx1[size_t(y)]);
            by0 = std::min(by0, y);
            by1 = y;
        }
    if (bx1 < 0) return;
    const float sigma = std::max(1.0f, radius / 2.0f);
    // The Gauss is needed only in the rectangle around the pixels to supplement
    const Plane den = gaussian(alpha, sigma, bx0, by0, bx1 + 1, by1 + 1);
    for (Plane& c : colour) {
        const Plane num = gaussian(c, sigma, bx0, by0, bx1 + 1, by1 + 1);
        parallel_rows(by1 + 1 - by0, [&](int r0, int r1) {
            for (int y = r0 + by0; y < r1 + by0; ++y)
                for (int x = bx0; x <= bx1; ++x) {
                    const size_t i = size_t(y) * w + x;
                    if (region[i]) c.v[i] = num.v[i] / std::max(den.v[i], 1e-6f);
                }
        });
    }
    for (size_t i = 0; i < region.size(); ++i)
        if (region[i]) alpha.v[i] = 1.0f;
}

// Rectangle around the pixels with value > 0 (x0, y0, x1, y1 inclusive); x1 < 0 if there is none
void content_box(int w, int h, const std::function<bool(size_t)>& on, int& bx0, int& by0, int& bx1, int& by1) {
    std::vector<int> rx0(static_cast<size_t>(h)), rx1(static_cast<size_t>(h));
    parallel_rows(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            int p = w, q = -1;
            for (int x = 0; x < w; ++x)
                if (on(size_t(y) * w + x)) {
                    p = std::min(p, x);
                    q = x;
                }
            rx0[size_t(y)] = p;
            rx1[size_t(y)] = q;
        }
    });
    bx0 = w, by0 = h, bx1 = -1, by1 = -1;
    for (int y = 0; y < h; ++y)
        if (rx1[size_t(y)] >= 0) {
            bx0 = std::min(bx0, rx0[size_t(y)]);
            bx1 = std::max(bx1, rx1[size_t(y)]);
            by0 = std::min(by0, y);
            by1 = y;
        }
}

// One layer in the grid (reduced for a large blur circle) for three channels: supplement once, convolve per channel
// (channels with radius below 0.5 stay unconvolved; the caller takes full resolution for them). Computation is done
// only in the rectangle around the content including margin for supplement and kernel; outside, the layer is empty and
// stays so. Result: out_c[ch], out_a[ch] in the grid of the layer.
void layer(Plane (&c)[3], Plane& a, const std::vector<uint8_t>& n, const float (&signed_rs)[3], const BokehOptions& o,
           Plane (&out_c)[3], Plane (&out_a)[3]) {
    const float rs = std::max({std::fabs(signed_rs[0]), std::fabs(signed_rs[1]), std::fabs(signed_rs[2])});
    int bx0, by0, bx1, by1;
    content_box(a.w, a.h, [&](size_t i) { return a.v[i] > 0.0f; }, bx0, by0, bx1, by1);
    for (int ch = 0; ch < 3; ++ch) {
        out_c[ch] = Plane(a.w, a.h);
        out_a[ch] = Plane(a.w, a.h);
    }
    if (bx1 < 0) return;
    const int khalf = int(std::ceil(rs)) + 1;
    const int margin = int(std::ceil(rs)) + 2 + int(std::ceil(4.0f * std::max(1.0f, rs / 2.0f))) + 1 + khalf + 1;
    const int x0 = std::max(0, bx0 - margin), y0 = std::max(0, by0 - margin);
    const int x1 = std::min(a.w, bx1 + 1 + margin), y1 = std::min(a.h, by1 + 1 + margin);
    const int cw = x1 - x0, chh = y1 - y0;
    Plane cc[3] = {Plane(cw, chh), Plane(cw, chh), Plane(cw, chh)}, ca(cw, chh);
    std::vector<uint8_t> cn(size_t(cw) * chh);
    parallel_rows(chh, [&](int r0, int r1) {
        for (int y = r0; y < r1; ++y) {
            const size_t src = size_t(y + y0) * a.w + x0, dst = size_t(y) * cw;
            for (int ch = 0; ch < 3; ++ch) std::copy_n(&c[ch].v[src], cw, &cc[ch].v[dst]);
            std::copy_n(&a.v[src], cw, &ca.v[dst]);
            std::copy_n(&n[src], cw, &cn[dst]);
        }
    });
    extend_behind(cc, ca, cn, rs);
    for (int ch = 0; ch < 3; ++ch) {
        if (std::fabs(signed_rs[ch]) < 0.5f) continue;
        Plane bc, ba;
        {
            int ksize = 0;
            const std::vector<float> k = bokeh_kernel(signed_rs[ch], o, ksize, ch);
            bc = cc[ch];
            ba = ca;
            convolve2(bc, ba, k, ksize);
        }
        parallel_rows(chh, [&](int r0, int r1) {
            for (int y = r0; y < r1; ++y) {
                const size_t dst = size_t(y + y0) * a.w + x0, src = size_t(y) * cw;
                std::copy_n(&bc.v[src], cw, &out_c[ch].v[dst]);
                std::copy_n(&ba.v[src], cw, &out_a[ch].v[dst]);
            }
        });
    }
}

// Layers in the space of the blur circle of green (offset per channel by delta[ch]: longitudinal CA), softly
// assigned, composited from back (−) to front (+); like lab render_joint. Each layer is computed only in the rectangle
// around its content including margin (aligned to the grid of the reduction); outside it is empty and
// leaves the composite unchanged. Downscaling (block mean, like lab block_down) happens directly when building
// the layer, upscaling (bilinear, like lab bilinear_up) directly when compositing.
void render(Plane (&img)[3], const std::vector<float>& coc, const float (&delta)[3], const BokehOptions& o) {
    const auto [mn, mx] = std::minmax_element(coc.begin(), coc.end());
    const float lo = *mn, hi = *mx;
    const int w = img[0].w, h = img[0].h;
    const int count = hi > lo ? std::max(2, o.layers) : 1;
    std::vector<float> pos(coc.size());
    parallel_rows(h, [&](int y0, int y1) {
        for (size_t i = size_t(y0) * w; i < size_t(y1) * w; ++i)
            pos[i] = count == 1 ? 0.0f : std::clamp((coc[i] - lo) / (hi - lo) * float(count - 1), 0.0f, float(count - 1));
    });
    Plane acc[3] = {Plane(w, h), Plane(w, h), Plane(w, h)}, acc_a[3] = {Plane(w, h), Plane(w, h), Plane(w, h)};
    for (int l = 0; l < count; ++l) {
        const float centre = count == 1 ? lo : lo + (hi - lo) * float(l) / float(count - 1);
        // Hard assignment (like lab layer_mask): entirely to the nearest layer, no soft transition (docs/39 §17.6)
        const auto alpha_at = [&](size_t i) { return std::floor(pos[i] + 0.5f) == float(l) ? 1.0f : 0.0f; };
        int bx0, by0, bx1, by1;
        content_box(w, h, [&](size_t i) { return alpha_at(i) > 0.0f; }, bx0, by0, bx1, by1);
        if (bx1 < 0) continue;
        const float sr[3] = {centre + delta[0], centre + delta[1], centre + delta[2]};
        const float radius = std::max({std::fabs(sr[0]), std::fabs(sr[1]), std::fabs(sr[2])});
        const int f = radius < 0.5f ? 1 : std::max(1, int(std::ceil(radius / float(o.max_kernel_px))));
        const float rs = radius / float(f);
        const int margin = (2 * int(std::ceil(rs)) + int(std::ceil(4.0f * std::max(1.0f, rs / 2.0f))) + 8) * f;
        const int x0 = std::max(0, (bx0 - margin) / f * f), y0 = std::max(0, (by0 - margin) / f * f);
        const int x1 = std::min(w, bx1 + 1 + margin), y1 = std::min(h, by1 + 1 + margin);
        Plane out_c[3], out_a[3];
        const int sw = (x1 - x0 + f - 1) / f, sh = (y1 - y0 + f - 1) / f;
        if (radius >= 0.5f) {
            // layer in the reduced grid (blocks from x0, y0; edge blocks cut off at the image edge)
            Plane colour[3] = {Plane(sw, sh), Plane(sw, sh), Plane(sw, sh)}, alpha(sw, sh);
            std::vector<uint8_t> nearer(size_t(sw) * sh);
            {
                parallel_rows(sh, [&](int r0, int r1) {
                    for (int ys = r0; ys < r1; ++ys)
                        for (int xs = 0; xs < sw; ++xs) {
                            float sc[3] = {0.0f, 0.0f, 0.0f}, sa = 0.0f, sn = 0.0f;
                            int cnt = 0;
                            const int ya = y0 + ys * f, yb = std::min(y1, ya + f);
                            const int xa = x0 + xs * f, xb = std::min(x1, xa + f);
                            for (int y = ya; y < yb; ++y)
                                for (int x = xa; x < xb; ++x, ++cnt) {
                                    const size_t i = size_t(y) * w + x;
                                    const float a = alpha_at(i);
                                    sa += a;
                                    for (int ch = 0; ch < 3; ++ch) sc[ch] += img[ch].v[i] * a;
                                    sn += pos[i] - float(l) > 0.5f ? 1.0f : 0.0f;
                                }
                            const size_t j = size_t(ys) * sw + xs;
                            for (int ch = 0; ch < 3; ++ch) colour[ch].v[j] = sc[ch] / float(cnt);
                            alpha.v[j] = sa / float(cnt);
                            nearer[j] = sn / float(cnt) > 0.5f;
                        }
                });
            }
            const float srs[3] = {sr[0] / float(f), sr[1] / float(f), sr[2] / float(f)};
            layer(colour, alpha, nearer, srs, o, out_c, out_a);
        }
        parallel_rows(y1 - y0, [&](int r0, int r1) {
            for (int y = r0 + y0; y < r1 + y0; ++y) {
                const float fy = std::clamp((float(y - y0) + 0.5f) / float(f) - 0.5f, 0.0f, float(sh - 1));
                const int ra = int(std::floor(fy)), rb = std::min(ra + 1, sh - 1);
                const float ty = fy - float(ra);
                for (int x = x0; x < x1; ++x) {
                    const size_t i = size_t(y) * w + x;
                    const float fx = std::clamp((float(x - x0) + 0.5f) / float(f) - 0.5f, 0.0f, float(sw - 1));
                    const int ca = int(std::floor(fx)), cb = std::min(ca + 1, sw - 1);
                    const float tx = fx - float(ca);
                    const auto bil = [&](const Plane& p) {
                        const float top = p.at(ca, ra) * (1 - tx) + p.at(cb, ra) * tx;
                        const float bot = p.at(ca, rb) * (1 - tx) + p.at(cb, rb) * tx;
                        return top * (1 - ty) + bot * ty;
                    };
                    for (int ch = 0; ch < 3; ++ch) {
                        float c, a;
                        if (std::fabs(sr[ch]) < 0.5f) {  // channel stays unconvolved: layer at full resolution
                            a = alpha_at(i);
                            c = img[ch].v[i] * a;
                        } else {
                            c = bil(out_c[ch]);
                            a = bil(out_a[ch]);
                        }
                        acc[ch].v[i] = c + (1.0f - a) * acc[ch].v[i];
                        acc_a[ch].v[i] = a + (1.0f - a) * acc_a[ch].v[i];
                    }
                }
            }
        });
    }
    for (int ch = 0; ch < 3; ++ch)
        parallel_rows(h, [&](int y0, int y1) {
            for (size_t i = size_t(y0) * w; i < size_t(y1) * w; ++i)
                img[ch].v[i] = acc[ch].v[i] / std::max(acc_a[ch].v[i], 1e-6f);
        });
}

}  // namespace

// Values of the lens (shape, profile, focal plane) from a JSON object; shared by parse_bokeh and parse_bokeh_lens
static bool parse_lens_values(const json::Value& o, BokehOptions& out, std::string& error) {
    auto num = [&](const char* k, float& dst) { if (const json::Value* x = o.find(k)) dst = float(x->num(dst)); };
    num("fNumber", out.f_number);
    num("focalMm", out.focal_mm);
    num("nearM", out.near_m);
    num("roundness", out.roundness);
    num("rotationDeg", out.rotation_deg);
    num("ring", out.ring);
    num("soft", out.soft);
    num("spherical", out.spherical);
    num("lcaUm", out.lca_um);
    num("bladeCurvature", out.blade_curvature);
    num("squeeze", out.squeeze);
    num("apodization", out.apodization);
    num("onionAmount", out.onion_amount);
    num("onionRings", out.onion_rings);
    num("maskA", out.mask_a);
    num("maskB", out.mask_b);
    num("maskAngleDeg", out.mask_angle_deg);
    num("maskC", out.mask_c);
    num("bladeSkew", out.blade_skew);
    num("ringPower", out.ring_power);
    num("coreAmount", out.core_amount);
    num("skew", out.skew);
    num("skewAngleDeg", out.skew_angle_deg);
    num("sphericalChroma", out.spherical_chroma);
    num("splitBand", out.split_band);
    num("splitDiopter", out.split_diopter);
    num("splitAngleDeg", out.split_angle_deg);
    num("splitPos", out.split_pos);
    num("splitWidth", out.split_width);
    if (const json::Value* m = o.find("mask")) {
        if (!bokeh_mask_from_name(m->str(), out.mask)) return error = "bokeh: unknown mask " + m->str(), false;
    }
    out.squeeze = std::clamp(out.squeeze, 1.0f, 2.5f);
    out.blade_curvature = std::clamp(out.blade_curvature, -0.9f, 0.0f);
    out.split_width = std::max(out.split_width, 0.01f);
    out.split_band = std::clamp(out.split_band, 0.0f, 1.0f);
    out.blade_skew = std::clamp(out.blade_skew, 0.0f, 0.6f);
    out.ring_power = std::clamp(out.ring_power, 1.0f, 32.0f);
    out.core_amount = std::clamp(out.core_amount, 0.0f, 6.0f);
    out.skew = std::clamp(out.skew, 0.0f, 1.0f);
    out.spherical_chroma = std::clamp(out.spherical_chroma, -1.0f, 1.0f);
    out.max_kernel_px = std::clamp(int(o["maxKernelPx"].num(double(kBokehMaxKernelPx))), 4, kBokehMaxKernelPxFine);
    out.blades = int(o["blades"].num(0.0));
    out.f_number = std::max(out.f_number, 0.5f);
    return true;
}

bool parse_bokeh(const std::string& adjust_json, BokehOptions& out, std::string& error) {
    out = BokehOptions{};
    if (adjust_json.empty()) return true;
    json::Value v;
    if (!json::parse(adjust_json, v, error)) return false;
    const json::Value* b = v.find("bokeh");
    if (!b || !b->is_object()) return true;
    const json::Value& o = *b;
    out.depth_path = o["depth"].str();
    if (out.depth_path.empty()) return error = "bokeh: depth map is missing", false;
    out.on = true;
    auto num = [&](const char* k, float& dst) { if (const json::Value* x = o.find(k)) dst = float(x->num(dst)); };
    num("focusX", out.focus_x);
    num("focusY", out.focus_y);
    if (!parse_lens_values(o, out, error)) return false;
    out.layers = std::clamp(int(o["layers"].num(16.0)), 2, 48);
    out.aspect = o["aspect"].num(0.0);
    out.zoom = o["zoom"].num(1.0);
    return true;
}

bool parse_bokeh_lens(const std::string& lens_json, BokehOptions& out, std::string& error) {
    out = BokehOptions{};
    json::Value v;
    if (!json::parse(lens_json, v, error)) return false;
    if (!v.is_object()) return error = "bokeh: object expected", false;
    return parse_lens_values(v, out, error);
}

bool read_depth_map(const std::string& path, int& width, int& height, std::vector<float>& values, std::string& error) {
    std::ifstream in(path, std::ios::binary | std::ios::ate);
    if (!in) return error = "depth map is missing: " + path, false;
    // Largest possible map: 65535 × 65535 half floats (8 GB); refuse large files before reading
    if (in.tellg() > std::streamoff(512ll << 20)) return error = "depth map too large: " + path, false;
    in.seekg(0);
    std::vector<uint8_t> b((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    if (b.size() < 11 || std::memcmp(b.data(), "NLGD", 4) != 0) return error = "no depth map: " + path, false;
    auto u16 = [&](size_t at) { return int(b[at]) | (int(b[at + 1]) << 8); };
    if (u16(4) != 1) return error = "depth map: unknown version", false;
    width = u16(6);
    height = u16(8);
    if (width <= 0 || height <= 0 || b.size() < 11 + size_t(width) * height * 2)
        return error = "depth map: too short", false;
    values.resize(size_t(width) * height);
    for (size_t i = 0; i < values.size(); ++i) values[i] = half_to_float(uint16_t(u16(11 + 2 * i)));
    return true;
}

void depth_for_scene(const std::vector<float>& map, int mw, int mh, int w, int h, int orientation,
                     const BokehOptions& o, std::vector<float>& depth, float& focus_depth) {
    const bool swap = orientation >= 5 && orientation <= 8;  // width and height swapped
    const int uw = swap ? h : w, uh = swap ? w : h;
    const Rect r = output_crop(uw, uh, o.aspect, o.zoom);
    depth.resize(size_t(w) * h);
    auto sample = [&](float fx, float fy) {
        fx = std::clamp(fx, 0.0f, float(mw - 1));
        fy = std::clamp(fy, 0.0f, float(mh - 1));
        const int x0 = int(std::floor(fx)), y0 = int(std::floor(fy));
        const int x1 = std::min(x0 + 1, mw - 1), y1 = std::min(y0 + 1, mh - 1);
        const float tx = fx - float(x0), ty = fy - float(y0);
        const float top = map[size_t(y0) * mw + x0] * (1 - tx) + map[size_t(y0) * mw + x1] * tx;
        const float bot = map[size_t(y1) * mw + x0] * (1 - tx) + map[size_t(y1) * mw + x1] * tx;
        return top * (1 - ty) + bot * ty;
    };
    parallel_rows(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y)
            for (int x = 0; x < w; ++x) {
                int u = x, v = y;  // upright pixel for the scene pixel (inverse of output.cpp source)
                switch (orientation) {
                    case 2: u = w - 1 - x; break;
                    case 3: u = w - 1 - x; v = h - 1 - y; break;
                    case 4: v = h - 1 - y; break;
                    case 5: u = y; v = x; break;
                    case 6: v = x; u = h - 1 - y; break;
                    case 7: u = h - 1 - y; v = w - 1 - x; break;
                    case 8: u = y; v = w - 1 - x; break;
                    default: break;
                }
                const float fx = (float(u - r.x) + 0.5f) / float(r.w) * float(mw) - 0.5f;
                const float fy = (float(v - r.y) + 0.5f) / float(r.h) * float(mh) - 0.5f;
                depth[size_t(y) * w + x] = sample(fx, fy);
            }
    });
    // Focus depth: median in the window around the focus point on the map (like lab Defocus.focus_depth). The focus point
    // is in fractions of the whole upright image (like the darkroom preview); the map only over the crop.
    const float fu = (o.focus_x * float(uw) - float(r.x)) / float(r.w), fv = (o.focus_y * float(uh) - float(r.y)) / float(r.h);
    const int cy = std::clamp(int(fv * float(mh)), 0, mh - 1), cx = std::clamp(int(fu * float(mw)), 0, mw - 1);
    const int rad = std::max(1, std::min(mw, mh) / 100);
    std::vector<float> win;
    for (int y = std::max(0, cy - rad); y <= std::min(mh - 1, cy + rad); ++y)
        for (int x = std::max(0, cx - rad); x <= std::min(mw - 1, cx + rad); ++x) win.push_back(map[size_t(y) * mw + x]);
    std::sort(win.begin(), win.end());
    const size_t n = win.size();
    focus_depth = n % 2 ? win[n / 2] : 0.5f * (win[n / 2 - 1] + win[n / 2]);
}

float signed_coc_px(float depth, float focus_depth, float focal_mm, float f_number, float near_m, float um_per_px,
                    float shift_um) {
    const double near_mm = double(near_m) * 1000.0;
    const double d = double(depth) / near_mm, d_f = std::max(double(focus_depth) / near_mm, 1e-9);
    const double z_f = 1.0 / d_f, f = focal_mm, a = f / f_number;
    const double v = f * z_f / std::max(z_f - f, 1e-6), k = a * f * z_f / std::max(z_f - f, 1e-6);
    const double diameter_mm = k * (d - d_f) + double(shift_um) / 1000.0 * a / v;
    return float(0.5 * diameter_mm * 1000.0 / double(um_per_px));
}

bool bokeh_mask_from_name(const std::string& name, BokehMask& out) {
    static const char* const names[kBokehMaskCount] = {
        "disc", "annulus", "sieve", "twin", "slit", "crescent", "chroma", "mesh", "spider", "trichroma",
        "chromarings", "spiral", "checker", "rings", "spokes", "phyllo", "stripes", "carpet"};
    for (int i = 0; i < kBokehMaskCount; ++i)
        if (name == names[i]) return out = BokehMask(i), true;
    return false;
}

void bokeh_upright(int orientation, float& x, float& y) {
    const float a = x, b = y;
    switch (orientation) {  // like depth_for_scene: upright pixel for the pixel of the rotated image
        case 2: x = -a; break;
        case 3: x = -a; y = -b; break;
        case 4: y = -b; break;
        case 5: x = b; y = a; break;
        case 6: x = -b; y = a; break;
        case 7: x = -b; y = -a; break;
        case 8: x = b; y = -a; break;
        default: break;
    }
}

float bokeh_split_shift(const BokehOptions& o, float u, float v) {
    if (o.split_diopter == 0.0f) return 0.0f;
    const float ang = o.split_angle_deg * kPi / 180.0f;
    float s = u * std::cos(ang) + v * std::sin(ang) - o.split_pos;
    if (o.split_band > 0.0f) s = o.split_band - std::fabs(s);  // strip diopter: the band around the dividing line is near
    s /= std::max(o.split_width, 0.01f);
    const float t = std::clamp(0.5f + 0.5f * s, 0.0f, 1.0f);
    return t * t * (3.0f - 2.0f * t) * o.split_diopter * o.near_m;
}

std::vector<float> bokeh_kernel(float signed_r, const BokehOptions& o, int& size, int channel) {
    const float radius = std::fabs(signed_r);
    if (radius < 0.5f) {
        size = 1;
        return {1.0f};
    }
    // Radial profile per side of the focal plane (docs/03 §5.1): spherical aberration gives one side the bright edge
    // Spherochromatism: red and blue get an opposite offset to the spherical aberration
    const bool behind = signed_r < 0.0f;
    const float sa = std::clamp(o.spherical + o.spherical_chroma * (channel == 0 ? 1.0f : channel == 1 ? 0.0f : -1.0f),
                                -1.0f, 1.0f);
    const float edge = behind ? std::max(sa, 0.0f) : std::max(-sa, 0.0f);
    const float smooth = behind ? std::max(-sa, 0.0f) : std::max(sa, 0.0f);
    const float ring = std::min(1.0f, o.ring + edge), soft = std::min(1.0f, o.soft + smooth);
    const int half = int(std::ceil(radius)) + 1;
    size = 2 * half + 1;
    const float rot = o.rotation_deg * kPi / 180.0f;
    const float mask_sign = signed_r > 0.0f ? -1.0f : 1.0f;  // in front of the focal plane: mask point-mirrored
    const float apod = o.apodization > 0.0f ? -0.5f / (o.apodization * o.apodization) : 0.0f;
    const float ring_gain = (o.ring_power + 2.0f) / 2.0f;  // same amount of light of the edge at every width
    const float skew_ang = o.skew_angle_deg * kPi / 180.0f, skew_x = std::cos(skew_ang), skew_y = std::sin(skew_ang);
    std::vector<float> disk(size_t(size) * size, 0.0f);
    double total = 0.0;
    for (int i = 0; i < size; ++i)
        for (int j = 0; j < size; ++j) {
            float acc = 0.0f;
            for (int si = 0; si < kSupersample; ++si)
                for (int sj = 0; sj < kSupersample; ++sj) {
                    const float yy = (float(i * kSupersample + si) + 0.5f) / kSupersample - (float(half) + 0.5f);
                    const float xx = (float(j * kSupersample + sj) + 0.5f) / kSupersample - (float(half) + 0.5f);
                    float u = xx / radius, w = yy / radius;
                    // Shape upright in the image (the image lies in the sensor's orientation), then the squeeze
                    bokeh_upright(o.orientation, u, w);
                    u *= o.squeeze;
                    if (!inside_aperture(u, w, o.blades, o.roundness, rot, o.blade_curvature, o.blade_skew)) continue;
                    if (o.mask != BokehMask::Disc && !inside_mask(mask_sign * u, mask_sign * w, o, channel)) continue;
                    const float rr = std::min(std::hypot(u, w), 1.0f);
                    float profile = (1.0f - ring) + ring * ring_gain * std::pow(rr, o.ring_power);
                    if (o.core_amount > 0.0f)                              // bright core with halo
                        profile *= 1.0f + o.core_amount * std::exp(-0.5f * rr * rr / (kCoreSigma * kCoreSigma));
                    if (o.skew > 0.0f)  // brighter on one side; mirrored in front of the focal plane like the mask
                        profile *= std::max(1.0f + o.skew * mask_sign * (u * skew_x + w * skew_y), 0.0f);
                    if (apod != 0.0f) profile *= std::exp(apod * rr * rr);  // apodization: discs without edge
                    if (o.onion_amount > 0.0f)                             // onion rings
                        profile *= 1.0f + o.onion_amount * std::cos(2.0f * kPi * o.onion_rings * rr * rr);
                    acc += profile;
                }
            disk[size_t(i) * size + j] = acc / float(kSupersample * kSupersample);
            total += disk[size_t(i) * size + j];
        }
    if (total <= 0.0) {  // thin pupil (slit, mesh, spokes) missed by every sample: no blur instead of an empty layer
        size = 1;
        return {1.0f};
    }
    for (float& x : disk) x = float(x / total);
    if (soft <= 0.0f) return disk;
    const float sigma = 0.5f * radius;
    std::vector<float> g(disk.size());
    double gs = 0.0;
    for (int i = 0; i < size; ++i)
        for (int j = 0; j < size; ++j) {
            const float dy = float(i - half), dx = float(j - half);
            gs += (g[size_t(i) * size + j] = std::exp(-0.5f * (dx * dx + dy * dy) / (sigma * sigma)));
        }
    for (size_t i = 0; i < disk.size(); ++i) disk[i] = (1.0f - soft) * disk[i] + soft * float(g[i] / gs);
    return disk;
}

bool apply_bokeh(std::vector<float>& xyz, int w, int h, int orientation, float um_per_px, const BokehOptions& options,
                 std::string& error, const vk::Context* ctx, bool* used_gpu) {
    if (used_gpu) *used_gpu = false;
    if (!options.on) return true;
    BokehOptions o = options;
    o.orientation = orientation;  // shape of the kernels upright in the image (bokeh_kernel)
    o.max_kernel_px = std::clamp(o.max_kernel_px, 4, kBokehMaxKernelPxFine);
    int mw = 0, mh = 0;
    std::vector<float> map;
    if (!read_depth_map(o.depth_path, mw, mh, map, error)) return false;
    std::vector<float> depth;
    float focus = 0.0f;
    depth_for_scene(map, mw, mh, w, h, orientation, o, depth, focus);
    // The longitudinal CA shifts the blur circle per channel by a fixed amount (red, green, blue)
    const float shifts[3] = {o.lca_um, 0.0f, -o.lca_um};
    float delta[3];
    for (int c = 0; c < 3; ++c)
        delta[c] = signed_coc_px(focus, focus, o.focal_mm, o.f_number, o.near_m, um_per_px, shifts[c]);
    std::vector<float> coc(depth.size());
    parallel_rows(h, [&](int y0, int y1) {
        {
            const size_t i0 = size_t(y0) * w;
            for (size_t i = i0; i < size_t(y1) * w; ++i) {
                // Half lens: focus depth per image position; the dividing line lies in the upright image
                float uu = (float(i % size_t(w)) + 0.5f) / float(w) * 2.0f - 1.0f;
                float vv = (float(i / size_t(w)) + 0.5f) / float(h) * 2.0f - 1.0f;
                bokeh_upright(orientation, uu, vv);
                const float focus_px = focus + bokeh_split_shift(o, uu, vv);
                coc[i] = signed_coc_px(depth[i], focus_px, o.focal_mm, o.f_number, o.near_m, um_per_px, 0.0f);
            }
        }
    });
    std::vector<float>().swap(depth);
    if (ctx) {
        std::string gpu_error;
        bool out_of_memory = false;
        if (render_bokeh_gpu(*ctx, xyz, w, h, coc, delta, o, gpu_error, &out_of_memory)) {
            if (used_gpu) *used_gpu = true;
            return true;
        }
        // The CPU path needs even more memory than the GPU buffers: for a large image it would only fail later
        if (out_of_memory && size_t(w) * size_t(h) > kBokehCpuFallbackMaxPx)
            return error = "bokeh: not enough memory for " + std::to_string(w) + "x" + std::to_string(h) + " (" +
                           gpu_error + "), no CPU fallback", false;
        __android_log_print(ANDROID_LOG_WARN, "nlg.bokeh", "GPU: %s, continuing on the CPU", gpu_error.c_str());
    }
    Plane img[3] = {Plane(w, h), Plane(w, h), Plane(w, h)};
    parallel_rows(h, [&](int y0, int y1) {
        for (size_t i = size_t(y0) * w; i < size_t(y1) * w; ++i)
            for (int c = 0; c < 3; ++c) img[c].v[i] = xyz[i * 3 + size_t(c)];
    });
    render(img, coc, delta, o);
    parallel_rows(h, [&](int y0, int y1) {
        for (size_t i = size_t(y0) * w; i < size_t(y1) * w; ++i)
            for (int c = 0; c < 3; ++c) xyz[i * 3 + size_t(c)] = img[c].v[i];
    });
    return true;
}

}  // namespace nlg::develop
