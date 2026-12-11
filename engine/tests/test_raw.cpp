// Raw stage (docs/04 §3) against the lab reference (lab/tools/make_raw_vectors.py).
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <atomic>
#include <fstream>
#include <tuple>
#include <vector>
#include <thread>

#include "color_util.h"
#include "develop/denoise.h"
#include "develop/jpegdec.h"
#include "develop/ljpeg.h"
#include "develop/merge.h"
#include "develop/opcodes.h"
#include "develop/raw.h"
#include "develop/select.h"
#include "nlg/nlg.h"
#include "util/json.h"
#include "nlg_test.h"

using namespace nlg::develop;

static const char* kRawDir = "/data/local/tmp/nlg_data/raw_ref";

TEST(cct_known_points) {
    // D65 (x 0.3127, y 0.3290) ≈ 6504 K, standard illuminant A (0.4476, 0.4074) ≈ 2856 K; comparison in mired (visible from about 5)
    CHECK(std::fabs(1e6 / xy_to_cct(0.3127, 0.3290) - 1e6 / 6504.0) < 1.0);
    CHECK(std::fabs(1e6 / xy_to_cct(0.4476, 0.4074) - 1e6 / 2856.0) < 1.0);
    // Points on the curve itself yield their temperature back
    for (double t : {1500.0, 2856.0, 5000.0, 10000.0, 14000.0}) {
        double u, v;
        planck_uv(t, u, v);
        const double den = 2.0 * u - 8.0 * v + 4.0;
        CHECK(std::fabs(xy_to_cct(3.0 * u / den, 2.0 * v / den) / t - 1.0) < 1e-6);
    }
}

TEST(demosaic_flat_field_exact) {
    const int patterns[4][4] = {{0, 1, 1, 2}, {2, 1, 1, 0}, {1, 0, 2, 1}, {1, 2, 0, 1}};
    const float rgb[3] = {0.3f, 0.5f, 0.2f};
    for (const auto& p : patterns) {
        RawImage raw;
        raw.width = 20;
        raw.height = 16;
        for (int i = 0; i < 4; ++i) raw.pattern[i / 2][i % 2] = p[i];
        raw.cfa.resize(size_t(raw.width) * raw.height);
        for (int y = 0; y < raw.height; ++y)
            for (int x = 0; x < raw.width; ++x) raw.cfa[size_t(y) * raw.width + x] = rgb[raw.pattern[y % 2][x % 2]];
        std::vector<float> out;
        demosaic_mhc(raw, out);
        float worst = 0.0f;
        for (size_t i = 0; i < out.size(); ++i) worst = std::max(worst, std::fabs(out[i] - rgb[i % 3]));
        CHECK(worst < 1e-6f);
    }
}

// Next to clipped values bilinear instead of MHC; the same scene and values as lab
// tests/test_raw.py::test_demosaic_is_bilinear_near_clipped_values (_clip_edge_cfa, CLIP_EDGE_PARITY)
TEST(demosaic_bilinear_near_clip_parity) {
    RawImage raw;
    raw.width = 12;
    raw.height = 10;
    const int p[4] = {0, 1, 1, 2};
    for (int i = 0; i < 4; ++i) raw.pattern[i / 2][i % 2] = p[i];
    const float base[3] = {0.1f, 0.2f, 0.15f};
    raw.cfa.resize(size_t(raw.width) * raw.height);
    for (int y = 0; y < raw.height; ++y)
        for (int x = 0; x < raw.width; ++x)
            raw.cfa[size_t(y) * raw.width + x] =
                x >= 6 ? 1.0f : float(double(base[raw.pattern[y % 2][x % 2]]) * (1.0 + 0.05 * y));
    std::vector<float> out;
    demosaic_mhc(raw, out);
    float lo = 1e9f;
    for (int y = 0; y < raw.height; ++y)
        for (int x = 0; x < 6; ++x)
            for (int c = 0; c < 3; ++c) lo = std::min(lo, out[(size_t(y) * raw.width + x) * 3 + c]);
    CHECK(lo >= 0.1f * 0.975f - 1e-6f);
    const struct { int y, x; double v[3]; } px[] = {
        {4, 4, {0.11999999731779099, 0.23999999836087227, 0.17999999970197678}},
        {5, 5, {0.5624999981373549, 0.4374999962747097, 0.1875}},
        {7, 5, {0.5674999989569187, 0.45250000059604645, 0.20250000059604645}},
        {2, 1, {0.10999999940395355, 0.2199999988079071, 0.16499999910593033}},
    };
    for (const auto& q : px)
        for (int c = 0; c < 3; ++c)
            CHECK(std::fabs(out[(size_t(q.y) * raw.width + q.x) * 3 + c] - q.v[c]) < 1e-6 * std::fabs(q.v[c]) + 1e-7);
}

// The fast path in the image interior yields the same bits as the general path with edge mirroring
TEST(demosaic_fast_path_is_bit_exact) {
    const int patterns[4][4] = {{0, 1, 1, 2}, {2, 1, 1, 0}, {1, 0, 2, 1}, {1, 2, 0, 1}};
    const int sizes[3][2] = {{67, 45}, {64, 48}, {5, 5}};
    uint32_t seed = 12345;
    for (const auto& p : patterns)
        for (const auto& sz : sizes) {
            RawImage raw;
            raw.width = sz[0];
            raw.height = sz[1];
            for (int i = 0; i < 4; ++i) raw.pattern[i / 2][i % 2] = p[i];
            raw.cfa.resize(size_t(raw.width) * raw.height);
            for (float& v : raw.cfa) {
                seed = seed * 1664525u + 1013904223u;
                v = float(seed >> 8) / float(1 << 24);
            }
            std::vector<float> fast, generic;
            demosaic_mhc(raw, fast);
            demosaic_mhc(raw, generic, true);
            CHECK(fast.size() == generic.size());
            CHECK(std::memcmp(fast.data(), generic.data(), fast.size() * sizeof(float)) == 0);
        }
}

// Order statistics from the histogram passes are the same as with nth_element, also with negative values
TEST(select2_matches_nth_element) {
    uint32_t seed = 777;
    std::vector<float> v(200001);
    for (float& x : v) {
        seed = seed * 1664525u + 1013904223u;
        x = float(int32_t(seed) >> 8) / float(1 << 20);  // about −8 … 8, with repetitions
    }
    v[10] = 0.0f;
    v[11] = -0.0f;
    for (size_t k : {size_t(0), size_t(1), v.size() / 2, size_t(0.995 * double(v.size() - 1)), v.size() - 2}) {
        float a = 0.0f, b = 0.0f;
        select2(v.size(), [&](size_t i) { return v[i]; }, k, k + 1, a, b);
        std::vector<float> s = v;
        std::nth_element(s.begin(), s.begin() + long(k), s.end());
        const float ea = s[k], eb = *std::min_element(s.begin() + long(k) + 1, s.end());
        CHECK(a == ea);
        CHECK(b == eb);
    }
}

// Face as metering region (docs/22), like lab tests/test_raw.py::test_meter_scale_face_region_*
TEST(meter_scale_face_region) {
    const int w = 80, h = 60;
    std::vector<float> xyz(size_t(w) * h * 3, 0.6f);
    for (int y = 20; y < 40; ++y)
        for (int x = 16; x < 40; ++x) xyz[(size_t(y) * w + x) * 3 + 1] = 0.05f;  // dark face in front of a bright window
    const MeterRegion face{16.0 / w, 20.0 / h, 40.0 / w, 40.0 / h};
    const double center = meter_scale(xyz, w, h, Meter::Center);
    const double s = meter_scale(xyz, w, h, Meter::Center, face);
    CHECK(s > center);
    CHECK(std::fabs(s / std::min(0.18 * FACE_KEY / 0.05, center * 4.0) - 1.0) < 1e-5);
    // one stop darker: within the limit, face exactly at 0.18 · FACE_KEY
    std::vector<float> soft(size_t(w) * h * 3, 0.2f);
    for (int y = 20; y < 40; ++y)
        for (int x = 16; x < 40; ++x) soft[(size_t(y) * w + x) * 3 + 1] = 0.1f;
    CHECK(std::fabs(meter_scale(soft, w, h, Meter::Center, face) / (0.18 * FACE_KEY / 0.1) - 1.0) < 1e-5);
    CHECK(meter_scale(soft, w, h, Meter::Center, MeterRegion{0.5, 0.5, 0.5, 0.6}) == meter_scale(soft, w, h, Meter::Center));
}

// Viewfinder measurement (docs/22 §4), like lab tests/test_raw.py::test_meter_view_*
TEST(meter_view_parity) {
    const int w = 80, h = 60;
    std::vector<float> xyz(size_t(w) * h * 3, 0.0f);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x)
            xyz[(size_t(y) * w + x) * 3 + 1] = (y >= 20 && y < 40 && x >= 16 && x < 40)
                                                   ? 0.05f
                                                   : float(0.01 + 0.5 * double(x) / w * (1.0 + double(y) / h));
    int gw = 0, gh = 0;
    std::vector<float> g = luma_grid(xyz.data() + 1, 3, w, h, 1.0, gw, gh);
    CHECK(gw == 64 && gh == 48);
    CHECK(std::fabs(grid_meter(g, gw, gh) / 0.23186643047685992 - 1.0) < 1e-5);
    g = luma_grid(xyz.data() + 1, 3, w, h, 2.0, gw, gh);
    CHECK(gw == 40 && gh == 30);
    CHECK(std::fabs(grid_meter(g, gw, gh) / 0.17575440197112185 - 1.0) < 1e-5);
    // Scale brings the image to the viewfinder value; the face then does not count
    const double s = meter_scale(xyz, w, h, Meter::Center, MeterRegion{0.2, 0.3, 0.5, 0.6}, ViewMeter{0.1, 1.0});
    CHECK(std::fabs(s / 0.43128278549999033 - 1.0) < 1e-5);
    // Limit (docs/22 §4.1): at most VIEW_LIMIT_EV above the own measurement, darker stays like the viewfinder;
    // the same values as lab tests/test_raw.py::test_meter_view_limit_caps_brightening
    const double own = meter_scale(xyz, w, h, Meter::Center, MeterRegion{}, ViewMeter{});
    CHECK(std::fabs(own / 0.7706790680521762 - 1.0) < 1e-5);
    CHECK(meter_scale(xyz, w, h, Meter::Center, MeterRegion{}, ViewMeter{1.0, 1.0}) > 2.0 * own);
    const double capped = meter_scale(xyz, w, h, Meter::Center, MeterRegion{}, ViewMeter{1.0, 1.0, true});
    CHECK(std::fabs(capped / 1.5413581361043525 - 1.0) < 1e-5);
    const double dark = meter_scale(xyz, w, h, Meter::Center, MeterRegion{}, ViewMeter{0.1, 1.0, true});
    CHECK(std::fabs(dark / 0.43128278549999033 - 1.0) < 1e-5);
}

TEST(low_light_parity) {
    // the same values as lab tests/test_raw.py::test_low_light_parity_values (_low_scene)
    const std::map<int, std::vector<double>> tags{
        {50721, {0.9, -0.25, -0.15, -0.45, 1.35, 0.1, -0.05, 0.2, 0.6}}, {50778, {21}}};
    std::string err;
    std::array<double, 3> n5500{};
    CHECK(neutral_for_cct(tags, 5500.0, n5500, err));
    const double want5500[3] = {0.4806688687501842, 1.0, 0.7216953377688815};
    for (int k = 0; k < 3; ++k) CHECK(std::fabs(n5500[size_t(k)] / want5500[k] - 1.0) < 1e-9);
    const int w = 60, h = 40;
    std::vector<float> rgb(size_t(w) * h * 3);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) {
            const double sig = std::pow(2.0, -14.0 + 4.0 * x / (w - 1));
            const double tint[3] = {1.0 + 0.3 * y / h, 1.0, 1.0 - 0.2 * y / h};
            const double base[3] = {0.5, 1.0, 0.8};
            for (int k = 0; k < 3; ++k) rgb[(size_t(y) * w + x) * 3 + k] = float(sig * base[k] * tint[k]);
        }
    std::array<double, 3> neutral{0.5, 1.0, 0.8};
    double level = 0.0;
    CHECK(low_light(rgb.data(), w, w, h, neutral, tags, 1.0, level, err));
    CHECK(std::fabs(level / -11.9735234046098 - 1.0) < 1e-6);
    const double want_n[3] = {0.4721196402061917, 1.0, 0.7386923802842333};
    for (int k = 0; k < 3; ++k) CHECK(std::fabs(neutral[size_t(k)] / want_n[k] - 1.0) < 1e-6);
    const struct { int y, x; double v[3]; } px[] = {
        {0, 0, {2.983920967380982e-05, 6.32026421953924e-05, 4.668730980483815e-05}},
        {20, 10, {4.832194827031344e-05, 0.00010235106310574338, 7.560595258837566e-05}},
        {39, 30, {0.0001404584472766146, 0.0002586425107438117, 0.00018107943469658494}},
        {10, 45, {0.0002703639038372785, 0.0005071746418252587, 0.00038472190499305725}},
        {39, 59, {0.0006311035249382257, 0.0009765625, 0.0006289062439464033}},
    };
    for (const auto& q : px)
        for (int k = 0; k < 3; ++k) CHECK(std::fabs(rgb[(size_t(q.y) * w + q.x) * 3 + k] / q.v[k] - 1.0) < 1e-5);
    // enough light: nothing changes
    for (float& v : rgb) v *= 256.0f;
    const std::vector<float> before = rgb;
    std::array<double, 3> n2{0.5, 1.0, 0.8};
    CHECK(low_light(rgb.data(), w, w, h, n2, tags, 1.0, level, err));
    CHECK(level > LOW_WB_HI && n2[0] == 0.5 && n2[2] == 0.8 && rgb == before);
}

