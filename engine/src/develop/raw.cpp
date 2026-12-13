#include "develop/raw.h"
#include "util/parallel.h"

#include "develop/denoise.h"
#include "develop/jpegdec.h"
#include "develop/ljpeg.h"
#include "develop/select.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstring>
#include <fstream>
#include <functional>
#include <initializer_list>
#include <iterator>
#include <memory>
#include <mutex>
#include <thread>

namespace nlg::develop {
namespace {
// At most this many values in the raw image (pixels · samples per pixel, ≈ 100 MP CFA); larger figures are a defect or
// an attack
constexpr uint64_t kMaxRawSamples = 100'000'000ull;

double light_source_cct(int code, double fallback) {
    switch (code) {
        case 1: case 4: case 9: return 5500;
        case 2: return 4200;
        case 3: case 17: return 2856;
        case 10: return 6500;
        case 11: return 7500;
        case 12: return 6430;
        case 13: return 5000;
        case 14: return 4150;
        case 15: return 3450;
        case 16: return 2940;
        case 18: return 4874;
        case 19: return 6774;
        case 20: return 5503;
        case 21: return 6504;
        case 22: return 7504;
        case 23: return 5003;
        case 24: return 3200;
        default: return fallback;
    }
}

// --- Reading TIFF ----------------------------------------------------------------------------------------------------

struct Reader {
    const uint8_t* d;
    size_t n;
    bool le;
    bool ok = true;
    // Memory of all tag values together (cnt · sizeof(double)) at most twice the file size plus reserve: entries with
    // 2^24 values, all pointing to the same bytes, would otherwise demand hundreds of GB from a small file (audit
    // 2026-11-26). Measured: camera DNGs need < 0.1 % of the file size, the small lab test DNGs at most 10 %.
    size_t budget = 2 * n + (1u << 20);
    uint32_t u(size_t pos, int bytes) {
        if (pos + size_t(bytes) > n) {
            ok = false;
            return 0;
        }
        uint32_t v = 0;
        for (int i = 0; i < bytes; ++i) v |= uint32_t(d[pos + (le ? i : bytes - 1 - i)]) << (8 * i);
        return v;
    }
};

using Tags = std::map<int, std::vector<double>>;

int type_size(int t) {
    switch (t) {
        case 1: case 2: case 6: case 7: return 1;
        case 3: case 8: return 2;
        case 4: case 9: case 11: case 13: return 4;
        case 5: case 10: case 12: return 8;
        default: return 0;
    }
}

// Read an IFD. Errors (false) only for an invalid entry count, next pointer or exhausted budget; an entry
// whose values would lie beyond the end of the file is skipped instead of discarding the whole IFD.
bool read_ifd(Reader& r, uint32_t offset, Tags& tags, uint32_t& next) {
    if (size_t(offset) + 2 > r.n) return false;
    const uint32_t count = r.u(offset, 2);
    if (size_t(offset) + 2 + 12 * size_t(count) + 4 > r.n) return false;
    for (uint32_t k = 0; k < count; ++k) {
        const size_t e = offset + 2 + 12 * size_t(k);
        const int tag = int(r.u(e, 2)), type = int(r.u(e + 2, 2));
        const uint32_t cnt = r.u(e + 4, 4);
        const int ts = type_size(type);
        if (ts == 0 || cnt > (1u << 24)) continue;
        // Large tags (XMP, maker notes, profiles) only if the engine reads them: every value costs 8 bytes as double
        // (docs/49 RAW-18). Strips, tiles, linearization, black level and its deltas, opcode lists.
        if (cnt > 4096 && tag != 273 && tag != 279 && tag != 324 && tag != 325 && tag != 50712 && tag != 50714 &&
            tag != 50715 && tag != 50716 && tag != 51008 && tag != 51009 && tag != 51022)
            continue;
        const size_t bytes = size_t(ts) * cnt;
        const size_t pos = bytes <= 4 ? e + 8 : r.u(e + 8, 4);
        if (pos + bytes > r.n) continue;  // values beyond the end of the file: skip only this entry
        const size_t mem = size_t(cnt) * sizeof(double);
        if (mem > r.budget) return r.ok = false;  // read_dng_memory then aborts with an error
        r.budget -= mem;
        std::vector<double> vals;
        vals.reserve(cnt);
        bool finite = true;  // NaN/∞ in FLOAT/DOUBLE: skip the entry, otherwise a NaN image results
        for (uint32_t i = 0; i < cnt; ++i) {
            const size_t p = pos + size_t(i) * ts;
            switch (type) {
                case 1: case 2: case 7: vals.push_back(r.u(p, 1)); break;
                case 6: vals.push_back(int8_t(r.u(p, 1))); break;
                case 3: vals.push_back(r.u(p, 2)); break;
                case 8: vals.push_back(int16_t(r.u(p, 2))); break;
                case 4: case 13: vals.push_back(r.u(p, 4)); break;
                case 9: vals.push_back(int32_t(r.u(p, 4))); break;
                case 5: {
                    const uint32_t a = r.u(p, 4), b = r.u(p + 4, 4);
                    vals.push_back(b ? double(a) / b : 0.0);
                    break;
                }
                case 10: {
                    const int32_t a = int32_t(r.u(p, 4)), b = int32_t(r.u(p + 4, 4));
                    vals.push_back(b ? double(a) / b : 0.0);
                    break;
                }
                case 11: {
                    const uint32_t bits = r.u(p, 4);
                    float f;
                    std::memcpy(&f, &bits, 4);
                    finite = finite && std::isfinite(f);
                    vals.push_back(f);
                    break;
                }
                case 12: {
                    const uint64_t bits = uint64_t(r.u(p, 4)) | (uint64_t(r.u(p + 4, 4)) << 32);
                    uint64_t b = r.le ? bits : ((bits >> 32) | (bits << 32));
                    double v;
                    std::memcpy(&v, &b, 8);
                    finite = finite && std::isfinite(v);
                    vals.push_back(v);
                    break;
                }
            }
        }
        if (finite) tags[tag] = std::move(vals);
    }
    next = r.u(offset + 2 + 12 * size_t(count), 4);
    return r.ok;
}

double tag(const Tags& t, int code, size_t i, double fallback) {
    auto it = t.find(code);
    return it != t.end() && it->second.size() > i ? it->second[i] : fallback;
}

// BlackLevelDeltaH (50715, one value per column) or BlackLevelDeltaV (50716, one per row) of the active area, added to
// BlackLevel (DNG specification, RAW-04). Used only with exactly n finite values; otherwise n zeros.
std::vector<double> black_delta(const Tags& t, int code, int n) {
    std::vector<double> d(size_t(n), 0.0);
    auto it = t.find(code);
    if (it == t.end() || it->second.size() != size_t(n)) return d;
    for (double v : it->second)
        if (!std::isfinite(v)) return d;
    return it->second;
}

double max_of(const std::vector<double>& v) { return v.empty() ? 0.0 : *std::max_element(v.begin(), v.end()); }

// Tag value as int: NaN and values outside the int range give −1 (int(3.3e9) was undefined, host fuzz 2026-12-02)
int tag_int(const Tags& t, int code, size_t i, int fallback) {
    const double v = tag(t, code, i, fallback);
    return v > -2147483649.0 && v < 2147483648.0 ? int(v) : -1;
}

// Offset and length of a strip or tile from the tag values (double, read_ifd also accepts FLOAT, DOUBLE
// and SLONG): finite, non-negative and entirely within the file. Without forming off + cnt, which for off = 2^64 − 2048
// and cnt = 2048 overflowed to 0 (audit 2026-11-26).
bool byte_range(double off, double cnt, size_t size, size_t& o, size_t& c) {
    if (!(off >= 0.0 && off <= double(size) && cnt >= 0.0 && cnt <= double(size))) return false;
    o = size_t(off);
    c = size_t(cnt);
    return o <= size && c <= size - o;
}

bool mat(const Tags& t, int code, Mat3& m) {
    auto it = t.find(code);
    if (it == t.end() || it->second.size() < 9) return false;
    for (int r = 0; r < 3; ++r)
        for (int c = 0; c < 3; ++c) m[r][c] = it->second[size_t(r) * 3 + c];
    return true;
}

// Malvar-He-Cutler, kernels ·8 (like raw.py)
constexpr float kGatRB[5][5] = {{0, 0, -1, 0, 0}, {0, 0, 2, 0, 0}, {-1, 2, 4, 2, -1}, {0, 0, 2, 0, 0}, {0, 0, -1, 0, 0}};
constexpr float kRow[5][5] = {{0, 0, 0.5f, 0, 0}, {0, -1, 0, -1, 0}, {-1, 4, 5, 4, -1}, {0, -1, 0, -1, 0}, {0, 0, 0.5f, 0, 0}};
constexpr float kCol[5][5] = {{0, 0, -1, 0, 0}, {0, -1, 4, -1, 0}, {0.5f, 0, 5, 0, 0.5f}, {0, -1, 4, -1, 0}, {0, 0, -1, 0, 0}};
constexpr float kDiag[5][5] = {{0, 0, -1.5f, 0, 0}, {0, 2, 0, 2, 0}, {-1.5f, 0, 6, 0, -1.5f}, {0, 2, 0, 2, 0}, {0, 0, -1.5f, 0, 0}};
// Bilinear (like B_* in lab sources/raw.py): replaces MHC where a value is blown out in the 5×5 window
constexpr float kBilGatRB[5][5] = {{0, 0, 0, 0, 0}, {0, 0, 2, 0, 0}, {0, 2, 0, 2, 0}, {0, 0, 2, 0, 0}, {0, 0, 0, 0, 0}};
constexpr float kBilRow[5][5] = {{0, 0, 0, 0, 0}, {0, 0, 0, 0, 0}, {0, 4, 0, 4, 0}, {0, 0, 0, 0, 0}, {0, 0, 0, 0, 0}};
constexpr float kBilCol[5][5] = {{0, 0, 0, 0, 0}, {0, 0, 4, 0, 0}, {0, 0, 0, 0, 0}, {0, 0, 4, 0, 0}, {0, 0, 0, 0, 0}};
constexpr float kBilDiag[5][5] = {{0, 0, 0, 0, 0}, {0, 2, 0, 2, 0}, {0, 0, 0, 0, 0}, {0, 2, 0, 2, 0}, {0, 0, 0, 0, 0}};

inline int reflect(int i, int n) { return i < 0 ? -i : (i >= n ? 2 * (n - 1) - i : i); }

// Taps ≠ 0 of a kernel in row order (dx relative to the center). The fast path in the image interior sums in
// the same order as the general path with edge mirroring, so the result is bit-identical (test_raw).
struct KernelTaps {
    int n = 0;
    int dy[13]{}, dx[13]{};
    float w[13]{};
};
constexpr KernelTaps taps_of(const float (&k)[5][5]) {
    KernelTaps t;
    for (int dy = 0; dy < 5; ++dy)
        for (int dx = 0; dx < 5; ++dx)
            if (k[dy][dx] != 0.0f) {
                t.dy[t.n] = dy;
                t.dx[t.n] = dx - 2;
                t.w[t.n] = k[dy][dx];
                ++t.n;
            }
    return t;
}
constexpr KernelTaps kTapsGatRB = taps_of(kGatRB), kTapsRow = taps_of(kRow), kTapsCol = taps_of(kCol),
                     kTapsDiag = taps_of(kDiag);

// Kernel in the image interior, without mirroring: r points to the five rows y − 2 … y + 2, x is at least 2 from the edge.
__attribute__((always_inline)) inline float conv_inner(const KernelTaps& t, const float* const r[5], int x) {
    float s = 0.0f;
    for (int i = 0; i < t.n; ++i) s += t.w[i] * r[t.dy[i]][x + t.dx[i]];
    return s / 8.0f;
}

}  // namespace

bool read_dng_memory(const uint8_t* data, size_t size, RawImage& out, std::string& error) {
    if (size < 8 || !((data[0] == 'I' && data[1] == 'I') || (data[0] == 'M' && data[1] == 'M')))
        return error = "not a TIFF/DNG", false;
    Reader r{data, size, data[0] == 'I'};
    if (r.u(2, 2) != 42) return error = "not a TIFF/DNG", false;
    Tags ifd0;
    uint32_t next = 0;
    if (!read_ifd(r, r.u(4, 4), ifd0, next)) return error = "DNG corrupt", false;
    std::vector<Tags> subs;
    if (auto it = ifd0.find(330); it != ifd0.end()) {
        // At most 16 SubIFDs, each only once: otherwise a tag with 10^6 identical offsets would parse the same IFD 10^6 times
        std::vector<uint32_t> seen;
        for (double off : it->second) {
            if (!(off >= 0.0 && off < double(size))) continue;
            if (std::find(seen.begin(), seen.end(), uint32_t(off)) != seen.end()) continue;
            if (seen.size() >= 16) break;
            seen.push_back(uint32_t(off));
            Tags sub;
            if (read_ifd(r, uint32_t(off), sub, next)) subs.push_back(std::move(sub));
            if (!r.ok) return error = "DNG corrupt (too many tag values)", false;
        }
    }
    std::vector<const Tags*> candidates{&ifd0};
    for (const Tags& t : subs) candidates.push_back(&t);
    // Raw image: CFA preferred, otherwise LinearRaw (lab raw.read_dng)
    const Tags* raw = nullptr;
    for (int want : {32803, 34892}) {
        for (const Tags* t : candidates)
            if (tag(*t, 254, 0, 0) == 0 && tag(*t, 262, 0, 0) == want) {
                raw = t;
                break;
            }
        if (raw) break;
    }
    if (!raw) return error = "no raw image (CFA or LinearRaw) found", false;
    const bool linear_raw = tag(*raw, 262, 0, 0) == 34892;
    const int spp = tag_int(*raw, 277, 0, 1);
    const int comp = tag_int(*raw, 259, 0, 1);
    const int bits = tag_int(*raw, 258, 0, 16);
    if (spp != (linear_raw ? 3 : 1) || (comp != 1 && comp != 7 && comp != 34892) || (comp == 1 && bits != 16) ||
        (comp == 34892 && bits != 8))
        return error = "only uncompressed 16-bit DNGs, lossless and lossy JPEG are supported", false;
    const int w = tag_int(*raw, 256, 0, 0), h = tag_int(*raw, 257, 0, 0);
    if (w <= 0 || h <= 0) return error = "DNG without image size", false;
    // Limit the size from the file before memory is allocated: a crafted DNG with 100 000 × 100 000
    // pixels would otherwise demand ≈ 20 GB and end the app (bad_alloc through JNI)
    const uint64_t samples = uint64_t(w) * uint64_t(h) * uint64_t(spp);
    if (samples > kMaxRawSamples) return error = "DNG too large", false;
    // The image data must fit in the file: repeated strip or tile offsets would otherwise let a 1 MB file declare
    // 100 MP. Lower bounds: uncompressed bits per sample; lossless JPEG at least 1 bit per sample (Huffman code);
    // baseline JPEG at least 2 bits per 8 × 8 block (DC and EOB code), with 4:2:0 1.5 blocks per 64 pixels · 3 samples.
    const uint64_t min_bytes = comp == 1 ? (samples * uint64_t(bits) + 7) / 8 : comp == 7 ? samples / 8 : samples / 512;
    if (min_bytes > size) return error = "DNG incomplete", false;
    if (comp == 1 && raw->count(273) && raw->count(279) && !raw->count(322)) {
        uint64_t total = 0;
        // limited to the file size: uint64_t(1e300) was undefined
        for (double c : raw->at(279)) total += uint64_t(std::min(std::max(0.0, c), double(size)));
        if (total < uint64_t(w) * uint64_t(h) * uint64_t(spp) * 2) return error = "DNG incomplete", false;
    }
    // Enough offsets and lengths for the whole image before img is created: otherwise the loop below did not run with
    // missing tiles or compressed strips and reported an image of zeros as success
    const double rps_tag = tag(*raw, 278, 0, h);
    const int rps = rps_tag >= h ? h : rps_tag >= 1 ? int(rps_tag) : 0;  // 2^32 − 1 ("one strip") without overflow
    if (raw->count(322)) {
        const double tw = std::floor(tag(*raw, 322, 0, 0)), tl = std::floor(tag(*raw, 323, 0, 0));
        if (!(tw >= 1 && tl >= 1)) return error = "tiles incomplete", false;
        // Tile at most as large as the image (at least 1 MP): otherwise overflow when converting to int
        // (TileWidth 0x7FFFFFFF) and huge buffers per tile (65 535 × 3000 at 64 × 64 pixels)
        if (tw * tl > std::max(double(w) * h, double(1 << 20))) return error = "tiles too large", false;
        if (raw->count(324) && raw->count(325)) {
            const double tiles = std::ceil(w / tw) * std::ceil(h / tl);
            if (double(std::min(raw->at(324).size(), raw->at(325).size())) < tiles)
                return error = "DNG incomplete", false;
        }
    } else if (raw->count(273)) {
        if (!raw->count(279)) return error = "DNG incomplete", false;
        if (comp != 1 && (rps < 1 || double(std::min(raw->at(273).size(), raw->at(279).size())) < std::ceil(double(h) / rps)))
            return error = "DNG incomplete", false;
    }
    // Not zero-filled: every path below writes all values or fails
    const std::unique_ptr<uint16_t[]> img_buf(new uint16_t[samples]);
    uint16_t* const img = img_buf.get();
    // A strip or a tile (lab raw._block): rows × cols raw values (× spp) at (y0, x0), cut off at the edge
    auto block = [&](double off_tag, double cnt_tag, int rows, int cols, int y0, int x0, std::string& err) -> bool {
        size_t off = 0, cnt = 0;
        if (!byte_range(off_tag, cnt_tag, size, off, cnt)) return err = "DNG corrupt (image data)", false;
        std::vector<uint16_t> tmp;
        int stride = cols;  // values per row of the source (without spp)
        if (comp == 1) {
            if (cnt < size_t(rows) * cols * spp * 2) return err = "DNG incomplete", false;
            tmp.resize(size_t(rows) * cols * spp);
            std::memcpy(tmp.data(), data + off, tmp.size() * 2);
            if (!r.le)
                for (auto& v : tmp) v = uint16_t((v >> 8) | (v << 8));
        } else if (comp == 34892) {  // lossy JPEG, 8 bit
            std::vector<uint8_t> px;
            int jw = 0, jh = 0, jc = 0;
            // Pass the tile size: the decoder rejects larger frames before allocating (otherwise up to 200 MP per tile)
            if (!decode_jpeg_baseline(data + off, cnt, px, jw, jh, jc, err, cols, rows)) return false;
            if (jw < cols || jh < rows || jc != spp) return err = "JPEG block does not fit the tile", false;
            tmp.assign(px.begin(), px.end());
            stride = jw;
        } else {
            int jr = 0, jc = 0;
            if (!decode_ljpeg(data + off, cnt, tmp, jr, jc, err, uint64_t(rows) * uint64_t(cols) * uint64_t(spp)))
                return false;
            // per row cols · spp values (LinearRaw: three components per pixel)
            if (size_t(jr) * jc != size_t(rows) * cols * spp)
                return err = "JPEG block does not fit the tile", false;
        }
        const int rr = std::min(rows, h - y0), cc = std::min(cols, w - x0);
        for (int y = 0; y < rr; ++y)
            std::memcpy(&img[(size_t(y0 + y) * w + x0) * spp], tmp.data() + size_t(y) * stride * spp,
                        size_t(cc) * spp * 2);
        return true;
    };
    // Blocks 0 … n−1 in parallel (they write disjoint regions of img); the error of the first failing block wins
    auto blocks = [&](size_t n, const std::function<bool(size_t, std::string&)>& one) -> bool {
        std::vector<std::string> errs(n);
        std::vector<char> ok(n, 0);
        parallel_rows(int(n), [&](int a, int b) {
            for (int k = a; k < b; ++k) ok[size_t(k)] = one(size_t(k), errs[size_t(k)]);
        }, 2);
        for (size_t k = 0; k < n; ++k)
            if (!ok[k]) return error = errs[k], false;
        return true;
    };
    if (raw->count(322)) {  // tiles
        const int tw = int(tag(*raw, 322, 0, 0)), tl = int(tag(*raw, 323, 0, 0));  // limited above
        if (tw <= 0 || tl <= 0 || !raw->count(324) || !raw->count(325)) return error = "tiles incomplete", false;
        const auto& offs = raw->at(324);
        const auto& cnts = raw->at(325);
        const int across = (w + tw - 1) / tw, down = (h + tl - 1) / tl;
        const size_t n = std::min({offs.size(), cnts.size(), size_t(across) * size_t(down)});
        if (!blocks(n, [&](size_t k, std::string& err) {
                const int ty = int(k / size_t(across)) * tl, tx = int(k % size_t(across)) * tw;
                return block(offs[k], cnts[k], tl, tw, ty, tx, err);
            }))
            return false;
    } else if (!raw->count(273)) {
        return error = "no image data (neither strips nor tiles)", false;
    } else if (comp == 1) {  // uncompressed: strips one after another
        const auto& offs = raw->at(273);
        const auto& cnts = raw->at(279);
        const size_t total = size_t(samples) * 2;
        size_t filled = 0;  // img already has spp values per pixel
        for (size_t s = 0; s < offs.size() && s < cnts.size() && filled < total; ++s) {
            size_t off = 0, cnt = 0;
            if (!byte_range(offs[s], cnts[s], size, off, cnt)) return error = "DNG corrupt (strips)", false;
            const size_t take = std::min(cnt, total - filled);
            std::memcpy(reinterpret_cast<uint8_t*>(img) + filled, data + off, take);
            filled += take;
        }
        if (filled < total) return error = "DNG incomplete", false;
        if (!r.le)
            for (size_t i = 0; i < size_t(samples); ++i) img[i] = uint16_t((img[i] >> 8) | (img[i] << 8));
    } else {  // compressed strips (rps ≥ 1, checked above)
        const auto& offs = raw->at(273);
        const auto& cnts = raw->at(279);
        const size_t n = std::min({offs.size(), cnts.size(), size_t((h + rps - 1) / rps)});
        if (!blocks(n, [&](size_t s, std::string& err) {
                const int y0 = int(s) * rps;
                return block(offs[s], cnts[s], std::min(rps, h - y0), w, y0, 0, err);
            }))
            return false;
    }
    // Opcode lists (lab sources/dng_opcodes.py); list 1 (defective pixels) acts on the stored raw image
    std::vector<Opcode> list1;
    for (auto [code, target] : {std::pair{51008, &list1}, {51009, &out.opcodes2}, {51022, &out.opcodes3}}) {
        auto it = raw->find(code);
        if (it == raw->end()) continue;
        std::vector<uint8_t> bytes(it->second.size());
        for (size_t i = 0; i < bytes.size(); ++i) bytes[i] = uint8_t(it->second[i]);
        if (!parse_opcodes(bytes, *target, error)) return false;
    }
    std::unordered_map<size_t, double> fixed;
    if (!list1.empty() && !linear_raw) bad_pixel_values(img, w, h, list1, fixed);  // skipped for LinearRaw
    // LinearizationTable: stored value → table (rule 2)
    std::vector<double> lin_table;
    if (auto it = raw->find(50712); it != raw->end()) lin_table = it->second;
    auto linearize = [&](double x) {
        return lin_table.empty() ? x : lin_table[std::min(size_t(x), lin_table.size() - 1)];
    };
    // WhiteLevel missing: 2^BitsPerSample − 1 (DNG specification), with LinearizationTable 65535 (16 bit output)
    const double default_white = lin_table.empty() && bits > 0 && bits < 16 ? double((1u << bits) - 1) : 65535.0;
    // Check ActiveArea before the conversion to int (int(double) outside the range is undefined) and without
    // subtraction: left = 2147483643, right = −2147483648 gave right − left = 5 and reading far behind img
    const double top_tag = tag(*raw, 50829, 0, 0), left_tag = tag(*raw, 50829, 1, 0);
    const double bottom_tag = tag(*raw, 50829, 2, h), right_tag = tag(*raw, 50829, 3, w);
    if (!(top_tag >= 0 && left_tag >= 0 && top_tag < bottom_tag && left_tag < right_tag && bottom_tag <= h &&
          right_tag <= w))
        return error = "ActiveArea invalid", false;  // otherwise reading before or behind the buffer
    const int top = int(top_tag), left = int(left_tag), bottom = int(bottom_tag), right = int(right_tag);
    out.active_x = left;
    out.active_y = top;
    auto finish_crop = [&]() -> bool {
        out.crop_x = int(std::lround(tag(*raw, 50719, 0, 0)));
        out.crop_y = int(std::lround(tag(*raw, 50719, 1, 0)));
        if (out.crop_x < 0 || out.crop_y < 0) return error = "DefaultCrop invalid", false;
        out.crop_w = std::min(int(std::lround(tag(*raw, 50720, 0, out.width))), out.width - out.crop_x);
        out.crop_h = std::min(int(std::lround(tag(*raw, 50720, 1, out.height))), out.height - out.crop_y);
        if (out.crop_w <= 0 || out.crop_h <= 0) return error = "DefaultCrop invalid", false;
        out.orientation = tag_int(ifd0, 274, 0, 1);
        out.tags = std::move(ifd0);  // last use of raw, which may point to ifd0
        return true;
    };
    if (linear_raw) {  // LinearRaw: black per pattern position and channel, white per channel
        const int rr = tag_int(*raw, 50713, 0, 1), rc = tag_int(*raw, 50713, 1, 1);
        if (rr < 1 || rc < 1 || rr > 16 || rc > 16) return error = "BlackLevelRepeatDim invalid", false;
        std::vector<double> black(size_t(std::max(1, rr * rc)) * 3), white(3);
        auto bl = raw->find(50714);
        const std::vector<double> bv = bl != raw->end() && !bl->second.empty() ? bl->second : std::vector<double>{0.0};
        for (size_t i = 0; i < black.size(); ++i) black[i] = bv[i % bv.size()];
        auto wl = raw->find(50717);
        const std::vector<double> wv =
            wl != raw->end() && !wl->second.empty() ? wl->second : std::vector<double>{default_white};
        for (size_t i = 0; i < 3; ++i) white[i] = wv[i % wv.size()];
        // White equal to black divided by zero (NaN through the whole chain)
        for (size_t i = 0; i < black.size(); ++i)
            if (!std::isfinite(black[i]) || !std::isfinite(white[i % 3]) || !(white[i % 3] > black[i]))
                return error = "DNG corrupt (black or white level)", false;
        out.width = right - left;
        out.height = bottom - top;
        if (out.width <= 0 || out.height <= 0 || right > w || bottom > h) return error = "ActiveArea invalid", false;
        if (out.width < 4 || out.height < 4) return error = "DNG too small", false;
        const std::vector<double> dh = black_delta(*raw, 50715, out.width), dv = black_delta(*raw, 50716, out.height);
        for (size_t i = 0; i < black.size(); ++i)  // also with the largest deltas white stays above black
            if (!(white[i % 3] > black[i] + max_of(dh) + max_of(dv))) return error = "DNG corrupt (black or white level)", false;
        out.pattern[0][0] = 0;
        out.pattern[0][1] = out.pattern[1][0] = 1;
        out.pattern[1][1] = 2;
        out.rgb.resize(size_t(out.width) * out.height * 3);
        parallel_rows(out.height, [&](int y0, int y1) {  // independent per pixel
            for (int y = y0; y < y1; ++y)
                for (int x = 0; x < out.width; ++x)
                    for (int c = 0; c < 3; ++c) {
                        const double b = black[(size_t(y % rr) * rc + (x % rc)) * 3 + c] + dh[size_t(x)] + dv[size_t(y)];
                        const double v = (linearize(img[(size_t(y + top) * w + x + left) * 3 + c]) - b) / (white[c] - b);
                        out.rgb[(size_t(y) * out.width + x) * 3 + c] = float(std::clamp(v, 0.0, 1.0));
                    }
        });
        return finish_crop();
    }
    if (tag(*raw, 33421, 0, 2) != 2 || tag(*raw, 33421, 1, 2) != 2)
        return error = "only 2×2 color patterns (Bayer) are supported", false;
    int counts[3] = {0, 0, 0};
    for (int i = 0; i < 4; ++i) {
        const int c = tag_int(*raw, 33422, size_t(i), -1);
        if (c < 0 || c > 2) return error = "not a Bayer pattern", false;
        out.pattern[i / 2][i % 2] = c;
        ++counts[c];
    }
    if (counts[0] != 1 || counts[1] != 2 || counts[2] != 1) return error = "not an RGGB-like Bayer pattern", false;
    const int rr = tag_int(*raw, 50713, 0, 1), rc = tag_int(*raw, 50713, 1, 1);
    if (rr < 1 || rc < 1 || rr > 16 || rc > 16) return error = "BlackLevelRepeatDim invalid", false;  // y % 0
    std::vector<double> black(size_t(std::max(1, rr * rc)));
    {
        auto it = raw->find(50714);
        const std::vector<double> vals = it != raw->end() && !it->second.empty() ? it->second : std::vector<double>{0.0};
        for (size_t i = 0; i < black.size(); ++i) black[i] = vals[i % vals.size()];  // like np.resize
    }
    const double white = tag(*raw, 50717, 0, default_white);
    // White equal to black divided by zero (NaN through the whole chain)
    for (double b : black)
        if (!std::isfinite(b) || !std::isfinite(white) || !(white > b))
            return error = "DNG corrupt (black or white level)", false;
    out.width = right - left;
    out.height = bottom - top;
    if (out.width <= 0 || out.height <= 0 || right > w || bottom > h) return error = "ActiveArea invalid", false;
    // Below 4 × 4 the demosaicing (reflect, window ±2) mirrored indices out of the buffer
    if (out.width < 4 || out.height < 4) return error = "DNG too small", false;
    const std::vector<double> dh = black_delta(*raw, 50715, out.width), dv = black_delta(*raw, 50716, out.height);
    if (!(white > max_of(black) + max_of(dh) + max_of(dv))) return error = "DNG corrupt (black or white level)", false;
    // CFA is always denoised (develop_scene), whose budget is below kMaxRawSamples: refuse before allocating
    if (!denoise_fits(out.width, out.height)) return error = "image too large for denoising", false;
    out.cfa.resize(size_t(out.width) * out.height);
    auto cfa_value = [&](int y, int x, double raw_value) {
        const double b = black[size_t(y % rr) * rc + (x % rc)] + dh[size_t(x)] + dv[size_t(y)];
        const double v = (linearize(raw_value) - b) / (white - b);
        // Do not clip downward (like lab sources/raw.py): the noise around black thus keeps its
        // mean until it is denoised. Clipped, it lifts dark areas, and the gains turn them magenta.
        return float(std::min(v, 1.0));
    };
    parallel_rows(out.height, [&](int y0, int y1) {  // independent per pixel
        for (int y = y0; y < y1; ++y)
            for (int x = 0; x < out.width; ++x)
                out.cfa[size_t(y) * out.width + x] = cfa_value(y, x, img[size_t(y + top) * w + x + left]);
    });
    // Replacement values for defective pixels afterwards: a map lookup per pixel cost more than the conversion
    for (const auto& [src, value] : fixed) {
        const int y = int(src / size_t(w)) - top, x = int(src % size_t(w)) - left;
        if (y >= 0 && y < out.height && x >= 0 && x < out.width) out.cfa[size_t(y) * out.width + x] = cfa_value(y, x, value);
    }
    return finish_crop();
}

RawTimings& last_raw_timings() {
    thread_local RawTimings t;
    return t;
}

namespace {
double ms_from(std::chrono::steady_clock::time_point& t) {
    const auto now = std::chrono::steady_clock::now();
    const double ms = std::chrono::duration<double, std::milli>(now - t).count();
    t = now;
    return ms;
}
}  // namespace

bool read_dng(const std::string& path, RawImage& out, std::string& error) {
    auto t_read = std::chrono::steady_clock::now();
    struct Done {
        std::chrono::steady_clock::time_point& t;
        ~Done() { last_raw_timings().read = ms_from(t); }
    } done{t_read};
    std::ifstream f(path, std::ios::binary | std::ios::ate);
    if (!f) return error = "DNG not readable: " + path, false;
    const std::streamoff size = f.tellg();  // buffer of the right size instead of growing step by step
    if (size <= 0) return error = "DNG empty: " + path, false;
    // Check before allocating: a large foreign file (e.g. 3 GB video) got the process killed
    if (size > kMaxDngFileBytes) return error = "DNG too large (over 512 MB): " + path, false;
    char magic[8] = {};
    f.seekg(0);
    if (!f.read(magic, 8) || (std::memcmp(magic, "II*\0", 4) != 0 && std::memcmp(magic, "MM\0*", 4) != 0))
        return error = "not a DNG (no TIFF header): " + path, false;
    std::vector<uint8_t> data(static_cast<size_t>(size));
    f.seekg(0);
    if (!f.read(reinterpret_cast<char*>(data.data()), size)) return error = "DNG not readable: " + path, false;
    return read_dng_memory(data.data(), data.size(), out, error);
}

void planck_uv(double t, double& u, double& v) {
    // Planck curve in the CIE 1960 uv plane, rational approximation after Krystek (1985), valid for about 1000 to 15000 K
    u = (0.860117757 + 1.54118254e-4 * t + 1.28641212e-7 * t * t) / (1.0 + 8.42420235e-4 * t + 7.08145163e-7 * t * t);
    v = (0.317398726 + 4.22806245e-5 * t + 4.20481691e-8 * t * t) / (1.0 - 2.89741816e-5 * t + 1.61456053e-7 * t * t);
}

double xy_to_cct(double x, double y) {
    // Correlated color temperature: nearest point of the Planck curve in uv (CIE definition). Own implementation like lab
    // raw.xy_to_cct: coarse search in steps of 5 mired, then golden section in the neighboring interval.
    const double denom = 1.5 - x + 6.0 * y;
    const double u = 2.0 * x / denom, v = 3.0 * y / denom;
    const auto dist2 = [&](double mired) {
        double pu, pv;
        planck_uv(1.0e6 / mired, pu, pv);
        return (u - pu) * (u - pu) + (v - pv) * (v - pv);
    };
    const double lo_m = 1.0e6 / 15000.0, hi_m = 1.0e6 / 1000.0;
    double best = lo_m, best_d = dist2(lo_m);
    for (double m = lo_m; m < hi_m;) {
        m = std::min(m + 5.0, hi_m);
        const double d = dist2(m);
        if (d < best_d) {
            best = m;
            best_d = d;
        }
    }
    double a = std::max(lo_m, best - 5.0), b = std::min(hi_m, best + 5.0);
    const double g = (std::sqrt(5.0) - 1.0) / 2.0;
    double c = b - g * (b - a), d = a + g * (b - a), fc = dist2(c), fd = dist2(d);
    for (int i = 0; i < 60; ++i) {
        if (fc < fd) {
            b = d;
            d = c;
            fd = fc;
            c = b - g * (b - a);
            fc = dist2(c);
        } else {
            a = c;
            c = d;
            fc = fd;
            d = a + g * (b - a);
            fd = dist2(d);
        }
    }
    return 1.0e6 / (0.5 * (a + b));
}

static void demosaic_mhc_generic(const RawImage& raw, std::vector<float>& rgb, int y, int x, bool bilinear = false) {
    const int w = raw.width, h = raw.height;
    const float* cfa = raw.cfa.data();
    const int color = raw.pattern[y % 2][x % 2];
    const int row_color = raw.pattern[y % 2][(x + 1) % 2];
    auto conv = [&](const float (&k)[5][5]) {
        float s = 0.0f;
        for (int dy = 0; dy < 5; ++dy) {
            const int yy = reflect(y + dy - 2, h);
            for (int dx = 0; dx < 5; ++dx)
                if (k[dy][dx] != 0.0f) s += k[dy][dx] * cfa[size_t(yy) * w + reflect(x + dx - 2, w)];
        }
        return s / 8.0f;
    };
    const float c0 = cfa[size_t(y) * w + x];
    float out[3];
    if (color == 1) {
        out[1] = c0;
        const float a = conv(bilinear ? kBilRow : kRow), b = conv(bilinear ? kBilCol : kCol);
        // Green in a row with color c: c from left/right (row kernel), the other from above/below
        out[row_color] = a;
        out[2 - row_color] = b;
    } else {
        out[color] = c0;
        out[1] = conv(bilinear ? kBilGatRB : kGatRB);
        out[2 - color] = conv(bilinear ? kBilDiag : kDiag);
    }
    float* px = &rgb[(size_t(y) * w + x) * 3];
    for (int c = 0; c < 3; ++c) px[c] = out[c];  // not clipped, also negative like the mosaic
}

size_t fix_hot_pixels(RawImage& raw, const std::array<double, 3>& s, const std::array<double, 3>& o,
                      const std::array<double, 3>& neutral) {
    constexpr double kK = 8.0, kRatio = 2.0, kRing = 3.0;  // like HOT_K, HOT_RATIO, HOT_RING in lab sources/raw.py
    const int w = raw.width, h = raw.height;
    if (w < 5 || h < 5 || raw.cfa.empty()) return 0;
    const float* cfa = raw.cfa.data();
    // Decisions are made on the unchanged image: collect replacement values first, then write (otherwise
    // a replaced pixel influences its neighbors)
    std::vector<std::vector<std::pair<size_t, float>>> found(static_cast<size_t>(h));
    parallel_rows(h, [&](int y0, int y1) {
        for (int y = std::max(y0, 2); y < std::min(y1, h - 2); ++y) {
            for (int x = 2; x < w - 2; ++x) {
                const int c = raw.pattern[y % 2][x % 2];
                const double v = cfa[size_t(y) * w + x];
                double m = -1e300, sum = 0.0;
                for (int dy = -2; dy <= 2; dy += 2)
                    for (int dx = -2; dx <= 2; dx += 2) {
                        if (dy == 0 && dx == 0) continue;
                        const double q = cfa[size_t(y + dy) * w + (x + dx)];
                        m = std::max(m, q);
                        sum += q;
                    }
                // σ² = S · v + O at the level of the pixel itself (the same-color neighbors are often at 0 in the dark)
                const double sigma = std::sqrt(std::max(s[size_t(c)] * std::max(v, 0.0) + o[size_t(c)], 0.0));
                if (!(v > kRatio * m + kK * sigma)) continue;
                // ring: brightest direct neighbor white-balanced (light from the optics also hits it); box: maximum in the 3×3 field
                double ring = -1e300, box = v;
                for (int dy = -1; dy <= 1; ++dy)
                    for (int dx = -1; dx <= 1; ++dx) {
                        if (dy == 0 && dx == 0) continue;
                        const double q = cfa[size_t(y + dy) * w + (x + dx)];
                        box = std::max(box, q);
                        ring = std::max(ring, q / neutral[size_t(raw.pattern[(y + dy) % 2][(x + dx) % 2])]);
                    }
                if (kRing * ring < v / neutral[size_t(c)] && box < double(kClip))
                    found[size_t(y)].emplace_back(size_t(y) * w + x, float(sum / 8.0));
            }
        }
    });
    size_t count = 0;
    for (const auto& row : found)
        for (const auto& [i, value] : row) {
            raw.cfa[i] = value;
            ++count;
        }
    return count;
}

void demosaic_mhc(const RawImage& raw, std::vector<float>& rgb, bool generic_only) {
    const int w = raw.width, h = raw.height;
    rgb.assign(size_t(w) * h * 3, 0.0f);
    const float* cfa = raw.cfa.data();
    parallel_rows(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            // Edges (2 pixels each) and very small images via the general path with mirroring
            if (generic_only || y < 2 || y >= h - 2 || w < 5) {
                for (int x = 0; x < w; ++x) demosaic_mhc_generic(raw, rgb, y, x);
                continue;
            }
            for (int x : {0, 1, w - 2, w - 1}) demosaic_mhc_generic(raw, rgb, y, x);
            // Image interior: without mirroring and without zero check in the kernel, a separate loop per column parity
            const float* const r[5] = {cfa + size_t(y - 2) * w, cfa + size_t(y - 1) * w, cfa + size_t(y) * w,
                                       cfa + size_t(y + 1) * w, cfa + size_t(y + 2) * w};
            float* row = &rgb[size_t(y) * w * 3];
            for (int parity = 0; parity < 2; ++parity) {
                const int color = raw.pattern[y % 2][parity];
                const int row_color = raw.pattern[y % 2][1 - parity];
                if (color == 1) {
                    const int ia = row_color, ib = 2 - row_color;
                    for (int x = 2 + parity; x < w - 2; x += 2) {
                        float* px = row + size_t(x) * 3;
                        px[1] = r[2][x];
                        px[ia] = conv_inner(kTapsRow, r, x);
                        px[ib] = conv_inner(kTapsCol, r, x);
                    }
                } else {
                    const int id = 2 - color;
                    for (int x = 2 + parity; x < w - 2; x += 2) {
                        float* px = row + size_t(x) * 3;
                        px[color] = r[2][x];
                        px[1] = conv_inner(kTapsGatRB, r, x);
                        px[id] = conv_inner(kTapsDiag, r, x);
                    }
                }
            }
        }
    });
    // MHC takes blown-out values as real and overshoots at their edges (R negative, B too high, in a zigzag).
    // Wherever a value ≥ kClip lies in the 5×5 window (cut at the edge), bilinear is therefore used (like lab demosaic_mhc).
    std::vector<uint8_t> near(size_t(w) * h, 0);  // first extended horizontally by 2
    std::atomic<bool> any{false};
    parallel_rows(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const float* c = cfa + size_t(y) * w;
            uint8_t* n = &near[size_t(y) * w];
            for (int x = 0; x < w; ++x)
                if (c[x] >= kClip) {
                    for (int xx = std::max(x - 2, 0); xx <= std::min(x + 2, w - 1); ++xx) n[xx] = 1;
                    any.store(true, std::memory_order_relaxed);
                }
        }
    });
    if (!any.load()) return;
    parallel_rows(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const int a = std::max(y - 2, 0), b = std::min(y + 2, h - 1);
            for (int x = 0; x < w; ++x) {
                bool hit = false;
                for (int yy = a; yy <= b && !hit; ++yy) hit = near[size_t(yy) * w + x] != 0;
                if (hit) demosaic_mhc_generic(raw, rgb, y, x, true);
            }
        }
    });
}

