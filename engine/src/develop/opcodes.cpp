#include "develop/opcodes.h"
#include "util/parallel.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <functional>
#include <thread>

namespace nlg::develop {
namespace {

constexpr uint32_t kWarpRectilinear = 1, kFixBadConstant = 4, kFixBadList = 5, kGainMap = 9;
// Limits from the file (audit 2026-11-26): at most this many opcodes per list; processed area per list at most
// kAreaBudget · image area (Pixel: four gain maps together 1 ·, one distortion 1 ·), otherwise ≈ 10^12 iterations
constexpr uint32_t kMaxOpcodes = 256;
constexpr uint64_t kAreaBudget = 4;

// Big-endian reader over the parameters of an opcode
struct Be {
    const std::vector<uint8_t>& d;
    size_t pos = 0;
    bool ok = true;
    uint32_t u32() {
        if (pos + 4 > d.size()) return ok = false, 0u;
        const uint32_t v = (uint32_t(d[pos]) << 24) | (uint32_t(d[pos + 1]) << 16) | (uint32_t(d[pos + 2]) << 8) | d[pos + 3];
        pos += 4;
        return v;
    }
    double f64() {
        if (pos + 8 > d.size()) return ok = false, 0.0;
        uint64_t b = 0;
        for (int i = 0; i < 8; ++i) b = (b << 8) | d[pos + i];
        pos += 8;
        double v;
        std::memcpy(&v, &b, 8);
        return v;
    }
    float f32() {
        const uint32_t b = u32();
        float v;
        std::memcpy(&v, &b, 4);
        return v;
    }
};

struct GainMap {
    uint32_t top = 0, left = 0, bottom = 0, right = 0, plane = 0, planes = 1, row_pitch = 1, col_pitch = 1;
    uint32_t nv = 0, nh = 0, mp = 1;
    double sv = 0, sh = 0, ov = 0, oh = 0;
    std::vector<double> gains;  // [V][H][mp]

