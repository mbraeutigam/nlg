#include "develop/jpeg.h"
#include "util/parallel.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <functional>
#include <thread>

namespace nlg::develop {
namespace {

// IJG standard tables (ITU T.81, Annex K.1), row order
constexpr int kLumQ[64] = {16, 11, 10, 16, 24,  40,  51,  61,  12, 12, 14, 19, 26,  58,  60,  55,
                           14, 13, 16, 24, 40,  57,  69,  56,  14, 17, 22, 29, 51,  87,  80,  62,
                           18, 22, 37, 56, 68,  109, 103, 77,  24, 35, 55, 64, 81,  104, 113, 92,
                           49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99};
constexpr int kChrQ[64] = {17, 18, 24, 47, 99, 99, 99, 99, 18, 21, 26, 66, 99, 99, 99, 99, 24, 26, 56, 99, 99, 99,
                           99, 99, 47, 66, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99,
                           99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99};
constexpr int kZigzag[64] = {0,  1,  8,  16, 9,  2,  3,  10, 17, 24, 32, 25, 18, 11, 4,  5,  12, 19, 26, 33, 40, 48,
                             41, 34, 27, 20, 13, 6,  7,  14, 21, 28, 35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23,
                             30, 37, 44, 51, 58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63};

// Standard Huffman tables (K.3): count per length, symbols
constexpr uint8_t kDcLumBits[16] = {0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0};
constexpr uint8_t kDcLumVal[12] = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11};
constexpr uint8_t kDcChrBits[16] = {0, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0};
constexpr uint8_t kDcChrVal[12] = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11};
constexpr uint8_t kAcLumBits[16] = {0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 0x7d};
constexpr uint8_t kAcLumVal[162] = {
    0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12, 0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07, 0x22, 0x71, 0x14,
    0x32, 0x81, 0x91, 0xa1, 0x08, 0x23, 0x42, 0xb1, 0xc1, 0x15, 0x52, 0xd1, 0xf0, 0x24, 0x33, 0x62, 0x72, 0x82, 0x09,
    0x0a, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x25, 0x26, 0x27, 0x28, 0x29, 0x2a, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a,
    0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a, 0x63, 0x64, 0x65,
    0x66, 0x67, 0x68, 0x69, 0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88,
    0x89, 0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5, 0xa6, 0xa7, 0xa8, 0xa9,
    0xaa, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3, 0xc4, 0xc5, 0xc6, 0xc7, 0xc8, 0xc9, 0xca,
    0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda, 0xe1, 0xe2, 0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9, 0xea,
    0xf1, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8, 0xf9, 0xfa};
constexpr uint8_t kAcChrBits[16] = {0, 2, 1, 2, 4, 4, 3, 4, 7, 5, 4, 4, 0, 1, 2, 0x77};
constexpr uint8_t kAcChrVal[162] = {
    0x00, 0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21, 0x31, 0x06, 0x12, 0x41, 0x51, 0x07, 0x61, 0x71, 0x13, 0x22, 0x32,
    0x81, 0x08, 0x14, 0x42, 0x91, 0xa1, 0xb1, 0xc1, 0x09, 0x23, 0x33, 0x52, 0xf0, 0x15, 0x62, 0x72, 0xd1, 0x0a, 0x16,
    0x24, 0x34, 0xe1, 0x25, 0xf1, 0x17, 0x18, 0x19, 0x1a, 0x26, 0x27, 0x28, 0x29, 0x2a, 0x35, 0x36, 0x37, 0x38, 0x39,
    0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a, 0x63, 0x64,
    0x65, 0x66, 0x67, 0x68, 0x69, 0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a, 0x82, 0x83, 0x84, 0x85, 0x86,
    0x87, 0x88, 0x89, 0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5, 0xa6, 0xa7,
    0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3, 0xc4, 0xc5, 0xc6, 0xc7, 0xc8,
    0xc9, 0xca, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda, 0xe2, 0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9,
    0xea, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8, 0xf9, 0xfa};