namespace {
// Color matrices of the two calibration illuminants (AnalogBalance · CameraCalibration · ColorMatrix) including color
// temperatures; without ColorMatrix2 the first one applies to both
bool color_matrices(const Tags& tags, Mat3& m1, Mat3& m2, double& t1, double& t2, std::string& error) {
    Mat3 cm1, cm2, cc1, cc2, ab{};
    const Mat3 eye{{{1, 0, 0}, {0, 1, 0}, {0, 0, 1}}};
    if (!mat(tags, 50721, cm1)) return error = "no DNG color matrix (ColorMatrix1)", false;
    const bool has2 = mat(tags, 50722, cm2);
    if (!has2) cm2 = cm1;
    if (!mat(tags, 50723, cc1)) cc1 = eye;
    if (!mat(tags, 50724, cc2)) cc2 = eye;
    if (tags.count(50727) && tags.at(50727).size() >= 3)
        for (int i = 0; i < 3; ++i) ab[i][i] = tags.at(50727)[size_t(i)];
    else
        ab = eye;
    t1 = light_source_cct(tag_int(tags, 50778, 0, 17), 2856);
    t2 = light_source_cct(tag_int(tags, 50779, 0, 21), 6504);
    if (!has2) t2 = t1;
    m1 = mul(mul(ab, cc1), cm1);
    m2 = mul(mul(ab, cc2), cm2);
    return true;
}
}  // namespace

