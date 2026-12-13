#include "develop/merge.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cmath>
#include <cstring>
#include <fstream>
#include <functional>
#include <future>
#include <thread>

#include "develop/denoise.h"
#include "util/parallel.h"
#include "develop/raw.h"
#include "develop/tiff_write.h"

namespace nlg::develop {
namespace {

constexpr int kTile = 16;  // Quads
constexpr int kLevels = 4;
// Minimum side in raw pixels: smaller images yield size 0 on the topmost of the 4 pyramid levels
// (clamp(x, 0, -1))
constexpr int kMinSide = 32;
constexpr int kSearchCoarse = 4, kSearchFine = 1, kSearchLocal = 2;
// Large sensors (long side above 6000 raw pixels, e.g. 50 MP): the same hand movement is twice as many pixels, so the
// coarsest global search goes to ±8 steps (docs/49 RAW-16; lab merge.SEARCH_COARSE_LARGE)
constexpr int kSearchCoarseLarge = 8, kLargeSide = 6000;
constexpr double kRobust = 8.0;
constexpr double kPi = 3.14159265358979323846;

// Timing of the merge steps (NLG_MERGE_TIMING=1, for measurements only)
struct StepTimer {
    bool on = std::getenv("NLG_MERGE_TIMING") != nullptr;
    std::chrono::steady_clock::time_point t = std::chrono::steady_clock::now();
    void lap(const char* what) {
        if (!on) return;
        const auto now = std::chrono::steady_clock::now();
        std::fprintf(stderr, "      %-22s %6.0f ms\n", what, std::chrono::duration<double, std::milli>(now - t).count());
        t = now;
    }
};
// HDR (lab hdr.py)
// At most this many DNGs of the exposure bracket are read and unpacked at the same time; each reader additionally holds
// file and 16-bit raw image (at 50 MP a few 100 MB), all frames end up in memory together anyway.
constexpr int kBracketReaders = 2;
constexpr double kSat = 0.95, kBlendLo = 0.80, kOverlapMin = 0.25, kSignificant = 0.5, kHeadroom = 0.98;

// Calls read(k) for k = 0 … n−1 on at most kBracketReaders threads. With std::async an exception (bad_alloc) reaches
// the caller instead of std::terminate, and if starting a reader fails, the readers already running are waited for.
void read_parallel(size_t n, const std::function<void(size_t)>& read) {
    std::atomic<size_t> next{0};
    std::vector<std::future<void>> readers;
    readers.reserve(size_t(kBracketReaders));
    for (size_t i = 0; i < std::min(n, size_t(kBracketReaders)); ++i)
        readers.push_back(std::async(std::launch::async, [&] {
            NoSpawnScope helper;  // RAW-15: no thread start per section while the other reader holds the pool
            try {
                for (size_t k; (k = next++) < n;) read(k);
            } catch (...) {
                next = n;  // the other reader stops too
                throw;
            }
        }));
    for (auto& r : readers) r.get();
}

// Weight of a frame against the reference (lab merge: ROBUST): var_d = msd = 0 (equal tiles, noise 0) gives 1 instead of 0/0
inline double robust_weight(double var_d, double msd) {
    const double den = kRobust * var_d + std::max(msd - var_d, 0.0);
    return den > 0.0 ? kRobust * var_d / den : 1.0;
}

// Index clamped to [0, n) without changing the Bayer phase (lab merge._clamp_same_phase)
inline int clamp_same_phase(int i, int n) {
    const int c = std::clamp(i, 0, n - 1);
    return ((c - i) & 1) ? (c == 0 ? 1 : c - 1) : c;
}

struct Plane {
    int w = 0, h = 0;
    std::vector<double> d;
    double at(int y, int x) const { return d[size_t(std::clamp(y, 0, h - 1)) * w + std::clamp(x, 0, w - 1)]; }
};

Plane quads(const std::vector<float>& cfa, int w, int h) {
    Plane p;
    p.w = w / 2;
    p.h = h / 2;
    p.d.resize(size_t(p.w) * p.h);
    parallel_rows(p.h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y)
            for (int x = 0; x < p.w; ++x) {
                const size_t i = size_t(2 * y) * w + 2 * x;
                p.d[size_t(y) * p.w + x] = 0.25 * ((double(cfa[i]) + cfa[i + 1]) + cfa[i + w] + cfa[i + w + 1]);
            }
    });
    return p;
}

Plane down(const Plane& s) {
    Plane p;
    p.w = s.w / 2;
    p.h = s.h / 2;
    p.d.resize(size_t(p.w) * p.h);
    parallel_rows(p.h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y)
            for (int x = 0; x < p.w; ++x) {
                const size_t i = size_t(2 * y) * s.w + 2 * x;
                p.d[size_t(y) * p.w + x] = 0.25 * (s.d[i] + s.d[i + 1] + s.d[i + s.w] + s.d[i + s.w + 1]);
            }
    });
    return p;
}

// Copies the region hh × ww of the plane from (y, x) into a reused buffer; outside it the edge of
// Plane::at applies. No allocation per tile: the threads otherwise fought over the allocator, on the Pixel the merge
// with 8 threads was slower than with one.
const std::vector<double>& patch_into(std::vector<double>& out, const Plane& p, int y, int x, int hh, int ww) {
    out.resize(size_t(hh) * ww);
    if (y >= 0 && x >= 0 && y + hh <= p.h && x + ww <= p.w) {
        for (int i = 0; i < hh; ++i) std::copy_n(&p.d[size_t(y + i) * p.w + x], ww, &out[size_t(i) * ww]);
    } else {
        for (int i = 0; i < hh; ++i)
            for (int j = 0; j < ww; ++j) out[size_t(i) * ww + j] = p.at(y + i, x + j);
    }
    return out;
}

double median(std::vector<double> v) {  // like numpy.median
    const size_t n = v.size(), mid = n / 2;
    std::nth_element(v.begin(), v.begin() + long(mid), v.end());
    const double hi = v[mid];
    if (n % 2) return hi;
    return 0.5 * (*std::max_element(v.begin(), v.begin() + long(mid)) + hi);
}

struct Shift {
    int dy = 0, dx = 0;
};

// Cost of the shift (dy, dx) of the patch ref (hh × ww from (y, x)) in alt. Stops after the row in which the cost
// exceeds limit (summands are never negative: the shift can no longer win). inside: the patch lies in alt for every
// shift of the search window, read without edge handling per access (same values, same order).
inline double shift_cost(const std::vector<double>& ref, int hh, int ww, const Plane& alt, int y, int x, int dy, int dx,
                         bool l1, double cap, bool inside, double limit) {
    double cost = 0.0;
    for (int i = 0; i < hh; ++i) {
        const double* rr = &ref[size_t(i) * ww];
        if (inside) {
            const double* ar = &alt.d[size_t(y + dy + i) * alt.w + x + dx];
            for (int j = 0; j < ww; ++j) {
                double d = std::fabs(ar[j] - rr[j]);
                if (cap > 0) d = std::min(d, cap);
                cost += l1 ? d : d * d;
            }
        } else {
            for (int j = 0; j < ww; ++j) {
                double d = std::fabs(alt.at(y + dy + i, x + dx + j) - rr[j]);
                if (cap > 0) d = std::min(d, cap);
                cost += l1 ? d : d * d;
            }
        }
        if (cost > limit) break;
    }
    return cost;
}

// Search window ±r around (cy, cx) entirely in the image
inline bool window_inside(const Plane& alt, int hh, int ww, int y, int x, int cy, int cx, int r) {
    return y + cy - r >= 0 && x + cx - r >= 0 && y + cy + r + hh <= alt.h && x + cx + r + ww <= alt.w;
}

// Choice among the shifts in search order: smaller cost, on a tie the smaller |dy| + |dx|
struct BestShift {
    bool have = false;
    double cost = 0;
    int m = 0;
    Shift s;
    void offer(double c, int dy, int dx) {
        const int mm = std::abs(dy) + std::abs(dx);
        if (!have || c < cost || (c == cost && mm < m)) {
            have = true;
            cost = c;
            m = mm;
            s = {dy, dx};
        }
    }
};

// Best shift in the window ±r around (cy, cx) (lab merge._search)
Shift search(const std::vector<double>& ref, int hh, int ww, const Plane& alt, int y, int x, int cy, int cx, int r,
             bool l1, double cap) {
    BestShift best;
    best.s = {cy, cx};
    const bool inside = window_inside(alt, hh, ww, y, x, cy, cx, r);
    for (int dy = cy - r; dy <= cy + r; ++dy)
        for (int dx = cx - r; dx <= cx + r; ++dx) {
            const double cost = shift_cost(ref, hh, ww, alt, y, x, dy, dx, l1, cap, inside,
                                           best.have ? best.cost : HUGE_VAL);
            if (best.have && cost > best.cost) continue;
            best.offer(cost, dy, dx);
        }
    return best.s;
}

