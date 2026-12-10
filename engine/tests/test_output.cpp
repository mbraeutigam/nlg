// Output stage (docs/09 §3, §5): film format, size, color space, ICC profile, JPEG and TIFF.
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <string>

#include "develop/develop.h"
#include "develop/icc.h"
#include "develop/jpeg.h"
#include "develop/jpegdec.h"
#include "develop/output.h"
#include <jxl/decode.h>
#include "film/film_pass.h"  // pixel_srgb255
#include "film/pack.h"  // float_to_half
#include "util/dither.h"
#include "nlg_test.h"
#include "vk/context.h"

using namespace nlg::develop;

namespace {
uint32_t be32(const uint8_t* p) { return (uint32_t(p[0]) << 24) | (uint32_t(p[1]) << 16) | (uint32_t(p[2]) << 8) | p[3]; }
double s15(const uint8_t* p) { return int32_t(be32(p)) / 65536.0; }
bool contains(const std::vector<uint8_t>& v, const std::string& s) {
    return std::search(v.begin(), v.end(), s.begin(), s.end()) != v.end();
}
}  // namespace

// The row-wise version of the coarse noise yields the same bits as dither_coarse per pixel
TEST(dither_row_matches_per_pixel) {
    std::vector<float> lat0, lat1;
    for (int w : {1, 2, 7, 64, 101})
        for (int y = 0; y < 9; ++y) {
            const nlg::preview::DitherRow row(y, w, lat0, lat1);
            for (int x = 0; x < w; ++x) {
                const float a = row.coarse(x), b = nlg::preview::dither_coarse(x, y);
                CHECK(std::memcmp(&a, &b, sizeof(float)) == 0);
            }
        }
}

TEST(aspect_crop_and_size) {
    Rect r = aspect_crop(4000, 3000, 1.5);  // 3:2 from 4:3, landscape
    CHECK(r.w == 4000 && r.h == 2667 && r.x == 0 && r.y == 166);
    r = aspect_crop(3000, 4000, 1.5);  // portrait
    CHECK(r.w == 2667 && r.h == 4000);
    r = aspect_crop(4000, 3000, 1.0);
    CHECK(r.w == 3000 && r.h == 3000 && r.x == 500);
    r = aspect_crop(4000, 3000, 65.0 / 24.0);  // panorama
    CHECK(r.w == 4000 && r.h == 1477);
    r = aspect_crop(4000, 3000, 0.0);
    CHECK(r.w == 4000 && r.h == 3000);
    r = output_crop(4000, 3000, 1.5, 2.0);  // 3:2, then half the sides centered
    CHECK(r.w == 2000 && r.h == 1334 && r.x == 1000 && r.y == 166 + 666);
    r = output_crop(4000, 3000, 0.0, 1.0);
    CHECK(r.w == 4000 && r.h == 3000 && r.x == 0);
    int w, h;
    output_size(4000, 3000, 2.0, w, h);
    CHECK(std::abs(w * h - 2'000'000) < 5000 && std::abs(double(w) / h - 4.0 / 3.0) < 1e-3);
    output_size(1000, 800, 8.0, w, h);  // small region (zoom): scaled up to the fixed size
    CHECK(std::abs(w * h - 8'000'000) < 8000 && std::abs(double(w) / h - 1.25) < 1e-3);
    output_size(1000, 800, 0.0, w, h);
    CHECK(w == 1000 && h == 800);
    // Reference frame 4080 × 3072 (docs/21): formats like a phone camera, independent of the size of the region
    output_size(4080, 3064, 0.0, w, h, 4080, 3072);  // 4:3 landscape
    CHECK(w == 4080 && h == 3072);
    output_size(1532, 2040, 0.0, w, h, 4080, 3072);  // 4:3 portrait, zoomed
    CHECK(w == 3072 && h == 4080);
    output_size(3064, 3064, 0.0, w, h, 4080, 3072);  // 1:1
    CHECK(w == 3072 && h == 3072);
    output_size(2040, 1360, 0.0, w, h, 4080, 3072);  // 3:2
    CHECK(w == 4080 && h == 2720);
    output_size(4080, 2295, 0.0, w, h, 4080, 3072);  // 16:9
    CHECK(w == 4080 && std::abs(h - 2295) <= 1);
    // Format instead of a rounded region: 3:2 from 2721 or 2723 pixels width yields the same size
    int w2, h2;
    output_size(1361, 2040, 0.0, w, h, 4080, 3072, 1.5);
    output_size(1362, 2040, 0.0, w2, h2, 4080, 3072, 1.5);
    CHECK(w == 2720 && h == 4080 && w2 == w && h2 == h);
    output_size(3064, 4080, 0.0, w, h, 4080, 3072, 4.0 / 3.0);  // 4:3 exactly the frame
    CHECK(w == 3072 && h == 4080);
}