struct Code {
    uint16_t code = 0;
    uint8_t len = 0;
};

std::array<Code, 256> build(const uint8_t bits[16], const uint8_t* vals) {
    std::array<Code, 256> t{};
    int code = 0, k = 0;
    for (int len = 1; len <= 16; ++len) {
        for (int i = 0; i < bits[len - 1]; ++i, ++k, ++code) t[vals[k]] = {uint16_t(code), uint8_t(len)};
        code <<= 1;
    }
    return t;
}

// IJG: scaling of the tables by quality (jcparam.c)
std::array<int, 64> scaled(const int base[64], int quality) {
    quality = std::clamp(quality, 1, 100);
    const int s = quality < 50 ? 5000 / quality : 200 - 2 * quality;
    std::array<int, 64> q{};
    for (int i = 0; i < 64; ++i) q[size_t(i)] = std::clamp((base[i] * s + 50) / 100, 1, 255);
    return q;
}

// AAN forward DCT in float (Arai, Agui, Nakajima); scaling is in the divisors
void fdct(float d[64]) {
    for (int pass = 0; pass < 2; ++pass) {
        for (int i = 0; i < 8; ++i) {
            float* p = pass == 0 ? d + i * 8 : d + i;
            const int s = pass == 0 ? 1 : 8;
            const float t0 = p[0] + p[7 * s], t7 = p[0] - p[7 * s], t1 = p[s] + p[6 * s], t6 = p[s] - p[6 * s];
            const float t2 = p[2 * s] + p[5 * s], t5 = p[2 * s] - p[5 * s], t3 = p[3 * s] + p[4 * s],
                        t4 = p[3 * s] - p[4 * s];
            float t10 = t0 + t3, t13 = t0 - t3, t11 = t1 + t2, t12 = t1 - t2;
            p[0] = t10 + t11;
            p[4 * s] = t10 - t11;
            const float z1 = (t12 + t13) * 0.707106781f;
            p[2 * s] = t13 + z1;
            p[6 * s] = t13 - z1;
            t10 = t4 + t5;
            t11 = t5 + t6;
            t12 = t6 + t7;
            const float z5 = (t10 - t12) * 0.382683433f, z2 = 0.541196100f * t10 + z5, z4 = 1.306562965f * t12 + z5,
                        z3 = t11 * 0.707106781f;
            const float z11 = t7 + z3, z13 = t7 - z3;
            p[5 * s] = z13 + z2;
            p[3 * s] = z13 - z2;
            p[s] = z11 + z4;
            p[7 * s] = z11 - z4;
        }
    }
}

std::array<float, 64> divisors(const std::array<int, 64>& q) {
    static const double aan[8] = {1.0, 1.387039845, 1.306562965, 1.175875602, 1.0, 0.785694958, 0.541196100, 0.275899379};
    std::array<float, 64> d{};
    for (int r = 0; r < 8; ++r)
        for (int c = 0; c < 8; ++c) d[size_t(r * 8 + c)] = float(1.0 / (q[size_t(r * 8 + c)] * aan[r] * aan[c] * 8.0));
    return d;
}

// Bit sequence of a section (an MCU row), most significant bit first, still without zero byte after 0xFF (append_bits
// inserts it). The sections are created in parallel and then appended in image order: the file
// is byte for byte the same as with a single pass over all blocks.
struct Writer {
    std::vector<uint8_t> out;  // finished whole bytes
    uint64_t acc = 0;          // bit buffer, the lower n bits are valid
    int n = 0;
    void bits(uint32_t v, int len) {  // len ≤ 16; stored only when 32 bits have accumulated
        acc = (acc << len) | (v & ((1u << len) - 1));
        n += len;
        if (n >= 32) {
            n -= 32;
            const uint32_t w = uint32_t(acc >> n);
            const uint8_t b[4] = {uint8_t(w >> 24), uint8_t(w >> 16), uint8_t(w >> 8), uint8_t(w)};
            out.insert(out.end(), b, b + 4);
        }
    }
    // At the end of the row: store the remaining whole bytes; fewer than 8 bits remain in acc
    void finish() {
        while (n >= 8) {
            n -= 8;
            out.push_back(uint8_t(acc >> n));
        }
        acc &= (uint64_t(1) << n) - 1;
    }
};