Shift global_shift(const std::vector<Plane>& pr, const std::vector<Plane>& pa) {
    int sy = 0, sx = 0;
    for (int lev = kLevels - 1; lev >= 0; --lev) {
        const Plane& img = pr[size_t(lev)];
        const Plane& alt = pa[size_t(lev)];
        const int y = img.h / 4, x = img.w / 4, hh = std::max(img.h / 2, 1), ww = std::max(img.w / 2, 1);
        const bool large = 2 * std::max(pr[0].w, pr[0].h) > kLargeSide;  // level 0 = quads, 2 raw pixels each
        const int r = lev == kLevels - 1 ? (large ? kSearchCoarseLarge : kSearchCoarse) : kSearchFine;
        std::vector<double> ref;
        patch_into(ref, img, y, x, hh, ww);
        std::vector<double> diff(ref.size());
        for (int i = 0; i < hh; ++i)
            for (int j = 0; j < ww; ++j)
                diff[size_t(i) * ww + j] = std::fabs(alt.at(y + sy + i, x + sx + j) - ref[size_t(i) * ww + j]);
        const double cap = std::max(3.0 * median(std::move(diff)), 1e-9);
        // Candidates in parallel with full cost, then chosen in search order: same result as search (a shift skipped
        // there early has a larger cost than the best and does not win here either)
        const int side = 2 * r + 1, n = side * side;
        const bool inside = window_inside(alt, hh, ww, y, x, sy, sx, r);
        std::vector<double> cost(static_cast<size_t>(n));
        parallel_rows(n, [&](int k0, int k1) {
            for (int k = k0; k < k1; ++k)
                cost[size_t(k)] = shift_cost(ref, hh, ww, alt, y, x, sy + k / side - r, sx + k % side - r, true, cap,
                                             inside, HUGE_VAL);
        }, 1);
        BestShift best;
        for (int k = 0; k < n; ++k) best.offer(cost[size_t(k)], sy + k / side - r, sx + k % side - r);
        const Shift s = best.s;
        sy = s.dy;
        sx = s.dx;
        if (lev) {
            sy *= 2;
            sx *= 2;
        }
    }
    return {sy, sx};
}

// Pyramid of kLevels levels, level 0 = q
std::vector<Plane> pyramid(Plane q) {
    std::vector<Plane> p;
    p.reserve(kLevels);
    p.push_back(std::move(q));
    for (int l = 1; l < kLevels; ++l) p.push_back(down(p.back()));
    return p;
}

// Shifts in quads per tile (lab merge.align) from finished pyramids pr and pa. global receives, if not
// nullptr, the global shift. pr is only read and may be the same for all frames.
std::vector<Shift> align(const std::vector<Plane>& pr, const std::vector<Plane>& pa, int ty, int tx,
                         Shift* global = nullptr) {
    const Plane &ref_q = pr[0], &alt_q = pa[0];
    const Shift g = global_shift(pr, pa);
    if (global) *global = g;
    const int step = kTile / 2;
    std::vector<Shift> out(size_t(ty) * tx);
    // Tiles are independent: tile rows in parallel (result per tile as in serial)
    parallel_rows(ty, [&](int j0, int j1) {
    std::vector<double> buf;  // per thread
    for (int j = j0; j < j1; ++j)
        for (int i = 0; i < tx; ++i) {
            const int size1 = kTile / 2;
            const int cy1 = (j * step + kTile / 2) / 2, cx1 = (i * step + kTile / 2) / 2;
            const int y1 = cy1 - size1 / 2, x1 = cx1 - size1 / 2;
            // Python: gy // 2 rounds down (also for negative values)
            auto fdiv2 = [](int v) { return v >= 0 ? v / 2 : -((-v + 1) / 2); };
            Shift s = search(patch_into(buf, pr[1], y1, x1, size1, size1), size1, size1, pa[1], y1, x1, fdiv2(g.dy),
                             fdiv2(g.dx), kSearchLocal, true, -1.0);
            const int y0 = j * step, x0 = i * step;
            s = search(patch_into(buf, ref_q, y0, x0, kTile, kTile), kTile, kTile, alt_q, y0, x0, 2 * s.dy, 2 * s.dx,
                       kSearchFine, false, -1.0);
            out[size_t(j) * tx + i] = s;
        }
    }, 1);
    return out;
}

// --- Writing DNG (lab raw.write_merged_dng) -----------------------------------------------------------------

using Entry = TiffEntry;

template <typename T>
void put(std::vector<uint8_t>& b, T v) {
    const size_t n = b.size();
    b.resize(n + sizeof(T));
    std::memcpy(b.data() + n, &v, sizeof(T));  // little endian (Android)
}

Entry e_long(int tag, std::vector<uint32_t> v) {
    Entry e{tag, 4, uint32_t(v.size()), {}};
    for (uint32_t x : v) put(e.payload, x);
    return e;
}
Entry e_short(int tag, std::vector<uint16_t> v) {
    Entry e{tag, 3, uint32_t(v.size()), {}};
    for (uint16_t x : v) put(e.payload, x);
    return e;
}
Entry e_bytes(int tag, int type, const std::vector<uint8_t>& v) { return Entry{tag, type, uint32_t(v.size()), v}; }
Entry e_double(int tag, const std::vector<double>& v) {
    Entry e{tag, 12, uint32_t(v.size()), {}};
    for (double x : v) put(e.payload, x);
    return e;
}

std::vector<uint8_t> opcode_list(const std::vector<Opcode>& ops) {  // like dng_opcodes.build_list
    std::vector<uint8_t> b;
    auto be = [&](uint32_t v) {
        for (int s = 24; s >= 0; s -= 8) b.push_back(uint8_t(v >> s));
    };
    be(uint32_t(ops.size()));
    for (const Opcode& op : ops) {
        be(op.id);
        be(0x01030000);
        be(op.flags);
        be(uint32_t(op.params.size()));
        b.insert(b.end(), op.params.begin(), op.params.end());
    }
    return b;
}

Entry e_rational(int tag, double v) {  // positive, below 42 (exposure time in s)
    Entry e{tag, 5, 1, {}};
    put(e.payload, uint32_t(std::llround(v * 1e8)));
    put(e.payload, uint32_t(100000000));
    return e;
}
Entry e_srational(int tag, double v) {  // like lab: (round(v · 10⁶), 10⁶)
    Entry e{tag, 10, 1, {}};
    put(e.payload, int32_t(std::llround(v * 1e6)));
    put(e.payload, int32_t(1000000));
    return e;
}

// Black level of merged DNGs, same as lab raw.MERGED_BLACK. With black 0 negative noise was clipped on saving;
// that lifted dark areas, and the white balance gains turned them magenta.
constexpr double kMergedBlack = 4096.0;

// Normalized value (black 0, white 1) → 16 bit with black kMergedBlack and white 65535, like lab raw.encode_merged;
// values below black are preserved
uint16_t encode_merged(double v) {
    return uint16_t(std::clamp(std::nearbyint(kMergedBlack + v * (65535.0 - kMergedBlack)), 0.0, 65535.0));
}