// EXIF orientation 1 … 8 (like PhotoStore.orientationMatrix of the app): a 3 × 2 image with six different values
// yields the expected upright image; for 5 … 8 width and height are swapped
TEST(encode_output_all_orientations) {
    // a b c / d e f in red as fp16 (0; 1/16; 1/8; 1/4; 1/2; 1), green and blue 0, alpha 1
    const uint16_t val[6] = {0x0000, 0x2C00, 0x3000, 0x3400, 0x3800, 0x3C00};
    std::vector<uint16_t> half(6 * 4, 0);
    for (int i = 0; i < 6; ++i) half[size_t(i) * 4] = val[i], half[size_t(i) * 4 + 3] = 0x3C00;
    // expected order of the source pixels (0 = a … 5 = f), row by row in the upright image
    const std::vector<int> expected[9] = {
        {}, {0, 1, 2, 3, 4, 5}, {2, 1, 0, 5, 4, 3}, {5, 4, 3, 2, 1, 0}, {3, 4, 5, 0, 1, 2},
        {0, 3, 1, 4, 2, 5}, {3, 0, 4, 1, 5, 2}, {5, 2, 4, 1, 3, 0}, {2, 5, 1, 4, 0, 3}};
    auto red8 = [](uint16_t h) {  // sRGB 8 bit of the fp16 value (only the six values above)
        const double lin = h == 0 ? 0.0 : std::ldexp(1.0, int(h >> 10) - 15);
        return int(std::lround(encode_srgb(lin) * 255.0));
    };
    int worst = 0;  // largest deviation in 8-bit steps, printed so that a drift inside the bound is visible
    for (int o = 1; o <= 8; ++o) {
        OutputOptions opt;
        std::vector<uint8_t> out;
        int ow = 0, oh = 0;
        std::string err;
        CHECK_MSG(encode_output(half.data(), 3, 2, o, opt, out, ow, oh, err), err);
        const bool swap = o >= 5;
        CHECK_MSG(ow == (swap ? 2 : 3) && oh == (swap ? 3 : 2), "Orientation " + std::to_string(o));
        if (out.size() != 6 * 4) continue;
        for (int i = 0; i < 6; ++i) {
            const int d = std::abs(int(out[size_t(i) * 4]) - red8(val[expected[o][size_t(i)]]));
            worst = std::max(worst, d);
            CHECK_MSG(d <= 4, "Orientation " + std::to_string(o) + ", pixel " + std::to_string(i));
        }
    }
    std::printf("    Orientations 1-8: largest deviation %d/255\n", worst);
}

TEST(output_space_and_gamut_mapping) {
    float o[3];
    const float grey[3] = {0.18f, 0.18f, 0.18f};
    to_output_space(grey, o, OutputSpace::DisplayP3);
    CHECK(std::fabs(o[0] - 0.18f) < 1e-4f && std::fabs(o[1] - 0.18f) < 1e-4f && std::fabs(o[2] - 0.18f) < 1e-4f);
    const float red[3] = {1.0f, 0.0f, 0.0f};  // sRGB red lies inside in P3
    to_output_space(red, o, OutputSpace::DisplayP3);
    CHECK(std::fabs(o[0] - 0.8225f) < 2e-3f && std::fabs(o[1] - 0.0332f) < 2e-3f && std::fabs(o[2] - 0.0171f) < 2e-3f);
    // Outside sRGB (negative blue): hue-preserving into the gamut, luminance stays
    const float sat[3] = {0.05f, 0.4f, -0.08f};
    to_output_space(sat, o, OutputSpace::Srgb);
    const auto m = rgb_to_xyz(OutputSpace::Srgb);
    const double y_in = m[1][0] * sat[0] + m[1][1] * sat[1] + m[1][2] * sat[2];
    const double y_out = m[1][0] * o[0] + m[1][1] * o[1] + m[1][2] * o[2];
    CHECK(o[2] >= 0.0f && std::fabs(y_in - y_out) < 1e-4);
    CHECK(o[1] > o[0] && o[0] > o[2]);  // green stays in front, order preserved
    // Green outside sRGB but inside P3: in P3 without mapping (pure matrix)
    const float green[3] = {-0.05f, 0.5f, 0.0f};
    to_output_space(green, o, OutputSpace::DisplayP3);
    const auto p = srgb_to_space(OutputSpace::DisplayP3);
    for (int i = 0; i < 3; ++i)
        CHECK(std::fabs(o[i] - (p[i][0] * green[0] + p[i][1] * green[1] + p[i][2] * green[2])) < 1e-5);
    to_output_space(green, o, OutputSpace::Srgb);  // in sRGB it must be mapped
    CHECK(o[0] >= 0.0f && o[0] < 0.01f);
}