// Scene of lab tests/test_raw.py::_hue_scene in camera RGB (30 × 20): gray field, a bright green light with a noisy
// red (x 5–14, y 4–13) and a thin red line (y 17)
static std::vector<float> hue_scene(int w, int h) {
    // Camera RGB from white-balanced sRGB: inverse of the matrix of lab raw.hue_smooth_matrix
    const double m[3][3] = {{3.21810932, -0.68676395, 0.09496697},
                            {-0.38798961, 1.40135393, -0.26136867},
                            {-0.05314992, -0.43442955, 1.82408591}};
    const double det = m[0][0] * (m[1][1] * m[2][2] - m[1][2] * m[2][1]) - m[0][1] * (m[1][0] * m[2][2] - m[1][2] * m[2][0]) +
                       m[0][2] * (m[1][0] * m[2][1] - m[1][1] * m[2][0]);
    const double inv[3][3] = {{(m[1][1] * m[2][2] - m[1][2] * m[2][1]) / det, (m[0][2] * m[2][1] - m[0][1] * m[2][2]) / det,
                               (m[0][1] * m[1][2] - m[0][2] * m[1][1]) / det},
                              {(m[1][2] * m[2][0] - m[1][0] * m[2][2]) / det, (m[0][0] * m[2][2] - m[0][2] * m[2][0]) / det,
                               (m[0][2] * m[1][0] - m[0][0] * m[1][2]) / det},
                              {(m[1][0] * m[2][1] - m[1][1] * m[2][0]) / det, (m[0][1] * m[2][0] - m[0][0] * m[2][1]) / det,
                               (m[0][0] * m[1][1] - m[0][1] * m[1][0]) / det}};
    std::vector<float> rgb(size_t(w) * h * 3);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) {
            double s[3] = {0.2, 0.2, 0.2};
            if (x >= 5 && x < 15 && y >= 4 && y < 14) {
                s[0] = 0.08 * std::sin(1.7 * x + 2.3 * y) * 30.0;
                s[1] = 30.0;
                s[2] = 3.0;
            }
            if (y == 17 && x >= 3 && x < 27) {
                s[0] = 4.0;
                s[1] = 0.1;
                s[2] = 0.05;
            }
            for (int r = 0; r < 3; ++r)
                rgb[(size_t(y) * w + x) * 3 + r] = float(inv[r][0] * s[0] + inv[r][1] * s[1] + inv[r][2] * s[2]);
        }
    return rgb;
}

static const std::map<int, std::vector<double>> kHueTags{
    {50721, {0.9, -0.25, -0.15, -0.45, 1.35, 0.1, -0.05, 0.2, 0.6}}, {50778, {21}}};

TEST(hue_smooth_parity) {
    // the same scene and values as lab tests/test_raw.py::test_hue_smooth_parity_values (_hue_scene)
    const std::array<double, 3> neutral{0.5, 1.0, 0.8};
    const int w = 30, h = 20;
    std::vector<float> rgb = hue_scene(w, h);
    const std::vector<float> before = rgb;
    std::string err;
    CHECK_MSG(hue_smooth(rgb.data(), w, w, h, neutral, kHueTags, err), err);
    const struct { int y, x; double v[3]; } px[] = {
        {4, 5, {5.079145908355713, 24.22452735900879, 7.562037467956543}},
        {8, 9, {4.9197564125061035, 24.177438735961914, 7.546178817749023}},
        {13, 14, {5.100550651550293, 24.230850219726562, 7.564167022705078}},
        {10, 12, {4.902041912078857, 24.172204971313477, 7.5444159507751465}},
    };
    // The input is created here with the matrix rounded to 8 digits: tolerance 1e-5 relative
    for (const auto& q : px)
        for (int k = 0; k < 3; ++k) CHECK(std::fabs(rgb[(size_t(q.y) * w + q.x) * 3 + k] / q.v[k] - 1.0) < 1e-5);
    // Gray stays unchanged
    for (int k = 0; k < 3; ++k) CHECK(rgb[size_t(k)] == before[size_t(k)]);
}

TEST(hue_smooth_near_black) {
    // lab tests/test_raw.py::test_hue_smooth_near_black_pixel_does_not_spread: a near-black pure pixel above the light
    // (q ≈ −480 without the bound HUE_Q_MIN) must not turn its neighbors deep negative
    const std::array<double, 3> neutral{0.5, 1.0, 0.8};
    const int w = 30, h = 20;
    std::vector<float> rgb = hue_scene(w, h);
    const float dark[3] = {-0.006430300418287516f, -0.05319332331418991f, -0.1608753800392151f};
    for (int k = 0; k < 3; ++k) rgb[(size_t(3) * w + 9) * 3 + k] = dark[k];
    std::string err;
    CHECK_MSG(hue_smooth(rgb.data(), w, w, h, neutral, kHueTags, err), err);
    const struct { int y, x; double v[3]; } px[] = {
        {4, 9, {7.018959999084473, 24.18079948425293, 4.448034286499023}},
        {4, 10, {6.901817798614502, 24.210758209228516, 4.782549858093262}},
    };
    for (const auto& q : px)
        for (int k = 0; k < 3; ++k)
            CHECK_MSG(std::fabs(rgb[(size_t(q.y) * w + q.x) * 3 + k] / q.v[k] - 1.0) < 1e-5,
                      "hue_smooth_near_black: (" + std::to_string(q.y) + ", " + std::to_string(q.x) + ")");
}

TEST(read_dng_rejects_garbage) {
    RawImage raw;
    std::string err;
    const uint8_t junk[16] = {'I', 'I', 42, 0, 8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    CHECK(!read_dng_memory(junk, sizeof junk, raw, err));
    CHECK(!err.empty());
}

// Small uncompressed CFA DNG (little endian, with big_endian big endian) from tags (number, type, values); image data
// and values over 4 bytes behind the IFD. For the error cases of imported files (audit 2026-11-24). A tag in extra
// replaces the standard tag of the same name.
using Tag = std::tuple<int, int, std::vector<int64_t>>;
// image: own image data (e.g. an LJ92 stream) instead of zeros.
static std::vector<uint8_t> tiny_dng(int w, int h, std::vector<Tag> extra, bool big_endian = false,
                                     const std::vector<uint8_t>& image = {}) {
    const size_t pixels = !image.empty()                    ? image.size()
                          : size_t(w) * h * 2 <= (1u << 20) ? size_t(w) * h * 2
                                                            : 32;  // large entries: few bytes
    std::vector<Tag> tags = {{254, 4, {0}}, {256, 4, {w}}, {257, 4, {h}}, {258, 3, {16}}, {259, 3, {1}},
                             {262, 3, {32803}}, {273, 4, {0}}, {277, 3, {1}}, {279, 4, {int64_t(pixels)}},
                             {33421, 3, {2, 2}}, {33422, 1, {0, 1, 1, 2}}};
    for (auto& t : extra) {
        tags.erase(std::remove_if(tags.begin(), tags.end(), [&](const Tag& b) { return std::get<0>(b) == std::get<0>(t); }),
                   tags.end());
        tags.push_back(t);
    }
    std::sort(tags.begin(), tags.end(), [](const Tag& a, const Tag& b) { return std::get<0>(a) < std::get<0>(b); });
    auto size_of = [](int type) { return type == 1 || type == 6 ? 1 : type == 3 || type == 8 ? 2 : type == 5 || type == 10 || type == 12 ? 8 : 4; };
    std::vector<uint8_t> f(8);
    auto put = [big_endian](std::vector<uint8_t>& v, size_t at, uint64_t x, int n) {
        if (v.size() < at + n) v.resize(at + n);
        for (int i = 0; i < n; ++i) v[at + (big_endian ? n - 1 - i : i)] = uint8_t(x >> (8 * i));
    };
    f[0] = f[1] = big_endian ? 'M' : 'I';
    put(f, 2, 42, 2);
    put(f, 4, 8, 4);
    const size_t ifd = 8, data0 = ifd + 2 + tags.size() * 12 + 4;
    size_t data = data0;
    put(f, ifd, tags.size(), 2);
    std::vector<std::pair<size_t, size_t>> fixups;  // entry 273 points to the image data
    for (size_t i = 0; i < tags.size(); ++i) {
        const auto& [tag, type, vals] = tags[i];
        const size_t e = ifd + 2 + i * 12;
        const int ts = size_of(type);
        put(f, e, tag, 2);
        put(f, e + 2, type, 2);
        put(f, e + 4, vals.size(), 4);
        size_t at = e + 8;
        if (ts * vals.size() > 4) {
            put(f, e + 8, data, 4);
            at = data;
            data += ts * vals.size();
        }
        for (size_t k = 0; k < vals.size(); ++k) {
            if (type == 5 || type == 10) {
                put(f, at + 8 * k, uint32_t(int32_t(vals[k])), 4);
                put(f, at + 8 * k + 4, 1, 4);
            } else {
                put(f, at + ts * k, uint64_t(vals[k]), ts);
            }
        }
        if (tag == 273) fixups.push_back({e + 8, 0});
    }
    put(f, ifd + 2 + tags.size() * 12, 0, 4);
    const size_t image_at = std::max(data, f.size());
    for (auto& fx : fixups) put(f, fx.first, image_at, 4);
    f.resize(image_at + pixels, 0);
    std::copy(image.begin(), image.end(), f.begin() + std::ptrdiff_t(image_at));
    return f;
}

TEST(read_dng_rejects_bad_tags_from_imported_files) {
    RawImage raw;
    std::string err;
    auto dng = tiny_dng(4, 4, {});
    CHECK_MSG(read_dng_memory(dng.data(), dng.size(), raw, err), err);  // the toolkit yields a valid DNG
    // ActiveArea with negative margin: formerly reading before the buffer
    dng = tiny_dng(4, 4, {{50829, 8, {-2, 0, 4, 4}}});
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("ActiveArea") != std::string::npos);
    // BlackLevelRepeatDim 0 × 0: formerly division by zero
    dng = tiny_dng(4, 4, {{50713, 3, {0, 0}}});
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("BlackLevelRepeatDim") != std::string::npos);
    // DefaultCropOrigin negative: formerly reading outside the image
    dng = tiny_dng(4, 4, {{50719, 10, {-1, 0}}});
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("DefaultCrop") != std::string::npos);
    // 100 000 × 100 000 pixels with few bytes of data: rejected, without allocating ≈ 20 GB
    dng = tiny_dng(100000, 100000, {});
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && !err.empty());
}

// Location of the IFD entry of a tag in a file from tiny_dng (one IFD at 8, entries sorted by number)
static size_t entry_of(const std::vector<uint8_t>& f, int tag) {
    const size_t n = size_t(f[8]) | (size_t(f[9]) << 8);
    for (size_t i = 0; i < n; ++i) {
        const size_t e = 10 + 12 * i;
        if ((int(f[e]) | (int(f[e + 1]) << 8)) == tag) return e;
    }
    return 0;
}

static void put_le32(std::vector<uint8_t>& f, size_t at, uint32_t v) {
    for (int i = 0; i < 4; ++i) f[at + i] = uint8_t(v >> (8 * i));
}

TEST(read_dng_limits_tag_values_and_subifds) {
    RawImage raw;
    std::string err;
    // 100 entries with 2^20 byte values each, all on the same bytes: formerly 100 · 8 MB of values from a 1 MB file
    std::vector<Tag> many;
    for (int i = 0; i < 100; ++i) many.push_back({60000 + i, 1, {0}});
    auto dng = tiny_dng(4, 4, many);
    dng.resize(dng.size() + (1u << 20), 0);
    std::vector<size_t> entries;
    for (int i = 0; i < 100; ++i) {
        const size_t e = entry_of(dng, 60000 + i);
        put_le32(dng, e + 4, 1u << 20);
        put_le32(dng, e + 8, 0);
        entries.push_back(e);
    }
    // Large tags that the engine does not read are skipped (docs/49 RAW-18)
    CHECK_MSG(read_dng_memory(dng.data(), dng.size(), raw, err), err);
    CHECK(raw.tags.count(60000) == 0);
    // As an opcode list (read by the engine) the budget applies
    for (size_t e : entries) dng[e] = 0x40, dng[e + 1] = 0xC7;  // tag 51008
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("corrupt") != std::string::npos);
    // SubIFDs: 100 000 times the same offset to an IFD with 30 000 values; formerly read 100 000 times (≈ 3 · 10^9 values)
    dng = tiny_dng(4, 4, {{330, 4, std::vector<int64_t>(100000, 0)}});
    const size_t sub = dng.size();
    const size_t e330 = entry_of(dng, 330);
    const size_t vals = size_t(dng[e330 + 8]) | (size_t(dng[e330 + 9]) << 8) | (size_t(dng[e330 + 10]) << 16);
    for (size_t i = 0; i < 100000; ++i) put_le32(dng, vals + 4 * i, uint32_t(sub));
    dng.resize(sub + 2 + 12 + 4, 0);
    dng[sub] = 1;                                // one entry
    dng[sub + 2] = 0x50;                         // Tag 60000 (0xEA60)
    dng[sub + 3] = 0xEA;
    dng[sub + 4] = 1;                            // BYTE
    put_le32(dng, sub + 6, 30000);               // 30 000 values from offset 0
    put_le32(dng, sub + 10, 0);
    err.clear();
    const auto t0 = std::chrono::steady_clock::now();
    CHECK_MSG(read_dng_memory(dng.data(), dng.size(), raw, err), err);
    CHECK(std::chrono::steady_clock::now() - t0 < std::chrono::seconds(2));
    // Entry count behind the end of the file remains an error
    dng = tiny_dng(4, 4, {});
    dng[8] = dng[9] = 0xFF;
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && !err.empty());
}