    // Support point and weight in one direction (vertical: n = nv, s = sv, o = ov; horizontal accordingly)
    struct Axis {
        int i0, i1;
        double t;
    };
    static Axis axis(double rel, double s, double o, uint32_t n) {
        const double f = s != 0.0 ? std::clamp((rel - o) / s, 0.0, double(n - 1)) : 0.0;
        const int i0 = std::min(int(std::floor(f)), std::max(int(n) - 2, 0));
        return {i0, std::min(i0 + 1, int(n) - 1), f - i0};
    }
    Axis row_axis(double rel_v) const { return axis(rel_v, sv, ov, nv); }
    Axis col_axis(double rel_h) const { return axis(rel_h, sh, oh, nh); }
    double value(const Axis& v, const Axis& h, uint32_t p) const {
        p = std::min(p, mp - 1);
        auto g = [&](int vi, int hi) { return gains[(size_t(vi) * nh + hi) * mp + p]; };
        return (g(v.i0, h.i0) * (1 - h.t) + g(v.i0, h.i1) * h.t) * (1 - v.t) +
               (g(v.i1, h.i0) * (1 - h.t) + g(v.i1, h.i1) * h.t) * v.t;
    }
    double value(double rel_v, double rel_h, uint32_t p) const { return value(row_axis(rel_v), col_axis(rel_h), p); }
};

bool parse_gain_map(const Opcode& op, GainMap& gm) {
    Be r{op.params};
    gm.top = r.u32();
    gm.left = r.u32();
    gm.bottom = r.u32();
    gm.right = r.u32();
    gm.plane = r.u32();
    gm.planes = r.u32();
    gm.row_pitch = std::max(1u, r.u32());
    gm.col_pitch = std::max(1u, r.u32());
    gm.nv = r.u32();
    gm.nh = r.u32();
    gm.sv = r.f64();
    gm.sh = r.f64();
    gm.ov = r.f64();
    gm.oh = r.f64();
    gm.mp = std::max(1u, r.u32());
    // Each factor individually and the product step by step limited: 2^22 · 2^22 · 2^20 overflowed to 0 in size_t,
    // gains stayed empty and value() read from the empty vector (audit 2026-11-26)
    constexpr uint64_t kMaxGains = 1u << 24;
    if (!r.ok || gm.nv == 0 || gm.nh == 0 || gm.nv > kMaxGains || gm.nh > kMaxGains || gm.mp > kMaxGains ||
        uint64_t(gm.nv) * gm.nh > kMaxGains || uint64_t(gm.nv) * gm.nh * gm.mp > kMaxGains)
        return false;
    // non-finite spacings gave int(NaN) at the support point
    if (!std::isfinite(gm.sv) || !std::isfinite(gm.sh) || !std::isfinite(gm.ov) || !std::isfinite(gm.oh)) return false;
    gm.gains.resize(size_t(gm.nv) * gm.nh * gm.mp);
    for (double& g : gm.gains) g = r.f32();
    return r.ok && std::all_of(gm.gains.begin(), gm.gains.end(), [](double g) { return std::isfinite(g); });
}

// Does a map with start and spacing cover this Bayer position (0/1)? (like dng_opcodes._covers)
bool covers(uint32_t pitch, uint32_t start, int pos) {
    if (pitch == 1 || pitch % 2 == 1) return true;
    return ((pos - int(start)) % 2 + 2) % 2 == 0;
}

// Catmull-Rom weights of the four taps x0 − 1 … x0 + 2 at the fraction t (docs/49 RAW-06; lab dng_opcodes.catmull_rom)
void catmull_rom(double t, double wt[4]) {
    const double t2 = t * t, t3 = t2 * t;
    wt[0] = 0.5 * (-t3 + 2.0 * t2 - t);
    wt[1] = 0.5 * (3.0 * t3 - 5.0 * t2 + 2.0);
    wt[2] = 0.5 * (-3.0 * t3 + 4.0 * t2 + t);
    wt[3] = 0.5 * (t3 - t2);
}

void apply_warp(std::vector<float>& rgb, int w, int h, const Opcode& op) {
    Be r{op.params};
    const uint32_t n = r.u32();
    if (!r.ok || n == 0 || n > 16) return;
    std::vector<double> k(size_t(n) * 6);
    for (double& v : k) v = r.f64();
    const double cxr = r.f64(), cyr = r.f64();
    if (!r.ok || !std::isfinite(cxr) || !std::isfinite(cyr)) return;
    for (double v : k)
        if (!std::isfinite(v)) return;  // non-finite coefficients: discard the opcode
    const double cx = cxr * w, cy = cyr * h;
    double m = 0.0;
    for (const auto& [x, y] : {std::pair{0.0, 0.0}, {double(w), 0.0}, {0.0, double(h)}, {double(w), double(h)}})
        m = std::max(m, std::hypot(cx - x, cy - y));
    // One pass for all three colors into one output buffer instead of one plane per color with writing back
    // on one thread; with equal coefficients (no lateral CA) compute once per pixel. Bit-identical.
    // On the Pixel about 50 ms less; memory as with denoising (12 bytes more per pixel).
    const double* q[3];
    for (int c = 0; c < 3; ++c) q[c] = &k[size_t(std::min<uint32_t>(uint32_t(c), n - 1)) * 6];
    const bool same = std::equal(q[0], q[0] + 6, q[1]) && std::equal(q[0], q[0] + 6, q[2]);
    std::vector<float> out(rgb.size());
    parallel_rows(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y)
            for (int x = 0; x < w; ++x) {
                const double dx = (x + 0.5 - cx) / m, dy = (y + 0.5 - cy) / m;
                const double r2 = dx * dx + dy * dy;
                int xi[4] = {}, yi[4] = {};
                double wx[4] = {}, wy[4] = {};
                for (int c = 0; c < 3; ++c) {
                    if (c == 0 || !same) {
                        const double* qc = q[c];
                        const double f = qc[0] + r2 * (qc[1] + r2 * (qc[2] + r2 * qc[3]));
                        double sx = cx + m * (f * dx + 2 * qc[4] * dx * dy + qc[5] * (r2 + 2 * dx * dx)) - 0.5;
                        double sy = cy + m * (f * dy + qc[4] * (r2 + 2 * dy * dy) + 2 * qc[5] * dx * dy) - 0.5;
                        // like std::clamp, but NaN (inf · 0 with extreme coefficients) ends up at 0 instead of in int(NaN)
                        sx = sx > 0.0 ? std::min(sx, w - 1.0) : 0.0;
                        sy = sy > 0.0 ? std::min(sy, h - 1.0) : 0.0;
                        const int x0 = std::min(int(std::floor(sx)), w - 2);
                        const int yy0 = std::min(int(std::floor(sy)), h - 2);
                        // 4 × 4 Catmull-Rom instead of 2 × 2 bilinear: keeps fine detail at fractional offsets
                        // (docs/49 RAW-06); taps clamped to the image, negative lobes stay (linear float)
                        catmull_rom(sx - x0, wx);
                        catmull_rom(sy - yy0, wy);
                        for (int i = 0; i < 4; ++i) {
                            xi[i] = std::clamp(x0 - 1 + i, 0, w - 1);
                            yi[i] = std::clamp(yy0 - 1 + i, 0, h - 1);
                        }
                    }
                    double v = 0.0;
                    for (int j = 0; j < 4; ++j) {
                        const float* row = &rgb[size_t(yi[j]) * w * 3 + c];
                        double r = 0.0;
                        for (int i = 0; i < 4; ++i) r += wx[i] * row[size_t(xi[i]) * 3];
                        v += wy[j] * r;
                    }
                    out[(size_t(y) * w + x) * 3 + c] = float(v);
                }
            }
    });
    rgb.swap(out);
}

}  // namespace