TEST(icc_profile_is_well_formed) {
    for (OutputSpace s : {OutputSpace::Srgb, OutputSpace::DisplayP3}) {
        const auto p = icc_profile(s);
        CHECK(be32(p.data()) == p.size() && std::memcmp(p.data() + 36, "acsp", 4) == 0);
        CHECK(std::memcmp(p.data() + 12, "mntr", 4) == 0 && std::memcmp(p.data() + 16, "RGB ", 4) == 0);
        const uint32_t n = be32(p.data() + 128);
        CHECK(n == 10);
        double sum[3] = {0, 0, 0};
        for (uint32_t i = 0; i < n; ++i) {
            const uint8_t* e = p.data() + 132 + 12 * i;
            const std::string sig(reinterpret_cast<const char*>(e), 4);
            const uint32_t off = be32(e + 4), size = be32(e + 8);
            CHECK(off + size <= p.size() && off % 4 == 0);
            if (sig == "rXYZ" || sig == "gXYZ" || sig == "bXYZ")
                for (int c = 0; c < 3; ++c) sum[c] += s15(p.data() + off + 8 + 4 * c);
        }
        // Sum of the primaries = white of the PCS (D50)
        CHECK(std::fabs(sum[0] - 0.9642) < 2e-3 && std::fabs(sum[1] - 1.0) < 2e-3 && std::fabs(sum[2] - 0.8249) < 2e-3);
    }
}

TEST(jpeg_and_tiff_structure) {
    const int w = 37, h = 21;  // not divisible by 8 or 16
    std::vector<uint8_t> rgb(size_t(w) * h * 3);
    for (size_t i = 0; i < rgb.size(); ++i) rgb[i] = uint8_t((i * 7) % 256);
    for (bool sub : {false, true}) {
        JpegOptions o;
        o.subsampling420 = sub;
        o.icc = icc_profile(OutputSpace::DisplayP3);
        o.exif = {'E', 'x', 'i', 'f', 0, 0, 'I', 'I', 42, 0, 8, 0, 0, 0, 0, 0, 0, 0};
        const auto j = encode_jpeg(rgb.data(), w, h, o);
        CHECK(j.size() > 600 && j[0] == 0xFF && j[1] == 0xD8 && j[j.size() - 2] == 0xFF && j[j.size() - 1] == 0xD9);
        CHECK(contains(j, "ICC_PROFILE") && contains(j, "Exif") && contains(j, "JFIF"));
    }
    std::vector<uint16_t> rgb16(size_t(w) * h * 3, 1000);
    const auto t = encode_tiff16(rgb16.data(), w, h, icc_profile(OutputSpace::Srgb));
    CHECK(t[0] == 'I' && t[1] == 'I' && t[2] == 42 && t.size() > size_t(w) * h * 6);
    // Software (305): "NLG" with null byte, 4 bytes in the entry itself; formerly 6 bytes beyond the end of the literal
    bool software = false;
    const size_t entries = size_t(t[8] | (t[9] << 8));
    for (size_t k = 0; k < entries; ++k) {
        const uint8_t* e = &t[10 + 12 * k];
        if ((e[0] | (e[1] << 8)) != 305) continue;
        software = true;
        const uint32_t count = uint32_t(e[4] | (e[5] << 8) | (e[6] << 16) | (e[7] << 24));
        CHECK(count == 4 && e[8] == 'N' && e[9] == 'L' && e[10] == 'G' && e[11] == 0);
    }
    CHECK(software);
}