// A 1 MB XMP tag (700) is not kept as 8 MB of double values (docs/49 RAW-18); small tags stay
TEST(read_dng_skips_large_unread_tags) {
    auto dng = tiny_dng(4, 4, {{700, 1, {0}}, {50000, 4, {1, 2, 3}}});
    const size_t e = entry_of(dng, 700);
    const size_t pos = dng.size();
    dng.resize(pos + (1u << 20), 'x');
    put_le32(dng, e + 4, 1u << 20);
    put_le32(dng, e + 8, uint32_t(pos));
    RawImage raw;
    std::string err;
    CHECK_MSG(read_dng_memory(dng.data(), dng.size(), raw, err), err);
    CHECK(raw.tags.count(700) == 0);
    CHECK(raw.tags.count(50000) == 1 && raw.tags.at(50000).size() == 3);
}

TEST(read_dng_skips_single_broken_tag) {
    // A tag with values behind the end of the file formerly discarded the whole IFD ("DNG corrupt"); now only it is missing
    auto dng = tiny_dng(4, 4, {{50000, 4, {1, 2, 3}}});
    put_le32(dng, entry_of(dng, 50000) + 8, 0xFFFFFF00u);
    RawImage raw;
    std::string err;
    CHECK_MSG(read_dng_memory(dng.data(), dng.size(), raw, err), err);
    CHECK(raw.tags.count(50000) == 0);  // not partially read
    CHECK(raw.width == 4 && raw.height == 4);
}

TEST(read_dng_rejects_tiny_and_incomplete_images) {
    RawImage raw;
    std::string err;
    // Below 4 × 4: the demosaicing mirrored indices out of the buffer
    auto dng = tiny_dng(3, 3, {});
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("too small") != std::string::npos);
    dng = tiny_dng(4, 4, {{50829, 4, {0, 0, 2, 4}}});
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("too small") != std::string::npos);
    // One tile instead of four: formerly success with an image of zeros
    dng = tiny_dng(4, 4, {{322, 3, {2}}, {323, 3, {2}}, {324, 4, {0}}, {325, 4, {8}}});
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("incomplete") != std::string::npos);
    // Compressed (LJPEG), four strips of one row each, but only one offset
    dng = tiny_dng(4, 4, {{259, 3, {7}}, {278, 3, {1}}});
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("incomplete") != std::string::npos);
    // StripByteCounts is missing: formerly std::out_of_range from raw->at(279)
    dng = tiny_dng(4, 4, {});
    put_le32(dng, entry_of(dng, 279), 0x0004EA61u);  // tag 279 → 60001, type LONG stays
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && !err.empty());
}

TEST(read_dng_rejects_bad_levels_and_neutral) {
    RawImage raw;
    std::string err;
    // WhiteLevel equal to BlackLevel: formerly division by zero, NaN in the whole image
    auto dng = tiny_dng(4, 4, {{50714, 3, {100}}, {50717, 3, {100}}});
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("corrupt") != std::string::npos);
    // BlackLevel NaN (FLOAT): read_ifd skips non-finite entries (black then 0), the image is read and stays finite
    dng = tiny_dng(4, 4, {{50714, 11, {0x7FC00000}}});
    err.clear();
    CHECK_MSG(read_dng_memory(dng.data(), dng.size(), raw, err), err);
    for (float v : raw.cfa) CHECK(std::isfinite(v));
    // AsShotNeutral with 0: is ignored instead of dividing by zero
    dng = tiny_dng(8, 8, {{50721, 10, {1, 0, 0, 0, 1, 0, 0, 0, 1}}, {50728, 5, {0, 1, 1}}});
    err.clear();
    CHECK_MSG(read_dng_memory(dng.data(), dng.size(), raw, err), err);
    Scene scene;
    CHECK_MSG(develop_scene(raw, Meter::Center, scene, err), err);
    CHECK(std::isfinite(scene.cct) && std::isfinite(scene.meter_scale));
    CHECK(std::all_of(scene.xyz.begin(), scene.xyz.end(), [](float v) { return std::isfinite(v); }));
}

TEST(develop_scene_rejects_too_narrow_crop) {
    // Region 1 × 64 at at most 16 pixels: formerly width 0 after downscaling, then index −1
    auto dng = tiny_dng(4, 64, {{50721, 10, {1, 0, 0, 0, 1, 0, 0, 0, 1}}, {50720, 4, {1, 64}}});
    RawImage raw;
    std::string err;
    CHECK_MSG(read_dng_memory(dng.data(), dng.size(), raw, err), err);
    Scene scene;
    CHECK(!develop_scene(raw, Meter::Center, scene, err, 16) && !err.empty());
}

// RAW-02 (docs/49): a gray ramp that clips G first, then B, then R. The white-balanced level must not fall where the
// last channel clips (formerly the fully clipped core was neutral / max(neutral), one stop below the ring).
TEST(highlight_reconstruction_is_monotone) {
    const int w = 256, h = 8;
    const double neutral[3] = {0.5, 1.0, 0.65};
    RawImage raw;
    raw.width = raw.crop_w = w;
    raw.height = raw.crop_h = h;
    raw.tags = {{50721, {0.9, -0.25, -0.15, -0.45, 1.35, 0.1, -0.05, 0.2, 0.6}}, {50778, {21}},
                {50728, {neutral[0], neutral[1], neutral[2]}}};
    raw.rgb.resize(size_t(w) * h * 3);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x)
            for (int c = 0; c < 3; ++c)  // level 0.5 … 3 (R clips at 2)
                raw.rgb[(size_t(y) * w + x) * 3 + c] = float(std::min(1.0, (0.5 + 2.5 * x / (w - 1)) * neutral[c]));
    Scene sc;
    std::string err;
    CHECK_MSG(develop_scene(raw, Meter::Average, sc, err), err);
    const int y = sc.height / 2;
    double worst = 0.0;  // largest relative fall of Y from one pixel to the next
    for (int x = 1; x < sc.width; ++x) {
        const double a = sc.xyz[(size_t(y) * sc.width + x - 1) * 3 + 1], b = sc.xyz[(size_t(y) * sc.width + x) * 3 + 1];
        worst = std::max(worst, (a - b) / a);
    }
    std::printf("    largest fall of Y along the ramp: %.4f\n", worst);
    CHECK_MSG(worst < 1e-3, std::to_string(worst));
}

TEST(jpeg_baseline_rejects_short_sos) {
    // SOS with one byte of payload, but 4 components: formerly read up to 510 bytes behind the segment
    const std::vector<uint8_t> j = {0xFF, 0xD8, 0xFF, 0xC0, 0x00, 0x0B, 8, 0, 8, 0, 8, 1, 1, 0x11, 0,
                                    0xFF, 0xDA, 0x00, 0x03, 4, 0xFF, 0xD9};
    std::vector<uint8_t> px;
    int w = 0, h = 0, c = 0;
    std::string err;
    CHECK(!decode_jpeg_baseline(j.data(), j.size(), px, w, h, c, err) && err.find("SOS") != std::string::npos);
}

// Opcode in big endian (header: number, DNG version, flags, length of the parameters)
static void put_be32(std::vector<uint8_t>& v, uint32_t x) {
    for (int i = 3; i >= 0; --i) v.push_back(uint8_t(x >> (8 * i)));
}
static void put_be64(std::vector<uint8_t>& v, double d) {
    uint64_t b;
    std::memcpy(&b, &d, 8);
    for (int i = 7; i >= 0; --i) v.push_back(uint8_t(b >> (8 * i)));
}
static Opcode opcode(uint32_t id, std::vector<uint8_t> params) { return Opcode{id, 0, std::move(params)}; }

// GainMap over the whole image (plane 0, spacing 1): 2 × 2 sample points, spacings sv/sh
static Opcode gain_map(int w, int h, double spacing, float gain) {
    std::vector<uint8_t> p;
    for (uint32_t v : {0u, 0u, uint32_t(h), uint32_t(w), 0u, 1u, 1u, 1u, 2u, 2u}) put_be32(p, v);
    for (double v : {spacing, spacing, 0.0, 0.0}) put_be64(p, v);
    put_be32(p, 1);
    uint32_t g;
    std::memcpy(&g, &gain, 4);
    for (int i = 0; i < 4; ++i) put_be32(p, g);
    return opcode(9, p);
}

TEST(opcodes_limit_count_and_area) {
    // 300 opcodes in one list: rejected
    std::vector<uint8_t> list;
    put_be32(list, 300);
    for (int i = 0; i < 300; ++i)
        for (uint32_t v : {6u, 0x01030000u, 0u, 0u}) put_be32(list, v);
    std::vector<Opcode> ops;
    std::string err;
    CHECK(!parse_opcodes(list, ops, err) && !err.empty());
    // 20 000 rectangles over the whole image (FixBadPixelsList): formerly 20 000 · image area passes
    const int w = 256, h = 256;
    std::vector<uint8_t> p;
    for (uint32_t v : {0u, 0u, 20000u}) put_be32(p, v);
    for (int i = 0; i < 20000; ++i)
        for (uint32_t v : {0u, 0u, uint32_t(h), uint32_t(w)}) put_be32(p, v);
    std::vector<uint16_t> img(size_t(w) * h, 100);
    std::unordered_map<size_t, double> fixed;
    const auto t0 = std::chrono::steady_clock::now();
    bad_pixel_values(img, w, h, {opcode(5, p)}, fixed);
    CHECK(fixed.empty());  // all pixels marked, none has a good neighbor
    // 50 GainMaps (gain 2, plane 0 only) over the whole image in list 3: only as many as the area allows (4);
    // red becomes 0.5 · 2^4, green and blue stay
    std::vector<Opcode> maps(50, gain_map(w, h, 1.0, 2.0f));
    std::vector<float> rgb(size_t(w) * h * 3, 0.5f);
    apply_list3(rgb, w, h, maps);
    bool limited = true;
    for (size_t i = 0; i < rgb.size(); ++i) limited &= rgb[i] == (i % 3 == 0 ? 8.0f : 0.5f);
    CHECK(limited);
    CHECK(std::chrono::steady_clock::now() - t0 < std::chrono::seconds(2));
}

TEST(opcodes_drop_non_finite_parameters) {
    const int w = 8, h = 8;
    std::vector<float> rgb(size_t(w) * h * 3, 0.5f);
    // GainMap with spacing NaN and gain 2: discarded (formerly int(NaN) as index)
    apply_list3(rgb, w, h, {gain_map(w, h, std::nan(""), 2.0f)});
    CHECK(std::all_of(rgb.begin(), rgb.end(), [](float v) { return v == 0.5f; }));
    // WarpRectilinear with NaN coefficient: discarded
    std::vector<uint8_t> p;
    put_be32(p, 1);
    for (double v : {std::nan(""), 0.0, 0.0, 0.0, 0.0, 0.0, 0.5, 0.5}) put_be64(p, v);
    apply_list3(rgb, w, h, {opcode(1, p)});
    CHECK(std::all_of(rgb.begin(), rgb.end(), [](float v) { return v == 0.5f; }));
}

TEST(fix_bad_pixels_constant_skips_common_value) {
    const int w = 64, h = 64;
    std::vector<uint8_t> p;
    for (uint32_t v : {0u, 0u}) put_be32(p, v);  // constant 0, Bayer phase
    // a single pixel with 0: replaced by the mean of the same-colored neighbors
    std::vector<uint16_t> img(size_t(w) * h, 100);
    img[size_t(10) * w + 10] = 0;
    std::unordered_map<size_t, double> fixed;
    bad_pixel_values(img, w, h, {opcode(4, p)}, fixed);
    CHECK(fixed.size() == 1 && fixed.count(size_t(10) * w + 10) && fixed[size_t(10) * w + 10] == 100.0);
    // half of the image 0 (more than 1/64): opcode skipped, no replacement values
    std::fill(img.begin(), img.begin() + long(img.size() / 2), 0);
    fixed.clear();
    bad_pixel_values(img, w, h, {opcode(4, p)}, fixed);
    CHECK(fixed.empty());
}