bool camera_to_xyz(const Tags& tags, const std::array<double, 3>& neutral, Mat3& to_xyz, double& cct, std::string& error) {
    Mat3 m1, m2;
    double t1, t2;
    if (!color_matrices(tags, m1, m2, t1, t2, error)) return false;
    cct = 5000.0;
    for (int it = 0; it < 8; ++it) {
        const double wgt = t1 == t2 ? 1.0 : std::clamp((1.0 / cct - 1.0 / t2) / (1.0 / t1 - 1.0 / t2), 0.0, 1.0);
        Mat3 cm;
        for (int r = 0; r < 3; ++r)
            for (int c = 0; c < 3; ++c) cm[r][c] = wgt * m1[r][c] + (1.0 - wgt) * m2[r][c];
        if (!inverse_checked(cm, to_xyz, 1e-300)) return error = "color matrix not invertible", false;
        double white[3];
        for (int r = 0; r < 3; ++r) white[r] = to_xyz[r][0] * neutral[0] + to_xyz[r][1] * neutral[1] + to_xyz[r][2] * neutral[2];
        const double s = white[0] + white[1] + white[2];
        cct = std::clamp(xy_to_cct(white[0] / s, white[1] / s), 2000.0, 12000.0);
    }
    return true;
}

bool neutral_for_cct(const Tags& tags, double t, std::array<double, 3>& neutral, std::string& error) {
    double u, v;
    planck_uv(t, u, v);
    const double d = 2.0 * u - 8.0 * v + 4.0, x = 3.0 * u / d, y = 2.0 * v / d;
    const double white[3] = {x / y, 1.0, (1.0 - x - y) / y};
    Mat3 m1, m2;
    double t1, t2;
    if (!color_matrices(tags, m1, m2, t1, t2, error)) return false;
    const double wgt = t1 == t2 ? 1.0 : std::clamp((1.0 / t - 1.0 / t2) / (1.0 / t1 - 1.0 / t2), 0.0, 1.0);
    for (int r = 0; r < 3; ++r) {
        neutral[size_t(r)] = 0.0;
        for (int k = 0; k < 3; ++k) neutral[size_t(r)] += (wgt * m1[r][k] + (1.0 - wgt) * m2[r][k]) * white[k];
    }
    const double g = neutral[1];
    if (!(g > 0.0)) return error = "color matrix gives no neutral", false;
    for (double& n : neutral) n /= g;
    return true;
}