bool write_merged(const std::string& path, const std::vector<uint16_t>& cfa, const RawImage& ref,
                  const std::vector<double>& noise, std::string& error, const std::vector<Entry>& extra = {}) {
    const int w = ref.width, h = ref.height;
    std::vector<Entry> entries = {
        e_long(254, {0}), e_long(256, {uint32_t(w)}), e_long(257, {uint32_t(h)}), e_short(258, {16}), e_short(259, {1}),
        e_short(262, {32803}), e_short(277, {1}), e_short(284, {1}), e_short(33421, {2, 2}),
        e_bytes(33422, 1, {uint8_t(ref.pattern[0][0]), uint8_t(ref.pattern[0][1]), uint8_t(ref.pattern[1][0]),
                           uint8_t(ref.pattern[1][1])}),
        e_short(50713, {1, 1}), e_long(50714, {uint32_t(kMergedBlack)}), e_long(50717, {65535}),
        e_long(50719, {uint32_t(ref.crop_x), uint32_t(ref.crop_y)}),
        e_long(50720, {uint32_t(ref.crop_w), uint32_t(ref.crop_h)}), e_double(51041, noise),
        e_long(273, {0}), e_long(278, {uint32_t(h)}), e_long(279, {uint32_t(cfa.size() * 2)}),
    };
    if (!ref.opcodes2.empty()) entries.push_back(e_bytes(51009, 7, opcode_list(ref.opcodes2)));
    if (!ref.opcodes3.empty()) entries.push_back(e_bytes(51022, 7, opcode_list(ref.opcodes3)));
    for (const Entry& e : extra) entries.push_back(e);
    for (int tag : {271, 272, 274, 50706, 50708, 50721, 50722, 50723, 50724, 50727, 50728, 50778, 50779, 50964, 50965}) {
        auto it = ref.tags.find(tag);
        if (it == ref.tags.end()) continue;
        const auto& v = it->second;
        if (tag == 271 || tag == 272 || tag == 50708 || tag == 50706) {
            std::vector<uint8_t> b(v.size());
            for (size_t i = 0; i < v.size(); ++i) b[i] = uint8_t(v[i]);
            entries.push_back(e_bytes(tag, tag == 50706 ? 1 : 2, b));
        } else if (tag == 274 || tag == 50778 || tag == 50779) {
            std::vector<uint16_t> s(v.size());
            for (size_t i = 0; i < v.size(); ++i) s[i] = uint16_t(v[i]);
            entries.push_back(e_short(tag, s));
        } else {
            entries.push_back(e_double(tag, v));
        }
    }
    std::vector<uint8_t> head = tiff_head(entries);
    for (Entry& e : entries)
        if (e.tag == 273) e = e_long(273, {uint32_t(head.size())});
    head = tiff_head(entries);
    std::ofstream f(path, std::ios::binary);
    if (!f) return error = "DNG not writable: " + path, false;
    f.write(reinterpret_cast<const char*>(head.data()), std::streamsize(head.size()));
    f.write(reinterpret_cast<const char*>(cfa.data()), std::streamsize(cfa.size() * 2));
    return bool(f) || (error = "DNG not fully written", false);
}

// Tile grid of the merges (lab merge.tile_extent, tile_window): tiles of 2·kTile raw pixels in steps of kTile with a
// raised-cosine window. The last tile row and column reach to the image border with weight 1 beyond 2·kTile, otherwise
// the rows and columns behind the last full tile keep the single reference frame.
class TileWindow {
public:
    TileWindow(int w, int h, int tx, int ty) : w_(w), h_(h), tx_(tx), ty_(ty), win_(size_t(kSize) + kTile, 1.0) {
        for (int i = 0; i < kSize; ++i) win_[size_t(i)] = 0.5 - 0.5 * std::cos(2 * kPi * (i + 0.5) / kSize);
    }
    double operator()(int a) const { return win_[size_t(a)]; }  // a = position in the tile, a < 3·kTile (win_ is 1 beyond 2·kTile)
    int width(int i) const { return i == tx_ - 1 ? w_ - i * kTile : kSize; }
    int height(int j) const { return j == ty_ - 1 ? h_ - j * kTile : kSize; }
    // Calls fn(y, a, j) for every tile row j that covers row y (a = position in the tile), in ascending order
    template <class Fn> void rows(int y, const Fn& fn) const {
        for (int j = std::max(0, y / kTile - 1); j <= std::min(ty_ - 1, y / kTile); ++j)
            if (y - j * kTile < kSize) fn(y, y - j * kTile, j);
        if (ty_ > 0 && y >= (ty_ - 1) * kTile + kSize) fn(y, y - (ty_ - 1) * kTile, ty_ - 1);
    }

private:
    static constexpr int kSize = 2 * kTile;
    int w_, h_, tx_, ty_;
    std::vector<double> win_;
};

// Noise of the single image (lab merge.noise_for_merge): mean from NoiseProfile, otherwise from same-color neighbors;
// pairs: S, O per color for the result
void frame_noise(const RawImage& img, double& s, double& o, std::vector<double>* pairs) {
    const int w = img.width, h = img.height;
    const auto model = noise_model(img.tags, img.pattern);
    s = 0;
    o = 0;
    if (pairs) pairs->clear();
    if (model) {
        for (int c = 0; c < 3; ++c) s += model->s[c] / 3.0, o += model->o[c] / 3.0;
        if (pairs)
            for (int c = 0; c < 3; ++c) pairs->push_back(model->s[c]), pairs->push_back(model->o[c]);
        return;
    }
    // Median over a regular sample like the denoiser (docs/49 RAW-17): a full copy cost 8 B/pixel on one thread. The lab
    // takes the full median; files without NoiseProfile may differ slightly (camera frames have a profile).
    const int dw = w - 2;
    const double sigma = median_sampled(dw, h, [&](size_t j) {
        const size_t p = (j / size_t(dw)) * size_t(w) + j % size_t(dw);
        return std::fabs(img.cfa[p + 2] - img.cfa[p]);
    }) / 0.6745 / std::sqrt(2.0);
    o = std::max(sigma * sigma, 1e-12);
    if (pairs)
        for (int c = 0; c < 3; ++c) pairs->push_back(0.0), pairs->push_back(o);
}

}  // namespace