TEST(fix_bad_pixels_list_half_marked_stays_bounded) {
    // FixBadPixelsList marking every second column (half of the image, every pixel keeps good neighbors at ±2 rows):
    // more than 1/64 marked, so no replacement values (formerly one map entry per marked pixel, GBs at 100 M samples)
    const int w = 256, h = 256;
    std::vector<uint8_t> p;
    for (uint32_t v : {0u, 0u, uint32_t(w / 2)}) put_be32(p, v);  // Bayer phase, no points, w/2 rectangles
    for (int x = 0; x < w; x += 2)
        for (uint32_t v : {0u, uint32_t(x), uint32_t(h), uint32_t(x + 1)}) put_be32(p, v);
    std::vector<uint16_t> img(size_t(w) * h, 100);
    std::unordered_map<size_t, double> fixed;
    bad_pixel_values(img, w, h, {opcode(5, p)}, fixed);
    CHECK(fixed.empty());
    // a few points (below 1/64): replaced as before
    p.clear();
    for (uint32_t v : {0u, 2u, 0u, 10u, 10u, 20u, 30u}) put_be32(p, v);
    bad_pixel_values(img, w, h, {opcode(5, p)}, fixed);
    CHECK(fixed.size() == 2 && fixed[size_t(10) * w + 10] == 100.0);
}

TEST(read_dng_rejects_width_beyond_int) {
    // Host fuzz 2026-12-02: ImageWidth 3 322 080 000 (LONG) was converted to int (undefined behavior)
    const auto dng = tiny_dng(64, 64, {{256, 4, {3322080000ll}}});
    RawImage raw;
    std::string err;
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("image size") != std::string::npos);
}

TEST(read_dng_rejects_non_tiff_and_oversize) {
    const std::string dir = "/data/local/tmp";
    RawImage raw;
    std::string err;
    {  // not a TIFF: refused by the header check
        std::ofstream(dir + "/nlg_not_tiff.dng", std::ios::binary) << "RIFF....WEBPVP8 some foreign file";
        CHECK(!read_dng(dir + "/nlg_not_tiff.dng", raw, err) && err.find("TIFF header") != std::string::npos);
    }
    {  // TIFF header, but over the size limit (sparse file): refused before allocating
        std::ofstream f(dir + "/nlg_huge.dng", std::ios::binary);
        f.write("II*\0\x08\0\0\0", 8);
        f.seekp(std::streamoff(kMaxDngFileBytes) + 16);
        f.put('\0');
    }
    err.clear();
    CHECK(!read_dng(dir + "/nlg_huge.dng", raw, err) && err.find("too large") != std::string::npos);
    std::remove((dir + "/nlg_not_tiff.dng").c_str());
    std::remove((dir + "/nlg_huge.dng").c_str());
}

TEST(read_dng_rejects_oversized_tiles) {
    // 64 × 64 LinearRaw with lossy JPEG (34892); tile 65 535 × 3000 with a matching SOF0 in the data
    auto make = [](int64_t tw, int64_t tl, int64_t off) {
        return tiny_dng(64, 64, {{258, 3, {8, 8, 8}}, {259, 3, {34892}}, {262, 3, {34892}}, {277, 3, {3}},
                                 {322, 4, {tw}}, {323, 4, {tl}}, {324, 4, {off}}, {325, 4, {17}}});
    };
    const std::vector<uint8_t> sof = {0xFF, 0xD8, 0xFF, 0xC0, 0x00, 0x11, 8, 0x0B, 0xB8, 0xFF, 0xFF, 3,
                                      1, 0x11, 0, 2, 0x11, 0, 3, 0x11, 0};
    auto dng = make(65535, 3000, 0);
    const int64_t at = int64_t(dng.size()) - 64 * 64 * 2;  // start of the image data
    dng = make(65535, 3000, at);
    std::copy(sof.begin(), sof.end(), dng.begin() + at);
    RawImage raw;
    std::string err;
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("tiles") != std::string::npos);
    // TileWidth 0x7FFFFFFF: formerly overflow at (w + tw − 1) and when converting to int
    dng = make(0x7FFFFFFF, 16, at);
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("tiles") != std::string::npos);
}

TEST(read_dng_drops_non_finite_color_matrix) {
    // ColorMatrix1 as DOUBLE: validly developable, with NaN the entry is discarded and the development fails
    auto bits = [](double d) {
        int64_t b;
        std::memcpy(&b, &d, 8);
        return b;
    };
    std::vector<int64_t> m;
    for (double v : {1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0}) m.push_back(bits(v));
    auto dng = tiny_dng(64, 64, {{50721, 12, m}});
    RawImage raw;
    Scene scene;
    std::string err;
    CHECK_MSG(read_dng_memory(dng.data(), dng.size(), raw, err), err);
    CHECK_MSG(develop_scene(raw, Meter::Center, scene, err), err);
    m[4] = bits(std::nan(""));
    dng = tiny_dng(64, 64, {{50721, 12, m}});
    err.clear();
    const bool ok = read_dng_memory(dng.data(), dng.size(), raw, err) && develop_scene(raw, Meter::Center, scene, err);
    CHECK(!ok && !err.empty());
    CHECK(!raw.tags.count(50721));
}

// Small DNG 40 × 38 with ActiveArea from (column 4, row 2), 32 × 32; the subsequent frame is the whole buffer. Stacked,
// the image must equal the first frame; a buffer that does not cover the ActiveArea is rejected
// (Audit 2026-11-26).
TEST(stack_reads_frames_at_active_area) {
    const int bw = 40, bh = 38, top = 2, left = 4, w = 32, h = 32;
    auto dng = tiny_dng(bw, bh, {{50829, 4, {top, left, top + h, left + w}}});
    std::vector<uint16_t> buf(size_t(bw) * bh);
    for (int y = 0; y < bh; ++y)
        for (int x = 0; x < bw; ++x) buf[size_t(y) * bw + x] = uint16_t(1000 + 997 * y + 131 * x);
    std::memcpy(dng.data() + dng.size() - buf.size() * 2, buf.data(), buf.size() * 2);
    const std::string ref_path = "/data/local/tmp/nlg_test_stack_offset_ref.dng";
    {
        std::ofstream f(ref_path, std::ios::binary);
        f.write(reinterpret_cast<const char*>(dng.data()), std::streamsize(dng.size()));
    }
    RawImage ref;
    std::string err;
    CHECK_MSG(read_dng(ref_path, ref, err), err);
    CHECK(ref.width == w && ref.height == h && ref.active_x == left && ref.active_y == top);
    const float black[4] = {0, 0, 0, 0};
    LongStack st;
    CHECK_MSG(st.begin(ref_path, false, false, err), err);
    CHECK_MSG(st.add(buf.data(), bw, bh, bw, black, 65535.0f, err), err);
    // Buffer narrower than left + width of the ActiveArea is rejected
    std::string small_err;
    CHECK(!st.add(buf.data(), left + w - 1, bh, bw, black, 65535.0f, small_err) && !small_err.empty());
    StackInfo info;
    const std::string out_path = "/data/local/tmp/nlg_test_stack_offset.dng";
    CHECK_MSG(st.finish(out_path, info, err), err);
    CHECK(info.frames == 2 && info.width == w && info.height == h);
    RawImage out;
    CHECK_MSG(read_dng(out_path, out, err), err);
    double worst = 0;
    for (size_t i = 0; i < out.cfa.size() && i < ref.cfa.size(); ++i)
        worst = std::max(worst, std::fabs(double(out.cfa[i]) - ref.cfa[i]));
    std::printf("    ActiveArea (%d, %d): largest deviation %.2e\n", left, top, worst);
    CHECK(out.cfa.size() == ref.cfa.size() && worst < 1e-4);
}

TEST(ljpeg_rejects_impossible_huffman_tables) {
    std::vector<uint16_t> out;
    int rows = 0, spr = 0;
    std::string err;
    // DHT with 255 codes of length 1 (at most 2 possible): formerly writing far behind the table on the stack
    std::vector<uint8_t> j = {0xFF, 0xD8, 0xFF, 0xC4, 0x01, 0x12, 0x00, 255};
    j.insert(j.end(), 15, 0);
    j.insert(j.end(), 255, 0);
    CHECK(!decode_ljpeg(j.data(), j.size(), out, rows, spr, err) && !err.empty());
    // SOS selects table 5 (there are 0 … 3): formerly access behind the array
    std::vector<uint8_t> k = {0xFF, 0xD8, 0xFF, 0xC3, 0x00, 0x0B, 16, 0, 2, 0, 2, 1, 1, 0x11, 0,
                              0xFF, 0xDA, 0x00, 0x08, 1, 1, 0x50, 1, 0, 0};
    err.clear();
    CHECK(!decode_ljpeg(k.data(), k.size(), out, rows, spr, err) && !err.empty());
}

// Small LJ92 stream (one component, predictor 1): a Huffman table with two codes of length 2
// (00 → category sym0, 01 → sym1), optionally with restart interval (DRI) and RST markers in scan.
static std::vector<uint8_t> tiny_lj92(int precision, int rows, int cols, uint8_t sym0, uint8_t sym1, int restart,
                                      const std::vector<uint8_t>& scan) {
    std::vector<uint8_t> j = {0xFF, 0xD8, 0xFF, 0xC4, 0x00, 0x15, 0x00, 0, 2};
    j.insert(j.end(), 14, 0);
    j.insert(j.end(), {sym0, sym1});
    j.insert(j.end(), {0xFF, 0xC3, 0x00, 0x0B, uint8_t(precision), uint8_t(rows >> 8), uint8_t(rows), uint8_t(cols >> 8),
                       uint8_t(cols), 1, 1, 0x11, 0});
    if (restart) j.insert(j.end(), {0xFF, 0xDD, 0x00, 0x04, uint8_t(restart >> 8), uint8_t(restart)});
    j.insert(j.end(), {0xFF, 0xDA, 0x00, 0x08, 1, 1, 0x00, 1, 0, 0});
    j.insert(j.end(), scan.begin(), scan.end());
    j.insert(j.end(), {0xFF, 0xD9});
    return j;
}

// Restart in the middle of the row: the first value of the new interval is predicted from 2^(P−Pt−1), not from the
// left neighbor (T.81 H.1.2.1). Values 32769 … 32772, restart after every two values.
TEST(ljpeg_restart_inside_row_uses_initial_prediction) {
    // Differences 1, 1 | 3, 1: category 1 = 00, category 2 = 01; 0010 01(11) RST0 0111 001(1), parentheses = fill bits
    const auto j = tiny_lj92(16, 1, 4, 1, 2, 2, {0x27, 0xFF, 0xD0, 0x73});
    std::vector<uint16_t> out;
    int rows = 0, spr = 0;
    std::string err;
    CHECK_MSG(decode_ljpeg(j.data(), j.size(), out, rows, spr, err), err);
    CHECK(rows == 1 && spr == 4 && out == std::vector<uint16_t>({32769, 32770, 32771, 32772}));
}

// WhiteLevel is missing: default 2^BitsPerSample − 1 (DNG specification), not 65535. 12-bit LJ92 4 × 4 (smallest
// permitted size), all values 4095.
TEST(read_dng_default_white_level_from_bits) {
    // first value: category 11 (01) and 2047 = eleven ones; then 15 differences 0 (00)
    const auto j = tiny_lj92(12, 4, 4, 0, 11, 0, {0x7F, 0xF8, 0x00, 0x00, 0x00, 0x1F});
    const auto dng = tiny_dng(4, 4, {{258, 3, {12}}, {259, 3, {7}}}, false, j);
    RawImage raw;
    std::string err;
    CHECK_MSG(read_dng_memory(dng.data(), dng.size(), raw, err), err);
    CHECK(raw.cfa.size() == 16);
    for (float v : raw.cfa) CHECK(std::fabs(v - 1.0f) < 1e-6f);
}

// GainMaps per Bayer position (start 0/1, spacing 2): the range is checked at the Bayer position of the 2×2 block.
// Formerly row 0 and column 0 did not get the maps with start 1.
TEST(gain_maps_cfa_cover_first_row_and_column) {
    auto be32 = [](std::vector<uint8_t>& b, uint32_t v) {
        for (int s = 24; s >= 0; s -= 8) b.push_back(uint8_t(v >> s));
    };
    auto be64 = [&](std::vector<uint8_t>& b, double d) {
        uint64_t v;
        std::memcpy(&v, &d, 8);
        be32(b, uint32_t(v >> 32));
        be32(b, uint32_t(v));
    };
    const int w = 6, h = 6;
    const float gain[2][2] = {{2.0f, 3.0f}, {5.0f, 7.0f}};
    std::vector<Opcode> ops;
    for (int py = 0; py < 2; ++py)
        for (int px = 0; px < 2; ++px) {
            Opcode op;
            op.id = 9;  // GainMap
            for (uint32_t v : {uint32_t(py), uint32_t(px), uint32_t(h), uint32_t(w), 0u, 1u, 2u, 2u, 2u, 2u})
                be32(op.params, v);
            for (double v : {1.0, 1.0, 0.0, 0.0}) be64(op.params, v);
            be32(op.params, 1);
            for (int k = 0; k < 4; ++k) {
                uint32_t bits;
                std::memcpy(&bits, &gain[py][px], 4);
                be32(op.params, bits);
            }
            ops.push_back(op);
        }
    const int pattern[2][2] = {{0, 1}, {1, 2}};
    std::vector<float> rgb(size_t(w) * h * 3, 1.0f);
    apply_gain_maps_cfa(rgb, w, h, pattern, ops);
    float worst = 0.0f;
    const float expect[3] = {2.0f, 4.0f, 7.0f};  // green: mean of the two green positions
    for (size_t i = 0; i < rgb.size(); ++i) worst = std::max(worst, std::fabs(rgb[i] - expect[i % 3]));
    CHECK(worst < 1e-5f);
}