namespace {
double smoothstep01(double t) {
    t = std::clamp(t, 0.0, 1.0);
    return t * t * (3.0 - 2.0 * t);
}
}  // namespace

bool low_light(float* rgb, int stride, int w, int h, std::array<double, 3>& neutral, const Tags& tags, double crop,
               double& level, std::string& error) {
    const size_t n = size_t(w) * h;
    std::vector<float> buf(n);  // first green for the measurement, then the white-balanced brightness
    parallel_rows(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y)
            for (int x = 0; x < w; ++x) buf[size_t(y) * w + x] = rgb[(size_t(y) * stride + x) * 3 + 1];
    });
    {
        int gw = 0, gh = 0;
        const std::vector<float> g = luma_grid(buf.data(), 1, w, h, crop, gw, gh);
        level = std::log2(std::max(grid_meter(g, gw, gh), 1e-12));
    }
    if (level < LOW_WB_HI) {
        Mat3 to_xyz;
        double cam_cct = 0.0;
        if (!camera_to_xyz(tags, neutral, to_xyz, cam_cct, error)) return false;
        const double c = smoothstep01((level - LOW_WB_LO) / (LOW_WB_HI - LOW_WB_LO));
        // A crafted ColorMatrix can give a neutral ≤ 0 or NaN: then keep the previous one
        std::array<double, 3> n2;
        std::string ignored;
        if (neutral_for_cct(tags, 1.0 / (c / cam_cct + (1.0 - c) / LOW_WB_CCT), n2, ignored) &&
            std::all_of(n2.begin(), n2.end(), [](double v) { return std::isfinite(v) && v > 0.0; }))
            neutral = n2;
    }
    const double inv[3] = {1.0 / neutral[0], 1.0 / neutral[1], 1.0 / neutral[2]};
    // Brightness (white-balanced) ≥ 0; the box mean runs first over the columns, then over the rows (like lab)
    parallel_rows(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y)
            for (int x = 0; x < w; ++x) {
                const float* p = &rgb[(size_t(y) * stride + x) * 3];
                buf[size_t(y) * w + x] =
                    float(std::max(0.25 * (p[0] * inv[0]) + 0.5 * (p[1] * inv[1]) + 0.25 * (p[2] * inv[2]), 0.0));
            }
    });
    const int r = std::max(1, int(std::lround(double(std::max(w, h)) / LOW_FADE_DIV)));
    std::vector<float> big(n);
    {  // vertical: running sum per column, window [y − r, y + r] ∩ image
        std::vector<double> acc(size_t(w), 0.0);
        for (int y = 0; y <= std::min(r - 1, h - 1); ++y)
            for (int x = 0; x < w; ++x) acc[size_t(x)] += buf[size_t(y) * w + x];
        for (int y = 0; y < h; ++y) {
            const int add = y + r, sub = y - r - 1;
            if (add < h)
                for (int x = 0; x < w; ++x) acc[size_t(x)] += buf[size_t(add) * w + x];
            if (sub >= 0)
                for (int x = 0; x < w; ++x) acc[size_t(x)] -= buf[size_t(sub) * w + x];
            const double cnt = double(std::min(y + r, h - 1) - std::max(y - r, 0) + 1);
            for (int x = 0; x < w; ++x) big[size_t(y) * w + x] = float(acc[size_t(x)] / cnt);
        }
    }
    // Lower bound above which the weight is surely exactly 1: 2^LOW_FADE_HI with relative safety margin 1e-6 (far above
    // the rounding of float and log2). Pixels above it stayed unchanged anyway, the comparison only saves the logarithm
    // and does not change the result (bit-identical).
    const float bright = float(std::exp2(LOW_FADE_HI) * (1.0 + 1e-6));
    parallel_rows(h, [&](int y0, int y1) {  // horizontal, then weight and blend
        std::vector<float> row(static_cast<size_t>(w));
        for (int y = y0; y < y1; ++y) {
            const float* b = &big[size_t(y) * w];
            double s = 0.0;
            for (int x = 0; x <= std::min(r - 1, w - 1); ++x) s += b[x];
            for (int x = 0; x < w; ++x) {
                if (x + r < w) s += b[x + r];
                if (x - r - 1 >= 0) s -= b[x - r - 1];
                row[size_t(x)] = float(s / double(std::min(x + r, w - 1) - std::max(x - r, 0) + 1));
            }
            for (int x = 0; x < w; ++x) {
                if (row[size_t(x)] >= bright) continue;
                const double wgt = smoothstep01((std::log2(std::max(double(row[size_t(x)]), 1e-12)) - LOW_FADE_LO) /
                                                (LOW_FADE_HI - LOW_FADE_LO));
                if (wgt >= 1.0) continue;
                float* p = &rgb[(size_t(y) * stride + x) * 3];
                const double bb[3] = {p[0] * inv[0], p[1] * inv[1], p[2] * inv[2]};
                const double l = 0.25 * bb[0] + 0.5 * bb[1] + 0.25 * bb[2];
                for (int k = 0; k < 3; ++k) p[k] = float((l + wgt * (bb[k] - l)) * neutral[size_t(k)]);
            }
        }
    });
    return true;
}

