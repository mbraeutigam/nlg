#include "develop/output.h"
#include "util/parallel.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <functional>
#include <thread>

#include "develop/jpeg.h"
#include "develop/jxl.h"
#include "develop/tiff_write.h"
#include "util/dither.h"
#include "film/tables.h"  // half_to_float

namespace nlg::develop {
namespace {

constexpr double kPi = 3.14159265358979323846;

// Source pixel (x, y) to the upright pixel (u, v) for EXIF orientation (like PhotoStore.orientationMatrix of the app):
// 2 mirrored horizontally, 3 rotated by 180°, 4 mirrored vertically, 5 transposed, 6 rotated 90° clockwise,
// 7 transverse (mirrored on the anti-diagonal), 8 rotated 90° counterclockwise
inline void source(int u, int v, int w, int h, int orientation, int& x, int& y) {
    switch (orientation) {
        case 2: x = w - 1 - u; y = v; break;
        case 3: x = w - 1 - u; y = h - 1 - v; break;
        case 4: x = u; y = h - 1 - v; break;
        case 5: x = v; y = u; break;
        case 6: x = v; y = h - 1 - u; break;
        case 7: x = w - 1 - v; y = h - 1 - u; break;
        case 8: x = w - 1 - v; y = u; break;
        default: x = u; y = v; break;
    }
}

double lanczos(double x) {
    if (x == 0.0) return 1.0;
    if (std::fabs(x) >= 3.0) return 0.0;
    const double px = kPi * x;
    return 3.0 * std::sin(px) * std::sin(px / 3.0) / (px * px);
}

// Weights for the reduction n → m (Lanczos 3, kernel width stretched with the scale)
struct Taps {
    std::vector<int> start, count;
    std::vector<float> w;
    int width = 0;
};
Taps taps(int n, int m) {
    Taps t;
    const double scale = double(n) / m, support = 3.0 * std::max(scale, 1.0);
    t.width = int(std::ceil(2 * support)) + 1;
    t.start.resize(size_t(m));
    t.count.resize(size_t(m));
    t.w.assign(size_t(m) * t.width, 0.0f);
    for (int i = 0; i < m; ++i) {
        const double c = (i + 0.5) * scale - 0.5;
        const int a = std::max(0, int(std::floor(c - support)) + 1), b = std::min(n - 1, int(std::floor(c + support)));
        double sum = 0;
        const int cnt = std::min(b - a + 1, t.width);
        for (int k = 0; k < cnt; ++k) sum += lanczos((a + k - c) / std::max(scale, 1.0));
        for (int k = 0; k < cnt; ++k)
            t.w[size_t(i) * t.width + k] = float(lanczos((a + k - c) / std::max(scale, 1.0)) / (sum != 0 ? sum : 1.0));
        t.start[size_t(i)] = a;
        t.count[size_t(i)] = cnt;
    }
    return t;
}

// Rows of the upright crop at the output size in linear light (RGB float, ow × 3), for one band of output rows in
// ascending order (docs/49 DEV-05). With a resize only the source rows of the current output row are kept, in a ring
// of tv.width rows: no intermediate image of the crop (formerly r.h × ow × 12 B) and none of the result.
class RowSource {
public:
    RowSource(const uint16_t* half, int w, int h, int orientation, const Rect& r, int ow, const Taps* th, const Taps* tv)
        : half_(half), w_(w), h_(h), orientation_(orientation), r_(r), ow_(ow), th_(th), tv_(tv),
          out_(size_t(ow) * 3) {
        if (tv_) {
            line_.resize(size_t(r.w) * 3);
            ring_.resize(size_t(tv_->width) * ow * 3);
        }
    }
    // Linear pixel (u, v) of the upright crop; source() finds it in the unrotated result of the film pass
    void linear_at(int u, int v, float* out3) const {
        int x, y;
        source(r_.x + u, r_.y + v, w_, h_, orientation_, x, y);
        const uint16_t* p = &half_[(size_t(y) * w_ + x) * 4];
        for (int c = 0; c < 3; ++c) out3[c] = preview::half_to_float(p[c]);
    }
    // Output row j; valid until the next call. Calls must ascend.
    const float* row(int j) {
        if (!tv_) {
            for (int x = 0; x < ow_; ++x) linear_at(x, j, &out_[size_t(x) * 3]);
            return out_.data();
        }
        const Taps& tv = *tv_;
        const int s0 = tv.start[size_t(j)], cnt = tv.count[size_t(j)], cap = tv.width;
        have_ = std::max(have_, s0);
        for (; have_ < s0 + cnt; ++have_) horizontal(have_, &ring_[size_t(have_ % cap) * ow_ * 3]);
        // Taps outside, samples of the row inside (vectorises); per sample the same sums in the same order as one
        // loop over the taps per sample, so bit-identical (docs/49 DEV-17). Clamped like the horizontal pass.
        const size_t n = size_t(ow_) * 3;
        float* s = out_.data();
        std::fill(s, s + n, 0.0f);
        lo_.assign(n, HUGE_VALF);
        hi_.assign(n, -HUGE_VALF);
        for (int k = 0; k < cnt; ++k) {
            const float wk = tv.w[size_t(j) * tv.width + k];
            const float* v = &ring_[size_t((s0 + k) % cap) * n];
            for (size_t i = 0; i < n; ++i) s[i] += wk * v[i];
            if (wk != 0.0f)
                for (size_t i = 0; i < n; ++i) lo_[i] = std::min(lo_[i], v[i]), hi_[i] = std::max(hi_[i], v[i]);
        }
        for (size_t i = 0; i < n; ++i)
            if (lo_[i] <= hi_[i]) s[i] = std::clamp(s[i], lo_[i], hi_[i]);
        return out_.data();
    }

private:
    // Source row y of the crop, upright and linear, to the target width (Lanczos 3)
    void horizontal(int y, float* dst) {
        const Taps& th = *th_;
        for (int u = 0; u < r_.w; ++u) linear_at(u, y, &line_[size_t(u) * 3]);
        for (int i = 0; i < ow_; ++i)
            for (int c = 0; c < 3; ++c) {
                // Sum clamped to the range of the source samples (docs/49 DEV-03): no ringing to black next to
                // bright edges in linear light
                float s = 0, lo = HUGE_VALF, hi = -HUGE_VALF;
                for (int k = 0; k < th.count[size_t(i)]; ++k) {
                    const float v = line_[size_t(th.start[size_t(i)] + k) * 3 + c];
                    s += th.w[size_t(i) * th.width + k] * v;
                    if (th.w[size_t(i) * th.width + k] != 0.0f) lo = std::min(lo, v), hi = std::max(hi, v);
                }
                dst[size_t(i) * 3 + c] = lo <= hi ? std::clamp(s, lo, hi) : s;
            }
    }
    const uint16_t* half_;
    int w_, h_, orientation_;
    Rect r_;
    int ow_;
    const Taps *th_, *tv_;
    std::vector<float> out_, line_, ring_, lo_, hi_;
    int have_ = 0;  // source rows below have_ are in the ring (the last tv.width of them)
};

// fn(j0, j1) for bands of output rows, in parallel; a band starts its ring anew, so few large bands
void parallel_bands(int rows, const std::function<void(int, int)>& fn) {
    const int bands = std::max(1, std::min(rows, worker_count() * 4));
    parallel_rows(bands, [&](int b0, int b1) {
        for (int b = b0; b < b1; ++b) fn(int(int64_t(rows) * b / bands), int(int64_t(rows) * (b + 1) / bands));
    }, 1);
}

void le16(std::vector<uint8_t>& b, uint16_t v) {
    b.push_back(uint8_t(v));
    b.push_back(uint8_t(v >> 8));
}
void le32(std::vector<uint8_t>& b, uint32_t v) {
    for (int s = 0; s < 32; s += 8) b.push_back(uint8_t(v >> s));
}

}  // namespace

Rect aspect_crop(int w, int h, double aspect) {
    if (aspect <= 0.0) return {0, 0, w, h};
    const bool landscape = w >= h;
    const int lng = landscape ? w : h, sht = landscape ? h : w;
    int cl = lng, cs = sht;
    if (double(lng) / sht > aspect) cl = std::max(1, int(std::lround(sht * aspect)));
    else cs = std::max(1, int(std::lround(lng / aspect)));
    const int cw = landscape ? cl : cs, ch = landscape ? cs : cl;
    return {(w - cw) / 2, (h - ch) / 2, cw, ch};
}

Rect output_crop(int w, int h, double aspect, double zoom) {
    Rect r = aspect_crop(w, h, aspect);
    if (zoom <= 1.0) return r;
    const int cw = std::max(1, int(std::lround(r.w / zoom))), ch = std::max(1, int(std::lround(r.h / zoom)));
    return {r.x + (r.w - cw) / 2, r.y + (r.h - ch) / 2, cw, ch};
}

void output_size(int w, int h, double megapixels, int& ow, int& oh, int frame_long, int frame_short, double aspect) {
    if (frame_long > 0 && frame_short > 0 && w > 0 && h > 0) {
        const bool landscape = w >= h;
        const double fr = double(frame_long) / frame_short;
        double a = aspect > 0.0 ? std::max(aspect, 1.0 / aspect) : double(std::max(w, h)) / std::min(w, h);
        if (std::abs(a - fr) < 0.01 * fr) a = fr;
        const double lng = a >= fr ? frame_long : frame_short * a, sht = a >= fr ? frame_long / a : frame_short;
        const int L = std::max(1, int(std::lround(lng))), S = std::max(1, int(std::lround(sht)));
        ow = landscape ? L : S;
        oh = landscape ? S : L;
        return;
    }
    // Always exactly to the target size, also upward: photos from every zoom and every lens are the same size.
    const double px = double(w) * h, target = megapixels * 1e6;
    if (megapixels <= 0.0 || std::abs(target - px) < 0.001 * px) {
        ow = w;
        oh = h;
        return;
    }
    const double s = std::sqrt(target / px);
    ow = std::max(1, int(std::lround(w * s)));
    oh = std::max(1, int(std::lround(h * s)));
}

void to_output_space(const float* in, float* out, OutputSpace space) {
    static const Mat3d m_srgb = srgb_to_space(OutputSpace::Srgb), m_p3 = srgb_to_space(OutputSpace::DisplayP3);
    static const Mat3d y_srgb = rgb_to_xyz(OutputSpace::Srgb), y_p3 = rgb_to_xyz(OutputSpace::DisplayP3);
    const Mat3d& m = space == OutputSpace::DisplayP3 ? m_p3 : m_srgb;
    const Mat3d& yx = space == OutputSpace::DisplayP3 ? y_p3 : y_srgb;
    double c[3];
    for (int i = 0; i < 3; ++i) c[i] = m[i][0] * in[0] + m[i][1] * in[1] + m[i][2] * in[2];
    const double y = yx[1][0] * c[0] + yx[1][1] * c[1] + yx[1][2] * c[2];
    if (!(y > 0.0)) {  // also NaN: black instead of NaN in the output (LUT index, lround)
        out[0] = out[1] = out[2] = 0.0f;
        return;
    }
    if (y >= 1.0) {
        out[0] = out[1] = out[2] = 1.0f;
        return;
    }
    // hue-preserving: toward gray of the same luminance until all values lie in 0 … 1
    const double lo = std::min({c[0], c[1], c[2]}), hi = std::max({c[0], c[1], c[2]});
    double t = 1.0;
    if (lo < 0.0) t = std::min(t, y / (y - lo));
    if (hi > 1.0) t = std::min(t, (1.0 - y) / (hi - y));
    for (int i = 0; i < 3; ++i) out[i] = float(std::clamp(y + t * (c[i] - y), 0.0, 1.0));
}

bool encode_output(const uint16_t* half, int w, int h, int orientation, const OutputOptions& opt,
                   std::vector<uint8_t>& out, int& out_w, int& out_h, std::string& error) {
    const bool swap = orientation >= 5 && orientation <= 8;  // width and height swapped
    const int uw = swap ? h : w, uh = swap ? w : h;
    const Rect r = output_crop(uw, uh, opt.aspect, opt.zoom);
    int ow, oh;
    output_size(r.w, r.h, opt.megapixels, ow, oh, opt.frame_long, opt.frame_short, opt.aspect);
    // TIFF offsets and StripByteCounts are 32 bit: above 4 GB the file would wrap silently (DEV-13). Checked before
    // any buffer is allocated; the margin covers header, tags and ICC profile.
    if (opt.format == OutputFormat::Tiff16 && size_t(ow) * size_t(oh) * 6 + 65536 > size_t(UINT32_MAX))
        return error = "TIFF larger than 4 GB (" + std::to_string(ow) + " × " + std::to_string(oh) + ")", false;
    const bool resize = ow != r.w || oh != r.h;
    Taps th, tv;
    if (resize) th = taps(r.w, ow), tv = taps(r.h, oh);
    auto source_rows = [&] { return RowSource(half, w, h, orientation, r, ow, resize ? &th : nullptr, resize ? &tv : nullptr); };
    out_w = ow;
    out_h = oh;
    // Per output row (RowSource: crop, upright, size), then target space, tone curve, bit depth
    const size_t n = size_t(ow) * oh;
    // TIFF 16 and JPEG XL: 16 bit without dither. JPEG XL stores float XYB and needs no 8-bit input; the JPEG dither
    // would only cost bits there (docs/49 DEV-11)
    if (opt.format == OutputFormat::Tiff16 || opt.format == OutputFormat::Jxl) {
        // TIFF: header first, then the samples straight behind it into the file (docs/49 DEV-12: no second copy of
        // 6 B/pixel); JPEG XL: into a sample buffer for the encoder
        const bool tiff = opt.format == OutputFormat::Tiff16;
        std::vector<uint16_t> rgb;
        size_t off = 0;
        if (tiff) {
            out = tiff16_head(ow, oh, icc_profile(opt.space));
            off = out.size();
            out.resize(off + n * 6);
        } else {
            rgb.resize(n * 3);
        }
        uint8_t* file = out.data() + off;
        parallel_bands(oh, [&](int y0, int y1) {
            RowSource src = source_rows();
            for (int y = y0; y < y1; ++y) {
                const float* lin = src.row(y);
                for (int x = 0; x < ow; ++x) {
                    const size_t i = size_t(y) * ow + x;
                    float o[3];
                    to_output_space(&lin[size_t(x) * 3], o, opt.space);
                    for (int c = 0; c < 3; ++c) {
                        const auto v = uint16_t(std::lround(encode_srgb(o[c]) * 65535.0));
                        if (tiff) {  // little endian
                            file[(i * 3 + c) * 2] = uint8_t(v);
                            file[(i * 3 + c) * 2 + 1] = uint8_t(v >> 8);
                        } else {
                            rgb[i * 3 + c] = v;
                        }
                    }
                }
            }
        });
        if (tiff) return true;
        JxlOptions xo;
        xo.quality = opt.quality;
        xo.display_p3 = opt.space == OutputSpace::DisplayP3;
        return encode_jxl(rgb.data(), ow, oh, xo, out, error);
    }
    static const std::vector<float> lut = [] {  // linear 0 … 1 in 16384 steps → sRGB tone curve 0 … 255 (also applies to Display P3)
        std::vector<float> t(16385);
        for (int i = 0; i <= 16384; ++i) t[size_t(i)] = float(encode_srgb(i / 16384.0) * 255.0);
        return t;
    }();
    const bool rgba = opt.format == OutputFormat::Rgba8 || opt.format == OutputFormat::RgbaFile;
    const int stride = rgba ? 4 : 3;
    std::vector<uint8_t> px(n * stride, 255);
    parallel_bands(oh, [&](int y0, int y1) {
        RowSource src = source_rows();
        std::vector<float> lat0, lat1;  // grid rows of the coarse noise, per band
        for (int y = y0; y < y1; ++y) {
            const float* lin = src.row(y);
            // Coarse noise once per pixel, the same for all channels (brightness only). It survives the
            // JPEG compression, the fine dither alone does not. Determined per pixel coordinate, hence no
            // difference between the parallel row blocks.
            const preview::DitherRow row(y, ow, lat0, lat1);
            for (int x = 0; x < ow; ++x) {
                const size_t i = size_t(y) * ow + x;
                float o[3];
                to_output_space(&lin[size_t(x) * 3], o, opt.space);
                const float g = row.coarse(x);
                for (int c = 0; c < 3; ++c) {
                    const float v = o[c] > 0.0f ? std::min(o[c], 1.0f) : 0.0f;  // NaN → 0, never outside the LUT
                    px[i * stride + c] = preview::quantize8_dither(lut[size_t(std::lround(v * 16384.0f))], g, x, y, c);
                }
            }
        }
    });
    if (rgba) {
        out.swap(px);
        return true;
    }
    JpegOptions jo;
    jo.quality = opt.quality;
    jo.subsampling420 = opt.subsampling420;
    jo.exif = opt.exif;
    jo.icc = icc_profile(opt.space);
    out = encode_jpeg(px.data(), ow, oh, jo);
    if (out.size() < 4) return error = "JPEG empty", false;
    return true;
}

std::vector<uint8_t> encode_tiff16(const uint16_t* rgb, int w, int h, const std::vector<uint8_t>& icc) {
    std::vector<uint8_t> out = tiff16_head(w, h, icc);
    const size_t off = out.size(), pixels = size_t(w) * h * 6;
    out.resize(off + pixels);
    std::memcpy(out.data() + off, rgb, pixels);  // little endian
    return out;
}

std::vector<uint8_t> tiff16_head(int w, int h, const std::vector<uint8_t>& icc) {
    const uint32_t pixels = uint32_t(size_t(w) * h * 6);
    auto shorts = [](uint16_t tag, std::vector<uint16_t> v) {
        TiffEntry t{tag, 3, uint32_t(v.size()), {}};
        for (uint16_t x : v) le16(t.payload, x);
        return t;
    };
    auto longs = [](uint16_t tag, std::vector<uint32_t> v) {
        TiffEntry t{tag, 4, uint32_t(v.size()), {}};
        for (uint32_t x : v) le32(t.payload, x);
        return t;
    };
    static const char software[] = "NLG";
    TiffEntry sw{305, 2, uint32_t(sizeof software), std::vector<uint8_t>(software, software + sizeof software)};
    std::vector<TiffEntry> tags = {
        longs(256, {uint32_t(w)}), longs(257, {uint32_t(h)}), shorts(258, {16, 16, 16}), shorts(259, {1}),
        shorts(262, {2}), longs(273, {0}), shorts(274, {1}), shorts(277, {3}), longs(278, {uint32_t(h)}),
        longs(279, {pixels}), shorts(284, {1}), sw, TiffEntry{34675, 7, uint32_t(icc.size()), icc},
    };
    auto build = [&](uint32_t pixel_offset) {  // StripOffsets points behind the header
        for (TiffEntry& t : tags)
            if (t.tag == 273) {
                t.payload.clear();
                le32(t.payload, pixel_offset);
            }
        return tiff_head(tags);
    };
    const std::vector<uint8_t> head = build(0);
    return build(uint32_t(head.size()));
}

}  // namespace nlg::develop