TEST(jpeg_baseline_rejects_giant_frames) {
    // SOF with 65 535 × 65 535: formerly tens of GB allocated, the app ended with bad_alloc
    const std::vector<uint8_t> j = {0xFF, 0xD8, 0xFF, 0xC0, 0x00, 0x0B, 8, 0xFF, 0xFF, 0xFF, 0xFF, 1, 1, 0x11, 0,
                                    0xFF, 0xD9};
    std::vector<uint8_t> px;
    int w = 0, h = 0, c = 0;
    std::string err;
    CHECK(!decode_jpeg_baseline(j.data(), j.size(), px, w, h, c, err) && !err.empty());
}

TEST(read_dng_big_endian) {
    // Big endian (MM): tags and 16-bit raw values are read byte-swapped
    auto dng = tiny_dng(4, 4, {{50717, 3, {1000}}}, true);
    const size_t image = dng.size() - 32;  // tiny_dng puts the 4 · 4 · 2 bytes of image data at the end
    dng[image] = 0x01;                      // first raw value 500 (0x01F4)
    dng[image + 1] = 0xF4;
    RawImage raw;
    std::string err;
    CHECK_MSG(read_dng_memory(dng.data(), dng.size(), raw, err), err);
    CHECK(raw.width == 4 && raw.height == 4);
    CHECK(!raw.cfa.empty() && raw.cfa[0] == 0.5f);
}

// Switch the entry of a tag from tiny_dng to a DOUBLE value (8 bytes, appended to the end of the file)
static void set_double_tag(std::vector<uint8_t>& f, int tag, double v) {
    const size_t e = entry_of(f, tag), at = f.size();
    uint64_t b;
    std::memcpy(&b, &v, 8);
    for (int i = 0; i < 8; ++i) f.push_back(uint8_t(b >> (8 * i)));
    f[e + 2] = 12;  // type DOUBLE
    f[e + 3] = 0;
    put_le32(f, e + 4, 1);
    put_le32(f, e + 8, uint32_t(at));
}

TEST(read_dng_rejects_wrapping_offsets) {
    // Offset 2^64 − 2048 (DOUBLE) with length 2048: off + cnt overflowed to 0, then memcpy far behind the file
    RawImage raw;
    std::string err;
    auto dng = tiny_dng(4, 4, {{279, 4, {2048}}});
    set_double_tag(dng, 273, 18446744073709549568.0);
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("corrupt") != std::string::npos);
    // the same for a tile (lambda block)
    dng = tiny_dng(4, 4, {{322, 3, {4}}, {323, 3, {4}}, {324, 4, {0}}, {325, 4, {2048}}});
    set_double_tag(dng, 324, 18446744073709549568.0);
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("corrupt") != std::string::npos);
    // Length 10^300: uint64_t(10^300) in the sum check was undefined
    dng = tiny_dng(4, 4, {});
    set_double_tag(dng, 279, 1e300);
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && !err.empty());
}

TEST(read_dng_rejects_overflowing_active_area) {
    RawImage raw;
    std::string err;
    // left = 2147483643, right = −2147483648 (SLONG): right − left overflowed to 5, index far behind img
    auto dng = tiny_dng(4, 4, {{50829, 9, {0, 2147483643, 4, -2147483648LL}}});
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("ActiveArea") != std::string::npos);
    // right = 4 · 10^9 (LONG): int(double) outside the int range was undefined
    dng = tiny_dng(4, 4, {{50829, 4, {0, 0, 4, 4000000000LL}}});
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("ActiveArea") != std::string::npos);
}

TEST(read_dng_rejects_jpeg_tiles_larger_than_tile) {
    // Tile 16 × 16, the JPEG in it reports 4096 × 4096: formerly rejected only after decoding (and allocating)
    RawImage raw;
    std::string err;
    auto with_jpeg = [](int comp, int bits, std::vector<uint8_t> jpeg) {
        auto dng = tiny_dng(16, 16, {{258, 3, {bits}}, {259, 3, {comp}}, {322, 3, {16}}, {323, 3, {16}}, {324, 4, {0}},
                                     {325, 4, {int64_t(jpeg.size())}}});
        put_le32(dng, entry_of(dng, 324) + 8, uint32_t(dng.size()));
        dng.insert(dng.end(), jpeg.begin(), jpeg.end());
        return dng;
    };
    // Baseline (Compression 34892): SOF0 with 4096 × 4096, one component
    auto dng = with_jpeg(34892, 8, {0xFF, 0xD8, 0xFF, 0xC0, 0x00, 0x0B, 8, 0x10, 0x00, 0x10, 0x00, 1, 1, 0x11, 0,
                                    0xFF, 0xD9});
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("larger than the tile") != std::string::npos);
    // Lossless (Compression 7): SOF3 with 4096 × 4096, one component
    dng = with_jpeg(7, 16, {0xFF, 0xD8, 0xFF, 0xC3, 0x00, 0x0B, 16, 0x10, 0x00, 0x10, 0x00, 1, 1, 0x11, 0,
                            0xFF, 0xD9});
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("larger than the tile") != std::string::npos);
    // Without an expected size (other callers) the frame stays allowed (without scan a gray 32 × 32)
    const std::vector<uint8_t> j = {0xFF, 0xD8, 0xFF, 0xC0, 0x00, 0x0B, 8, 0x00, 0x20, 0x00, 0x20, 1, 1, 0x11, 0,
                                    0xFF, 0xD9};
    std::vector<uint8_t> px;
    int w = 0, h = 0, c = 0;
    CHECK_MSG(decode_jpeg_baseline(j.data(), j.size(), px, w, h, c, err) && w == 32 && h == 32, err);
    // rejected with expected size 16 × 16 (MCU 8 × 8)
    err.clear();
    CHECK(!decode_jpeg_baseline(j.data(), j.size(), px, w, h, c, err, 16, 16) &&
          err.find("larger than the tile") != std::string::npos);
}

// Switch the entry of a tag from tiny_dng to an array of LONG values (appended to the end of the file)
static void set_long_array(std::vector<uint8_t>& f, int tag, const std::vector<uint32_t>& vals) {
    const size_t e = entry_of(f, tag), at = f.size();
    f.resize(at + 4 * vals.size());
    for (size_t i = 0; i < vals.size(); ++i) put_le32(f, at + 4 * i, vals[i]);
    f[e + 2] = 4;  // type LONG
    f[e + 3] = 0;
    put_le32(f, e + 4, uint32_t(vals.size()));
    put_le32(f, e + 8, uint32_t(at));
}

TEST(read_dng_rejects_repeated_strip_offsets) {
    // 1024 × 1024 (2 MB of image data) from 64 strips that all point to the same 32 KB: formerly loaded as a whole
    // image; a small file could declare the largest permitted image this way (audit 2026-12-01)
    RawImage raw;
    std::string err;
    auto dng = tiny_dng(1024, 1024, {{278, 4, {16}}});
    const size_t strip = dng.size();
    dng.resize(strip + 16 * 1024 * 2, 0);
    set_long_array(dng, 273, std::vector<uint32_t>(64, uint32_t(strip)));
    set_long_array(dng, 279, std::vector<uint32_t>(64, 16 * 1024 * 2));
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("incomplete") != std::string::npos);
    // the same with 16 tiles of 256 × 256 on the same 128 KB
    dng = tiny_dng(1024, 1024, {{322, 3, {256}}, {323, 3, {256}}, {324, 4, {0}}, {325, 4, {0}}});
    const size_t tile = dng.size();
    dng.resize(tile + 256 * 256 * 2, 0);
    set_long_array(dng, 324, std::vector<uint32_t>(16, uint32_t(tile)));
    set_long_array(dng, 325, std::vector<uint32_t>(16, 256 * 256 * 2));
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("incomplete") != std::string::npos);
    // Lossless JPEG: 1024 strips of one row on the same valid 256-byte stream (all differences 0, 2 bits each)
    const auto j = tiny_lj92(16, 1, 1024, 0, 1, 0, std::vector<uint8_t>(256, 0));
    std::vector<uint16_t> out;
    int rows = 0, spr = 0;
    CHECK_MSG(decode_ljpeg(j.data(), j.size(), out, rows, spr, err), err);  // the stream itself is valid
    dng = tiny_dng(1024, 1024, {{259, 3, {7}}, {278, 3, {1}}}, false, j);
    const size_t stream = dng.size() - j.size();
    set_long_array(dng, 273, std::vector<uint32_t>(1024, uint32_t(stream)));
    set_long_array(dng, 279, std::vector<uint32_t>(1024, uint32_t(j.size())));
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("incomplete") != std::string::npos);
}

TEST(ljpeg_rejects_truncated_stream) {
    // The 12-bit 4 × 4 stream of read_dng_default_white_level_from_bits cut after 16 of 43 bits: formerly the
    // zeros appended at the end were decoded as data and the block "succeeded"
    const auto j = tiny_lj92(12, 4, 4, 0, 11, 0, {0x7F, 0xF8});
    std::vector<uint16_t> out;
    int rows = 0, spr = 0;
    std::string err;
    CHECK(!decode_ljpeg(j.data(), j.size(), out, rows, spr, err) && err.find("truncated") != std::string::npos);
    const auto dng = tiny_dng(4, 4, {{258, 3, {12}}, {259, 3, {7}}}, false, j);
    RawImage raw;
    err.clear();
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("truncated") != std::string::npos);
    // the complete stream still decodes
    const auto full = tiny_lj92(12, 4, 4, 0, 11, 0, {0x7F, 0xF8, 0x00, 0x00, 0x00, 0x1F});
    err.clear();
    CHECK_MSG(decode_ljpeg(full.data(), full.size(), out, rows, spr, err), err);
}

// Baseline JPEG with only DC coefficients: quantization 1, DC table 00 → category 4, 01 → category 5, AC table
// 0 → EOB. A block with DC coefficient 8k gives 128 + k in all 64 pixels (ISLOW IDCT). Block codes: difference 8 =
// 00 1000 0, difference 24 = 01 11000 0. Components: (id, sampling 0x11, table 0).
static std::vector<uint8_t> tiny_dc_jpeg(int w, int h, int components, int restart, bool adobe_no_transform) {
    std::vector<uint8_t> j = {0xFF, 0xD8, 0xFF, 0xDB, 0x00, 0x43, 0x00};
    j.insert(j.end(), 64, 1);
    j.insert(j.end(), {0xFF, 0xC4, 0x00, 0x15, 0x00, 0, 2});
    j.insert(j.end(), 14, 0);
    j.insert(j.end(), {4, 5, 0xFF, 0xC4, 0x00, 0x14, 0x10, 1});
    j.insert(j.end(), 15, 0);
    j.push_back(0x00);
    if (adobe_no_transform)
        j.insert(j.end(), {0xFF, 0xEE, 0x00, 0x0E, 'A', 'd', 'o', 'b', 'e', 0x00, 0x64, 0, 0, 0, 0, 0});
    if (restart) j.insert(j.end(), {0xFF, 0xDD, 0x00, 0x04, uint8_t(restart >> 8), uint8_t(restart)});
    j.insert(j.end(), {0xFF, 0xC0, 0x00, uint8_t(8 + 3 * components), 8, uint8_t(h >> 8), uint8_t(h), uint8_t(w >> 8),
                       uint8_t(w), uint8_t(components)});
    for (int c = 1; c <= components; ++c) j.insert(j.end(), {uint8_t(c), 0x11, 0});
    return j;
}

static void add_scan(std::vector<uint8_t>& j, int component, const std::vector<uint8_t>& data) {
    j.insert(j.end(), {0xFF, 0xDA, 0x00, 0x08, 1, uint8_t(component), 0x00, 0, 63, 0});
    j.insert(j.end(), data.begin(), data.end());
}

TEST(jpeg_baseline_restart_markers_reset_dc) {
    // 32 × 8, four blocks, restart after two: differences 8, 8 | RST0 | 24, 8. The DC prediction starts again at 0
    // after the marker: 129, 130 | 131, 132 (without the reset the third block would be 133)
    auto j = tiny_dc_jpeg(32, 8, 1, 2, false);
    // 0010000 0010000 (11) RST0 01110000 0010000 (1), parentheses = fill bits
    add_scan(j, 1, {0x20, 0x43, 0xFF, 0xD0, 0x70, 0x21});
    j.insert(j.end(), {0xFF, 0xD9});
    std::vector<uint8_t> px;
    int w = 0, h = 0, c = 0;
    std::string err;
    CHECK_MSG(decode_jpeg_baseline(j.data(), j.size(), px, w, h, c, err), err);
    CHECK(w == 32 && h == 8 && c == 1 && px.size() == 32 * 8);
    bool same = px.size() == 32 * 8;
    for (int y = 0; y < 8 && same; ++y)
        for (int x = 0; x < 32; ++x) same = same && px[size_t(y) * 32 + x] == 129 + x / 8;
    CHECK(same);
}