bool hue_smooth(float* rgb, int stride, int w, int h, const std::array<double, 3>& neutral, const Tags& tags,
                std::string& error) {
    // Camera RGB → linear sRGB, white-balanced (CAT16 from the neutral to D65), like lab raw.hue_smooth_matrix
    Mat3 to_xyz;
    double cct = 0.0;
    if (!camera_to_xyz(tags, neutral, to_xyz, cct, error)) return false;
    std::array<double, 3> white = mul(to_xyz, neutral);
    const double wy = white[1];
    for (double& v : white) v /= wy;
    const std::array<double, 3> src = mul(kCat16, white), dst = mul(kCat16, kD65);
    Mat3 diag{};
    for (int i = 0; i < 3; ++i) diag[i][i] = dst[size_t(i)] / src[size_t(i)];
    const Mat3 m = mul(kSrgbFromXyz, mul(mul(inverse(kCat16), mul(diag, kCat16)), to_xyz));
    Mat3 m_inv;
    if (!inverse_checked(m, m_inv, 1e-300)) return error = "color matrix not invertible", false;

    // Source of a pixel: q·purity (q = ratio to the brightest channel in sRGB, at least HUE_Q_MIN) and the purity; 0 for
    // max ≤ 0
    auto source = [&](const float* p, float out[4]) {
        double b[3];
        for (int r = 0; r < 3; ++r) b[r] = m[r][0] * p[0] + m[r][1] * p[1] + m[r][2] * p[2];
        const double mx = std::max({b[0], b[1], b[2]});
        out[0] = out[1] = out[2] = out[3] = 0.0f;
        if (!(mx > 0.0)) return;
        const double q[3] = {std::max(b[0] / mx, HUE_Q_MIN), std::max(b[1] / mx, HUE_Q_MIN),
                             std::max(b[2] / mx, HUE_Q_MIN)};
        const double pure =
            smoothstep01((1.0 - std::min({q[0], q[1], q[2]}) - HUE_PURITY_LO) / (HUE_PURITY_HI - HUE_PURITY_LO));
        if (!(pure > 0.0)) return;
        for (int k = 0; k < 3; ++k) out[k] = float(q[k] * pure);
        out[3] = float(pure);
    };
    // 1. Are there any pure pixels at all? (read only; otherwise everything stays as it is)
    std::atomic<bool> any{false};
    parallel_rows(h, [&](int y0, int y1) {
        float s4[4];
        for (int y = y0; y < y1 && !any; ++y)
            for (int x = 0; x < w; ++x) {
                source(&rgb[(size_t(y) * stride + x) * 3], s4);
                if (s4[3] > 0.0f) {
                    any = true;
                    break;
                }
            }
    });
    if (!any) return true;
    // 2. In strips from top to bottom: source (4 values per pixel) of the rows [s0 − r, s1 + r) in a buffer, then
    // per row the vertical sum over 2r + 1 rows and horizontally a running sum. The source of a row is always created
    // from the values before smoothing: rows above the strip come from the previous buffer, rows below
    // are still unchanged. The box mean in the lab divides numerator and denominator by the same area, sums suffice.
    const int rad = std::max(1, int(std::lround(double(std::max(w, h)) / HUE_DIV)));
    const int strip = 128;
    const size_t row4 = size_t(w) * 4;
    std::vector<float> buf(size_t(strip + 2 * rad) * row4), next(buf.size());
    std::vector<double> vsum(size_t(strip) * row4);  // vertical sums of the rows of a strip
    int buf_y0 = 0, buf_y1 = 0;  // rows [buf_y0, buf_y1) are in the buffer
    for (int s0 = 0; s0 < h; s0 += strip) {
        const int s1 = std::min(s0 + strip, h);
        const int need0 = std::max(s0 - rad, 0), need1 = std::min(s1 + rad, h);
        // take over already computed rows, the others from rgb (still unchanged)
        const int keep0 = std::max(need0, buf_y0), keep1 = std::min(need1, buf_y1);
        if (keep1 > keep0)
            std::memcpy(&next[size_t(keep0 - need0) * row4], &buf[size_t(keep0 - buf_y0) * row4],
                        size_t(keep1 - keep0) * row4 * sizeof(float));
        const int fresh0 = keep1 > keep0 ? keep1 : need0;
        parallel_rows(need1 - fresh0, [&](int a0, int a1) {
            for (int y = fresh0 + a0; y < fresh0 + a1; ++y)
                for (int x = 0; x < w; ++x) source(&rgb[(size_t(y) * stride + x) * 3], &next[size_t(y - need0) * row4 + size_t(x) * 4]);
        }, 8);
        buf.swap(next);
        buf_y0 = need0;
        buf_y1 = need1;
        // vertical: running sum per column over the rows of the strip (parallel over column blocks)
        const int rows = s1 - s0;
        parallel_rows(w, [&](int x0, int x1) {
            const size_t i0 = size_t(x0) * 4, i1 = size_t(x1) * 4;
            std::vector<double> acc(i1 - i0, 0.0);
            for (int yy = std::max(s0 - rad, 0); yy <= std::min(s0 + rad, h - 1); ++yy) {
                const float* src = &buf[size_t(yy - buf_y0) * row4];
                for (size_t i = i0; i < i1; ++i) acc[i - i0] += src[i];
            }
            for (int y = s0; y < s1; ++y) {
                if (y > s0) {
                    if (y + rad < h) {
                        const float* add = &buf[size_t(y + rad - buf_y0) * row4];
                        for (size_t i = i0; i < i1; ++i) acc[i - i0] += add[i];
                    }
                    if (y - rad - 1 >= 0) {
                        const float* sub = &buf[size_t(y - rad - 1 - buf_y0) * row4];
                        for (size_t i = i0; i < i1; ++i) acc[i - i0] -= sub[i];
                    }
                }
                std::memcpy(&vsum[size_t(y - s0) * row4 + i0], acc.data(), (i1 - i0) * sizeof(double));
            }
        }, 64);
        // horizontal: running sum per row, so the pure pixels blend anew
        parallel_rows(rows, [&](int a0, int a1) {
            for (int y = s0 + a0; y < s0 + a1; ++y) {
                const float* own = &buf[size_t(y - buf_y0) * row4];
                bool row_pure = false;
                for (int x = 0; x < w && !row_pure; ++x) row_pure = own[size_t(x) * 4 + 3] > 0.0f;
                if (!row_pure) continue;
                const double* col = &vsum[size_t(y - s0) * row4];
                double run[4] = {0.0, 0.0, 0.0, 0.0};
                for (int x = 0; x <= std::min(rad - 1, w - 1); ++x)
                    for (int k = 0; k < 4; ++k) run[k] += col[size_t(x) * 4 + k];
                for (int x = 0; x < w; ++x) {
                    if (x + rad < w)
                        for (int k = 0; k < 4; ++k) run[k] += col[size_t(x + rad) * 4 + k];
                    if (x - rad - 1 >= 0)
                        for (int k = 0; k < 4; ++k) run[k] -= col[size_t(x - rad - 1) * 4 + k];
                    const double pure = own[size_t(x) * 4 + 3];
                    if (!(pure > 0.0)) continue;
                    const double smax = std::max({run[0], run[1], run[2]});
                    if (!(smax > 0.0)) continue;
                    float* p = &rgb[(size_t(y) * stride + x) * 3];
                    double b[3];
                    for (int r = 0; r < 3; ++r) b[r] = m[r][0] * p[0] + m[r][1] * p[1] + m[r][2] * p[2];
                    const double mx = std::max({b[0], b[1], b[2]});
                    double o[3];
                    for (int k = 0; k < 3; ++k) o[k] = b[k] + pure * (mx * run[k] / smax - b[k]);
                    for (int r = 0; r < 3; ++r) p[r] = float(m_inv[r][0] * o[0] + m_inv[r][1] * o[1] + m_inv[r][2] * o[2]);
                }
            }
        }, 8);
    }
    return true;
}