bool parse_opcodes(const std::vector<uint8_t>& data, std::vector<Opcode>& out, std::string& error) {
    out.clear();
    if (data.size() < 4) return true;
    Be r{data};
    const uint32_t count = r.u32();
    if (count > kMaxOpcodes) return error = "Opcode list too long", false;
    for (uint32_t i = 0; i < count; ++i) {
        Opcode op;
        op.id = r.u32();
        r.u32();  // DNG version
        op.flags = r.u32();
        const uint32_t n = r.u32();
        if (!r.ok || r.pos + n > data.size()) return error = "Opcode list corrupt", false;
        op.params.assign(data.begin() + long(r.pos), data.begin() + long(r.pos + n));
        r.pos += n;
        out.push_back(std::move(op));
    }
    return true;
}

void bad_pixel_values(const uint16_t* img, int w, int h, const std::vector<Opcode>& ops,
                      std::unordered_map<size_t, double>& replace) {
    const size_t img_size = size_t(w) * h;
    std::vector<uint8_t> bad;
    size_t marked = 0;
    auto mark = [&](size_t i) {
        if (bad.empty()) bad.assign(size_t(w) * h, 0);
        marked += !bad[i];
        bad[i] = 1;
    };
    uint64_t budget = kAreaBudget * img_size;  // area that the opcodes together may still process
    auto take = [&](uint64_t area) {
        if (area > budget) return false;
        budget -= area;
        return true;
    };
    for (const Opcode& op : ops) {
        Be r{op.params};
        if (op.id == kFixBadConstant) {
            const uint32_t c = r.u32();
            if (!r.ok || !take(img_size)) continue;
            // If the value hits more than 1/64 of the image, it is not an error value (e.g. 0 at black): skip the opcode,
            // otherwise the replacement-value map would grow to millions of entries
            if (c > 0xFFFF || size_t(std::count(img, img + img_size, uint16_t(c))) > img_size / 64) continue;
            for (size_t i = 0; i < img_size; ++i)
                if (img[i] == c) mark(i);
        } else if (op.id == kFixBadList) {
            r.u32();  // Bayer phase
            const uint32_t npts = r.u32(), nrects = r.u32();
            for (uint32_t k = 0; k < npts && r.ok; ++k) {
                const uint32_t y = r.u32(), x = r.u32();
                if (r.ok && y < uint32_t(h) && x < uint32_t(w)) mark(size_t(y) * w + x);
            }
            for (uint32_t k = 0; k < nrects && r.ok; ++k) {
                const uint32_t t = r.u32(), l = r.u32(), b = r.u32(), rr = r.u32();
                if (!r.ok) break;
                const uint64_t rows = std::min(b, uint32_t(h)) > t ? std::min(b, uint32_t(h)) - t : 0;
                const uint64_t cols = std::min(rr, uint32_t(w)) > l ? std::min(rr, uint32_t(w)) - l : 0;
                if (!take(rows * cols)) break;
                for (uint32_t y = t; y < std::min(b, uint32_t(h)); ++y)
                    for (uint32_t x = l; x < std::min(rr, uint32_t(w)); ++x) mark(size_t(y) * w + x);
            }
        }
    }
    // More than 1/64 of the image marked (like FixBadConstant): no real defect list; the replacement-value map would grow
    // to tens of millions of entries (GBs). Skip all replacements.
    if (bad.empty() || marked > img_size / 64) return;
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) {
            const size_t i = size_t(y) * w + x;
            if (!bad[i]) continue;
            double s = 0.0;
            int n = 0;
            for (const auto& [dy, dx] : {std::pair{-2, 0}, {2, 0}, {0, -2}, {0, 2}}) {
                const int yy = y + dy, xx = x + dx;
                if (yy >= 0 && yy < h && xx >= 0 && xx < w && !bad[size_t(yy) * w + xx]) {
                    s += img[size_t(yy) * w + xx];
                    ++n;
                }
            }
            if (n) replace[i] = s / n;
        }
}