bool merge_dngs(const std::vector<std::string>& paths, int ref_index, const std::string& out_path, MergeInfo& info,
                std::string& error, int max_in_memory) {
    if (paths.empty() || ref_index < 0 || ref_index >= int(paths.size())) return error = "no frames", false;
    StepTimer timer;
    RawImage ref;
    if (!read_dng(paths[size_t(ref_index)], ref, error)) return false;
    if (ref.cfa.empty()) return error = "Merge needs CFA raw images (no LinearRaw)", false;
    if (ref.width < kMinSide || ref.height < kMinSide) return error = "Image too small (at least 32 × 32)", false;
    const int w = ref.width, h = ref.height;
    timer.lap("read reference");
    double s = 0, o = 0;
    std::vector<double> pairs;
    frame_noise(ref, s, o, &pairs);
    timer.lap("noise");
    const int size = 2 * kTile, step = kTile;  // raw pixels
    const int ty = h >= size ? (h - size) / step + 1 : 0, tx = w >= size ? (w - size) / step + 1 : 0;
    const size_t tiles = size_t(ty) * tx;
    // Build the reference pyramid once for all frames; align only reads it
    std::vector<Plane> ref_pyr = pyramid(quads(ref.cfa, w, h));
    std::vector<double> mean(tiles), den(tiles, 1.0), den2(tiles, 1.0);
    parallel_rows(ty, [&](int j0, int j1) {
        for (int j = j0; j < j1; ++j)
            for (int i = 0; i < tx; ++i) {
                double m = 0;
                for (int a = 0; a < size; ++a)
                    for (int b = 0; b < size; ++b) m += ref.cfa[size_t(j * step + a) * w + i * step + b];
                mean[size_t(j) * tx + i] = m / (size * size);
            }
    }, 1);
    std::vector<std::vector<Shift>> shifts(paths.size());
    std::vector<std::vector<double>> weights(paths.size());
    // If merge_in_memory applies: read all remaining frames once and simultaneously (formerly once per pass,
    // one after another: on the Pixel at 12 MP ≈ 85 ms per read); in memory ≈ 48 MB per frame
    auto check = [&](const RawImage& img, const std::string& err) -> bool {
        if (!err.empty()) return error = err, false;
        if (img.cfa.empty()) return error = "Merge needs CFA raw images (no LinearRaw)", false;
        if (img.width != w || img.height != h || std::memcmp(img.pattern, ref.pattern, sizeof ref.pattern) != 0)
            return error = "Burst frames differ in size or Bayer phase", false;
        return true;
    };
    const bool in_memory = merge_in_memory(paths.size(), size_t(w) * h, max_in_memory);
    std::vector<RawImage> frames(in_memory ? paths.size() : 0);
    if (in_memory) {
        std::vector<std::string> errs(paths.size());
        read_parallel(paths.size(), [&](size_t k) {
            if (int(k) != ref_index) read_dng(paths[k], frames[k], errs[k]);
        });
        for (size_t k = 0; k < paths.size(); ++k)
            if (int(k) != ref_index && !check(frames[k], errs[k])) return false;
        timer.lap("read frames");
    }
    // Long burst: frames in sequence, the next one is already being read while the current one is being computed
    struct Loaded {
        RawImage img;
        std::string err;
    };
    auto load = [&](size_t k) {
        return std::async(std::launch::async, [&paths, k] {
            NoSpawnScope helper;  // read-ahead next to the alignment: the main thread keeps the cores (RAW-15)
            Loaded l;
            read_dng(paths[k], l.img, l.err);
            return l;
        });
    };
    // Calls fn(k, frame) for all frames except the reference in ascending order
    auto for_frames = [&](const std::function<void(size_t, const RawImage&)>& fn) -> bool {
        if (in_memory) {
            for (size_t k = 0; k < paths.size(); ++k)
                if (int(k) != ref_index) fn(k, frames[k]);
            return true;
        }
        std::vector<size_t> order;
        for (size_t k = 0; k < paths.size(); ++k)
            if (int(k) != ref_index) order.push_back(k);
        std::future<Loaded> next = order.empty() ? std::future<Loaded>() : load(order[0]);
        for (size_t i = 0; i < order.size(); ++i) {
            Loaded cur = next.get();
            if (i + 1 < order.size()) next = load(order[i + 1]);
            if (!check(cur.img, cur.err)) {
                if (next.valid()) next.wait();
                return false;
            }
            fn(order[i], cur.img);
        }
        return true;
    };
    auto value = [&](const RawImage& img, int y, int x) {
        return double(img.cfa[size_t(clamp_same_phase(y, h)) * w + clamp_same_phase(x, w)]);
    };
    // Pass 1: alignment and weights per frame
    double wsum_all = 0;
    if (!for_frames([&](size_t k, const RawImage& alt) {
        shifts[k] = align(ref_pyr, pyramid(quads(alt.cfa, w, h)), ty, tx);
        weights[k].resize(tiles);
        // Tiles in parallel (own values per tile); the sum afterwards in tile order as in serial
        parallel_rows(int(tiles), [&](int t0, int t1) {
            for (size_t t = size_t(t0); t < size_t(t1); ++t) {
                Shift& sh = shifts[k][t];
                sh.dy *= 2;
                sh.dx *= 2;
                const int y = int(t / size_t(tx)) * step, x = int(t % size_t(tx)) * step;
                double msd = 0;
                // Shifted tile inside the image: row pointers without clamping (same values, docs/49 RAW-08)
                const int sy = y + sh.dy, sx = x + sh.dx;
                if (sy >= 0 && sx >= 0 && sy + size <= h && sx + size <= w) {
                    for (int a = 0; a < size; ++a) {
                        const float* s_row = &alt.cfa[size_t(sy + a) * w + sx];
                        const float* r_row = &ref.cfa[size_t(y + a) * w + x];
                        for (int b = 0; b < size; ++b) {
                            const double d = double(s_row[b]) - r_row[b];
                            msd += d * d;
                        }
                    }
                } else {
                    for (int a = 0; a < size; ++a)
                        for (int b = 0; b < size; ++b) {
                            const double d = value(alt, sy + a, sx + b) - ref.cfa[size_t(y + a) * w + x + b];
                            msd += d * d;
                        }
                }
                msd /= size * size;
                const double var_d = 2.0 * (s * std::max(mean[t], 0.0) + o);
                const double wk = robust_weight(var_d, msd);
                weights[k][t] = wk;
                den[t] += wk;
                den2[t] += wk * wk;
            }
        }, 256);
        for (size_t t = 0; t < tiles; ++t) wsum_all += weights[k][t];
        timer.lap("align frame");
    })) return false;
    std::vector<Plane>().swap(ref_pyr);
    // Pass 2: assemble tiles with a raised-cosine window
    const TileWindow win(w, h, tx, ty);
    std::vector<float> acc(size_t(w) * h, 0.0f), wsum(size_t(w) * h, 0.0f);
    // Per output row in parallel; per pixel the tiles come in the same order as in serial (tile row, then
    // column ascending), so the result stays the same. fn(y, a, j): row y lies in tile row j at position a.
    auto rows_of_tiles = [&](const std::function<void(int, int, int)>& fn) {
        parallel_rows(h, [&](int y0, int y1) {
            for (int y = y0; y < y1; ++y) win.rows(y, fn);
        });
    };
    rows_of_tiles([&](int y, int a, int j) {
        for (int i = 0; i < tx; ++i) {
            const size_t t = size_t(j) * tx + i;
            const int x = i * step;
            for (int b = 0; b < win.width(i); ++b) {
                const size_t p = size_t(y) * w + x + b;
                const double wn = win(a) * win(b);
                acc[p] = float(acc[p] + wn * ref.cfa[p] / den[t]);
                wsum[p] = float(wsum[p] + wn);
            }
        }
    });
    if (!for_frames([&](size_t k, const RawImage& alt) {
        rows_of_tiles([&](int y, int a, int j) {
            for (int i = 0; i < tx; ++i) {
                const size_t t = size_t(j) * tx + i;
                const int x = i * step;
                const Shift sh = shifts[k][t];
                const double f = weights[k][t] / den[t];
                const int sy = y + sh.dy, sx = x + sh.dx, n = win.width(i);
                float* row = &acc[size_t(y) * w + x];
                if (sy >= 0 && sx >= 0 && sy < h && sx + n <= w) {  // inside: without clamping, same values
                    const float* src = &alt.cfa[size_t(sy) * w + sx];
                    for (int b = 0; b < n; ++b) row[b] = float(row[b] + win(a) * win(b) * f * double(src[b]));
                } else {
                    for (int b = 0; b < n; ++b) row[b] = float(row[b] + win(a) * win(b) * f * value(alt, sy, sx + b));
                }
            }
        });
        if (in_memory) frames[k] = RawImage{};  // last read of this frame: free before out is allocated
    })) return false;
    timer.lap("assemble");
    std::vector<uint16_t> out(size_t(w) * h);
    parallel_rows(h, [&](int y0, int y1) {
        for (size_t p = size_t(y0) * w; p < size_t(y1) * w; ++p) {
            // Where the reference is clipped the true value is unknown: the mean with unclipped frames would fall
            // below kClip and escape the highlight reconstruction (colour fringes around lights, RAW-03)
            const double v = wsum[p] > 1e-12f && ref.cfa[p] < kClip ? double(acc[p]) / wsum[p] : double(ref.cfa[p]);
            out[p] = encode_merged(v);
        }
    });
    double neff = 0;
    for (size_t t = 0; t < tiles; ++t) neff += den[t] * den[t] / den2[t];
    info.width = w;
    info.height = h;
    info.frames = int(paths.size());
    info.n_eff = tiles ? neff / double(tiles) : 1.0;
    info.mean_weight = tiles && paths.size() > 1 ? wsum_all / double(tiles * (paths.size() - 1)) : 0.0;
    for (double& v : pairs) v /= info.n_eff;
    timer.lap("output");
    const bool ok = write_merged(out_path, out, ref, pairs, error);
    timer.lap("write DNG");
    return ok;
}

// --- Burst alignment (docs/50 C1) ----------------------------------------------------------------------------------

bool align_burst_dngs(const std::vector<std::string>& paths, int ref_index, std::vector<std::pair<int, int>>& shifts,
                      std::string& error) {
    shifts.assign(paths.size(), {0, 0});
    if (paths.empty() || ref_index < 0 || ref_index >= int(paths.size())) return error = "no frames", false;
    RawImage ref;
    if (!read_dng(paths[size_t(ref_index)], ref, error)) return false;
    if (ref.cfa.empty()) return error = "Alignment needs CFA raw images (no LinearRaw)", false;
    if (ref.width < kMinSide || ref.height < kMinSide) return error = "Image too small (at least 32 × 32)", false;
    const int w = ref.width, h = ref.height;
    const std::vector<Plane> ref_pyr = pyramid(quads(ref.cfa, w, h));
    ref = RawImage{};
    for (size_t k = 0; k < paths.size(); ++k) {
        if (int(k) == ref_index) continue;
        RawImage alt;
        if (!read_dng(paths[k], alt, error)) return false;
        if (alt.cfa.empty() || alt.width != w || alt.height != h)
            return error = "Burst frames differ in size or are not CFA raw images", false;
        const Shift q = global_shift(ref_pyr, pyramid(quads(alt.cfa, w, h)));
        const int dy = 2 * q.dy, dx = 2 * q.dx;  // whole quads: the Bayer phase stays
        shifts[k] = {dy, dx};
        if (dy == 0 && dx == 0) continue;  // already in place: file unchanged
        std::vector<uint16_t> out(size_t(w) * h);
        parallel_rows(h, [&](int y0, int y1) {
            for (int y = y0; y < y1; ++y)
                for (int x = 0; x < w; ++x)
                    out[size_t(y) * w + x] = encode_merged(
                        double(alt.cfa[size_t(clamp_same_phase(y + dy, h)) * w + clamp_same_phase(x + dx, w)]));
        });
        double s = 0, o = 0;
        std::vector<double> pairs;
        frame_noise(alt, s, o, &pairs);
        const std::string tmp = paths[k] + ".tmp";
        std::vector<Entry> exposure;  // time and ISO stay: the frames of the module sequence are matched with them
        const std::vector<double>&time = alt.tags[33434], &iso = alt.tags[34855];
        if (!time.empty() && !iso.empty()) exposure = {e_rational(33434, time[0]), e_short(34855, {uint16_t(iso[0])})};
        if (!write_merged(tmp, out, alt, pairs, error, exposure)) return false;
        if (std::rename(tmp.c_str(), paths[k].c_str()) != 0) {
            std::remove(tmp.c_str());
            return error = "cannot replace " + paths[k], false;
        }
    }
    return true;
}