namespace {
// Quantile with linear interpolation (like numpy.percentile)
double quantile(std::vector<float> v, double q) {
    const size_t n = v.size();
    if (n == 0) return 0.0;
    const double idx = q * double(n - 1);
    const size_t lo = size_t(std::floor(idx)), hi = std::min(n - 1, lo + 1);
    std::nth_element(v.begin(), v.begin() + lo, v.end());
    const double a = v[lo];
    const double b = hi == lo ? a : *std::min_element(v.begin() + lo + 1, v.end());
    return a + (b - a) * (idx - double(lo));
}
}  // namespace

std::vector<float> luma_grid(const float* y, int stride, int w, int h, double crop, int& gw, int& gh) {
    const double c = std::max(crop, 1.0);
    const int x0 = std::clamp(int(std::floor((0.5 - 0.5 / c) * w)), 0, w - 1);
    const int y0 = std::clamp(int(std::floor((0.5 - 0.5 / c) * h)), 0, h - 1);
    const int x1 = std::clamp(int(std::ceil((0.5 + 0.5 / c) * w)), x0 + 1, w);
    const int y1 = std::clamp(int(std::ceil((0.5 + 0.5 / c) * h)), y0 + 1, h);
    const int ww = x1 - x0, wh = y1 - y0;
    gw = std::min(VIEW_GRID, ww);
    gh = std::clamp(int(std::lround(double(gw) * wh / ww)), 1, wh);
    std::vector<float> g(size_t(gw) * gh);
    parallel_rows(gh, [&](int j0, int j1) {  // cells independent, summation order per cell unchanged
        for (int j = j0; j < j1; ++j) {
            const int r0 = y0 + int(int64_t(j) * wh / gh), r1 = y0 + int(int64_t(j + 1) * wh / gh);
            for (int i = 0; i < gw; ++i) {
                const int c0 = x0 + int(int64_t(i) * ww / gw), c1 = x0 + int(int64_t(i + 1) * ww / gw);
                double s = 0.0;
                for (int r = r0; r < r1; ++r)
                    for (int q = c0; q < c1; ++q) s += y[(size_t(r) * w + q) * stride];
                g[size_t(j) * gw + i] = float(s / double(size_t(r1 - r0) * size_t(c1 - c0)));
            }
        }
    }, 4);
    return g;
}

