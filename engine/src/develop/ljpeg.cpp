#include "develop/ljpeg.h"

#include <array>

namespace nlg::develop {
namespace {

constexpr int kLutBits = 9;
// At most this many values per tile (≈ 200 MP); larger figures are a defect or an attack
constexpr uint64_t kMaxSamples = 200'000'000ull;

struct Huffman {
    // Fast table for codes up to kLutBits: (length << 8) | symbol, 0 = longer
    std::array<uint16_t, 1 << kLutBits> lut{};
    // Canonical codes per length for longer codes
    int mincode[17]{}, maxcode[18]{}, valptr[17]{};
    std::vector<uint8_t> symbols;
    bool ok = false;

    // Returns false for impossible code lengths from the file (more codes of one length than there are bit patterns);
    // otherwise the fast table would write beyond its end.
    bool build(const uint8_t counts[16], const uint8_t* syms, int n) {
        ok = false;
        symbols.assign(syms, syms + n);
        int code = 0, k = 0;
        for (int len = 1; len <= 16; ++len) {
            valptr[len] = k;
            mincode[len] = code;
            if (code + counts[len - 1] > (1 << len)) return false;
            for (int i = 0; i < counts[len - 1]; ++i, ++k, ++code) {
                if (len <= kLutBits) {
                    const int shift = kLutBits - len;
                    for (int f = 0; f < (1 << shift); ++f)
                        lut[size_t((code << shift) | f)] = uint16_t((len << 8) | symbols[size_t(k)]);
                }
            }
            maxcode[len] = counts[len - 1] ? code - 1 : -1;
            code <<= 1;
        }
        maxcode[17] = 0x7FFFFFFF;
        ok = true;
        return true;
    }
};

struct Bits {
    const uint8_t* d;
    size_t n, pos;
    uint64_t acc = 0;
    int count = 0;
    bool marker = false;
    uint8_t marker_code = 0;
    int pad = 0;  // zero bits appended at a marker or the end of the data (the last pad bits of acc)