// The JPEG encoder writes what it was given (docs/49 DEV-15, TST-08): decoded with the baseline decoder of the engine,
// sizes that are not a multiple of 8 or 16, both subsamplings, smooth pattern with a checker in blue
TEST(jpeg_decodes_to_the_input) {
    for (auto [w, h] : {std::pair{37, 21}, {16, 16}, {1, 1}, {255, 257}}) {
        std::vector<uint8_t> rgb(size_t(w) * h * 3);
        for (int y = 0; y < h; ++y)
            for (int x = 0; x < w; ++x) {
                uint8_t* p = &rgb[(size_t(y) * w + x) * 3];
                p[0] = uint8_t(40 + (170 * x) / std::max(w - 1, 1));
                p[1] = uint8_t(40 + (170 * y) / std::max(h - 1, 1));
                p[2] = ((x / 16 + y / 16) % 2) ? 200 : 60;
            }
        for (bool sub : {false, true}) {
            JpegOptions o;
            o.subsampling420 = sub;
            const auto j = encode_jpeg(rgb.data(), w, h, o);
            std::vector<uint8_t> dec;
            int dw = 0, dh = 0, dc = 0;
            std::string err;
            CHECK_MSG(decode_jpeg_baseline(j.data(), j.size(), dec, dw, dh, dc, err), err);
            CHECK(dw == w && dh == h && dc == 3);
            if (dw != w || dh != h || dc != 3) continue;
            double se = 0.0;
            for (size_t i = 0; i < rgb.size(); ++i) se += (double(dec[i]) - rgb[i]) * (double(dec[i]) - rgb[i]);
            const double psnr = se > 0.0 ? 10.0 * std::log10(255.0 * 255.0 * double(rgb.size()) / se) : 99.0;
            std::printf("    %d x %d %s: PSNR %.1f dB\n", w, h, sub ? "4:2:0" : "4:4:4", psnr);
            // Quality 95. In 4:2:0 the edges of the blue checker cost most: libjpeg (PIL, quality 95) gives the same
            // pattern 29.0 to 29.7 dB, 4:4:4 about 50 dB
            CHECK_MSG(psnr > (sub ? 27.0 : 45.0), std::to_string(w) + " x " + std::to_string(h));
        }
    }
}

// TIFF 16 holds the samples unchanged (docs/49 TST-08): one strip, little endian, behind StripOffsets
TEST(tiff16_holds_the_samples) {
    const int w = 37, h = 21;
    std::vector<uint16_t> rgb16(size_t(w) * h * 3);
    for (size_t i = 0; i < rgb16.size(); ++i) rgb16[i] = uint16_t((i * 2654435761u) >> 16);
    const auto t = encode_tiff16(rgb16.data(), w, h, icc_profile(OutputSpace::Srgb));
    uint32_t offset = 0;
    const size_t entries = size_t(t[8] | (t[9] << 8));
    for (size_t k = 0; k < entries; ++k) {
        const uint8_t* e = &t[10 + 12 * k];
        if ((e[0] | (e[1] << 8)) == 273) offset = uint32_t(e[8] | (e[9] << 8) | (e[10] << 16) | (e[11] << 24));
    }
    CHECK(offset > 0 && offset + rgb16.size() * 2 <= t.size());
    if (offset == 0 || offset + rgb16.size() * 2 > t.size()) return;
    bool same = true;
    for (size_t i = 0; i < rgb16.size(); ++i) same &= uint16_t(t[offset + 2 * i] | (t[offset + 2 * i + 1] << 8)) == rgb16[i];
    CHECK(same);
}