// --- HDR merge of an exposure bracket (lab hdr.bracket_merge / bracket_merge_dngs) --------------------------------

bool merge_bracket_dngs(const std::vector<std::string>& paths, const std::vector<double>& exposures, int ref,
                        const std::string& out_path, bool blend_ref, BracketInfo& info, std::string& error) {
    const int n = int(paths.size());
    if (n == 0 || int(exposures.size()) != n || ref < 0 || ref >= n) return error = "no frames", false;
    std::vector<RawImage> img(static_cast<size_t>(n));
    {  // Read and unpack frames simultaneously (at most kBracketReaders readers)
        std::vector<std::string> errs(static_cast<size_t>(n));
        read_parallel(size_t(n), [&](size_t k) { read_dng(paths[k], img[k], errs[k]); });
        for (int k = 0; k < n; ++k) {
            if (!errs[size_t(k)].empty()) return error = errs[size_t(k)], false;
            if (img[size_t(k)].cfa.empty()) return error = "HDR merge needs CFA raw images (no LinearRaw)", false;
            if (exposures[size_t(k)] <= 0) return error = "exposure must be > 0", false;
        }
    }
    const RawImage& r0 = img[size_t(ref)];
    const int w = r0.width, h = r0.height, qw = w / 2, qh = h / 2;
    if (w < kMinSide || h < kMinSide) return error = "Image too small (at least 32 × 32)", false;
    for (const RawImage& im : img)
        if (im.width != w || im.height != h || std::memcmp(im.pattern, r0.pattern, sizeof r0.pattern) != 0)
            return error = "Frames differ in size or Bayer phase", false;
    if (!bracket_fits(size_t(n), size_t(w) * h))  // docs/49 RAW-07: the caller keeps the reference frame
        return error = "HDR merge: " + std::to_string(n) + " frames of " + std::to_string(w) + " × " + std::to_string(h) +
                       " need more than " + std::to_string(kBracketMaxBytes >> 20) + " MB", false;
    // Quad index clamped to the last quad row/column: with odd width/height (y/2)*qw + x/2 lay
    // behind the buffer
    auto qi = [&](int y, int x) { return size_t(std::min(y / 2, qh - 1)) * qw + std::min(x / 2, qw - 1); };
    // Per frame: scale, validity, variance and weight per quad (lab: _up(…) of the quad values)
    std::vector<double> scale(static_cast<size_t>(n));
    std::vector<std::vector<uint8_t>> valid(static_cast<size_t>(n));
    std::vector<std::vector<double>> var(static_cast<size_t>(n));
    for (int k = 0; k < n; ++k) {
        scale[size_t(k)] = exposures[size_t(ref)] / exposures[size_t(k)];
        double s = 0, o = 0;
        frame_noise(img[size_t(k)], s, o, nullptr);
        const std::vector<float>& c = img[size_t(k)].cfa;
        auto& v = valid[size_t(k)];
        auto& va = var[size_t(k)];
        v.resize(size_t(qw) * qh);
        va.resize(v.size());
        const double sk = scale[size_t(k)];
        parallel_rows(qh, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y)
            for (int x = 0; x < qw; ++x) {
                const size_t i = size_t(2 * y) * w + 2 * x, q = size_t(y) * qw + x;
                const double a = c[i], b = c[i + 1], cc = c[i + w], d = c[i + w + 1];
                const double m = 0.25 * (((a + b) + cc) + d);
                const double mx = std::max(std::max(a, b), std::max(cc, d));
                v[q] = mx < kSat;
                va[q] = sk * sk * (s * std::max(m, 0.0) + o);
            }
        });
    }
    // M3: remaining frames only near the white value of the reference; factor per quad of the reference, applied at the
    // position of the reference where the shifted frame contributes (otherwise all frames are missing at edges with camera shake)
    std::vector<double> alpha;
    if (blend_ref) {
        alpha.resize(size_t(qw) * qh);
        const std::vector<float>& c = r0.cfa;
        parallel_rows(qh, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y)
            for (int x = 0; x < qw; ++x) {
                const size_t i = size_t(2 * y) * w + 2 * x, q = size_t(y) * qw + x;
                const double mx = std::max(std::max(double(c[i]), double(c[i + 1])), std::max(double(c[i + w]), double(c[i + w + 1])));
                double t = std::clamp((mx - kBlendLo) / (kSat - kBlendLo), 0.0, 1.0);
                alpha[q] = t * t * (3.0 - 2.0 * t);
            }
        });
    }
    // Normalized values and quads (lab: norm = f · s, quads(norm))
    auto norm_at = [&](int k, int y, int x) {
        y = clamp_same_phase(y, h);
        x = clamp_same_phase(x, w);
        return double(img[size_t(k)].cfa[size_t(y) * w + x]) * scale[size_t(k)];
    };
    auto quad_at = [&](const std::vector<double>& qv, int y, int x) {  // quad value at the pixel (clamped)
        y = std::clamp(y, 0, h - 1);
        x = std::clamp(x, 0, w - 1);
        return qv[qi(y, x)];
    };
    // Weight of frame k at the pixel (clamped): 1 / variance where valid, else 0. Computed where it is read instead of a
    // stored plane per frame (docs/49 RAW-07: 8 B per quad and frame)
    auto weight_at = [&](int k, int y, int x) {
        const size_t q = qi(std::clamp(y, 0, h - 1), std::clamp(x, 0, w - 1));
        return (valid[size_t(k)][q] ? 1.0 : 0.0) / std::max(var[size_t(k)][q], 1e-30);
    };
    auto norm_quads = [&](int k) {
        Plane p;
        p.w = qw;
        p.h = qh;
        p.d.resize(size_t(qw) * qh);
        const double sk = scale[size_t(k)];
        const std::vector<float>& c = img[size_t(k)].cfa;
        parallel_rows(qh, [&](int y0, int y1) {
            for (int y = y0; y < y1; ++y)
                for (int x = 0; x < qw; ++x) {
                    const size_t i = size_t(2 * y) * w + 2 * x;
                    p.d[size_t(y) * qw + x] = 0.25 * (((double(c[i]) * sk + double(c[i + 1]) * sk) + double(c[i + w]) * sk) +
                                                      double(c[i + w + 1]) * sk);
                }
        });
        return p;
    };
    const int size = 2 * kTile, step = kTile;
    const int ty = h >= size ? (h - size) / step + 1 : 0, tx = w >= size ? (w - size) / step + 1 : 0;
    const size_t tiles = size_t(ty) * tx;
    // Share of valid reference pixels per tile
    std::vector<double> ref_valid(tiles, 0.0);
    parallel_rows(ty, [&](int j0, int j1) {
    for (int j = j0; j < j1; ++j)
        for (int i = 0; i < tx; ++i) {
            double cnt = 0;
            for (int a = 0; a < size; ++a)
                for (int b = 0; b < size; ++b)
                    cnt += valid[size_t(ref)][qi(j * step + a, i * step + b)];
            ref_valid[size_t(j) * tx + i] = cnt / (size * size);
        }
    }, 1);
    Plane ref_q = norm_quads(ref);
    std::vector<std::vector<Shift>> shifts(static_cast<size_t>(n), std::vector<Shift>(tiles));
    for (int k = 0; k < n; ++k) {
        if (k == ref) continue;
        const double cap = kSat * std::min(1.0, scale[size_t(k)] / scale[size_t(ref)]);
        Plane rq0 = ref_q, aq0 = norm_quads(k);
        for (double& v : rq0.d) v = std::min(v, cap);
        for (double& v : aq0.d) v = std::min(v, cap);
        const std::vector<Plane> pr = pyramid(std::move(rq0)), pa = pyramid(std::move(aq0));
        const Plane &rq = pr[0], &aq = pa[0];
        Shift g;
        shifts[size_t(k)] = align(pr, pa, ty, tx, &g);
        parallel_rows(int(tiles), [&](int t0, int t1) {
        for (size_t t = size_t(t0); t < size_t(t1); ++t) {
            Shift& sh = shifts[size_t(k)][t];
            if (ref_valid[t] < kOverlapMin) {
                sh = g;
                continue;
            }
            if (sh.dy == g.dy && sh.dx == g.dx) continue;
            // Own shift only if clearly better than the global one (lab: SIGNIFICANT)
            const int y0 = int(t / size_t(tx)) * (kTile / 2), x0 = int(t % size_t(tx)) * (kTile / 2);
            double loc = 0, glo = 0, expect = 0;
            for (int a = 0; a < kTile; ++a)
                for (int b = 0; b < kTile; ++b) {
                    const double r = rq.d[size_t(y0 + a) * qw + x0 + b];
                    const double dl = aq.at(y0 + sh.dy + a, x0 + sh.dx + b) - r;
                    const double dg = aq.at(y0 + g.dy + a, x0 + g.dx + b) - r;
                    loc += dl * dl;
                    glo += dg * dg;
                    const size_t q = size_t(y0 + a) * qw + x0 + b;
                    expect += (var[size_t(ref)][q] + var[size_t(k)][q]) / 4.0;
                }
            const double cnt = double(kTile * kTile);
            if (glo / cnt - loc / cnt < kSignificant * (expect / cnt)) sh = g;
        }
        }, 256);
        for (Shift& sh : shifts[size_t(k)]) {
            sh.dy *= 2;
            sh.dx *= 2;
        }
    }
    std::vector<double>().swap(ref_q.d);  // only the alignment reads it
    int shortest = 0;
    for (int k = 1; k < n; ++k)
        if (exposures[size_t(k)] < exposures[size_t(shortest)]) shortest = k;
    const TileWindow win(w, h, tx, ty);
    std::vector<float> acc(size_t(w) * h, 0.0f), wsum(size_t(w) * h, 0.0f), clip_acc(size_t(w) * h, 0.0f);
    std::vector<double> gains;
    double min_ghost = 1.0;
    // Tiles in blocks: first the tiles of a block of tile rows in parallel (result per tile into a
    // buffer), then the output rows added up in parallel, per pixel in the same order as in serial
    // (tile row, then column ascending). Gain and ghost value per tile, afterwards collected in tile order.
    // A tile of the last row or column is larger (TileWindow): offsets of the tiles in the block buffer
    const size_t max_tile_px = size_t(win.height(ty - 1)) * win.width(tx - 1);
    std::vector<double> tile_gain(tiles, -1.0), tile_ghost(tiles, 1.0);
    const int batch = std::max(1, worker_count() * 4);
    std::vector<double> vbuf;
    std::vector<uint8_t> nbuf;
    std::vector<size_t> toff;
    for (int jb = 0; jb < ty; jb += batch) {
        const int je = std::min(ty, jb + batch);
        toff.assign(size_t(je - jb) * tx + 1, 0);
        for (int j = jb; j < je; ++j)
            for (int i = 0; i < tx; ++i) {
                const size_t t = size_t(j - jb) * tx + i;
                toff[t + 1] = toff[t] + size_t(win.height(j)) * win.width(i);
            }
        vbuf.assign(toff.back(), 0.0);
        nbuf.assign(vbuf.size(), 0);
        parallel_rows(je - jb, [&](int r0, int r1) {
            std::vector<double> num(max_tile_px), den(max_tile_px), fallback(max_tile_px);
            for (int j = jb + r0; j < jb + r1; ++j)
                for (int i = 0; i < tx; ++i) {
                    const size_t t = size_t(j) * tx + i;
                    const int y = j * step, x = i * step, th = win.height(j), tw = win.width(i);
                    bool any_valid = false;
                    for (int a = 0; a < th; ++a)
                        for (int b = 0; b < tw; ++b) {
                            const size_t p = size_t(a) * tw + b;
                            const double wr = weight_at(ref, y + a, x + b);
                            num[p] = wr * norm_at(ref, y + a, x + b);
                            den[p] = wr;
                            fallback[p] = norm_at(ref, y + a, x + b);
                        }
                    double ghost = 1.0;
                    for (int k = 0; k < n; ++k) {
                        if (k == ref) continue;
                        const Shift sh = shifts[size_t(k)][t];
                        // Ghosts: on the pixels valid in both (of the 2·kTile tile itself)
                        double msd = 0, vsum = 0, both = 0;
                        for (int a = 0; a < size; ++a)
                            for (int b = 0; b < size; ++b) {
                                const int yr = y + a, xr = x + b, ya = y + sh.dy + a, xa = x + sh.dx + b;
                                if (!valid[size_t(ref)][qi(yr, xr)]) continue;
                                const int yc = std::clamp(ya, 0, h - 1), xc = std::clamp(xa, 0, w - 1);
                                if (!valid[size_t(k)][qi(yc, xc)]) continue;
                                const double d = norm_at(k, ya, xa) - norm_at(ref, yr, xr);
                                msd += d * d;
                                vsum += var[size_t(ref)][qi(yr, xr)] + var[size_t(k)][qi(yc, xc)];
                                both += 1;
                            }
                        double g = 1.0;
                        if (both / (size * size) >= kOverlapMin) {
                            msd /= both;
                            const double var_d = vsum / both;
                            g = robust_weight(var_d, msd);
                        }
                        ghost = std::min(ghost, g);
                        for (int a = 0; a < th; ++a)
                            for (int b = 0; b < tw; ++b) {
                                const size_t p = size_t(a) * tw + b;
                                double wa = weight_at(k, y + sh.dy + a, x + sh.dx + b);
                                if (blend_ref) wa *= quad_at(alpha, y + a, x + b);
                                const double va = norm_at(k, y + sh.dy + a, x + sh.dx + b);
                                num[p] += g * wa * va;
                                den[p] += g * wa;
                                if (k == shortest) fallback[p] = va;
                            }
                    }
                    tile_ghost[t] = ghost;
                    double gain = 0, gcnt = 0;
                    double* vt = &vbuf[toff[size_t(j - jb) * tx + i]];
                    uint8_t* nt = &nbuf[toff[size_t(j - jb) * tx + i]];
                    for (int a = 0; a < th; ++a)
                        for (int b = 0; b < tw; ++b) {
                            const size_t p = size_t(a) * tw + b;
                            const bool none = den[p] <= 0.0;
                            vt[p] = none ? fallback[p] : num[p] / den[p];
                            nt[p] = none;
                            if (a < size && b < size && valid[size_t(ref)][qi(y + a, x + b)]) {
                                any_valid = true;
                                gain += den[p] / std::max(weight_at(ref, y + a, x + b), 1e-30);
                                gcnt += 1;
                            }
                        }
                    if (any_valid) tile_gain[t] = gain / gcnt;
                }
        }, 1);
        // Output rows of this block: contributions of the tile rows jb … je−1
        const int ylo = jb * step, yhi = je == ty ? h : std::min(h, (je - 1) * step + size);
        parallel_rows(yhi - ylo, [&](int r0, int r1) {
            for (int y = ylo + r0; y < ylo + r1; ++y)
                win.rows(y, [&](int, int a, int j) {
                    if (j < jb || j >= je) return;
                    for (int i = 0; i < tx; ++i) {
                        const int tw = win.width(i);
                        const double* vt = &vbuf[toff[size_t(j - jb) * tx + i] + size_t(a) * tw];
                        const uint8_t* nt = &nbuf[toff[size_t(j - jb) * tx + i] + size_t(a) * tw];
                        const int x = i * step;
                        for (int b = 0; b < tw; ++b) {
                            const size_t q = size_t(y) * w + x + b;
                            const double wn = win(a) * win(b);
                            acc[q] = float(acc[q] + wn * vt[b]);
                            wsum[q] = float(wsum[q] + wn);
                            if (nt[b]) clip_acc[q] = float(clip_acc[q] + wn);
                        }
                    }
                });
        });
    }
    for (size_t t = 0; t < tiles; ++t) {
        min_ghost = std::min(min_ghost, tile_ghost[t]);
        if (tile_gain[t] >= 0.0) gains.push_back(tile_gain[t]);
    }
    // From here on only the reference is read: free the other frames and the per-frame arrays before out is allocated
    for (int k = 0; k < n; ++k)
        if (k != ref) {
            img[size_t(k)] = RawImage{};
            std::vector<uint8_t>().swap(valid[size_t(k)]);
        }
    std::vector<std::vector<double>>().swap(var);
    std::vector<double>().swap(alpha);
    std::vector<double>().swap(vbuf);
    std::vector<uint8_t>().swap(nbuf);
    std::vector<std::vector<Shift>>().swap(shifts);
    // Result, scale for 16 bit, blown-out pixels = 1.0. Value and clip flag are computed from the sums where they are
    // needed, in both passes the same way (docs/49 RAW-07: no 9 B/pixel result planes)
    const auto result_at = [&](int y, int x, bool& clipped) {
        const size_t p = size_t(y) * w + x;
        const bool covered = wsum[p] > 1e-12f;
        clipped = covered ? (double(clip_acc[p]) / wsum[p] > 0.5) : !valid[size_t(ref)][qi(y, x)];
        return covered ? double(acc[p]) / wsum[p] : norm_at(ref, y, x);
    };
    // Maximum of the pixels that are not blown out: per row, then merged (the maximum does not depend on the order)
    std::vector<double> row_max(size_t(h), -1.0);
    std::vector<uint8_t> row_has(size_t(h), 0);
    parallel_rows(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y)
            for (int x = 0; x < w; ++x) {
                bool clipped;
                const double v = result_at(y, x, clipped);
                if (!clipped) {
                    row_max[size_t(y)] = row_has[size_t(y)] ? std::max(row_max[size_t(y)], v) : v;
                    row_has[size_t(y)] = 1;
                }
            }
    });
    double valid_max = 0;
    bool have_valid = false;
    for (int y = 0; y < h; ++y)
        if (row_has[size_t(y)]) {
            valid_max = have_valid ? std::max(valid_max, row_max[size_t(y)]) : row_max[size_t(y)];
            have_valid = true;
        }
    if (!have_valid) valid_max = 1.0;
    const double sc = valid_max > 0 ? std::min(1.0, kHeadroom / valid_max) : 1.0;
    std::vector<uint16_t> cfa16(size_t(w) * h);
    parallel_rows(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y)
            for (int x = 0; x < w; ++x) {
                bool clipped;
                const double v = result_at(y, x, clipped);
                cfa16[size_t(y) * w + x] = encode_merged(clipped ? 1.0 : v * sc);
            }
    });
    std::vector<float>().swap(acc);
    std::vector<float>().swap(wsum);
    std::vector<float>().swap(clip_acc);
    double neff = 0;
    for (double g : gains) neff += g;
    info.width = w;
    info.height = h;
    info.frames = n;
    info.n_eff = gains.empty() ? 1.0 : neff / double(gains.size());
    info.scale = sc;
    info.baseline_ev = std::log2(1.0 / sc);
    info.min_ghost = min_ghost;
    double s = 0, o = 0;
    std::vector<double> pairs;
    frame_noise(r0, s, o, &pairs);
    for (size_t i = 0; i < pairs.size(); i += 2) {
        pairs[i] *= sc / info.n_eff;
        pairs[i + 1] *= sc * sc / info.n_eff;
    }
    return write_merged(out_path, cfa16, r0, pairs, error, {e_srational(50730, info.baseline_ev)});
}