    void fill() {
        while (count <= 56) {
            uint8_t b = 0;
            bool real = false;
            if (!marker && pos < n) {
                b = d[pos];
                real = true;
                if (b == 0xFF) {
                    const uint8_t nxt = pos + 1 < n ? d[pos + 1] : 0;
                    if (nxt == 0x00) {
                        pos += 2;
                    } else {
                        marker = true;
                        marker_code = nxt;
                        b = 0;
                        real = false;
                    }
                } else {
                    ++pos;
                }
            }
            if (!real) pad += 8;
            acc = (acc << 8) | b;
            count += 8;
        }
    }
    // More bits consumed than the data holds: the stream is truncated (the padding was decoded as data)
    bool overrun() const { return pad > count; }
    uint32_t peek(int k) {
        if (count < k) fill();
        return uint32_t((acc >> (count - k)) & ((uint64_t(1) << k) - 1));
    }
    void skip(int k) { count -= k; }
    uint32_t get(int k) {
        if (k == 0) return 0;
        const uint32_t v = peek(k);
        skip(k);
        return v;
    }
    void restart() {  // like ljpeg._Bits.restart
        acc = 0;
        count = 0;
        pad = 0;
        if (!marker) {
            while (pos + 1 < n && !(d[pos] == 0xFF && d[pos + 1] >= 0xD0 && d[pos + 1] <= 0xD7)) ++pos;
            if (pos + 1 < n) marker = true, marker_code = d[pos + 1];
        }
        if (marker && marker_code >= 0xD0 && marker_code <= 0xD7) pos += 2;
        marker = false;
    }
};

int decode_symbol(Bits& b, const Huffman& h) {
    const uint16_t e = h.lut[b.peek(kLutBits)];
    if (e) {
        b.skip(e >> 8);
        return e & 0xFF;
    }
    int code = int(b.get(kLutBits)), len = kLutBits;
    while (len < 16 && code > h.maxcode[len]) {
        code = (code << 1) | int(b.get(1));
        ++len;
    }
    if (code > h.maxcode[len] || h.maxcode[len] < 0) return -1;
    return h.symbols[size_t(h.valptr[len] + code - h.mincode[len])];
}

uint16_t be16(const uint8_t* p) { return uint16_t((p[0] << 8) | p[1]); }

}  // namespace

bool decode_ljpeg(const uint8_t* data, size_t size, std::vector<uint16_t>& out, int& rows, int& samples_per_row,
                  std::string& error, uint64_t max_samples) {
    if (size < 4 || data[0] != 0xFF || data[1] != 0xD8) return error = "LJ92: no SOI", false;
    Huffman tables[4];
    int precision = 0, cols = 0, nf = 0, restart = 0;
    uint8_t comp_ids[4]{};
    rows = 0;
    size_t pos = 2;
    while (pos + 4 <= size) {
        if (data[pos] != 0xFF) return error = "LJ92: marker expected", false;
        const uint8_t m = data[pos + 1];
        pos += 2;
        if (m == 0xD8 || m == 0x01 || (m >= 0xD0 && m <= 0xD7)) continue;
        const size_t len = be16(data + pos);
        if (len < 2 || pos + len > size) return error = "LJ92: segment corrupt", false;
        const uint8_t* seg = data + pos + 2;
        const size_t sl = len - 2;
        if (m == 0xC4) {  // DHT
            size_t i = 0;
            while (i + 17 <= sl) {
                const int th = seg[i] & 0x0F;
                int total = 0;
                for (int k = 0; k < 16; ++k) total += seg[i + 1 + k];
                if (th > 3 || i + 17 + size_t(total) > sl) return error = "LJ92: DHT corrupt", false;
                if (!tables[th].build(seg + i + 1, seg + i + 17, total)) return error = "LJ92: DHT corrupt", false;
                i += 17 + size_t(total);
            }
        } else if (m == 0xC3) {  // SOF3
            if (sl < 6) return error = "LJ92: SOF3 corrupt", false;
            precision = seg[0];
            rows = be16(seg + 1);
            cols = be16(seg + 3);
            nf = seg[5];
            if (nf < 1 || nf > 4 || sl < size_t(6 + 3 * nf)) return error = "LJ92: components", false;
            if (precision < 2 || precision > 16) return error = "LJ92: precision", false;
            if (uint64_t(rows) * uint64_t(cols) * uint64_t(nf) > kMaxSamples) return error = "LJ92: image too large", false;
            // more values than the tile: raw.cpp demands equality anyway, but only checked after decoding
            if (max_samples > 0 && uint64_t(rows) * uint64_t(cols) * uint64_t(nf) > max_samples)
                return error = "LJ92: larger than the tile", false;
            for (int k = 0; k < nf; ++k) comp_ids[k] = seg[6 + 3 * k];
        } else if ((m >= 0xC0 && m <= 0xCF) && m != 0xC4 && m != 0xC8 && m != 0xCC) {
            return error = "LJ92: only lossless JPEG (SOF3)", false;
        } else if (m == 0xDD) {
            if (sl < 2) return error = "LJ92: DRI corrupt", false;
            restart = be16(seg);
        } else if (m == 0xDA) {  // SOS
            if (!nf || !rows || !cols) return error = "LJ92: SOS before SOF3", false;
            const int ns = sl > 0 ? seg[0] : 0;
            if (ns < 1 || ns > 4 || sl < size_t(1 + 2 * ns + 3)) return error = "LJ92: SOS corrupt", false;
            const Huffman* huff[4]{};
            for (int k = 0; k < nf; ++k)
                for (int j = 0; j < ns; ++j) {
                    const int t = seg[2 + 2 * j] >> 4;
                    if (t > 3) return error = "LJ92: Huffman table is missing", false;
                    if (seg[1 + 2 * j] == comp_ids[k]) huff[k] = &tables[t];
                }
            for (int k = 0; k < nf; ++k)
                if (!huff[k] || !huff[k]->ok) return error = "LJ92: Huffman table is missing", false;
            const int pred = seg[1 + 2 * ns], pt = seg[3 + 2 * ns] & 0x0F;
            if (pred < 1 || pred > 7) return error = "LJ92: predictor", false;
            if (pt >= precision) return error = "LJ92: point transform", false;
            samples_per_row = cols * nf;
            out.assign(size_t(rows) * samples_per_row, 0);
            Bits b{data, size, pos + len};
            const int initial = 1 << (precision - pt - 1);
            long count = 0;
            int first_row = 0, first_col = 0;  // first value of the current restart interval
            for (int y = 0; y < rows; ++y) {
                uint16_t* row = &out[size_t(y) * samples_per_row];
                const uint16_t* up = y ? row - samples_per_row : nullptr;
                for (int x = 0; x < cols; ++x) {
                    if (restart && count && count % restart == 0) {
                        if (b.overrun()) return error = "LJ92: data truncated", false;
                        b.restart();
                        first_row = y;
                        first_col = x;
                    }
                    ++count;
                    for (int c = 0; c < nf; ++c) {
                        const int s = decode_symbol(b, *huff[c]);
                        if (s < 0 || s > 16) return error = "LJ92: invalid Huffman code", false;
                        int diff;
                        if (s == 16) {
                            diff = 32768;
                        } else {
                            const int v = int(b.get(s));
                            diff = (s && v < (1 << (s - 1))) ? v - (1 << s) + 1 : v;
                        }
                        const int i = x * nf + c;
                        int p;
                        // Start value 2^(P−Pt−1) at the beginning of each restart interval, also in the middle of the row
                        // (T.81 H.1.2.1)
                        if (y == first_row && x == first_col) p = initial;
                        else if (y == first_row) p = row[i - nf];
                        else if (x == 0) p = up[i];
                        else {
                            const int ra = row[i - nf], rb = up[i], rc = up[i - nf];
                            switch (pred) {
                                case 1: p = ra; break;
                                case 2: p = rb; break;
                                case 3: p = rc; break;
                                case 4: p = ra + rb - rc; break;
                                case 5: p = ra + ((rb - rc) >> 1); break;
                                case 6: p = rb + ((ra - rc) >> 1); break;
                                default: p = (ra + rb) >> 1; break;
                            }
                        }
                        row[i] = uint16_t((p + diff) & 0xFFFF);
                    }
                }
                if (b.overrun()) return error = "LJ92: data truncated", false;
            }
            if (pt)
                for (uint16_t& v : out) v = uint16_t(v << pt);
            return true;
        } else if (m == 0xD9) {
            break;
        }
        pos += len;
    }
    return error = "LJ92: no image data", false;
}

}  // namespace nlg::develop