double grid_meter(const std::vector<float>& g, int gw, int gh) {
    if (g.empty() || gw <= 0 || gh <= 0) return 0.0;
    const double p = quantile(g, 0.995);
    const double floor = std::max(p, 1e-9) * std::pow(2.0, -LOG_FLOOR_EV);
    double sl = 0.0, ws = 0.0;
    for (int j = 0; j < gh; ++j) {
        const double wy = std::exp(-std::pow((j - gh / 2.0) / (0.35 * gh), 2));
        for (int i = 0; i < gw; ++i) {
            const double wt = wy * std::exp(-std::pow((i - gw / 2.0) / (0.35 * gw), 2));
            const double v = std::clamp(double(g[size_t(j) * gw + i]), 0.0, p);
            sl += std::log(std::max(v, floor)) * wt;
            ws += wt;
        }
    }
    return std::exp(sl / ws);
}

double meter_scale(const std::vector<float>& xyz, int w, int h, Meter meter, const MeterRegion& region,
                   const ViewMeter& view) {
    if (view.valid()) {  // as in the viewfinder (docs/22 §4)
        int gw = 0, gh = 0;
        const std::vector<float> g = luma_grid(xyz.data() + 1, 3, w, h, view.crop, gw, gh);
        const double s = view.value / std::max(grid_meter(g, gw, gh), 1e-12);
        if (!view.limit) return s;
        return std::min(s, meter_scale(xyz, w, h, meter, MeterRegion{}, ViewMeter{}) * std::pow(2.0, VIEW_LIMIT_EV));
    }
    const size_t n = size_t(w) * h;
    // 99.5% quantile with linear interpolation (like numpy.percentile). The two neighboring order values
    // come from two histogram passes on all cores (select.h), without a copy and without sorting; they are
    // the same values as with std::nth_element.
    double p = 0.0;
    {
        const double idx = 0.995 * double(n - 1);
        const size_t lo = size_t(std::floor(idx)), hi = std::min(n - 1, lo + 1);
        float va = 0.0f, vb = 0.0f;
        select2(n, [&](size_t i) { return xyz[i * 3 + 1]; }, lo, hi, va, vb);
        const double a = va, b = vb;
        p = a + (b - a) * (idx - double(lo));
    }
    double metered = 0.0;
    auto yc = [&](size_t i) { return std::clamp(double(xyz[i * 3 + 1]), 0.0, p); };
    if (meter == Meter::Spot) {
        const int cy = h / 2, cx = w / 2, r = std::max(2, int(0.1 * std::min(h, w)));
        double s = 0.0;
        int cnt = 0;
        for (int yy = std::max(0, cy - r); yy < std::min(h, cy + r); ++yy)
            for (int xx = std::max(0, cx - r); xx < std::min(w, cx + r); ++xx, ++cnt) s += yc(size_t(yy) * w + xx);
        metered = s / std::max(cnt, 1);
    } else if (meter == Meter::Average) {
        double s = 0.0;
        for (size_t i = 0; i < n; ++i) s += yc(i);
        metered = s / double(n);
    } else {
        std::vector<double> wy(h), wx(w);  // Gauss is separable: e^(−a−b) = e^(−a)·e^(−b)
        for (int yy = 0; yy < h; ++yy) wy[yy] = std::exp(-std::pow((yy - h / 2.0) / (0.35 * h), 2));
        for (int xx = 0; xx < w; ++xx) wx[xx] = std::exp(-std::pow((xx - w / 2.0) / (0.35 * w), 2));
        // Geometric mean (docs/22 §3, like lab raw.meter_scale): a bright sky counts less than on average.
        // Highlights limited as above; the floor for the logarithm lies LOG_FLOOR_EV below the brightest (limited) value.
        const double floor = std::max(p, 1e-9) * std::pow(2.0, -LOG_FLOOR_EV);
        // Sums per row on all cores, then added in fixed row order: independent of the thread count
        // (may differ from the earlier per-pixel sum in the last digits)
        const size_t rows = size_t(h);
        std::vector<double> rs(rows), rsl(rows), rws(rows);
        parallel_rows(h, [&](int a, int b) {
            for (int yy = a; yy < b; ++yy) {
                double s = 0.0, sl = 0.0, ws = 0.0;
                for (int xx = 0; xx < w; ++xx) {
                    const double wt = wy[yy] * wx[xx];
                    const double v = yc(size_t(yy) * w + xx);
                    s += v * wt;
                    sl += std::log(std::max(v, floor)) * wt;
                    ws += wt;
                }
                rs[size_t(yy)] = s;
                rsl[size_t(yy)] = sl;
                rws[size_t(yy)] = ws;
            }
        }, 16);
        double s = 0.0, sl = 0.0, ws = 0.0;
        for (int yy = 0; yy < h; ++yy) {
            s += rs[size_t(yy)];
            sl += rsl[size_t(yy)];
            ws += rws[size_t(yy)];
        }
        metered = std::max(std::exp(sl / ws), s / ws * std::pow(2.0, -CENTER_BOOST_EV));
    }
    if (region.valid()) {  // face at 0.18 · FACE_KEY, at most FACE_LIMIT_EV away from the measurement
        const int x0 = std::clamp(int(std::floor(region.x0 * w)), 0, w - 1);
        const int y0 = std::clamp(int(std::floor(region.y0 * h)), 0, h - 1);
        const int x1 = std::clamp(int(std::ceil(region.x1 * w)), x0 + 1, w);
        const int y1 = std::clamp(int(std::ceil(region.y1 * h)), y0 + 1, h);
        double s = 0.0;
        for (int yy = y0; yy < y1; ++yy)
            for (int xx = x0; xx < x1; ++xx) s += yc(size_t(yy) * w + xx);
        const double face = s / double(size_t(y1 - y0) * size_t(x1 - x0)) / FACE_KEY;
        const double limit = std::pow(2.0, FACE_LIMIT_EV);
        metered = std::clamp(face, metered / limit, metered * limit);
    }
    return 0.18 / std::max(metered, 1e-9);
}