// --- Long exposure (docs/25) -------------------------------------------------------------------------------

namespace {
constexpr double kTrailGain = 0.6;  // light trails: share of the maximum above the mean
}  // namespace

namespace {

// Fast global alignment for the long exposure (docs/25 §6). Pyramid in float: level 0 is the quads
// (2 × 2 raw pixels) only in the central field (at most 512 × 512), levels 1 … 3 arise directly from the raw image or
// from the level below. At most ≈ 16k measurement points per level, candidates in parallel. The burst merge stays with
// global_shift.
struct FPlane {
    int w = 0, h = 0;
    int oy = 0, ox = 0;  // position in the whole image of this level (level 0: central field)
    std::vector<float> d;
    // Value at (y, x) in coordinates of the whole level; outside the stored field the edge
    float at(int y, int x) const {
        return d[size_t(std::clamp(y - oy, 0, h - 1)) * w + std::clamp(x - ox, 0, w - 1)];
    }
};
struct FPyramid {
    std::vector<FPlane> lev;  // kLevels levels
    int full_h0 = 0, full_w0 = 0;  // size of the whole level 0 (quads)
};

constexpr int kFieldQuads = 512;
constexpr int kFieldMargin = 96;  // field of the new frame larger: camera shake up to ≈ 190 raw pixels
constexpr int kSamples = 16384;
constexpr int kStackSearchCoarse = 8;  // coarsest level: ±8 × 16 raw pixels, shake over seconds

FPlane fdown(const FPlane& s) {
    FPlane p;
    p.w = s.w / 2;
    p.h = s.h / 2;
    p.d.resize(size_t(p.w) * p.h);
    for (int y = 0; y < p.h; ++y)
        for (int x = 0; x < p.w; ++x) {
            const size_t i = size_t(2 * y) * s.w + 2 * x;
            p.d[size_t(y) * p.w + x] = 0.25f * (s.d[i] + s.d[i + 1] + s.d[i + s.w] + s.d[i + s.w + 1]);
        }
    return p;
}

// gray(y, x): normalized raw value at raw pixel (y, x)
template <class Gray>
FPyramid fpyramid(int w, int h, const Gray& gray, int field) {
    FPyramid pyr;
    pyr.full_w0 = w / 2;
    pyr.full_h0 = h / 2;
    pyr.lev.resize(kLevels);
    // Level 0: central field of the quads
    FPlane& f = pyr.lev[0];
    f.w = std::min(pyr.full_w0, field);
    f.h = std::min(pyr.full_h0, field);
    f.ox = (pyr.full_w0 - f.w) / 2;
    f.oy = (pyr.full_h0 - f.h) / 2;
    f.d.resize(size_t(f.w) * f.h);
    parallel_rows(f.h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y)
            for (int x = 0; x < f.w; ++x) {
                const int ry = 2 * (y + f.oy), rx = 2 * (x + f.ox);
                f.d[size_t(y) * f.w + x] = 0.25f * (gray(ry, rx) + gray(ry, rx + 1) + gray(ry + 1, rx) + gray(ry + 1, rx + 1));
            }
    });
    // Level 1: 4 × 4 raw pixels per point, whole image
    FPlane& g = pyr.lev[1];
    g.w = pyr.full_w0 / 2;
    g.h = pyr.full_h0 / 2;
    g.d.resize(size_t(g.w) * g.h);
    parallel_rows(g.h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y)
            for (int x = 0; x < g.w; ++x) {
                float sum = 0.0f;
                for (int i = 0; i < 4; ++i)
                    for (int j = 0; j < 4; ++j) sum += gray(4 * y + i, 4 * x + j);
                g.d[size_t(y) * g.w + x] = sum * (1.0f / 16.0f);
            }
    });
    for (int l = 2; l < kLevels; ++l) pyr.lev[size_t(l)] = fdown(pyr.lev[size_t(l - 1)]);
    return pyr;
}