// Appends the bits of a section to the data stream: o gets whole bytes (a zero byte after 0xFF, as the
// standard requires); cur and k hold the last k < 8 bits that do not yet fill a whole byte. The section is
// usually not byte-aligned to the stream, so every byte is shifted by k bits.
void append_bits(std::vector<uint8_t>& o, uint32_t& cur, int& k, const Writer& part) {
    auto emit = [&](uint8_t b) {
        o.push_back(b);
        if (b == 0xFF) o.push_back(0);
    };
    if (k == 0) {
        for (uint8_t b : part.out) emit(b);
    } else {
        for (uint8_t b : part.out) {
            emit(uint8_t((cur << (8 - k)) | (uint32_t(b) >> k)));
            cur = b & ((1u << k) - 1);
        }
    }
    cur = (cur << part.n) | uint32_t(part.acc);
    k += part.n;
    if (k >= 8) {
        k -= 8;
        emit(uint8_t(cur >> k));
        cur &= (1u << k) - 1;
    }
}

void marker(std::vector<uint8_t>& o, uint8_t m) {
    o.push_back(0xFF);
    o.push_back(m);
}
void u16(std::vector<uint8_t>& o, int v) {
    o.push_back(uint8_t(v >> 8));
    o.push_back(uint8_t(v));
}

int category(int v) {  // size category per T.81: number of bits of |v| (0 for 0)
    const uint32_t a = uint32_t(std::abs(v));
    return a ? 32 - __builtin_clz(a) : 0;
}

void encode_block(Writer& w, const int16_t q[64], int& dc, const std::array<Code, 256>& dct, const std::array<Code, 256>& act) {
    const int diff = q[0] - dc;
    dc = q[0];
    int c = category(diff);
    w.bits(dct[size_t(c)].code, dct[size_t(c)].len);
    if (c) w.bits(uint32_t(diff < 0 ? diff - 1 : diff), c);
    int run = 0;
    for (int k = 1; k < 64; ++k) {
        const int v = q[kZigzag[k]];
        if (!v) {
            ++run;
            continue;
        }
        while (run > 15) {
            w.bits(act[0xF0].code, act[0xF0].len);
            run -= 16;
        }
        c = category(v);
        const int sym = (run << 4) | c;
        w.bits(act[size_t(sym)].code, act[size_t(sym)].len);
        w.bits(uint32_t(v < 0 ? v - 1 : v), c);
        run = 0;
    }
    if (run) w.bits(act[0].code, act[0].len);
}

void parallel(int rows, const std::function<void(int, int)>& fn) { parallel_rows(rows, fn, 8); }

}  // namespace