TEST(jpeg_baseline_non_interleaved_scans) {
    // 16 × 8, three components with two blocks each, one scan per component in the order 3, 1, 2 (Adobe transform
    // 0: no YCbCr conversion). Differences: component 1: 8, 8 → 129, 130; component 2: 24, 8 → 131, 132;
    // component 3: 8, 24 → 129, 132. Each scan starts its DC prediction at 0.
    auto j = tiny_dc_jpeg(16, 8, 3, 0, true);
    add_scan(j, 3, {0x20, 0xE1});  // 0010000 01110000 (1)
    add_scan(j, 1, {0x20, 0x43});  // 0010000 0010000 (11)
    add_scan(j, 2, {0x70, 0x21});  // 01110000 0010000 (1)
    j.insert(j.end(), {0xFF, 0xD9});
    std::vector<uint8_t> px;
    int w = 0, h = 0, c = 0;
    std::string err;
    CHECK_MSG(decode_jpeg_baseline(j.data(), j.size(), px, w, h, c, err), err);
    CHECK(w == 16 && h == 8 && c == 3 && px.size() == 16 * 8 * 3);
    const int expect[2][3] = {{129, 131, 129}, {130, 132, 132}};
    bool same = px.size() == 16 * 8 * 3;
    for (int y = 0; y < 8 && same; ++y)
        for (int x = 0; x < 16; ++x)
            for (int k = 0; k < 3; ++k) same = same && px[(size_t(y) * 16 + x) * 3 + k] == expect[x / 8][k];
    CHECK(same);
}

// apply_gain_maps_cfa (list 2): R fixed ×2, green position horizontal 1 → 3; the mean with the second
// green position yields G
TEST(opcodes_gain_maps_cfa_per_bayer_position) {
    const int w = 4, h = 4;
    const int pattern[2][2] = {{0, 1}, {1, 2}};  // RGGB
    auto map = [&](uint32_t left, uint32_t nh, double sh, std::vector<float> gains) {
        std::vector<uint8_t> p;
        for (uint32_t v : {0u, left, uint32_t(h), uint32_t(w), 0u, 1u, 2u, 2u, 1u, nh}) put_be32(p, v);
        for (double v : {0.0, sh, 0.0, 0.0}) put_be64(p, v);
        put_be32(p, 1);
        for (float g : gains) {
            uint32_t b;
            std::memcpy(&b, &g, 4);
            put_be32(p, b);
        }
        return opcode(9, p);
    };
    std::vector<float> rgb(size_t(w) * h * 3, 1.0f);
    // R (0, 0): fixed 2; G (0, 1): horizontal 1 → 3 across the image, so 1 + x / 2; G (1, 0) and B without a map
    apply_gain_maps_cfa(rgb, w, h, pattern, {map(0, 1, 0.0, {2.0f}), map(1, 2, 1.0, {1.0f, 3.0f})});
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) {
            const float* v = &rgb[(size_t(y) * w + x) * 3];
            CHECK(v[0] == 2.0f);
            CHECK(std::fabs(v[1] - (1.0f + x / 4.0f)) < 1e-6f);  // mean of 1 + x / 2 and 1
            CHECK(v[2] == 1.0f);
        }
}

// odd image dimensions run through (quad index read behind the buffer); images under 32 × 32 reject merge,
// bracket and LongStack
TEST(merge_odd_size_and_too_small) {
    auto write = [](const std::string& path, int w, int h) {
        auto dng = tiny_dng(w, h, {});
        const size_t px = dng.size() - size_t(w) * h * 2;
        for (size_t i = 0; i < size_t(w) * h; ++i) {
            const uint16_t v = uint16_t(1000 + (i * 37) % 20000);
            dng[px + 2 * i] = uint8_t(v);
            dng[px + 2 * i + 1] = uint8_t(v >> 8);
        }
        std::ofstream(path, std::ios::binary).write(reinterpret_cast<const char*>(dng.data()), std::streamsize(dng.size()));
    };
    const std::string odd = "/data/local/tmp/nlg_merge_odd.dng", small = "/data/local/tmp/nlg_merge_small.dng";
    write(odd, 97, 95);
    write(small, 30, 30);
    std::string err;
    MergeInfo mi;
    CHECK_MSG(merge_dngs({odd, odd}, 0, "/data/local/tmp/nlg_merge_odd_out.dng", mi, err), err);
    BracketInfo bi;
    CHECK_MSG(merge_bracket_dngs({odd, odd}, {1.0, 0.5}, 0, "/data/local/tmp/nlg_merge_odd_out.dng", true, bi, err), err);
    err.clear();
    CHECK(!merge_dngs({small, small}, 0, "/data/local/tmp/nlg_merge_odd_out.dng", mi, err) && !err.empty());
    err.clear();
    CHECK(!merge_bracket_dngs({small, small}, {1.0, 0.5}, 0, "/data/local/tmp/nlg_merge_odd_out.dng", false, bi, err) &&
          !err.empty());
    err.clear();
    LongStack st;
    CHECK(!st.begin(small, false, true, err) && !err.empty());
}

// RAW-01 (docs/49): the last tile row and column reach to the image border. 4 frames of a noisy flat field of
// 72 × 72 pixels (not a multiple of 16): the noise of the last 8 rows and columns must fall like in the interior.
TEST(merge_reaches_the_image_border) {
    const int w = 72, h = 72, n = 4;
    uint64_t state = 12345;
    auto gauss = [&]() {  // Box-Muller from a 64-bit LCG
        auto uni = [&]() {
            state = state * 6364136223846793005ull + 1442695040888963407ull;
            return (double((state >> 11) & ((1ull << 53) - 1)) + 0.5) / double(1ull << 53);
        };
        const double u = uni(), v = uni();
        return std::sqrt(-2.0 * std::log(u)) * std::cos(2.0 * 3.14159265358979323846 * v);
    };
    std::vector<std::string> paths;
    for (int k = 0; k < n; ++k) {
        std::vector<uint8_t> image(size_t(w) * h * 2);
        for (size_t i = 0; i < size_t(w) * h; ++i) {
            const auto v = uint16_t(std::lround(20000.0 + 500.0 * gauss()));
            image[2 * i] = uint8_t(v);
            image[2 * i + 1] = uint8_t(v >> 8);
        }
        const auto dng = tiny_dng(w, h, {}, false, image);
        paths.push_back("/data/local/tmp/nlg_merge_border_" + std::to_string(k) + ".dng");
        std::ofstream(paths.back(), std::ios::binary).write(reinterpret_cast<const char*>(dng.data()),
                                                            std::streamsize(dng.size()));
    }
    // Variance of the region [y0, y1) × [x0, x1)
    auto variance = [&](const RawImage& r, int y0, int y1, int x0, int x1) {
        double s = 0, s2 = 0, c = 0;
        for (int y = y0; y < y1; ++y)
            for (int x = x0; x < x1; ++x) {
                const double v = r.cfa[size_t(y) * w + x];
                s += v, s2 += v * v, c += 1;
            }
        return s2 / c - (s / c) * (s / c);
    };
    auto check = [&](const std::string& out, const char* what) {
        RawImage r, single;
        std::string err;
        CHECK_MSG(read_dng(out, r, err), err);
        CHECK_MSG(read_dng(paths[0], single, err), err);
        const double inner = variance(r, 16, 56, 16, 56), one = variance(single, 16, 56, 16, 56);
        const double bottom = variance(r, h - 8, h, 0, w), right = variance(r, 0, h, w - 8, w);
        std::printf("    %s: variance single %.3g, interior %.3g, last 8 rows %.3g, last 8 columns %.3g\n", what, one,
                    inner, bottom, right);
        CHECK_MSG(inner < 0.4 * one, what);
        CHECK_MSG(bottom < 1.5 * inner && right < 1.5 * inner, what);
    };
    std::string err;
    MergeInfo mi;
    const std::string out = "/data/local/tmp/nlg_merge_border_out.dng";
    CHECK_MSG(merge_dngs(paths, 0, out, mi, err), err);
    check(out, "burst");
    BracketInfo bi;
    CHECK_MSG(merge_bracket_dngs(paths, {1.0, 1.0, 1.0, 1.0}, 0, out, false, bi, err), err);
    check(out, "bracket");
}

// RAW-03 (docs/49): two frames with a small clipped disc, the second shifted by 3 raw pixels: one quad (2 pixels) plus
// a 1-pixel residual that the quad alignment cannot remove. Every pixel clipped in the reference must stay clipped.
TEST(merge_keeps_clipped_reference) {
    const int w = 64, h = 64;
    uint64_t state = 777;
    auto gauss = [&]() {  // Box-Muller from a 64-bit LCG
        auto uni = [&]() {
            state = state * 6364136223846793005ull + 1442695040888963407ull;
            return (double((state >> 11) & ((1ull << 53) - 1)) + 0.5) / double(1ull << 53);
        };
        const double u = uni(), v = uni();
        return std::sqrt(-2.0 * std::log(u)) * std::cos(2.0 * 3.14159265358979323846 * v);
    };
    auto frame = [&](double cx) {  // background 0.2 with noise, disc of radius 3 at (cx, 30) clipped
        std::vector<float> f(size_t(w) * h);
        for (int y = 0; y < h; ++y)
            for (int x = 0; x < w; ++x)
                f[size_t(y) * w + x] = (x - cx) * (x - cx) + (y - 30.0) * (y - 30.0) <= 9.0
                                           ? 1.0f
                                           : float(std::clamp(0.2 + 0.01 * gauss(), 0.0, 1.0));
        return f;
    };
    const std::vector<float> ref = frame(30.0), alt = frame(33.0);
    std::vector<std::string> paths;
    for (const auto* f : {&ref, &alt}) {
        std::vector<uint8_t> image(size_t(w) * h * 2);
        for (size_t i = 0; i < f->size(); ++i) {
            const auto v = uint16_t(std::lround((*f)[i] * 65535.0));
            image[2 * i] = uint8_t(v);
            image[2 * i + 1] = uint8_t(v >> 8);
        }
        const auto dng = tiny_dng(w, h, {}, false, image);
        paths.push_back("/data/local/tmp/nlg_merge_clip_" + std::to_string(paths.size()) + ".dng");
        std::ofstream(paths.back(), std::ios::binary).write(reinterpret_cast<const char*>(dng.data()),
                                                            std::streamsize(dng.size()));
    }
    std::string err;
    MergeInfo mi;
    const std::string out = "/data/local/tmp/nlg_merge_clip_out.dng";
    CHECK_MSG(merge_dngs(paths, 0, out, mi, err), err);
    RawImage r;
    CHECK_MSG(read_dng(out, r, err), err);
    float lowest = 1.0f;
    for (size_t i = 0; i < ref.size(); ++i)
        if (ref[i] >= kClip) lowest = std::min(lowest, r.cfa[i]);
    std::printf("    weight %.2f, lowest merged value where the reference is clipped: %.4f\n", mi.mean_weight, lowest);
    CHECK_MSG(lowest >= kClip, std::to_string(lowest));
}

TEST(opcodes_reject_overflowing_gain_map) {
    // GainMap with 2^22 × 2^22 sample points and 2^20 planes: the product overflowed to 0 in size_t, gains stayed empty
    // and value() read from the empty vector
    const int w = 8, h = 8;
    std::vector<uint8_t> p;
    for (uint32_t v : {0u, 0u, uint32_t(h), uint32_t(w), 0u, 1u, 1u, 1u, 1u << 22, 1u << 22}) put_be32(p, v);
    for (double v : {1.0, 1.0, 0.0, 0.0}) put_be64(p, v);
    put_be32(p, 1u << 20);
    std::vector<float> rgb(size_t(w) * h * 3, 0.5f);
    apply_list3(rgb, w, h, {opcode(9, p)});
    CHECK(std::all_of(rgb.begin(), rgb.end(), [](float v) { return v == 0.5f; }));
}

static void compare_raw_case(const std::string& name) {
    const std::string dir = std::string(kRawDir) + "/" + name;
    if (!std::ifstream(dir + "/info.json")) {
        ::nlg::test::skip(dir + " is missing");
        return;
    }
    nlg::json::Value info;
    std::string err;
    CHECK_MSG(nlg::test::read_json(dir + "/info.json", info, err), err);
    RawImage raw;
    CHECK_MSG(read_dng(dir + "/input.dng", raw, err), err);
    const std::string meter_name = info["meter"].str();
    const Meter meter = meter_name == "spot" ? Meter::Spot : meter_name == "average" ? Meter::Average : Meter::Center;
    Scene scene;
    const auto t0 = std::chrono::steady_clock::now();
    CHECK_MSG(develop_scene(raw, meter, scene, err), err);
    const double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    CHECK(scene.width == int(info["width"].num()) && scene.height == int(info["height"].num()));
    CHECK(scene.orientation == int(info["orientation"].num()));
    CHECK_MSG(std::fabs(scene.cct - info["cct"].num()) < 0.01, name + ": CCT");
    CHECK_MSG(std::fabs(scene.meter_scale / info["meterScale"].num() - 1.0) < 1e-4, name + ": meter scale");
    CHECK_MSG(std::fabs(scene.clipped_share - info["clippedShare"].num()) < 1e-6, name + ": clipped share");
    std::ifstream f(dir + "/xyz.bin", std::ios::binary);
    std::vector<float> ref(scene.xyz.size());
    f.read(reinterpret_cast<char*>(ref.data()), std::streamsize(ref.size() * sizeof(float)));
    CHECK(f.gcount() == std::streamsize(ref.size() * sizeof(float)));
    double worst = 0.0;
    for (size_t i = 0; i < ref.size(); ++i)
        worst = std::max(worst, double(std::fabs(scene.xyz[i] - ref[i])) / std::max(1.0, double(std::fabs(ref[i]))));
    std::printf("    %s: %d×%d, %.0f K, max. deviation %.2e, %.0f ms\n", name.c_str(), scene.width, scene.height,
                scene.cct, worst, ms);
    CHECK_MSG(worst < 1e-4, name + ": XYZ");
}

