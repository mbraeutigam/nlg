// Uniforms of the lateral chromatic aberration (modules/lateral_ca/stage.glsl, docs/33 §3.1), like lab/nlglab/lateral_ca.py:
// [0] = (on = strength ≠ 0: 1, with a full single emulsion 2 = one image for all layers, s = strength · 1e-3,
//       q = clamp(profile, 0, 1), m = clamp(decentered element, 0, 1)),
// [1 … 27] distribution, [28 … 54] first moment, [55] lo, [56] hi, [57 … 101] viewfinder samples (layout in stage.glsl).
// Distributions and samples depend only on the tables (layer weights), the lens type and the single emulsion (CaPlate: wet
// plate, black-and-white infrared film, paper of the photo booth). They live in the module's intermediate state
// (ModuleFrame::caches, key = lens type, the plate behind the data) and are recomputed only when it changes, not in every
// viewfinder frame; FilmPass::create clears it (new tables).
#include <algorithm>
#include <array>
#include <cmath>
#include <cstring>
#include <vector>

#include "film/film_pass.h"
#include "film/module.h"
#include "film/tables.h"

namespace nlg::preview {
namespace {

// D(λ) relative to the d line in x = 1/λ² (Cauchy): singlet −(x − x_d), achromat (x − x_F)(x − x_C) − (x_d − x_F)(x_d − x_C),
// apochromat (x − x_F)(x − x_d)(x − x_C). Normalized: singlet D(650) − D(450) = 2, otherwise span 2 in 400 … 700 nm.
// Model: Conrady (1929), Kingslake (1978); own implementation.
constexpr int kCaBins = 32;
constexpr int kCaVec4 = 101;  // distribution 27, moment 27, lo, hi, samples 45: everything from [1]

double ca_raw(int kind, double lam_nm) {
    auto x = [](double l) { return (1000.0 / l) * (1000.0 / l); };
    const double xf = x(486.13), xd = x(587.56), xc = x(656.27), v = x(lam_nm);
    if (kind == 0) return -(v - xd);
    if (kind == 1) return (v - xf) * (v - xc) - (xd - xf) * (xd - xc);
    return (v - xf) * (v - xd) * (v - xc);
}

double ca_scale(int kind) {
    if (kind == 0) return 2.0 / (ca_raw(0, 650.0) - ca_raw(0, 450.0));
    double lo = 1e30, hi = -1e30;
    for (int l = 400; l <= 700; ++l) {
        const double r = ca_raw(kind, double(l));
        lo = std::min(lo, r);
        hi = std::max(hi, r);
    }
    return 2.0 / (hi - lo);
}

// One emulsion instead of three film layers: its share 0 … 1 and its weights on the red, green and blue layer
struct CaPlate {
    float share = 0.0f;
    std::array<double, 3> w{};
};

// The largest share wins, at the same share the first in the order of the hook exposure.light (collodion, sequence,
// infrared), because its light reaches the others already neutral. Like plate(u) in the lab.py of these modules.
CaPlate ca_plate_of(const FilmSettings& s, const ModuleFrame& frame) {
    constexpr double kBlue[3] = {0.00, 0.12, 0.88}, kOrtho[3] = {0.02, 0.48, 0.50};  // PLATE_W_BLUE, PLATE_W_ORTHO
    auto unit = [](float v) { return std::isfinite(v) ? std::clamp(v, 0.0f, 1.0f) : 0.0f; };
    CaPlate p;
    p.share = unit(s.collodion_amount);
    const float ortho = unit(s.collodion_ortho);
    if (p.share > 0.0f)
        for (int l = 0; l < 3; ++l) p.w[l] = kBlue[l] + (kOrtho[l] - kBlue[l]) * ortho;
    const bool booth = s.sequence_interval_s > 0.0f && s.sequence_kind >= 3.5f &&
                       !frame.tables->modules[kModule_multi_exposure].selected;  // like pack_sequence
    if (booth && p.share < 1.0f) p = {1.0f, {kOrtho[0], kOrtho[1], kOrtho[2]}};
    const float infrared = unit(s.infrared_amount) * unit(s.infrared_kind);
    if (infrared > p.share) p = {infrared, {0.6, 0.3, 0.1}};  // INFRARED_BASE: mostly red light
    return p;
}

// One image: each layer moves by the share from its own distribution to that of the single emulsion
void ca_plate(double (&w)[81][3], const CaPlate& p) {
    double sum[3] = {};
    for (const auto& row : w)
        for (int l = 0; l < 3; ++l) sum[l] += row[l];
    for (auto& row : w) {
        double plate = 0.0;
        for (int l = 0; l < 3; ++l) {
            row[l] /= std::max(sum[l], 1e-30);
            plate += p.w[l] * row[l];
        }
        for (double& x : row) x += (plate - x) * p.share;
    }
}

struct CaKernels {
    float cdf[3][kCaBins + 1], mom[3][kCaBins + 1], lo[3], hi[3];
};

// Distribution per layer over t = (D − lo)/(hi − lo) and its first moment; weights (81 × 3) from the tables, if they are
// missing (old tables), approximation by Gaussian curves at 610, 545 and 450 nm
CaKernels ca_kernels(const std::vector<float>& weights, int kind, const CaPlate& plate) {
    kind = std::clamp(kind, 0, 2);
    const double sc = ca_scale(kind);
    double w[81][3];
    for (int i = 0; i < 81; ++i)
        for (int l = 0; l < 3; ++l) {
            if (weights.size() == 243) {
                w[i][l] = std::max(0.0, double(weights[size_t(i) * 3 + size_t(l)]));
            } else {
                const double c[3] = {610.0, 545.0, 450.0}, z = (380.0 + 5.0 * i - c[l]) / 30.0;
                w[i][l] = std::exp(-0.5 * z * z);
            }
        }
    if (plate.share > 0.0f) ca_plate(w, plate);
    CaKernels k{};
    for (int l = 0; l < 3; ++l) {
        double wmax = 0.0;
        for (int i = 0; i < 81; ++i) wmax = std::max(wmax, w[i][l]);
        double lo = 1e30, hi = -1e30;
        for (int i = 0; i < 81; ++i)
            if (w[i][l] > 1e-3 * std::max(wmax, 1e-30)) {
                const double d = ca_raw(kind, 380.0 + 5.0 * i) * sc;
                lo = std::min(lo, d);
                hi = std::max(hi, d);
            }
        if (lo > hi) {  // no sensitivity: uniform
            for (int j = 0; j <= kCaBins; ++j) {
                k.cdf[l][j] = float(j) / kCaBins;
                k.mom[l][j] = 0.5f * k.cdf[l][j] * k.cdf[l][j];
            }
            k.lo[l] = 0.0f;
            k.hi[l] = 1e-6f;
            continue;
        }
        if (hi - lo < 1e-6) hi = lo + 1e-6;
        double mass[kCaBins] = {}, first[kCaBins] = {}, total = 0.0;
        for (int i = 0; i < 81; ++i) {
            if (!(w[i][l] > 1e-3 * std::max(wmax, 1e-30))) continue;
            const double t = (ca_raw(kind, 380.0 + 5.0 * i) * sc - lo) / (hi - lo);
            const int b = std::clamp(int(std::floor(t * kCaBins)), 0, kCaBins - 1);
            mass[b] += w[i][l];
            first[b] += w[i][l] * t;
            total += w[i][l];
        }
        double c = 0.0, m = 0.0;
        k.cdf[l][0] = k.mom[l][0] = 0.0f;
        for (int j = 0; j < kCaBins; ++j) {
            c += mass[j];
            m += first[j];
            k.cdf[l][j + 1] = float(c / total);
            k.mom[l][j + 1] = float(m / total);
        }
        k.lo[l] = float(lo);
        k.hi[l] = float(hi);
    }
    return k;
}

// Distribution, moment, lo, hi and viewfinder samples as kCaVec4 vec4 (from [1] in the module's uniform block)
void ca_uniforms(const std::vector<float>& weights, int type, const CaPlate& plate, float (*c)[4]) {
    float (*cdf)[4] = c, (*mom)[4] = c + 27, *lo = c[54], *hi = c[55], (*tap)[4] = c + 56;
    for (int i = 0; i < kCaVec4; ++i)
        for (int k = 0; k < 4; ++k) c[i][k] = 0.0f;
    const CaKernels k = ca_kernels(weights, type, plate);
    float lo_all = 0.0f, hi_all = 0.0f;  // range over all layers including the d line (D = 0)
    for (int l = 0; l < 3; ++l) {
        for (int j2 = 0; j2 <= kCaBins; ++j2) {
            const int idx = 36 * l + j2;
            cdf[idx / 4][idx % 4] = k.cdf[l][j2];
            mom[idx / 4][idx % 4] = k.mom[l][j2];
        }
        lo[l] = k.lo[l];
        hi[l] = k.hi[l];
        lo_all = std::min(lo_all, k.lo[l]);
        hi_all = std::max(hi_all, k.hi[l]);
    }
    lo[3] = lo_all;
    hi[3] = hi_all;
    // Viewfinder: samples per layer in four levels with 2, 4, 8 and 16 samples; each with the share of the layer in its
    // interval and at the centroid of this share (as in the photo). The shader chooses the level per image point by the
    // span.
    auto at = [&](const float* tab, float t) {
        const float x = std::clamp(t, 0.0f, 1.0f) * kCaBins;
        const int jj = std::min(int(x), kCaBins - 1);
        return tab[jj] + (tab[jj + 1] - tab[jj]) * (x - float(jj));
    };
    for (int l = 0; l < 3; ++l)
        for (int n = 2; n <= 16; n *= 2)
            for (int i = 0; i < n; ++i) {
                const float t0 = float(i) / n, t1 = float(i + 1) / n;
                const float w = at(k.cdf[l], t1) - at(k.cdf[l], t0);
                const float cm = w > 1e-9f ? (at(k.mom[l], t1) - at(k.mom[l], t0)) / w : 0.5f * (t0 + t1);
                const int t = 30 * l + (n - 2) + i;
                tap[t / 2][(t % 2) * 2] = k.lo[l] + (k.hi[l] - k.lo[l]) * cm;
                tap[t / 2][(t % 2) * 2 + 1] = std::max(w, 0.0f);
            }
}

}  // namespace

void pack_lateral_ca(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    const bool on = std::isfinite(s.lateral_ca) && s.lateral_ca != 0.0f;  // NaN: off (MOD-15)
    v[0][0] = on ? 1.0f : 0.0f;
    v[0][1] = std::clamp(s.lateral_ca, kMin_lateral_ca_strength, kMax_lateral_ca_strength) * 1e-3f;
    v[0][2] = std::clamp(s.lateral_ca_profile, 0.0f, 1.0f);  // profile
    v[0][3] = std::clamp(s.lateral_ca_center, 0.0f, 1.0f);   // decentered element
    if (!on) {  // off: the shader does not read the rest
        std::memset(v[1], 0, sizeof(float) * 4 * kCaVec4);
        return;
    }
    const int type = std::clamp(int(std::lround(s.lateral_ca_type)), 0, 2);
    const CaPlate plate = ca_plate_of(s, frame);
    if (plate.share >= 1.0f) v[0][0] = 2.0f;  // the layers are the same image
    ModuleCache& cache = frame.caches[kModule_lateral_ca];
    constexpr size_t kData = size_t(kCaVec4) * 4;  // behind it: the plate
    const float id[4] = {plate.share, float(plate.w[0]), float(plate.w[1]), float(plate.w[2])};
    if (cache.key != type || cache.data.size() != kData + 4 ||
        !std::equal(id, id + 4, cache.data.begin() + kData)) {  // only for a new film, lens type or plate
        cache.data.assign(kData + 4, 0.0f);
        ca_uniforms(frame.tables->layer_weights, type, plate, reinterpret_cast<float (*)[4]>(cache.data.data()));
        std::copy(id, id + 4, cache.data.begin() + kData);
        cache.key = type;
    }
    std::memcpy(v[1], cache.data.data(), sizeof(float) * 4 * kCaVec4);
}

}  // namespace nlg::preview