void apply_gain_maps_cfa(std::vector<float>& rgb, int w, int h, const int pattern[2][2], const std::vector<Opcode>& ops) {
    std::vector<GainMap> maps;
    // Effort per map: every pixel checks it for each covered Bayer position (even spacing: 1 of 2 per direction)
    uint64_t budget = kAreaBudget * uint64_t(w) * uint64_t(h) * 4;  // in quarter pixels
    for (const Opcode& op : ops) {
        GainMap gm;
        if (op.id == kGainMap && parse_gain_map(op, gm)) {
            const uint64_t cost = uint64_t(w) * uint64_t(h) * (gm.row_pitch % 2 ? 2 : 1) * (gm.col_pitch % 2 ? 2 : 1);
            if (cost > budget) continue;
            budget -= cost;
            maps.push_back(std::move(gm));
        }
    }
    if (maps.empty()) return;
    // per Bayer position the maps that cover it
    std::vector<const GainMap*> at[2][2];
    for (int py = 0; py < 2; ++py)
        for (int px = 0; px < 2; ++px)
            for (const GainMap& gm : maps)
                if (covers(gm.row_pitch, gm.top, py) && covers(gm.col_pitch, gm.left, px)) at[py][px].push_back(&gm);
    // Precompute support points and weights of the gain maps once per column for the image and once per row
    // instead of four times per pixel; same computation in the same order, hence bit-identical.
    std::vector<std::vector<GainMap::Axis>> cols(maps.size());
    for (size_t m = 0; m < maps.size(); ++m) {
        cols[m].resize(size_t(w));
        for (int x = 0; x < w; ++x) cols[m][size_t(x)] = maps[m].col_axis(double(x) / w);
    }
    parallel_rows(h, [&](int y0, int y1) {
        std::vector<GainMap::Axis> rows(maps.size());
        for (int y = y0; y < y1; ++y) {
            const double rv = double(y) / h;
            for (size_t m = 0; m < maps.size(); ++m) rows[m] = maps[m].row_axis(rv);
            for (int x = 0; x < w; ++x) {
                double g[2][2];
                for (int py = 0; py < 2; ++py)
                    for (int px = 0; px < 2; ++px) {
                        // check the range at the Bayer site of this position in the 2×2 block, not at the pixel itself
                        const uint32_t ys = (uint32_t(y) & ~1u) + uint32_t(py), xs = (uint32_t(x) & ~1u) + uint32_t(px);
                        double v = 1.0;
                        for (const GainMap* gm : at[py][px])
                            if (ys >= gm->top && ys < gm->bottom && xs >= gm->left && xs < gm->right) {
                                const size_t m = size_t(gm - maps.data());
                                v *= gm->value(rows[m], cols[m][size_t(x)], 0);
                            }
                        g[py][px] = v;
                    }
                for (int c = 0; c < 3; ++c) {
                    double s = 0.0;
                    int n = 0;
                    for (int py = 0; py < 2; ++py)
                        for (int px = 0; px < 2; ++px)
                            if (pattern[py][px] == c) {
                                s += g[py][px];
                                ++n;
                            }
                    float& v = rgb[(size_t(y) * w + x) * 3 + c];
                    v = float(double(v) * (s / n));
                }
            }
        }
    });
}

void apply_list3(std::vector<float>& rgb, int w, int h, const std::vector<Opcode>& ops) {
    uint64_t budget = kAreaBudget * uint64_t(w) * uint64_t(h);  // area that the opcodes together may still process
    auto take = [&](uint64_t area) {
        if (area > budget) return false;
        budget -= area;
        return true;
    };
    for (const Opcode& op : ops) {
        if (op.id == kGainMap) {
            GainMap gm;
            if (!parse_gain_map(op, gm)) continue;
            // one pass over the width per affected row
            const uint64_t rows = std::min(gm.bottom, uint32_t(h)) > gm.top ? std::min(gm.bottom, uint32_t(h)) - gm.top : 0;
            if (!take((rows + gm.row_pitch - 1) / gm.row_pitch * uint64_t(w))) continue;
            parallel_rows(h, [&](int y0, int y1) {
                for (int y = y0; y < y1; ++y) {
                    if (uint32_t(y) < gm.top || uint32_t(y) >= gm.bottom || (uint32_t(y) - gm.top) % gm.row_pitch) continue;
                    for (int x = 0; x < w; ++x) {
                        if (uint32_t(x) < gm.left || uint32_t(x) >= gm.right || (uint32_t(x) - gm.left) % gm.col_pitch)
                            continue;
                        for (uint32_t i = 0; i < gm.planes; ++i) {
                            const uint32_t c = gm.plane + i;
                            if (c >= 3) break;
                            float& v = rgb[(size_t(y) * w + x) * 3 + c];
                            v = float(double(v) * gm.value(double(y) / h, double(x) / w, i));
                        }
                    }
                }
            });
        } else if (op.id == kWarpRectilinear) {
            if (take(uint64_t(w) * uint64_t(h))) apply_warp(rgb, w, h, op);
        }
    }
}

}  // namespace nlg::develop