TEST(raw_stage_matches_lab) {
    compare_raw_case("rggb_d65");
    compare_raw_case("bggr_tungsten_crop");
    compare_raw_case("grbg_daylight_spot");
    compare_raw_case("opcodes_d65");  // defective pixels, lens shading, distortion with lateral CA
    compare_raw_case("noisy_iso3200");  // denoising with NoiseProfile
    compare_raw_case("night_dark");     // night capture: night weight 1, stronger thresholds (rule 5c)
    compare_raw_case("noisy_large");    // 1362×918, q = 2: parity of the medians on the sample
    compare_raw_case("night_dusk");     // dusk: night weight ≈ 0.55, transition of the thresholds
    compare_raw_case("night_hot");      // night capture with hot single pixels (rule 2a)
    compare_raw_case("ljpeg_tiles");    // lossless JPEG in tiles, two components
    compare_raw_case("ljpeg_strip");    // lossless JPEG as strips, predictor 6, restart markers
    compare_raw_case("lossy_420");      // lossy JPEG (34892), LinearRaw, 4:2:0, LinearizationTable
    compare_raw_case("lossy_444_crop"); // lossy, 4:4:4, tiles cut off at the edge, crop
    compare_raw_case("burst_5");        // series merged in the lab (DNG with 16 bit)
    compare_raw_case("emulator");  // real capture of the emulator camera
}

// Compressed and uncompressed yield the same raw image (lossless JPEG, tiles, strips, restart markers)
TEST(compressed_dng_equals_plain) {
    for (const char* name : {"ljpeg_tiles", "ljpeg_strip"}) {
        const std::string dir = std::string("/data/local/tmp/nlg_data/raw_ref/") + name;
        if (!std::ifstream(dir + "/plain.dng")) {
            ::nlg::test::skip(std::string(name) + " is missing");
            continue;
        }
        RawImage a, b;
        std::string err;
        CHECK_MSG(read_dng(dir + "/input.dng", a, err), err);
        CHECK_MSG(read_dng(dir + "/plain.dng", b, err), err);
        CHECK(a.width == b.width && a.height == b.height && a.cfa == b.cfa);
    }
}

// Scene light in the viewfinder (docs/12 §9): color temperature from neutral color and color matrices like the raw stage
TEST(scene_cct_matches_raw_stage) {
    for (const char* name : {"rggb_d65", "bggr_tungsten_crop", "grbg_daylight_spot"}) {
        const std::string dir = std::string(kRawDir) + "/" + name;
        if (!std::ifstream(dir + "/info.json")) continue;
        nlg::json::Value info;
        std::string err;
        CHECK_MSG(nlg::test::read_json(dir + "/info.json", info, err), err);
        RawImage raw;
        CHECK_MSG(read_dng(dir + "/input.dng", raw, err), err);
        auto m = [&](int code) -> const double* {
            auto it = raw.tags.find(code);
            return it != raw.tags.end() && it->second.size() >= 9 ? it->second.data() : nullptr;
        };
        auto t1 = raw.tags.count(50778) ? int(raw.tags.at(50778)[0]) : 17;
        auto t2 = raw.tags.count(50779) ? int(raw.tags.at(50779)[0]) : 21;
        const double* n = raw.tags.at(50728).data();
        double cct = 0.0;
        CHECK(nlg_scene_cct(m(50721), m(50722), m(50723), m(50724), t1, t2, n, &cct) == NLG_OK);
        std::printf("    %s: %.0f K (raw stage %.0f K)\n", name, cct, info["cct"].num());
        CHECK_MSG(std::fabs(cct - info["cct"].num()) < 0.01, std::string(name) + ": CCT");
    }
    double cct = 0.0;
    const double n[3] = {0.5, 1.0, 0.7};
    CHECK(nlg_scene_cct(nullptr, nullptr, nullptr, nullptr, 21, 21, n, &cct) != NLG_OK);
}

// Burst merge (docs/04 §3): engine against the DNG of the same series merged in the lab
// HDR merge (docs/16 M2 and M3) against the lab (hdr.bracket_merge_dngs): at most one rounding step
// Rounding step of merged DNGs (16 bit, black 4096 like lab raw.MERGED_BLACK, white 65535): factor from normalized
// values to LSB
constexpr double kMergedLsb = 65535.0 - 4096.0;

TEST(bracket_merge_matches_lab) {
    for (const char* name : {"bracket_3", "bracket_short"}) {
        const std::string dir = std::string(kRawDir) + "/" + name;
        if (!std::ifstream(dir + "/info.json")) {
            ::nlg::test::skip(std::string(name) + " is missing");
            continue;
        }
        nlg::json::Value info;
        std::string err;
        CHECK_MSG(nlg::test::read_json(dir + "/info.json", info, err), err);
        std::vector<std::string> paths;
        std::vector<double> exposures;
        for (const auto& f : info["frames"].array) paths.push_back(dir + "/" + f.str());
        for (const auto& e : info["exposures"].array) exposures.push_back(e.num());
        const std::string out = "/data/local/tmp/nlg_bracket_test.dng";
        BracketInfo bi;
        const auto t0 = std::chrono::steady_clock::now();
        CHECK_MSG(merge_bracket_dngs(paths, exposures, 0, out, info["blendRef"].flag(), bi, err), err);
        const double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
        RawImage a, b;
        CHECK_MSG(read_dng(out, a, err), err);
        CHECK_MSG(read_dng(dir + "/input.dng", b, err), err);
        CHECK(a.width == b.width && a.height == b.height && a.cfa.size() == b.cfa.size());
        double worst = 0;
        size_t off = 0;
        for (size_t i = 0; i < a.cfa.size() && i < b.cfa.size(); ++i) {
            const double d = std::fabs(double(a.cfa[i]) - b.cfa[i]) * kMergedLsb;
            worst = std::max(worst, d);
            if (d > 0.5) ++off;
        }
        std::printf("    %s: %d frames, N_eff %.2f (lab %.2f), scale %.3f (lab %.3f), ghosts min. %.3f, %.0f ms; "
                    "deviation max. %.1f LSB, %zu pixels ≠\n", name, bi.frames, bi.n_eff, info["nEff"].num(), bi.scale,
                    info["scale"].num(), bi.min_ghost, ms, worst, off);
        CHECK_MSG(worst <= 1.01 && off * 1000 <= a.cfa.size(), "HDR merge against lab");  // limit as for the series
        CHECK_MSG(std::fabs(bi.n_eff - info["nEff"].num()) < 1e-3, "N_eff");
        CHECK_MSG(std::fabs(bi.scale - info["scale"].num()) < 1e-6, "Skala");
        CHECK_MSG(a.tags.count(50730) && std::fabs(a.tags.at(50730)[0] - info["baselineEv"].num()) < 1e-5, "BaselineExposure");
        // The raw stage develops the result like the lab
        Scene sc;
        CHECK_MSG(develop_scene(a, Meter::Center, sc, err), err);
        CHECK(sc.width == int(info["width"].num()) && sc.height == int(info["height"].num()));
    }
}

TEST(burst_merge_matches_lab) {
    // burst_edge: large camera shake, edge tiles read over the edge (clamping with the same Bayer phase)
    for (const char* name : {"burst_5", "burst_edge"}) {
        const std::string dir = std::string(kRawDir) + "/" + name;
        if (!std::ifstream(dir + "/info.json")) {
            ::nlg::test::skip(std::string(name) + " is missing");
            continue;
        }
        nlg::json::Value info;
        std::string err;
        CHECK_MSG(nlg::test::read_json(dir + "/info.json", info, err), err);
        std::vector<std::string> paths;
        for (int k = 0; k < int(info["frames"].num()); ++k)
            paths.push_back(dir + "/frame" + std::to_string(k) + ".dng");
        const std::string out = "/data/local/tmp/nlg_merged_test.dng";
        MergeInfo mi;
        const auto t0 = std::chrono::steady_clock::now();
        CHECK_MSG(merge_dngs(paths, 0, out, mi, err), err);
        const double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
        RawImage a, b;
        CHECK_MSG(read_dng(out, a, err), err);
        CHECK_MSG(read_dng(dir + "/input.dng", b, err), err);
        CHECK(a.width == b.width && a.height == b.height && a.cfa.size() == b.cfa.size());
        double worst = 0;
        size_t off = 0;
        for (size_t i = 0; i < a.cfa.size() && i < b.cfa.size(); ++i) {
            const double d = std::fabs(double(a.cfa[i]) - b.cfa[i]) * kMergedLsb;
            worst = std::max(worst, d);
            if (d > 0.5) ++off;
        }
        std::printf("    %s: %d frames, N_eff %.2f (lab %.2f), weight %.2f, %.0f ms; "
                    "deviation max. %.4f LSB, %zu pixels ≠\n",
                    name, mi.frames, mi.n_eff, info["nEff"].num(), mi.mean_weight, ms, worst, off);
        // at most one rounding step; the engine reads the mosaic as float, hence just over 1 LSB (measured 1.0016):
        // limit 1.01
        CHECK_MSG(worst <= 1.01 && off * 1000 <= a.cfa.size(), "Merge against lab");
        CHECK_MSG(std::fabs(mi.n_eff - info["nEff"].num()) < 1e-3, "N_eff");
        CHECK(a.opcodes2.size() == 1 && a.crop_w == b.crop_w && a.tags.count(51041));
        // Long series (more frames than fit in memory): every frame read twice, result bit-identical
        MergeInfo mstream;
        const std::string out2 = "/data/local/tmp/nlg_merged_stream_test.dng";
        CHECK_MSG(merge_dngs(paths, 0, out2, mstream, err, 2), err);
        RawImage c;
        CHECK_MSG(read_dng(out2, c, err), err);
        CHECK_MSG(c.cfa == a.cfa, "Merge frame by frame against merge in memory");
        CHECK(mstream.n_eff == mi.n_eff && mstream.mean_weight == mi.mean_weight && mstream.frames == mi.frames);
    }
}

// Path choice of merge_dngs by bytes instead of only by frames: 12 MP up to 6 frames in memory, 50 MP at most 3
// (Audit 2026-11-26).
TEST(merge_in_memory_by_bytes) {
    const size_t mp12 = size_t(4080) * 3072, mp50 = size_t(8160) * 6144;
    CHECK(merge_in_memory(6, mp12, kMergeInMemory));
    CHECK(!merge_in_memory(7, mp12, kMergeInMemory));
    CHECK(merge_in_memory(3, mp50, kMergeInMemory));
    CHECK(!merge_in_memory(4, mp50, kMergeInMemory));
    CHECK(!merge_in_memory(6, mp50, kMergeInMemory));
}

// Size guard of the bracket merge (docs/49 RAW-07): 3 frames at 12.5 MP fit, 50 MP brackets are refused
TEST(bracket_fits_by_bytes) {
    const size_t mp12 = size_t(4080) * 3072, mp50 = size_t(8160) * 6144;
    CHECK(bracket_fits(3, mp12));
    CHECK(bracket_fits(5, mp12));
    CHECK(!bracket_fits(2, mp50));
    CHECK(!bracket_fits(3, mp50));
}

