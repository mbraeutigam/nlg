#include <algorithm>
#include <cstdio>
#include <cmath>
#include <vector>

#include "nlg_test.h"
#include "viewfinder/camera_calib.h"

using namespace nlg::viewfinder;

namespace {

constexpr int W = 64, H = 48;  // size of the grid in cells

// Color gradient from left (-10 EV) to right (0 EV) with a slight red/blue difference, the same in all rows
std::vector<float> ramp_scene() {
    std::vector<float> g(size_t(W) * H * 3);
    for (int y = 0; y < H; ++y)
        for (int x = 0; x < W; ++x) {
            const float v = std::exp2(-10.0f + 10.0f * float(x) / float(W - 1));
            const size_t i = (size_t(y) * W + x) * 3;
            g[i] = v * 1.1f;
            g[i + 1] = v;
            g[i + 2] = v * 0.9f;
        }
    return g;
}

}  // namespace

// Viewfinder image with 40 % too little green below -6 EV: the curve lifts green in the shadows, the midtones stay untouched.
TEST(camera_calib_finds_green_deficit_in_shadows) {
    const auto raw = ramp_scene();
    auto view = raw;
    for (size_t i = 0; i < view.size() / 3; ++i) {
        const float y = view[i * 3 + 1];
        if (y < std::exp2(-6.0f)) view[i * 3 + 1] *= 0.6f;
    }
    CameraCalib c;
    CHECK(c.add(view, raw, W, H));
    const auto t = c.target();
    const int shadow = int(std::lround((-8.0f - CameraCalib::kLo) / CameraCalib::kStep));
    const int mid = int(std::lround((-2.0f - CameraCalib::kLo) / CameraCalib::kStep));
    std::printf("    Shadow G %+.2f, R %+.2f; mid G %+.2f\n", t[shadow][1], t[shadow][0], t[mid][1]);
    CHECK(t[shadow][1] - t[shadow][0] > 0.6f);
    CHECK(std::abs(t[mid][1] - t[mid][0]) < 0.05f);
}

// The applied curve starts at identity and runs smoothly, but not completely, to the target within 1 s.
TEST(camera_calib_eases_from_identity) {
    const auto raw = ramp_scene();
    auto view = raw;
    for (size_t i = 0; i < view.size() / 3; ++i) view[i * 3 + 1] *= 0.5f;
    CameraCalib c;
    CHECK(c.add(view, raw, W, H));
    CHECK(std::abs(c.applied()[5][1]) < 1e-6f);
    for (int i = 0; i < 30; ++i) c.step(1.0 / 30.0);
    const float after1s = c.applied()[5][1] - c.applied()[5][0];
    CHECK(after1s > 0.3f && after1s < 1.0f);
}

// Viewfinder darker overall in the shadows and with a green deficit: the curve changes the brightness of no step and still lifts green.
TEST(camera_calib_keeps_brightness) {
    const auto raw = ramp_scene();
    auto view = raw;
    for (size_t i = 0; i < view.size() / 3; ++i) {
        const float y = raw[i * 3 + 1];
        const float s = y < std::exp2(-5.0f) ? 0.7f : 1.0f;  // shadows overall about half a stop darker
        for (int c = 0; c < 3; ++c) view[i * 3 + c] *= s;
        if (y < std::exp2(-6.0f)) view[i * 3 + 1] *= 0.6f;
    }
    CameraCalib c;
    CHECK(c.add(view, raw, W, H));
    const auto t = c.target();
    float worst = 0.0f;
    for (int b = 0; b < CameraCalib::kBins; ++b) {
        const float y = 0.2126f * std::exp2(t[b][0]) + 0.7152f * std::exp2(t[b][1]) + 0.0722f * std::exp2(t[b][2]);
        worst = std::max(worst, std::abs(std::log2(y)));
    }
    const int shadow = int(std::lround((-9.0f - CameraCalib::kLo) / CameraCalib::kStep));
    std::printf("    Brightness max. %.4f EV, Shadow G-R %+.2f\n", worst, t[shadow][1] - t[shadow][0]);
    CHECK(worst < 1e-4f);
    CHECK(t[shadow][1] - t[shadow][0] > 0.6f);
}

// Scene only from -6 EV: the step below the darkest measured one gets half the correction, below that there is none.
TEST(camera_calib_fades_below_darkest_bin) {
    std::vector<float> raw(size_t(W) * H * 3);
    for (int y = 0; y < H; ++y)
        for (int x = 0; x < W; ++x) {
            const float v = std::exp2(-6.0f + 6.0f * float(x) / float(W - 1));
            const size_t i = (size_t(y) * W + x) * 3;
            raw[i] = raw[i + 1] = raw[i + 2] = v;
        }
    auto view = raw;
    for (size_t i = 0; i < view.size() / 3; ++i) view[i * 3 + 1] *= 0.5f;
    CameraCalib c;
    CHECK(c.add(view, raw, W, H));
    const auto t = c.target();
    const auto gr = [&](int b) { return t[b][1] - t[b][0]; };
    int lo = 0;  // darkest step with full correction (the viewfinder is darker than the raw, so about -6.7 EV)
    while (lo < CameraCalib::kBins && gr(lo) < 0.9f) ++lo;
    std::printf("    G-R Step %d: %+.2f, %d: %+.2f, %d: %+.2f\n", lo, gr(lo), lo - 1, gr(lo - 1), lo - 2, gr(lo - 2));
    CHECK(lo >= 3 && lo <= 5);
    CHECK(std::abs(gr(lo - 1) - 0.5f * gr(lo)) < 0.05f);
    for (int b = 0; b <= lo - 2; ++b)
        for (int k = 0; k < 3; ++k) CHECK(std::abs(t[b][k]) < 1e-6f);
}

// A camera with sRGB primaries and the same white yields (almost) the identity matrix.
TEST(camera_calib_identity_matrix_for_srgb_camera) {
    const CameraCalib::Mat3 srgb_to_xyz{{{0.4124, 0.3576, 0.1805}, {0.2126, 0.7152, 0.0722}, {0.0193, 0.1192, 0.9505}}};
    const auto m = CameraCalib::camera_to_srgb(srgb_to_xyz, {1.0, 1.0, 1.0});
    for (int r = 0; r < 3; ++r)
        for (int c = 0; c < 3; ++c) CHECK(std::abs(m[r][c] - (r == c ? 1.0 : 0.0)) < 0.01);
}