Shift stack_shift(const FPyramid& pr, const FPyramid& pa) {
    int sy = 0, sx = 0;
    for (int lev = kLevels - 1; lev >= 0; --lev) {
        const FPlane& ref = pr.lev[size_t(lev)];
        const FPlane& alt = pa.lev[size_t(lev)];
        // Measurement field: centered, half the size of the level, on level 0 within the stored field
        const int fh = lev ? ref.h : pr.full_h0, fw = lev ? ref.w : pr.full_w0;
        const int hh = std::max(std::min(fh / 2, ref.h), 1), ww = std::max(std::min(fw / 2, ref.w), 1);
        const int y = (fh - hh) / 2, x = (fw - ww) / 2;
        const int step = std::max(1, int(std::ceil(std::sqrt(double(hh) * ww / kSamples))));
        const int r = lev == kLevels - 1 ? kStackSearchCoarse : kSearchFine;
        std::vector<float> diff;
        diff.reserve(size_t(hh / step + 1) * (ww / step + 1));
        for (int i = 0; i < hh; i += step)
            for (int j = 0; j < ww; j += step)
                diff.push_back(std::fabs(alt.at(y + sy + i, x + sx + j) - ref.at(y + i, x + j)));
        std::nth_element(diff.begin(), diff.begin() + long(diff.size() / 2), diff.end());
        const float cap = std::max(3.0f * diff[diff.size() / 2], 1e-9f);
        const int side = 2 * r + 1, n = side * side;
        std::vector<double> cost(size_t(n), 0.0);
        parallel_rows(n, [&](int k0, int k1) {
            for (int k = k0; k < k1; ++k) {
                const int dy = sy + k / side - r, dx = sx + k % side - r;
                double c = 0.0;
                for (int i = 0; i < hh; i += step)
                    for (int j = 0; j < ww; j += step)
                        c += std::min(std::fabs(alt.at(y + dy + i, x + dx + j) - ref.at(y + i, x + j)), cap);
                cost[size_t(k)] = c;
            }
        }, 1);
        int best = -1, best_m = 0;
        for (int k = 0; k < n; ++k) {
            const int m = std::abs(sy + k / side - r) + std::abs(sx + k % side - r);
            if (best < 0 || cost[size_t(k)] < cost[size_t(best)] || (cost[size_t(k)] == cost[size_t(best)] && m < best_m)) {
                best = k;
                best_m = m;
            }
        }
        sy += best / side - r;
        sx += best % side - r;
        if (lev) {
            sy *= 2;
            sx *= 2;
        }
    }
    return {sy, sx};
}