std::vector<uint8_t> encode_jpeg(const uint8_t* rgb, int w, int h, const JpegOptions& opt) {
    const bool sub = opt.subsampling420;
    const int mcu = sub ? 16 : 8;
    const int mx = (w + mcu - 1) / mcu, my = (h + mcu - 1) / mcu;
    const int ny = sub ? 4 : 1;  // Y blocks per MCU
    const auto ql = scaled(kLumQ, opt.quality), qc = scaled(kChrQ, opt.quality);
    const auto dl = divisors(ql), dc_ = divisors(qc);
    auto px = [&](int x, int y, int c) {
        x = std::min(x, w - 1);
        y = std::min(y, h - 1);
        return float(rgb[(size_t(y) * w + x) * 3 + c]);
    };
    auto ycc = [&](int x, int y, float& Y, float& cb, float& cr) {
        const float r = px(x, y, 0), g = px(x, y, 1), b = px(x, y, 2);
        Y = 0.299f * r + 0.587f * g + 0.114f * b - 128.0f;
        cb = -0.168736f * r - 0.331264f * g + 0.5f * b;
        cr = 0.5f * r - 0.418688f * g - 0.081312f * b;
    };
    // DCT and quantization of the MCU (bx, by) into out ((ny + 2) × 64 coefficients)
    auto dct_mcu = [&](int bx, int by, int16_t* out) {
        float blk[64];
        auto put = [&](const std::array<float, 64>& div, int16_t* o) {
            fdct(blk);
            for (int k = 0; k < 64; ++k) o[k] = int16_t(std::lround(blk[k] * div[size_t(k)]));
        };
        if (!sub) {
            float cbb[64], crb[64];
            for (int r = 0; r < 8; ++r)
                for (int c = 0; c < 8; ++c) ycc(bx * 8 + c, by * 8 + r, blk[r * 8 + c], cbb[r * 8 + c], crb[r * 8 + c]);
            put(dl, out);
            std::copy(cbb, cbb + 64, blk);
            put(dc_, out + 64);
            std::copy(crb, crb + 64, blk);
            put(dc_, out + 128);
        } else {
            float cbs[64]{}, crs[64]{};
            for (int q = 0; q < 4; ++q) {
                const int ox = bx * 16 + (q % 2) * 8, oy = by * 16 + (q / 2) * 8;
                for (int r = 0; r < 8; ++r)
                    for (int c = 0; c < 8; ++c) {
                        float cb, cr;
                        ycc(ox + c, oy + r, blk[r * 8 + c], cb, cr);
                        const int i = ((q / 2) * 4 + r / 2) * 8 + (q % 2) * 4 + c / 2;
                        cbs[i] += 0.25f * cb;
                        crs[i] += 0.25f * cr;
                    }
                put(dl, out + q * 64);
            }
            std::copy(cbs, cbs + 64, blk);
            put(dc_, out + 4 * 64);
            std::copy(crs, crs + 64, blk);
            put(dc_, out + 5 * 64);
        }
    };

    std::vector<uint8_t> o = {0xFF, 0xD8};
    // APP0 JFIF
    marker(o, 0xE0);
    u16(o, 16);
    for (char c : {'J', 'F', 'I', 'F', '\0'}) o.push_back(uint8_t(c));
    o.insert(o.end(), {1, 2, 0, 0, 1, 0, 1, 0, 0});
    if (!opt.exif.empty() && opt.exif.size() + 2 <= 65535) {
        marker(o, 0xE1);
        u16(o, int(opt.exif.size() + 2));
        o.insert(o.end(), opt.exif.begin(), opt.exif.end());
    }
    if (!opt.icc.empty()) {  // ICC_PROFILE in chunks of at most 65519 bytes
        const size_t chunk = 65519;
        const size_t count = (opt.icc.size() + chunk - 1) / chunk;
        for (size_t k = 0; k < count; ++k) {
            const size_t a = k * chunk, b = std::min(opt.icc.size(), a + chunk);
            marker(o, 0xE2);
            u16(o, int(2 + 12 + 2 + (b - a)));
            for (char c : {'I', 'C', 'C', '_', 'P', 'R', 'O', 'F', 'I', 'L', 'E', '\0'}) o.push_back(uint8_t(c));
            o.push_back(uint8_t(k + 1));
            o.push_back(uint8_t(count));
            o.insert(o.end(), opt.icc.begin() + long(a), opt.icc.begin() + long(b));
        }
    }
    // DQT (zigzag order)
    marker(o, 0xDB);
    u16(o, 2 + 2 * 65);
    for (int t = 0; t < 2; ++t) {
        o.push_back(uint8_t(t));
        const auto& q = t == 0 ? ql : qc;
        for (int k = 0; k < 64; ++k) o.push_back(uint8_t(q[size_t(kZigzag[k])]));
    }
    // SOF0
    marker(o, 0xC0);
    u16(o, 17);
    o.push_back(8);
    u16(o, h);
    u16(o, w);
    o.push_back(3);
    o.insert(o.end(), {1, uint8_t(sub ? 0x22 : 0x11), 0, 2, 0x11, 1, 3, 0x11, 1});
    // DHT
    marker(o, 0xC4);
    u16(o, 2 + (1 + 16 + 12) * 2 + (1 + 16 + 162) * 2);
    auto dht = [&](uint8_t cls, const uint8_t* bits, const uint8_t* vals, int n) {
        o.push_back(cls);
        o.insert(o.end(), bits, bits + 16);
        o.insert(o.end(), vals, vals + n);
    };
    dht(0x00, kDcLumBits, kDcLumVal, 12);
    dht(0x10, kAcLumBits, kAcLumVal, 162);
    dht(0x01, kDcChrBits, kDcChrVal, 12);
    dht(0x11, kAcChrBits, kAcChrVal, 162);
    // SOS
    marker(o, 0xDA);
    u16(o, 12);
    o.insert(o.end(), {3, 1, 0x00, 2, 0x11, 3, 0x11, 0, 63, 0});
    const auto dlt = build(kDcLumBits, kDcLumVal), alt = build(kAcLumBits, kAcLumVal);
    const auto dct = build(kDcChrBits, kDcChrVal), act = build(kAcChrBits, kAcChrVal);
    // DCT and Huffman coding per MCU row in parallel, each row into its own bit sequence; only the coefficients of one row
    // per thread are kept. The DC component is coded against the block before it; the predecessor at the start of the
    // row (last MCU of the row above) is computed once more here, so the rows do not depend on each other.
    const size_t per_mcu = size_t(ny + 2) * 64;
    std::vector<Writer> rows(static_cast<size_t>(my));
    parallel(my, [&](int y0, int y1) {
        std::vector<int16_t> coef(size_t(mx) * per_mcu), prev(per_mcu);  // per thread
        for (int by = y0; by < y1; ++by) {
            Writer& wr = rows[size_t(by)];
            wr.out.reserve(size_t(mx) * per_mcu / 4);
            int dy = 0, dcb = 0, dcr = 0;
            if (by > 0) {
                dct_mcu(mx - 1, by - 1, prev.data());
                dy = prev[size_t(ny - 1) * 64];
                dcb = prev[size_t(ny) * 64];
                dcr = prev[size_t(ny + 1) * 64];
            }
            for (int bx = 0; bx < mx; ++bx) dct_mcu(bx, by, &coef[size_t(bx) * per_mcu]);
            for (int bx = 0; bx < mx; ++bx) {
                const int16_t* blk = &coef[size_t(bx) * per_mcu];
                for (int q = 0; q < ny; ++q) encode_block(wr, blk + q * 64, dy, dlt, alt);
                encode_block(wr, blk + ny * 64, dcb, dct, act);
                encode_block(wr, blk + (ny + 1) * 64, dcr, dct, act);
            }
            wr.finish();
        }
    });
    size_t bytes = 0;
    for (const Writer& wr : rows) bytes += wr.out.size();
    o.reserve(o.size() + bytes + bytes / 64 + 16);
    uint32_t cur = 0;
    int k = 0;
    for (const Writer& wr : rows) append_bits(o, cur, k, wr);
    if (k) {  // fill the incomplete last byte with ones (T.81)
        const uint8_t b = uint8_t((cur << (8 - k)) | ((1u << (8 - k)) - 1));
        o.push_back(b);
        if (b == 0xFF) o.push_back(0);
    }
    o.push_back(0xFF);
    o.push_back(0xD9);
    return o;
}

}  // namespace nlg::develop