// Development as a file: JPEG in format 1:1 (6×6), downscaled to 0.5 MP, Display P3
TEST(develop_to_jpeg_file) {
    const std::string dng = "/data/local/tmp/nlg_data/raw_ref/emulator/input.dng";
    if (!std::ifstream("/data/local/tmp/nlg_data/packs/index.json")) SKIP("pack is missing");
    if (!std::ifstream(dng)) SKIP_OPTIONAL("emulator capture is missing (not in git)");
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    {
        Developer dev;
        dev.use_context(&ctx);
        Request req;
        req.dng_path = dng;
        req.pack_dir = "/data/local/tmp/nlg_data/packs";
        req.film = "teal100";
        req.output = "lighttable";
        req.file.format = OutputFormat::Jpeg;
        req.file.space = OutputSpace::DisplayP3;
        req.file.aspect = 1.0;
        req.file.format_long_mm = 56.0;
        req.file.megapixels = 0.5;
        Result res;
        CHECK_MSG(dev.develop(req, res, err), err);
        std::printf("    JPEG %d×%d, %zu bytes, film %.0f ms\n", res.width, res.height, res.encoded.size(), res.render_ms);
        CHECK(res.width == res.height && std::abs(res.width * res.height - 500'000) < 3000);
        CHECK(res.orientation == 1 && res.rgba.empty() && res.encoded.size() > 20'000);
        CHECK(contains(res.encoded, "ICC_PROFILE"));
        std::ofstream("/data/local/tmp/nlg_output_test.jpg", std::ios::binary)
            .write(reinterpret_cast<const char*>(res.encoded.data()), std::streamsize(res.encoded.size()));
    }
    nlg::vk::destroy_context(ctx);
}

// DEV-13: a TIFF above 4 GB (32-bit offsets) is an error before any buffer is allocated, not a wrapped file. 800 MP
// from a 3 × 2 input (megapixels also enlarges) is 4.8 GB of pixels; 700 MP (4.2 GB > 2^32 − header) too, 600 MP fits.
TEST(tiff16_over_4gb_is_an_error) {
    std::vector<uint16_t> half(6 * 4, 0x3800);
    OutputOptions opt;
    opt.format = OutputFormat::Tiff16;
    std::vector<uint8_t> out;
    int ow = 0, oh = 0;
    std::string err;
    for (double mp : {800.0, 716.0}) {
        opt.megapixels = mp;
        CHECK_MSG(!encode_output(half.data(), 3, 2, 1, opt, out, ow, oh, err) && err.find("4 GB") != std::string::npos,
                  std::to_string(mp) + " MP: " + err);
        CHECK(out.empty());
    }
    std::printf("    %s\n", err.c_str());
}

// DEV-10 (docs/49): the darkroom preview and the plain RGBA path (pixel_srgb255) map colours outside 0 … 1 like the
// saved file (to_output_space) instead of clipping each channel. Linear (2.0, 0.9, 0.3) has Y > 1: white in both.
TEST(preview_maps_gamut_like_the_file) {
    const float cols[][3] = {{2.0f, 0.9f, 0.3f}, {-0.1f, 0.5f, 0.5f}, {1.4f, 0.2f, 0.1f}, {0.18f, 0.18f, 0.18f},
                             {0.9f, 0.5f, 0.02f}, {0.0f, 0.0f, 1.3f}, {0.6f, 1.2f, 0.1f}, {0.02f, 0.01f, 0.0f}};
    const int n = int(sizeof cols / sizeof cols[0]);
    std::vector<uint16_t> half(size_t(n) * 4);
    for (int i = 0; i < n; ++i) {
        for (int c = 0; c < 3; ++c) half[size_t(i) * 4 + c] = nlg::preview::float_to_half(cols[i][c]);
        half[size_t(i) * 4 + 3] = 0x3C00;
    }
    OutputOptions opt;  // Rgba8, whole image: the file path (to_output_space, tone curve, dither)
    std::vector<uint8_t> out;
    int ow = 0, oh = 0;
    std::string err;
    CHECK_MSG(encode_output(half.data(), n, 1, 1, opt, out, ow, oh, err), err);
    CHECK(ow == n && oh == 1 && out.size() == size_t(n) * 4);
    double worst = 0.0;  // largest difference in 8-bit steps (the file adds its dither)
    for (int i = 0; i < n && out.size() == size_t(n) * 4; ++i) {
        float e[3];
        nlg::preview::pixel_srgb255(&half[size_t(i) * 4], e);
        for (int c = 0; c < 3; ++c) worst = std::max(worst, std::fabs(double(e[c]) - out[size_t(i) * 4 + c]));
    }
    float white[3];
    nlg::preview::pixel_srgb255(&half[0], white);
    std::printf("    preview against file: largest difference %.2f steps; (2.0, 0.9, 0.3) → %.0f %.0f %.0f\n", worst,
                white[0], white[1], white[2]);
    CHECK_MSG(worst < 2.0, std::to_string(worst));
    CHECK(white[0] > 254.5f && white[1] > 254.5f && white[2] > 254.5f);
}

// DEV-03 (docs/49): the Lanczos resize in linear light must not ring to black next to a bright edge. Half the image
// 0.02 (night sky), half 1.0 (lamp); 2:1 reduction and 1:2 enlargement to Rgba8: no pixel darker than the dark half
// minus the dither (2 steps).
TEST(resize_does_not_ring_to_black) {
    const int w = 64, h = 16;
    std::vector<uint16_t> half(size_t(w) * h * 4);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) {
            const uint16_t v = nlg::preview::float_to_half(x < w / 2 ? 0.02f : 1.0f);
            uint16_t* p = &half[(size_t(y) * w + x) * 4];
            p[0] = p[1] = p[2] = v;
            p[3] = 0x3C00;
        }
    const int dark = int(std::lround(encode_srgb(0.02) * 255.0));
    for (const int target : {w / 2, w * 2}) {
        OutputOptions opt;
        opt.frame_long = target;
        opt.frame_short = target * h / w;
        std::vector<uint8_t> out;
        int ow = 0, oh = 0;
        std::string err;
        CHECK_MSG(encode_output(half.data(), w, h, 1, opt, out, ow, oh, err), err);
        CHECK(ow == target && out.size() == size_t(ow) * oh * 4);
        int lo = 255;
        for (size_t i = 0; i < out.size(); i += 4) lo = std::min(lo, int(out[i + 1]));
        std::printf("    %d → %d px: darkest %d (dark half %d)\n", w, ow, lo, dark);
        CHECK_MSG(lo >= dark - 2, std::to_string(target));
    }
}

// DEV-11 (docs/49): JPEG XL gets 16-bit samples without the JPEG dither. A dark noisy gradient (0 … 0.05 linear) as
// JPEG XL: the file decodes, declares 16 bits per sample and matches the 16-bit reference closely; prints the size.
TEST(jxl_output_is_16_bit) {
    const int w = 256, h = 128;
    std::vector<uint16_t> half(size_t(w) * h * 4);
    uint32_t state = 1;
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) {
            state = state * 1664525u + 1013904223u;
            const float v = 0.05f * float(x) / float(w - 1) * (1.0f + 0.02f * (float(state >> 8) / 16777216.0f - 0.5f));
            uint16_t* p = &half[(size_t(y) * w + x) * 4];
            p[0] = p[1] = p[2] = nlg::preview::float_to_half(v);
            p[3] = 0x3C00;
        }
    OutputOptions opt;
    opt.format = OutputFormat::Jxl;
    std::vector<uint8_t> file;
    int ow = 0, oh = 0;
    std::string err;
    CHECK_MSG(encode_output(half.data(), w, h, 1, opt, file, ow, oh, err), err);
    std::printf("    JPEG XL %d×%d: %zu bytes\n", ow, oh, file.size());
    JxlDecoder* dec = JxlDecoderCreate(nullptr);
    CHECK(dec && JxlDecoderSubscribeEvents(dec, JXL_DEC_BASIC_INFO | JXL_DEC_FULL_IMAGE) == JXL_DEC_SUCCESS);
    JxlDecoderSetInput(dec, file.data(), file.size());
    JxlDecoderCloseInput(dec);
    const JxlPixelFormat fmt{3, JXL_TYPE_UINT16, JXL_NATIVE_ENDIAN, 0};
    JxlBasicInfo info{};
    std::vector<uint16_t> rgb(size_t(w) * h * 3);
    bool done = false;
    for (int guard = 0; guard < 16 && !done; ++guard) {
        const JxlDecoderStatus st = JxlDecoderProcessInput(dec);
        if (st == JXL_DEC_BASIC_INFO) {
            CHECK(JxlDecoderGetBasicInfo(dec, &info) == JXL_DEC_SUCCESS);
        } else if (st == JXL_DEC_NEED_IMAGE_OUT_BUFFER) {
            CHECK(JxlDecoderSetImageOutBuffer(dec, &fmt, rgb.data(), rgb.size() * 2) == JXL_DEC_SUCCESS);
        } else if (st == JXL_DEC_FULL_IMAGE || st == JXL_DEC_SUCCESS) {
            done = true;
        } else {
            break;
        }
    }
    JxlDecoderDestroy(dec);
    CHECK_MSG(done, "JPEG XL does not decode");
    double worst = 0.0;  // largest difference to the 16-bit reference in 8-bit steps
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) {
            const size_t i = size_t(y) * w + x;
            const double ref = encode_srgb(nlg::preview::half_to_float(half[i * 4 + 1])) * 255.0;
            worst = std::max(worst, std::fabs(rgb[i * 3 + 1] / 257.0 - ref));
        }
    std::printf("    bits per sample %u, largest difference %.2f steps (8 bit)\n", info.bits_per_sample, worst);
    CHECK(info.bits_per_sample == 16 && info.xsize == uint32_t(w) && info.ysize == uint32_t(h));
    CHECK(worst < 3.0);
}