bool raw_stage(RawImage& raw, RawStage& st, std::string& error) {
    std::vector<float>& rgb = st.rgb;
    rgb.clear();
    RawTimings& tm = last_raw_timings();
    auto t = std::chrono::steady_clock::now();
    const bool linear_raw = !raw.rgb.empty();
    std::array<double, 3>& neutral = st.neutral;
    neutral = {1.0, 1.0, 1.0};
    // AsShotNeutral only finite and positive (0 later divided by zero)
    if (auto it = raw.tags.find(50728); it != raw.tags.end() && it->second.size() >= 3 &&
        std::all_of(it->second.begin(), it->second.begin() + 3, [](double v) { return std::isfinite(v) && v > 0.0; }))
        for (int i = 0; i < 3; ++i) neutral[i] = it->second[size_t(i)];
    if (linear_raw) {
        rgb.swap(raw.rgb);  // LinearRaw: already demosaiced
    } else {
        // Hot pixels before demosaicing, otherwise they turn into colored blotches (rule 2a; nothing without a noise model)
        if (const auto model = noise_model(raw.tags, raw.pattern)) fix_hot_pixels(raw, model->s, model->o, neutral);
        demosaic_mhc(raw, rgb);
        std::vector<float>().swap(raw.cfa);  // mosaic is no longer needed
    }
    tm.demosaic = ms_from(t);
    // A fully blown-out pixel gets level 1 / min(neutral), the upper end of the partly blown-out range (RAW-02)
    const double nmin = std::min({neutral[0], neutral[1], neutral[2]});
    // Highlight reconstruction (lab sources/raw.py, rule 5) on the whole ActiveArea, before the gains of the opcodes
    std::vector<size_t> clipped_rows(size_t(raw.height), 0);
    parallel_rows(raw.height, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const bool in_crop_row = y >= raw.crop_y && y < raw.crop_y + raw.crop_h;
            for (int x = 0; x < raw.width; ++x) {
                float* px = &rgb[(size_t(y) * raw.width + x) * 3];
                const bool over[3] = {px[0] >= kClip, px[1] >= kClip, px[2] >= kClip};
                if (!(over[0] || over[1] || over[2])) continue;
                if (in_crop_row && x >= raw.crop_x && x < raw.crop_x + raw.crop_w) ++clipped_rows[size_t(y)];
                if (over[0] && over[1] && over[2]) {
                    for (int i = 0; i < 3; ++i) px[i] = float(neutral[i] / nmin);
                } else {
                    double level = -1e300;  // brightest channel that is not blown out, white-balanced
                    for (int i = 0; i < 3; ++i)
                        if (!over[i]) level = std::max(level, double(px[i]) / neutral[i]);
                    for (int i = 0; i < 3; ++i)
                        if (over[i]) px[i] = float(std::max(double(px[i]), level * neutral[i]));
                }
            }
        }
    });
    size_t clipped = 0;
    for (size_t n : clipped_rows) clipped += n;
    st.clipped = clipped;
    tm.highlights = ms_from(t);
    // Denoising (lab sources/denoise.py) before the gains: the noise model applies to the unamplified signal
    // (CFA only: LinearRaw is usually stored lossy, the noise model does not fit)
    if (!linear_raw) {
        if (!denoise_fits(raw.width, raw.height)) return error = "image too large for denoising", false;
        denoise(rgb, raw.width, raw.height, noise_model(raw.tags, raw.pattern), &neutral);
    }
    tm.denoise = ms_from(t);
    // Opcodes: lens shading (list 2, per color; for LinearRaw per plane like list 3), list 3 (GainMap per plane,
    // distortion, lateral CA)
    if (!raw.opcodes2.empty()) {
        if (linear_raw) apply_list3(rgb, raw.width, raw.height, raw.opcodes2);
        else apply_gain_maps_cfa(rgb, raw.width, raw.height, raw.pattern, raw.opcodes2);
    }
    if (!raw.opcodes3.empty()) apply_list3(rgb, raw.width, raw.height, raw.opcodes3);
    tm.opcodes = ms_from(t);
    st.linear_raw = linear_raw;
    st.width = raw.width;
    st.height = raw.height;
    st.crop_x = raw.crop_x;
    st.crop_y = raw.crop_y;
    st.crop_w = raw.crop_w;
    st.crop_h = raw.crop_h;
    st.orientation = raw.orientation;
    st.tags.swap(raw.tags);
    return true;
}

bool finish_scene(RawStage& st, bool keep, Meter meter, Scene& out, std::string& error, int max_size,
                  const MeterRegion& region, const ViewMeter& view) {
    RawTimings& tm = last_raw_timings();
    auto t = std::chrono::steady_clock::now();
    const bool linear_raw = st.linear_raw;
    std::array<double, 3> neutral = st.neutral;  // low_light may change it
    const auto& tags = st.tags;
    std::vector<float> rgb;
    int w = st.crop_w, h = st.crop_h;
    int stride = st.width, off_x = st.crop_x, off_y = st.crop_y;
    // Preview image (development space): box mean to at most max_size, like raw.develop_scene(max_size=…)
    const int factor = max_size > 0 ? (std::max(w, h) + max_size - 1) / max_size : 1;
    if (factor > 1) {
        const int w2 = w / factor, h2 = h / factor;
        // very narrow crop (e.g. 1 × 4000): otherwise an empty image and later index −1
        if (w2 < 1 || h2 < 1) return error = "DNG crop too narrow", false;
        std::vector<float> small(size_t(w2) * h2 * 3, 0.0f);
        const float norm = 1.0f / float(factor * factor);
        parallel_rows(h2, [&](int y0, int y1) {
            for (int y = y0; y < y1; ++y)
                for (int x = 0; x < w2; ++x) {
                    double s[3] = {0, 0, 0};
                    for (int dy = 0; dy < factor; ++dy)
                        for (int dx = 0; dx < factor; ++dx) {
                            const float* px = &st.rgb[(size_t(off_y + y * factor + dy) * stride + off_x + x * factor + dx) * 3];
                            for (int c = 0; c < 3; ++c) s[c] += px[c];
                        }
                    for (int c = 0; c < 3; ++c) small[(size_t(y) * w2 + x) * 3 + c] = float(s[c]) * norm;
                }
        });
        rgb.swap(small);
        w = w2;
        h = h2;
        stride = w2;
        off_x = off_y = 0;
        if (!keep) std::vector<float>().swap(st.rgb);
    } else if (keep) {
        rgb = st.rgb;
    } else {
        rgb.swap(st.rgb);
    }
    auto t_part = t;
    tm.xyz_shrink = ms_from(t_part);
    if (!linear_raw) {  // low light (docs/22 §7); LinearRaw comes from finished images
        double level = 0.0;
        if (!low_light(&rgb[(size_t(off_y) * stride + off_x) * 3], stride, w, h, neutral, tags,
                       view.valid() ? view.crop : 1.0, level, error))
            return false;
    }
    tm.xyz_low_light = ms_from(t_part);
    if (!linear_raw && !hue_smooth(&rgb[(size_t(off_y) * stride + off_x) * 3], stride, w, h, neutral, tags, error))
        return false;
    tm.xyz_hue = ms_from(t_part);
    Mat3 to_xyz;
    if (!camera_to_xyz(tags, neutral, to_xyz, out.cct, error)) return false;
    out.width = w;
    out.height = h;
    out.orientation = st.orientation;
    out.exposure = tag(tags, 33434, 0, 0.0) * tag(tags, 34855, 0, 0.0);  // ExposureTime · ISOSpeedRatings
    // XYZ in the same buffer, in two steps: first convert each pixel of the crop in place (on all
    // cores; each pixel reads and writes only itself), then shift the rows forward. The target
    // (y·w + x) never lies behind the source ((y + off_y)·stride + x + off_x); when shifting in ascending
    // order nothing is overwritten that still has to be read.
    parallel_rows(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            float* px = &rgb[(size_t(y + off_y) * stride + off_x) * 3];
            for (int x = 0; x < w; ++x, px += 3) {
                const double c[3] = {px[0], px[1], px[2]};
                for (int r = 0; r < 3; ++r) px[r] = float(to_xyz[r][0] * c[0] + to_xyz[r][1] * c[1] + to_xyz[r][2] * c[2]);
            }
        }
    });
    if (stride != w || off_x != 0 || off_y != 0)
        for (int y = 0; y < h; ++y)
            std::memmove(&rgb[size_t(y) * w * 3], &rgb[(size_t(y + off_y) * stride + off_x) * 3], size_t(w) * 3 * sizeof(float));
    rgb.resize(size_t(w) * h * 3);  // without copying
    out.xyz.swap(rgb);
    out.clipped_share = double(st.clipped) / double(size_t(st.crop_w) * st.crop_h);  // at full resolution
    tm.xyz_matrix = ms_from(t_part);
    out.meter_scale = meter_scale(out.xyz, w, h, meter, region, view);
    if (!linear_raw) out.meter_scale = std::min(out.meter_scale, std::pow(2.0, GAIN_LIMIT_EV));
    tm.xyz_meter = ms_from(t_part);
    {
        const double scale = out.meter_scale;
        float* v = out.xyz.data();
        parallel_rows(h, [&](int y0, int y1) {
            for (size_t i = size_t(y0) * w * 3; i < size_t(y1) * w * 3; ++i) v[i] = float(v[i] * scale);
        });
    }
    tm.xyz_scale = ms_from(t_part);
    tm.xyz = ms_from(t);
    return true;
}

bool develop_scene(RawImage& raw, Meter meter, Scene& out, std::string& error, int max_size, const MeterRegion& region,
                   const ViewMeter& view) {
    RawStage st;
    if (!raw_stage(raw, st, error)) return false;
    const bool ok = finish_scene(st, false, meter, out, error, max_size, region, view);
    raw.tags.swap(st.tags);  // the caller keeps its tags
    return ok;
}

}  // namespace nlg::develop