// Add up the frame normalized and shifted by (dy, dx) raw pixels (dx even), peaks into peak (or nullptr).
void stack_accumulate(float* acc, float* peak, int w, int h, const uint16_t* raw, int row_stride, const float black[4],
                      const float scale[4], int dy, int dx) {
    // Inside without clamping: x + dx lies in [0, w); dx is even, the Bayer phase of x stays
    // Limited to [0, w]: with |dx| > w the edge loops would otherwise run beyond the row
    const int x0 = std::clamp(-dx, 0, w), x1 = std::clamp(w - dx, 0, w);
    parallel_rows(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const int sy = clamp_same_phase(y + dy, h);
            const uint16_t* src = raw + size_t(sy) * row_stride;
            const int row = (sy & 1) * 2;
            const float b0 = black[row], b1 = black[row + 1], s0 = scale[row], s1 = scale[row + 1];
            float* a = acc + size_t(y) * w;
            float* pk = peak ? peak + size_t(y) * w : nullptr;
            auto value = [&](int sx) {
                // limited to 1 only upward; open downward so negative noise is preserved
                return std::min((float(src[sx]) - ((sx & 1) ? b1 : b0)) * ((sx & 1) ? s1 : s0), 1.0f);
            };
            for (int x = 0; x < x0; ++x) {
                const float v = value(clamp_same_phase(x + dx, w));
                a[x] += v;
                if (pk) pk[x] = std::max(pk[x], v);
            }
            const uint16_t* s = src + dx;
            const bool odd = ((x0 + dx) & 1) != 0;  // phase of the first inner pixel in the source
            const float bb[2] = {odd ? b1 : b0, odd ? b0 : b1}, ss[2] = {odd ? s1 : s0, odd ? s0 : s1};
            if (pk) {
                for (int x = x0; x < x1; ++x) {
                    const int k = (x - x0) & 1;
                    const float v = std::min((float(s[x]) - bb[k]) * ss[k], 1.0f);
                    a[x] += v;
                    pk[x] = std::max(pk[x], v);
                }
            } else {
                int x = x0;
                for (; x + 1 < x1; x += 2) {
                    a[x] += std::min((float(s[x]) - bb[0]) * ss[0], 1.0f);
                    a[x + 1] += std::min((float(s[x + 1]) - bb[1]) * ss[1], 1.0f);
                }
                if (x < x1) a[x] += std::min((float(s[x]) - bb[0]) * ss[0], 1.0f);
            }
            for (int x = std::max(x1, x0); x < w; ++x) {
                const float v = value(clamp_same_phase(x + dx, w));
                a[x] += v;
                if (pk) pk[x] = std::max(pk[x], v);
            }
        }
    });
}

}  // namespace

struct LongStack::State {
    RawImage ref;
    bool trails = false, align = false;
    FPyramid pyramid;  // gray quads of the first frame
    std::vector<float> acc, peak;
    int count = 0;
    double shift_sum = 0.0;
};

LongStack::LongStack() = default;
LongStack::~LongStack() = default;
int LongStack::frames() const { return s_ ? s_->count : 0; }

bool LongStack::begin(const std::string& ref_dng, bool trails, bool align, std::string& error) {
    s_ = std::make_unique<State>();
    State& st = *s_;
    if (!read_dng(ref_dng, st.ref, error)) return false;
    if (st.ref.cfa.empty()) return error = "Long exposure needs CFA raw images", false;
    if (st.ref.width < kMinSide || st.ref.height < kMinSide) return error = "Image too small (at least 32 × 32)", false;
    st.trails = trails;
    st.align = align;
    st.acc.assign(st.ref.cfa.begin(), st.ref.cfa.end());
    if (trails) st.peak = st.ref.cfa;
    if (align) {
        const int w = st.ref.width, h = st.ref.height;
        const float* c = st.ref.cfa.data();
        st.pyramid = fpyramid(w, h, [&](int y, int x) { return c[size_t(std::min(y, h - 1)) * w + std::min(x, w - 1)]; },
                              kFieldQuads);
    }
    // finish needs the image only for the noise estimate without a NoiseProfile (frame_noise)
    if (noise_model(st.ref.tags, st.ref.pattern)) std::vector<float>().swap(st.ref.cfa);
    st.count = 1;
    return true;
}

// One pass over the raw image: normalize (black/white per Bayer position), add up shifted, note peaks.
// The pyramid for alignment is created beforehand directly from the raw image; there is no normalized intermediate image.
bool LongStack::add(const uint16_t* raw, int width, int height, int row_stride, const float black[4], float white,
                    std::string& error) {
    if (!s_) return error = "Long exposure not started", false;
    State& st = *s_;
    const int w = st.ref.width, h = st.ref.height;
    if (!raw || row_stride < width) return error = "Invalid frame buffer (row stride smaller than width)", false;
    if (width < st.ref.active_x + w || height < st.ref.active_y + h)
        return error = "Frame smaller than the first", false;
    // The first frame (DNG) is cropped to the ActiveArea, the following frames come as a whole RAW_SENSOR buffer.
    // Therefore read from the corner of the ActiveArea so the same sensor pixels are added (otherwise double image or
    // wrong Bayer phase with offset). The black level index (y & 1, x & 1) thus applies relative to the ActiveArea.
    raw += size_t(st.ref.active_y) * row_stride + st.ref.active_x;
    float scale[4];
    for (int i = 0; i < 4; ++i) scale[i] = 1.0f / std::max(white - black[i], 1.0f);
    int dy = 0, dx = 0;
    if (st.align) {  // global shift in quads → raw pixels (even: Bayer phase stays)
        auto gray = [&](int y, int x) {
            y = std::min(y, h - 1);
            x = std::min(x, w - 1);
            const int k = (y & 1) * 2 + (x & 1);
            return std::clamp((float(raw[size_t(y) * row_stride + x]) - black[k]) * scale[k], 0.0f, 1.0f);
        };
        const Shift g = stack_shift(st.pyramid, fpyramid(w, h, gray, kFieldQuads + 2 * kFieldMargin));
        dy = 2 * g.dy;
        dx = 2 * g.dx;
        st.shift_sum += std::sqrt(double(dy) * dy + double(dx) * dx);
    }
    stack_accumulate(st.acc.data(), st.trails ? st.peak.data() : nullptr, w, h, raw, row_stride, black, scale, dy, dx);
    ++st.count;
    return true;
}

bool LongStack::finish(const std::string& out_path, StackInfo& info, std::string& error) {
    if (!s_) return error = "Long exposure not started", false;
    State& st = *s_;
    const int w = st.ref.width, h = st.ref.height;
    std::vector<uint16_t> out(size_t(w) * h);
    const float inv = 1.0f / float(st.count);
    parallel_rows(h, [&](int y0, int y1) {
        for (size_t p = size_t(y0) * w; p < size_t(y1) * w; ++p) {
            float v = st.acc[p] * inv;
            if (st.trails) v += std::max(0.0f, st.peak[p] - v) * float(kTrailGain);
            out[p] = encode_merged(double(v));
        }
    });
    double s = 0, o = 0;
    std::vector<double> pairs;
    frame_noise(st.ref, s, o, &pairs);
    for (double& v : pairs) v /= double(st.count);  // mean of N frames: variance / N
    info.width = w;
    info.height = h;
    info.frames = st.count;
    info.mean_shift = st.count > 1 ? st.shift_sum / double(st.count - 1) : 0.0;
    const bool ok = write_merged(out_path, out, st.ref, pairs, error);
    s_.reset();
    return ok;
}

}  // namespace nlg::develop