// Timing of merge with full-size images (measurement only, no parity test): 5 copies of a 12 MP DNG as a
// series, 3 as an exposure bracket. Compare threads via NLG_THREADS.
TEST(merge_speed_12mp) {
    const std::string src = std::string(kRawDir) + "/large_12mp/input.dng";
    if (!std::ifstream(src)) SKIP("large_12mp is missing");
    std::vector<std::string> paths(5, src);
    std::string err;
    MergeInfo mi;
    auto t0 = std::chrono::steady_clock::now();
    CHECK_MSG(merge_dngs(paths, 0, "/data/local/tmp/nlg_speed_burst.dng", mi, err), err);
    const double burst = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    BracketInfo bi;
    auto status_mb = [](const char* key) {  // VmRSS / VmHWM in MB
        std::ifstream f("/proc/self/status");
        std::string line;
        while (std::getline(f, line))
            if (line.rfind(key, 0) == 0) return std::stod(line.substr(6)) / 1024.0;
        return 0.0;
    };
    std::ofstream("/proc/self/clear_refs") << "5";
    const double base = status_mb("VmRSS:");
    t0 = std::chrono::steady_clock::now();
    CHECK_MSG(merge_bracket_dngs({src, src, src}, {1.0, 0.25, 4.0}, 0, "/data/local/tmp/nlg_speed_bracket.dng", false, bi, err), err);
    const double bracket = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    // Peak of the bracket merge per raw pixel (docs/49 RAW-07)
    const double bpp = (status_mb("VmHWM:") - base) * 1024.0 * 1024.0 / (double(bi.width) * bi.height);
    std::printf("    %d × %d: Series 5 frames %.0f ms, exposure bracket 3 frames %.0f ms, peak %.1f bytes/pixel\n",
                mi.width, mi.height, burst, bracket, bpp);
    CHECK_MSG(bpp <= 38.0, "bracket merge memory per pixel");
    // Long series at night: 12 frames, read frame by frame
    t0 = std::chrono::steady_clock::now();
    CHECK_MSG(merge_dngs(std::vector<std::string>(12, src), 0, "/data/local/tmp/nlg_speed_burst.dng", mi, err), err);
    std::printf("    Series 12 frames (frame by frame) %.0f ms\n",
                std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count());
}

// NoiseProfile (51041) from foreign DNGs: unusable values yield no profile (callers then estimate from the image)
TEST(noise_model_rejects_broken_profiles) {
    const int rggb[2][2] = {{0, 1}, {1, 2}};
    auto model = [&](std::vector<double> v, const int (*pat)[2] = nullptr) {
        std::map<int, std::vector<double>> tags{{51041, std::move(v)}};
        return noise_model(tags, pat ? pat : rggb);
    };
    const double nan = std::nan("");
    // real profiles: S > 0, O ≥ 0 (also 0 or very small)
    CHECK(model({2e-5, 1e-8}).has_value());
    CHECK(model({2e-5, 0.0}).has_value());
    CHECK(model({1e-5, 1e-9, 2e-5, 0.0, 3e-5, 1e-9}).has_value());
    const auto four = model({1e-5, 1e-9, 2e-5, 2e-9, 2e-5, 2e-9, 3e-5, 3e-9});
    CHECK(four && four->s[1] == 2e-5 && four->o[1] == 2e-9);
    // broken profiles
    CHECK(!model({0.0, 0.0}));
    CHECK(!model({-1e-5, 1e-8}));
    CHECK(!model({1e-5, -1e-8}));
    CHECK(!model({nan, 1e-8}));
    CHECK(!model({1e-5, INFINITY}));
    CHECK(model({0.05, 1e-4}).has_value());  // very high ISO
    CHECK(!model({1.95e88, 4e-6}));            // fuzzed files of RAW-19: non-finite images
    CHECK(!model({1e-5, 6.9e38}));
    CHECK(!model({1e-5, 1e-9, 0.0, 0.0, 3e-5, 1e-9}));
    const int no_blue[2][2] = {{0, 1}, {1, 0}};  // pattern without blue: no division by zero
    CHECK(!model({1e-5, 1e-9, 2e-5, 2e-9, 2e-5, 2e-9, 3e-5, 3e-9}, no_blue));
}

// RAW-04: BlackLevelDeltaH/V are added to BlackLevel per column/row of the active area: raw 1000 + 10·y + 3·x with
// the matching deltas gives (1000 − 64) / (white − b) with b = 64 + 10·y + 3·x. A delta with the wrong count is
// ignored. Same values as test_dng_black_level_deltas in lab/tests/test_raw.py.
TEST(read_dng_applies_black_level_deltas) {
    std::vector<uint8_t> image(8 * 8 * 2);
    for (int y = 0; y < 8; ++y)
        for (int x = 0; x < 8; ++x) {
            const int v = 1000 + 10 * y + 3 * x;
            image[size_t(y * 8 + x) * 2] = uint8_t(v);
            image[size_t(y * 8 + x) * 2 + 1] = uint8_t(v >> 8);
        }
    std::vector<int64_t> dh, dv;
    for (int i = 0; i < 8; ++i) dh.push_back(3 * i), dv.push_back(10 * i);
    RawImage raw;
    std::string err;
    auto dng = tiny_dng(8, 8, {{50714, 3, {64}}, {50717, 3, {4095}}, {50715, 5, dh}, {50716, 5, dv}}, false, image);
    CHECK_MSG(read_dng_memory(dng.data(), dng.size(), raw, err), err);
    double worst = 0.0;
    for (int y = 0; y < 8; ++y)
        for (int x = 0; x < 8; ++x)
            worst = std::max(worst, std::fabs(raw.cfa[size_t(y * 8 + x)] - 936.0 / (4095 - 64 - 10 * y - 3 * x)));
    CHECK_MSG(worst < 1e-6, std::to_string(worst));
    dv.pop_back();  // 7 values for 8 rows: ignored
    dng = tiny_dng(8, 8, {{50714, 3, {64}}, {50717, 3, {4095}}, {50716, 5, dv}}, false, image);
    CHECK_MSG(read_dng_memory(dng.data(), dng.size(), raw, err), err);
    CHECK(std::fabs(raw.cfa[size_t(7 * 8)] - (1070.0 - 64.0) / (4095 - 64)) < 1e-6);
    // Deltas that lift black to white: corrupt
    dng = tiny_dng(8, 8, {{50714, 3, {64}}, {50717, 3, {4095}}, {50716, 5, {0, 0, 0, 0, 0, 0, 0, 5000}}}, false, image);
    CHECK(!read_dng_memory(dng.data(), dng.size(), raw, err) && err.find("corrupt") != std::string::npos);
}

// RAW-06 (docs/49): WarpRectilinear resamples with a 4 × 4 Catmull-Rom kernel. Stripes at half the limit frequency
// (period 4 px), warp with kr0 = 1 + s so that the source moves by 0.45 … 0.55 px in the measuring window: bilinear kept
// about 71 % of the contrast there, Catmull-Rom about 88 %. Also prints the time of the warp at 12 MP.
TEST(warp_keeps_fine_detail) {
    const int w = 300, h = 8;
    const double s = 0.5 / 100.5, kw = 3.14159265358979 / 2.0;
    std::vector<float> rgb(size_t(w) * h * 3);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x)
            for (int c = 0; c < 3; ++c) rgb[(size_t(y) * w + x) * 3 + c] = float(0.5 + 0.5 * std::cos(kw * x + 0.3));
    auto warp_op = [](double kr0) {
        std::vector<uint8_t> p;
        put_be32(p, 1);
        for (double v : {kr0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.5, 0.5}) put_be64(p, v);
        return opcode(1, p);
    };
    apply_list3(rgb, w, h, {warp_op(1.0 + s)});
    // Amplitude at the local frequency kw · (1 + s) in x 240 … 259 (offset 0.45 … 0.55 px, five periods), row 4
    double re = 0.0, im = 0.0, mean = 0.0;
    for (int x = 240; x < 260; ++x) mean += rgb[(size_t(4) * w + x) * 3 + 1] / 20.0;
    for (int x = 240; x < 260; ++x) {
        const double v = rgb[(size_t(4) * w + x) * 3 + 1] - mean, a = kw * (1.0 + s) * (x + 0.5 - 150.0) + kw * 149.5;
        re += v * std::cos(a);
        im += v * std::sin(a);
    }
    const double contrast = 2.0 * std::hypot(re, im) / 20.0 / 0.5;
    std::printf("    contrast after a shift of 0.5 px at half the limit frequency: %.3f\n", contrast);
    CHECK(contrast > 0.8 && contrast < 1.05);
    // Time at 12 MP (4000 × 3000), radial term like a real lens
    const int W = 4000, H = 3000;
    std::vector<float> big(size_t(W) * H * 3, 0.25f);
    const auto t0 = std::chrono::steady_clock::now();
    apply_list3(big, W, H, {warp_op(1.002)});
    std::printf("    warp 12 MP: %.1f ms\n",
                std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count());
}

// RAW-16 (docs/49): the reach of the global alignment grows for large sensors. Two frames of a long thin image with
// 8192 raw pixels on the long side (the size rule of a 50 MP sensor), the second shifted by 150 raw pixels: beyond the
// reach of ±4 coarse steps (about ±90 raw pixels). The burst must align it (mean weight > 0.5).
TEST(merge_aligns_large_shift_on_large_sensor) {
    const int w = 8192, h = 128, shift = 150;
    // Value noise on a 24 raw pixel lattice (not periodic) plus a little noise, the same scene shifted for the second
    // frame
    auto lattice = [](int64_t i, int64_t j) {
        uint64_t v = uint64_t(i) * 0x9E3779B97F4A7C15ull ^ uint64_t(j) * 0xC2B2AE3D27D4EB4Full;
        v ^= v >> 29;
        v *= 0xBF58476D1CE4E5B9ull;
        v ^= v >> 32;
        return double(v & 0xFFFF) / 65535.0;
    };
    auto scene = [&](double x, double y) {
        const double gx = x / 24.0, gy = y / 24.0;
        const int64_t i = int64_t(std::floor(gx)), j = int64_t(std::floor(gy));
        const double tx = gx - double(i), ty = gy - double(j);
        const double a = lattice(i, j) * (1 - tx) + lattice(i + 1, j) * tx;
        const double b = lattice(i, j + 1) * (1 - tx) + lattice(i + 1, j + 1) * tx;
        return 8000.0 + 24000.0 * (a * (1 - ty) + b * ty);
    };
    uint64_t state = 99;
    auto noise = [&]() {
        state = state * 6364136223846793005ull + 1442695040888963407ull;
        return (double((state >> 11) & 1023) - 511.5) * 0.4;
    };
    std::vector<std::string> paths;
    for (int k = 0; k < 2; ++k) {
        std::vector<uint8_t> image(size_t(w) * h * 2);
        for (int y = 0; y < h; ++y)
            for (int x = 0; x < w; ++x) {
                const auto v = uint16_t(std::lround(scene(x + k * shift, y) + noise()));
                const size_t i = size_t(y) * w + x;
                image[2 * i] = uint8_t(v);
                image[2 * i + 1] = uint8_t(v >> 8);
            }
        const auto dng = tiny_dng(w, h, {}, false, image);
        paths.push_back("/data/local/tmp/nlg_merge_shift_" + std::to_string(k) + ".dng");
        std::ofstream(paths.back(), std::ios::binary).write(reinterpret_cast<const char*>(dng.data()),
                                                            std::streamsize(dng.size()));
    }
    std::string err;
    MergeInfo mi;
    CHECK_MSG(merge_dngs(paths, 0, "/data/local/tmp/nlg_merge_shift_out.dng", mi, err), err);
    std::printf("    shift %d raw pixels: mean weight %.3f, n_eff %.2f\n", shift, mi.mean_weight, mi.n_eff);
    CHECK(mi.mean_weight > 0.5);
}

// Frames without NoiseProfile on a large sensor (docs/49 RAW-17): the noise is estimated from a sample of the
// same-colour differences instead of a full copy; the written NoiseProfile still matches the true noise.
TEST(merge_noise_without_profile_large) {
    const int w = 1200, h = 1000, n = 2;
    const double sigma = 500.0;
    uint64_t state = 4242;
    auto gauss = [&]() {  // Box-Muller from a 64-bit LCG
        auto uni = [&]() {
            state = state * 6364136223846793005ull + 1442695040888963407ull;
            return (double((state >> 11) & ((1ull << 53) - 1)) + 0.5) / double(1ull << 53);
        };
        const double u = uni(), v = uni();
        return std::sqrt(-2.0 * std::log(u)) * std::cos(2.0 * 3.14159265358979323846 * v);
    };
    std::vector<std::string> paths;
    for (int k = 0; k < n; ++k) {
        std::vector<uint8_t> image(size_t(w) * h * 2);
        for (size_t i = 0; i < size_t(w) * h; ++i) {
            const auto v = uint16_t(std::lround(20000.0 + sigma * gauss()));
            image[2 * i] = uint8_t(v);
            image[2 * i + 1] = uint8_t(v >> 8);
        }
        const auto dng = tiny_dng(w, h, {}, false, image);
        paths.push_back("/data/local/tmp/nlg_merge_noprofile_" + std::to_string(k) + ".dng");
        std::ofstream(paths.back(), std::ios::binary).write(reinterpret_cast<const char*>(dng.data()),
                                                            std::streamsize(dng.size()));
    }
    std::string err;
    MergeInfo mi;
    const std::string out = "/data/local/tmp/nlg_merge_noprofile_out.dng";
    CHECK_MSG(merge_dngs(paths, 0, out, mi, err), err);
    RawImage r;
    CHECK_MSG(read_dng(out, r, err), err);
    CHECK(r.tags.count(51041) && r.tags.at(51041).size() >= 2);
    if (!r.tags.count(51041) || r.tags.at(51041).size() < 2) return;
    const double o = r.tags.at(51041)[1] * mi.n_eff, expect = (sigma / 65535.0) * (sigma / 65535.0);
    std::printf("    O × n_eff %.4g, expected %.4g (n_eff %.2f)\n", o, expect, mi.n_eff);
    CHECK(std::fabs(o / expect - 1.0) < 0.05);
    for (const std::string& p : paths) std::remove(p.c_str());
    std::remove(out.c_str());
}
