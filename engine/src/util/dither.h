#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>

// Dither when quantizing to 8 bit against banding in flat gradients, especially in the shadows.
// Two parts: a fine dither (±1 LSB per pixel, triangularly distributed) and a coarse noise with about 2 px grain.
// The fine part alone is not enough: the JPEG encoder at quality 95 smooths away the finest pixel-to-pixel detail
// to a large extent, because JPEG quantizes it most coarsely. Measured as step error after JPEG 95: on average 0.18
// LSB without dither, hardly better with fine dither, 0.05 LSB with coarse noise. The coarse noise survives the
// compression because it lies in the low spatial frequencies, which JPEG quantizes more finely.
// Deterministic per pixel coordinate (no state, no random sequence), so strips/tiles give the same image.
namespace nlg::preview {

// Integer hash (lowbias32)
// Source: lowbias32 by Chris Wellons, hash-prospector (https://github.com/skeeto/hash-prospector), Unlicense
// (public domain); constants and steps as there.
inline uint32_t dither_hash(uint32_t x) {
    x ^= x >> 16;
    x *= 0x7feb352dU;
    x ^= x >> 15;
    x *= 0x846ca68bU;
    x ^= x >> 16;
    return x;
}

// Triangularly distributed noise in (−1, 1) from a hash
inline float dither_tpdf_hash(uint32_t h) {
    return float(h & 0xffffU) * (1.0f / 65536.0f) - float(h >> 16) * (1.0f / 65536.0f);
}

// Fine noise, independent per pixel and channel, in (−1, 1) LSB
inline float dither_fine(int x, int y, int channel) {
    return dither_tpdf_hash(dither_hash(uint32_t(x) * 0x8da6b343U ^ uint32_t(y) * 0xd8163841U ^
                                        uint32_t(channel + 1) * 0xcb1ab31fU ^ 0x9e3779b9U));
}

// Grid value of the coarse noise at grid point (gx, gy), in (−1, 1); depends only on the point, hence the same everywhere
inline float dither_lattice(int gx, int gy) {
    return dither_tpdf_hash(dither_hash(uint32_t(gx) * 0x8da6b343U ^ uint32_t(gy) * 0xd8163841U));
}

// Coarse noise for JPEG-proof debanding: value noise on a grid with 2 px cells, smoothly (smoothstep)
// interpolated, in (−1, 1) LSB. Same for all channels, so only the brightness fluctuates and no color noise
// appears. Spread about 0.4 LSB after the weighting in quantize8_dither.
inline float dither_coarse(int x, int y) {
    constexpr float kCell = 2.0f;
    const float fx = float(x) / kCell, fy = float(y) / kCell;
    const int ix = int(std::floor(fx)), iy = int(std::floor(fy));
    float tx = fx - float(ix), ty = fy - float(iy);
    tx = tx * tx * (3.0f - 2.0f * tx);
    ty = ty * ty * (3.0f - 2.0f * ty);
    const float a = dither_lattice(ix, iy), b = dither_lattice(ix + 1, iy), c = dither_lattice(ix, iy + 1),
                d = dither_lattice(ix + 1, iy + 1);
    return (a + (b - a) * tx) * (1.0f - ty) + (c + (d - c) * tx) * ty;
}

// Coarse noise for a whole image row y (x, y ≥ 0): the same values as dither_coarse(x, y). The grid values
// of the two grid rows involved are computed once per image row instead of four times per pixel. lat0 and lat1
// are working buffers of the caller (one per thread), so nothing is allocated anew per row.
class DitherRow {
public:
    DitherRow(int y, int width, std::vector<float>& lat0, std::vector<float>& lat1) : a_(lat0), b_(lat1) {
        constexpr float kCell = 2.0f;
        const float fy = float(y) / kCell;
        const int iy = int(std::floor(fy));
        const float ty = fy - float(iy);
        ty_ = ty * ty * (3.0f - 2.0f * ty);
        const size_t n = size_t(width) / 2 + 2;
        a_.resize(n);
        b_.resize(n);
        for (size_t i = 0; i < n; ++i) {
            a_[i] = dither_lattice(int(i), iy);
            b_[i] = dither_lattice(int(i), iy + 1);
        }
    }
    float coarse(int x) const {
        constexpr float kCell = 2.0f;
        const float fx = float(x) / kCell;
        const size_t ix = size_t(x) >> 1;
        float tx = fx - float(ix);
        tx = tx * tx * (3.0f - 2.0f * tx);
        const float a = a_[ix], b = a_[ix + 1], c = b_[ix], d = b_[ix + 1];
        return (a + (b - a) * tx) * (1.0f - ty_) + (c + (d - c) * tx) * ty_;
    }

private:
    std::vector<float>& a_;
    std::vector<float>& b_;
    float ty_ = 0.0f;
};

// e in sRGB 0 … 255, coarse = dither_coarse(x, y) (computed once per pixel and given to all three channels).
// Pure black and white stay un-noised.
// Weight of the coarse part: 1 up to e = 32, tapering linearly to 0 at e = 96. Banding is less noticeable in lighter
// tones, and coarse noise would be visible there as grain. Hence it only acts in the shadows.
// The coarse part does not replace the fine one but is supplemented with 0.5 × fine, so steps are also broken up
// within a cell.
inline uint8_t quantize8_dither(float e, float coarse, int x, int y, int channel) {
    if (!(e > 0.0f)) return 0;
    if (e >= 255.0f) return 255;
    const float w = std::clamp((96.0f - e) * (1.0f / 64.0f), 0.0f, 1.0f);
    const float fine = dither_fine(x, y, channel);
    const float n = w * (coarse + 0.5f * fine) + (1.0f - w) * fine;
    return uint8_t(std::clamp(std::lround(e + n), 0L, 255L));
}

}  // namespace nlg::preview
