#include "develop/jpegdec.h"

#include <algorithm>
#include <array>
#include <cstring>

namespace nlg::develop {
namespace {

constexpr int kZigzag[64] = {0,  1,  8,  16, 9,  2,  3,  10, 17, 24, 32, 25, 18, 11, 4,  5,  12, 19, 26, 33, 40, 48,
                             41, 34, 27, 20, 13, 6,  7,  14, 21, 28, 35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23,
                             30, 37, 44, 51, 58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63};

constexpr int kConstBits = 13, kPass1Bits = 2;
constexpr int64_t F0298 = 2446, F0390 = 3196, F0541 = 4433, F0765 = 6270, F0899 = 7373, F1175 = 9633, F1501 = 12299,
                  F1847 = 15137, F1961 = 16069, F2053 = 16819, F2562 = 20995, F3072 = 25172;

inline int64_t descale(int64_t x, int n) { return (x + (int64_t(1) << (n - 1))) >> n; }

// One pass of the ISLOW IDCT (jidctint.c) over 8 values at distance stride
void butterfly(const int64_t* v, int64_t* out, int shift) {
    int64_t z1 = (v[2] + v[6]) * F0541;
    const int64_t tmp2 = z1 + v[6] * (-F1847), tmp3 = z1 + v[2] * F0765;
    const int64_t tmp0 = (v[0] + v[4]) * (int64_t(1) << kConstBits), tmp1 = (v[0] - v[4]) * (int64_t(1) << kConstBits);
    const int64_t tmp10 = tmp0 + tmp3, tmp13 = tmp0 - tmp3, tmp11 = tmp1 + tmp2, tmp12 = tmp1 - tmp2;
    int64_t t0 = v[7], t1 = v[5], t2 = v[3], t3 = v[1];
    z1 = t0 + t3;
    int64_t z2 = t1 + t2, z3 = t0 + t2, z4 = t1 + t3;
    const int64_t z5 = (z3 + z4) * F1175;
    t0 *= F0298;
    t1 *= F2053;
    t2 *= F3072;
    t3 *= F1501;
    z1 *= -F0899;
    z2 *= -F2562;
    z3 *= -F1961;
    z4 *= -F0390;
    z3 += z5;
    z4 += z5;
    t0 += z1 + z3;
    t1 += z2 + z4;
    t2 += z2 + z3;
    t3 += z1 + z4;
    out[0] = descale(tmp10 + t3, shift);
    out[7] = descale(tmp10 - t3, shift);
    out[1] = descale(tmp11 + t2, shift);
    out[6] = descale(tmp11 - t2, shift);
    out[2] = descale(tmp12 + t1, shift);
    out[5] = descale(tmp12 - t1, shift);
    out[3] = descale(tmp13 + t0, shift);
    out[4] = descale(tmp13 - t0, shift);
}

// Block (natural order) × quantization → 8 × 8 samples
void idct_islow(const int16_t* coef, const uint16_t* q, uint8_t* out, int out_stride) {
    int64_t ws[64];
    for (int col = 0; col < 8; ++col) {
        int64_t v[8];
        bool ac = false;
        for (int k = 0; k < 8; ++k) {
            v[k] = int64_t(coef[k * 8 + col]) * q[k * 8 + col];
            if (k && v[k]) ac = true;
        }
        if (!ac) {
            for (int k = 0; k < 8; ++k) ws[k * 8 + col] = v[0] * (1 << kPass1Bits);
            continue;
        }
        int64_t r[8];
        butterfly(v, r, kConstBits - kPass1Bits);
        for (int k = 0; k < 8; ++k) ws[k * 8 + col] = r[k];
    }
    for (int row = 0; row < 8; ++row) {
        const int64_t* v = &ws[row * 8];
        bool ac = false;
        for (int k = 1; k < 8; ++k) ac = ac || v[k];
        int64_t r[8];
        if (!ac) {
            for (int k = 0; k < 8; ++k) r[k] = descale(v[0], kPass1Bits + 3);
        } else {
            butterfly(v, r, kConstBits + kPass1Bits + 3);
        }
        for (int k = 0; k < 8; ++k) out[row * out_stride + k] = uint8_t(std::clamp<int64_t>(r[k] + 128, 0, 255));
    }
}

struct Huff {
    int maxcode[18];
    std::array<int, 17> valptr{}, mincode{};
    std::vector<uint8_t> symbols;
    bool present = false;
};

void build_huff(const uint8_t* counts, const uint8_t* syms, Huff& h) {
    int n = 0;
    for (int i = 0; i < 16; ++i) n += counts[i];
    h.symbols.assign(syms, syms + n);
    int code = 0, k = 0;
    for (int len = 1; len <= 16; ++len) {
        h.valptr[size_t(len)] = k;
        h.mincode[size_t(len)] = code;
        code += counts[len - 1];
        k += counts[len - 1];
        h.maxcode[len] = counts[len - 1] ? code - 1 : -1;
        code <<= 1;
    }
    h.maxcode[17] = 0x7fffffff;
    h.present = true;
}

struct Bits {
    const uint8_t* d;
    size_t size, p;
    uint64_t acc = 0;
    int n = 0;
    void fill() {
        while (n <= 48) {
            uint8_t b = 0;
            if (p < size) {
                b = d[p];
                if (b == 0xFF) {
                    const uint8_t next = p + 1 < size ? d[p + 1] : 0;
                    if (next == 0x00) p += 2;
                    else b = 0;  // marker: fill with zeros
                } else {
                    ++p;
                }
            }
            acc = (acc << 8) | b;
            n += 8;
        }
    }
    int bits(int k) {
        if (!k) return 0;
        if (n < k) fill();
        n -= k;
        return int((acc >> n) & ((uint64_t(1) << k) - 1));
    }
    bool huff(const Huff& h, int& sym) {
        int code = 0;
        for (int len = 1; len <= 16; ++len) {
            code = (code << 1) | bits(1);
            if (code <= h.maxcode[len]) {
                sym = h.symbols[size_t(h.valptr[size_t(len)] + code - h.mincode[size_t(len)])];
                return true;
            }
        }
        return false;
    }
    void restart() {
        acc = 0;
        n = 0;
        while (p + 1 < size && !(d[p] == 0xFF && d[p + 1] >= 0xD0 && d[p + 1] <= 0xD7)) ++p;
        p += 2;
    }
};

inline int extend(int v, int s) { return s && v < (1 << (s - 1)) ? v - (1 << s) + 1 : v; }

struct Comp {
    int id = 0, h = 1, v = 1, tq = 0, bx = 0, by = 0, w = 0, hgt = 0;
    std::vector<int16_t> coef;  // by × bx × 64
};

// Upsampling like libjpeg (jdsample.c), plane at the actual size of the component
void upsample(const std::vector<int32_t>& p, int pw, int ph, int fh, int fv, std::vector<int32_t>& out, int& ow, int& oh) {
    ow = pw * fh;
    oh = ph * fv;
    out.assign(size_t(ow) * oh, 0);
    auto at = [&](int y, int x) { return p[size_t(std::clamp(y, 0, ph - 1)) * pw + std::clamp(x, 0, pw - 1)]; };
    if (fh == 1 && fv == 1) {
        out = p;
    } else if (fh == 2 && fv == 1) {
        for (int y = 0; y < ph; ++y)
            for (int x = 0; x < pw; ++x) {
                const int c = at(y, x);
                out[size_t(y) * ow + 2 * x] = x == 0 ? c : (3 * c + at(y, x - 1) + 1) >> 2;
                out[size_t(y) * ow + 2 * x + 1] = x == pw - 1 ? c : (3 * c + at(y, x + 1) + 2) >> 2;
            }
    } else if (fh == 1 && fv == 2) {
        for (int y = 0; y < ph; ++y)
            for (int x = 0; x < pw; ++x) {
                const int c = at(y, x);
                out[size_t(2 * y) * ow + x] = (3 * c + at(y - 1, x) + 1) >> 2;
                out[size_t(2 * y + 1) * ow + x] = (3 * c + at(y + 1, x) + 2) >> 2;
            }
    } else if (fh == 2 && fv == 2) {
        for (int y = 0; y < ph; ++y)
            for (int v = 0; v < 2; ++v) {
                const int other = v == 0 ? y - 1 : y + 1;
                auto cs = [&](int x) { return 3 * at(y, x) + at(other, x); };
                int32_t* row = &out[size_t(2 * y + v) * ow];
                for (int x = 0; x < pw; ++x) {
                    const int c = cs(x);
                    row[2 * x] = x == 0 ? (4 * c + 8) >> 4 : (3 * c + cs(x - 1) + 8) >> 4;
                    row[2 * x + 1] = x == pw - 1 ? (4 * c + 7) >> 4 : (3 * c + cs(x + 1) + 7) >> 4;
                }
            }
    } else {
        for (int y = 0; y < oh; ++y)
            for (int x = 0; x < ow; ++x) out[size_t(y) * ow + x] = at(y / fv, x / fh);
    }
}

}  // namespace

bool decode_jpeg_baseline(const uint8_t* data, size_t size, std::vector<uint8_t>& out, int& width, int& height,
                          int& components, std::string& error, int max_width, int max_height) {
    if (size < 4 || data[0] != 0xFF || data[1] != 0xD8) return error = "JPEG: no SOI", false;
    std::array<std::array<uint16_t, 64>, 4> qt{};
    std::array<Huff, 4> dc{}, ac{};
    std::vector<Comp> comps;
    int restart = 0, transform = -1, hmax = 1, vmax = 1;
    width = height = 0;
    size_t pos = 2;
    while (pos + 1 < size) {
        if (data[pos] != 0xFF) {
            ++pos;
            continue;
        }
        const uint8_t marker = data[pos + 1];
        pos += 2;
        if (marker == 0xD8 || marker == 0x01 || marker == 0xFF || (marker >= 0xD0 && marker <= 0xD7)) {
            if (marker == 0xFF) --pos;
            continue;
        }
        if (marker == 0xD9) break;
        if (pos + 2 > size) return error = "JPEG: truncated", false;
        const size_t len = (size_t(data[pos]) << 8) | data[pos + 1];
        if (len < 2 || pos + len > size) return error = "JPEG: segment corrupt", false;
        const uint8_t* seg = data + pos + 2;
        const size_t sl = len - 2;
        if (marker == 0xC0 || marker == 0xC1) {
            if (sl < 6 || seg[0] != 8) return error = "JPEG: 8 bit only", false;
            height = (seg[1] << 8) | seg[2];
            width = (seg[3] << 8) | seg[4];
            const int nc = seg[5];
            if (nc < 1 || nc > 4 || sl < size_t(6 + 3 * nc) || width <= 0 || height <= 0)
                return error = "JPEG: frame invalid", false;
            // 65 535 × 65 535 from the SOF required many GB and ended the app (bad_alloc through JNI)
            if (uint64_t(width) * uint64_t(height) > 200'000'000ull) return error = "JPEG: too large", false;
            comps.resize(size_t(nc));
            for (int i = 0; i < nc; ++i) {
                comps[size_t(i)].id = seg[6 + 3 * i];
                comps[size_t(i)].h = seg[7 + 3 * i] >> 4;
                comps[size_t(i)].v = seg[7 + 3 * i] & 15;
                comps[size_t(i)].tq = seg[8 + 3 * i] & 3;
                if (comps[size_t(i)].h < 1 || comps[size_t(i)].h > 4 || comps[size_t(i)].v < 1 || comps[size_t(i)].v > 4)
                    return error = "JPEG: sampling factor invalid", false;
            }
            for (const Comp& c : comps) {
                hmax = std::max(hmax, c.h);
                vmax = std::max(vmax, c.v);
            }
            // Larger than the expected tile, rounded up to whole MCUs: 65 536 tiles onto the same small JPEG with
            // 14 142 × 14 142 would otherwise cost ≈ 3 GB each (audit 2026-11-26)
            auto up = [](int64_t n, int64_t m) { return (n + m - 1) / m * m; };
            if ((max_width > 0 && width > up(max_width, 8 * hmax)) || (max_height > 0 && height > up(max_height, 8 * vmax)))
                return error = "JPEG: larger than the tile", false;
            const int mcux = (width + 8 * hmax - 1) / (8 * hmax), mcuy = (height + 8 * vmax - 1) / (8 * vmax);
            for (Comp& c : comps) {
                c.bx = mcux * c.h;
                c.by = mcuy * c.v;
                c.coef.assign(size_t(c.bx) * c.by * 64, 0);
                c.w = (width * c.h + hmax - 1) / hmax;
                c.hgt = (height * c.v + vmax - 1) / vmax;
            }
        } else if ((marker >= 0xC2 && marker <= 0xCF) && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
            return error = "JPEG: only sequential baseline JPEG with Huffman", false;
        } else if (marker == 0xC4) {
            size_t p = 0;
            while (p + 17 <= sl) {
                const int tc = seg[p] >> 4, th = seg[p] & 3;
                int n = 0;
                for (int i = 0; i < 16; ++i) n += seg[p + 1 + i];
                if (p + 17 + size_t(n) > sl) return error = "JPEG: Huffman table corrupt", false;
                build_huff(seg + p + 1, seg + p + 17, tc == 0 ? dc[size_t(th)] : ac[size_t(th)]);
                p += 17 + size_t(n);
            }
        } else if (marker == 0xDB) {
            size_t p = 0;
            while (p < sl) {
                const int pq = seg[p] >> 4, tq = seg[p] & 3;
                if (p + 1 + (pq ? 128 : 64) > sl) return error = "JPEG: quantization corrupt", false;
                for (int i = 0; i < 64; ++i)
                    qt[size_t(tq)][size_t(kZigzag[i])] =
                        pq ? uint16_t((seg[p + 1 + 2 * i] << 8) | seg[p + 2 + 2 * i]) : seg[p + 1 + i];
                p += pq ? 129 : 65;
            }
        } else if (marker == 0xDD) {
            if (sl >= 2) restart = (seg[0] << 8) | seg[1];
        } else if (marker == 0xEE && sl >= 12 && std::memcmp(seg, "Adobe", 5) == 0) {
            transform = seg[11];
        } else if (marker == 0xDA) {
            if (comps.empty()) return error = "JPEG: scan before the frame", false;
            // Check the component count against the segment length (otherwise up to 510 bytes behind the segment would be read), like ljpeg.cpp
            const int ns = sl > 0 ? seg[0] : 0;
            if (ns < 1 || ns > 4 || sl < size_t(1 + 2 * ns + 3)) return error = "JPEG: SOS corrupt", false;
            struct SC {
                Comp* c;
                const Huff* dc;
                const Huff* ac;
                int pred = 0;
            };
            std::vector<SC> sc;
            for (int i = 0; i < ns; ++i) {
                Comp* c = nullptr;
                for (Comp& cc : comps)
                    if (cc.id == seg[1 + 2 * i]) c = &cc;
                const uint8_t t = seg[2 + 2 * i];
                if (!c || !dc[t >> 4 & 3].present || !ac[t & 3].present) return error = "JPEG: scan incomplete", false;
                sc.push_back({c, &dc[t >> 4 & 3], &ac[t & 3]});
            }
            Bits bits{data, size, pos + len};
            auto block = [&](SC& s, int16_t* out) -> bool {
                int sym = 0;
                if (!bits.huff(*s.dc, sym) || sym > 16) return false;  // DC size > 16: shifting would be undefined
                // Modulo 2^16 like the int16 coefficient: the sum of many DC differences overflowed int (undefined)
                s.pred = int16_t(uint16_t(uint32_t(s.pred) + uint32_t(extend(bits.bits(sym), sym))));
                out[0] = int16_t(s.pred);
                for (int i = 1; i < 64;) {
                    if (!bits.huff(*s.ac, sym)) return false;
                    const int r = sym >> 4, sz = sym & 15;
                    if (sz == 0) {
                        if (r != 15) break;
                        i += 16;
                        continue;
                    }
                    i += r;
                    if (i > 63) return false;
                    out[kZigzag[i]] = int16_t(extend(bits.bits(sz), sz));
                    ++i;
                }
                return true;
            };
            if (ns == 1) {  // not interleaved: blocks over the actual size of the component
                Comp& c = *sc[0].c;
                const int nbx = (c.w + 7) / 8, nby = (c.hgt + 7) / 8;
                for (int n = 0; n < nbx * nby; ++n) {
                    if (restart && n && n % restart == 0) {
                        bits.restart();
                        sc[0].pred = 0;
                    }
                    const int by = n / nbx, bx = n % nbx;
                    if (!block(sc[0], &c.coef[(size_t(by) * c.bx + bx) * 64])) return error = "JPEG: Huffman data corrupt", false;
                }
            } else {
                const int mcux = (width + 8 * hmax - 1) / (8 * hmax), mcuy = (height + 8 * vmax - 1) / (8 * vmax);
                for (int n = 0; n < mcux * mcuy; ++n) {
                    if (restart && n && n % restart == 0) {
                        bits.restart();
                        for (SC& s : sc) s.pred = 0;
                    }
                    const int my = n / mcux, mx = n % mcux;
                    for (SC& s : sc)
                        for (int v = 0; v < s.c->v; ++v)
                            for (int h = 0; h < s.c->h; ++h) {
                                const size_t b = size_t(my * s.c->v + v) * s.c->bx + size_t(mx * s.c->h + h);
                                if (!block(s, &s.c->coef[b * 64])) return error = "JPEG: Huffman data corrupt", false;
                            }
                }
            }
            size_t p = bits.p;  // after the entropy data: next marker that is not a restart
            while (p + 1 < size && !(data[p] == 0xFF && data[p + 1] != 0x00 && !(data[p + 1] >= 0xD0 && data[p + 1] <= 0xD7)))
                ++p;
            pos = p;
            continue;
        }
        pos += len;
    }
    if (comps.empty()) return error = "JPEG: no frame", false;
    components = int(comps.size());
    std::vector<std::vector<int32_t>> planes;
    for (const Comp& c : comps) {
        const int pw = c.bx * 8, ph = c.by * 8;
        std::vector<uint8_t> full(size_t(pw) * ph);
        for (int by = 0; by < c.by; ++by)
            for (int bx = 0; bx < c.bx; ++bx)
                idct_islow(&c.coef[(size_t(by) * c.bx + bx) * 64], qt[size_t(c.tq)].data(),
                           &full[size_t(by * 8) * pw + bx * 8], pw);
        std::vector<int32_t> plane(size_t(c.w) * c.hgt);
        for (int y = 0; y < c.hgt; ++y)
            for (int x = 0; x < c.w; ++x) plane[size_t(y) * c.w + x] = full[size_t(y) * pw + x];
        std::vector<int32_t> up;
        int uw = 0, uh = 0;
        upsample(plane, c.w, c.hgt, hmax / c.h, vmax / c.v, up, uw, uh);
        std::vector<int32_t> crop(size_t(width) * height);
        for (int y = 0; y < height; ++y)
            for (int x = 0; x < width; ++x) crop[size_t(y) * width + x] = up[size_t(std::min(y, uh - 1)) * uw + std::min(x, uw - 1)];
        planes.push_back(std::move(crop));
    }
    out.assign(size_t(width) * height * components, 0);
    const size_t n = size_t(width) * height;
    if (components == 3 && transform != 0) {  // YCbCr → RGB (jdcolor.c)
        auto fix = [](double v) { return int64_t(v * 65536.0 + 0.5); };
        int64_t cr_r[256], cb_b[256], cr_g[256], cb_g[256];
        for (int i = 0; i < 256; ++i) {
            const int64_t x = i - 128;
            cr_r[i] = (fix(1.40200) * x + 32768) >> 16;
            cb_b[i] = (fix(1.77200) * x + 32768) >> 16;
            cr_g[i] = -fix(0.71414) * x;
            cb_g[i] = -fix(0.34414) * x + 32768;
        }
        for (size_t i = 0; i < n; ++i) {
            const int64_t y = planes[0][i];
            const int cb = std::clamp(planes[1][i], 0, 255), cr = std::clamp(planes[2][i], 0, 255);
            out[i * 3] = uint8_t(std::clamp<int64_t>(y + cr_r[cr], 0, 255));
            out[i * 3 + 1] = uint8_t(std::clamp<int64_t>(y + ((cb_g[cb] + cr_g[cr]) >> 16), 0, 255));
            out[i * 3 + 2] = uint8_t(std::clamp<int64_t>(y + cb_b[cb], 0, 255));
        }
    } else {
        for (size_t i = 0; i < n; ++i)
            for (int k = 0; k < components; ++k) out[i * components + k] = uint8_t(std::clamp(planes[size_t(k)][i], 0, 255));
    }
    return true;
}

}  // namespace nlg::develop
