// Lens and color crossover (docs/33 N1): off = bit-identical, lateral CA at the edge, vignette, color fringing, color crossover.
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <fstream>
#include <functional>
#include <memory>

#include "film/film_pass.h"
#include "util/json.h"
#include "color_util.h"
#include "nlg_test.h"
#include "vk/context.h"

namespace {

const char* kDir = "/data/local/tmp/nlg_data/pack_ref/warm400_neutral";  // scan (color negative)
constexpr int W = 240, H = 160;
const float D65[3] = {0.9505f, 1.0f, 1.089f};

struct Run {
    nlg::vk::Context ctx;
    nlg::preview::PreviewTables tables;
    std::unique_ptr<nlg::preview::FilmPass> pass;
    std::unique_ptr<nlg::preview::OffscreenRenderer> r;
    bool ok = false;
    explicit Run(const std::vector<float>& scene) {
        std::string err;
        if (!std::ifstream(std::string(kDir) + "/manifest.json")) {
            ::nlg::test::skip(std::string(kDir) + " is missing");
            return;
        }
        CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
        CHECK_MSG(nlg::preview::load_from_directory(kDir, tables, err), err);
        pass = std::make_unique<nlg::preview::FilmPass>(ctx);
        CHECK_MSG(pass->create(tables, err), err);
        r = std::make_unique<nlg::preview::OffscreenRenderer>(ctx, *pass);
        CHECK_MSG(r->set_input(scene, W, H, err), err);
        ok = true;
    }
    ~Run() {
        r.reset();
        pass.reset();
        if (ok) nlg::vk::destroy_context(ctx);
    }
    std::vector<float> render(const std::function<void(nlg::preview::FilmSettings&)>& set) {
        nlg::preview::FilmSettings s = pass->defaults();
        s.grain = 0.0f;
        set(s);
        pass->update(s);
        std::vector<float> out;
        std::string err;
        CHECK_MSG(r->render(out, err), err);
        return out;
    }
};

std::vector<float> grey(float y) {
    std::vector<float> v(size_t(W) * H * 3);
    for (size_t i = 0; i < size_t(W) * H; ++i)
        for (int c = 0; c < 3; ++c) v[i * 3 + c] = D65[c] * y;
    return v;
}
const float* px(const std::vector<float>& o, int x, int y) { return &o[(size_t(y) * W + x) * 3]; }
float lum(const float* p) { return 0.2126f * p[0] + 0.7152f * p[1] + 0.0722f * p[2]; }

// The scene as an sRGB-encoded camera image (D65, white Y = 1), for camera_input
std::vector<float> camera_image(const std::vector<float>& scene) {
    std::vector<float> enc(scene.size());
    for (size_t i = 0; i < size_t(W) * H; ++i) {
        const float* p = &scene[i * 3];
        const float lin[3] = {3.2406f * p[0] - 1.5372f * p[1] - 0.4986f * p[2],
                              -0.9689f * p[0] + 1.8758f * p[1] + 0.0415f * p[2],
                              0.0557f * p[0] - 0.2040f * p[1] + 1.0570f * p[2]};
        for (int c = 0; c < 3; ++c) {
            const float v = std::max(lin[c], 0.0f);
            enc[i * 3 + c] = v <= 0.0031308f ? 12.92f * v : 1.055f * std::pow(v, 1.0f / 2.4f) - 0.055f;
        }
    }
    return enc;
}

// Edges between two linear sRGB colors (neutral, yellow/blue, red/cyan)
constexpr float kEdges[3][2][3] = {{{0.02f, 0.02f, 0.02f}, {0.8f, 0.8f, 0.8f}},
                                   {{0.7f, 0.5f, 0.05f}, {0.05f, 0.1f, 0.6f}},
                                   {{0.6f, 0.03f, 0.03f}, {0.1f, 0.5f, 0.5f}}};

// Disc near the corner: the edge in every direction
std::vector<float> edge_scene(const float (&e)[2][3]) {
    std::vector<float> scene(size_t(W) * H * 3);
    for (int y = 0; y < H; ++y)
        for (int x = 0; x < W; ++x) {
            const float r = 0.5f * (1.0f + std::tanh(std::hypot(x + 0.5f - 225.0f, y + 0.5f - 148.0f) - 22.0f));
            float c[3];
            for (int k = 0; k < 3; ++k) c[k] = e[0][k] + r * (e[1][k] - e[0][k]);
            float* q = &scene[(size_t(y) * W + x) * 3];
            q[0] = 0.4124f * c[0] + 0.3576f * c[1] + 0.1805f * c[2];
            q[1] = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2];
            q[2] = 0.0193f * c[0] + 0.1192f * c[1] + 0.9505f * c[2];
        }
    return scene;
}

// Largest difference between the channels in 8-bit sRGB steps
float spread(const std::vector<float>& o) {
    auto enc = [](float v) {
        v = std::clamp(v, 0.0f, 1.0f);
        return 255.0f * (v <= 0.0031308f ? 12.92f * v : 1.055f * std::pow(v, 1.0f / 2.4f) - 0.055f);
    };
    float d = 0.0f;
    for (size_t i = 0; i + 2 < o.size(); i += 3)
        d = std::max(d, enc(std::max({o[i], o[i + 1], o[i + 2]})) - enc(std::min({o[i], o[i + 1], o[i + 2]})));
    return d;
}

}  // namespace

// All new values at their default: bit-identical to the output without the blocks
TEST(lens_off_is_identical) {
    auto scene = grey(0.18f);
    for (int y = 60; y < 100; ++y)
        for (int x = 200; x < 220; ++x)
            for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * 4.0f;
    Run run(scene);
    if (!run.ok) return;
    const auto a = run.render([](auto&) {});
    const auto b = run.render([](auto& s) { s.fringe_hue = 200.0f; s.cross_high_hue = 10.0f; });  // hues only, strength 0
    CHECK(a == b);
}

// Lateral CA: bright vertical edge on the right of the image → red and blue shifted, nothing in the center. The test image
// is small (240 px): 40 ‰ shift ≈ 1–2 px here (in the 12 MP photo 8 ‰ would already be ≈ 19 px in the corner).
TEST(lens_lateral_ca) {
    auto scene = grey(0.05f);
    for (int y = 0; y < H; ++y)
        for (int x = 225; x < W; ++x)
            for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * 1.0f;
    Run run(scene);
    if (!run.ok) return;
    const auto a = run.render([](auto&) {});
    const auto b = run.render([](auto& s) { s.lateral_ca = 40.0f; });
    // center unchanged
    for (int c = 0; c < 3; ++c) CHECK(std::fabs(px(a, W / 2, H / 2)[c] - px(b, W / 2, H / 2)[c]) < 1e-4f);
    // at the edge: red reaches further out (less red right of the edge), blue inward (more blue on the left)
    double dr = 0, db = 0;
    for (int x = 218; x < 232; ++x) {
        dr += px(b, x, H / 2)[0] - px(a, x, H / 2)[0];
        db += px(b, x, H / 2)[2] - px(a, x, H / 2)[2];
    }
    std::printf("    Edge: ΔRed %.4f, ΔBlue %.4f (opposite signs)\n", dr, db);
    CHECK(dr * db < 0.0);
}

// Lateral CA in the center too: vertical edge in the image center; 0 % like a real lens (nothing),
// 100 % fixed offset (red to the right, blue to the left)
TEST(lens_lateral_ca_center) {
    auto scene = grey(0.05f);
    for (int y = 0; y < H; ++y)
        for (int x = W / 2; x < W; ++x)
            for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * 1.0f;
    Run run(scene);
    if (!run.ok) return;
    const auto a = run.render([](auto&) {});
    const auto r0 = run.render([](auto& s) { s.lateral_ca = 40.0f; });
    const auto r1 = run.render([](auto& s) { s.lateral_ca = 40.0f; s.lateral_ca_center = 1.0f; });
    auto shift = [&](const std::vector<float>& img, int ch) {
        double d = 0;
        for (int x = W / 2 - 8; x < W / 2 + 8; ++x) d += px(img, x, H / 2)[ch] - px(a, x, H / 2)[ch];
        return d;
    };
    std::printf("    Center 0 %%: ΔRed %.4f ΔBlue %.4f · center 100 %%: ΔRed %.4f ΔBlue %.4f\n", shift(r0, 0), shift(r0, 2),
                shift(r1, 0), shift(r1, 2));
    CHECK(std::fabs(shift(r0, 0)) < 0.02 && std::fabs(shift(r0, 2)) < 0.02);
    CHECK(shift(r1, 0) < -0.05 && shift(r1, 2) > 0.05);  // red to the right: left of the edge red is missing, blue reaches to the left
}

// Cap for shifted light (CA_CAP_REF/CA_CAP_KNEE): the fringe that a very bright area shifts into dark neighbors
// does not grow with its brightness. Edge in the center, fixed offset (center 100 %), area 4 and 40 times white.
TEST(lens_lateral_ca_capped) {
    auto fringe = [&](float bright) {
        auto scene = grey(0.05f);
        for (int y = 0; y < H; ++y)
            for (int x = W / 2; x < W; ++x)
                for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * bright;
        Run run(scene);
        if (!run.ok) return -1.0;
        auto base = [](auto& s) { s.halation = 0.0f; s.adjacency = 0.0f; };
        const auto a = run.render(base);
        const auto b = run.render([&](auto& s) { base(s); s.lateral_ca = 40.0f; s.lateral_ca_center = 1.0f; });
        double d = 0.0;
        for (int x = W / 2 - 10; x < W / 2 - 1; ++x)
            for (int c = 0; c < 3; ++c) d += std::fabs(px(b, x, H / 2)[c] - px(a, x, H / 2)[c]);
        return d;
    };
    const double f4 = fringe(4.0f), f40 = fringe(40.0f);
    if (f4 < 0.0 || f40 < 0.0) return;  // skipped in Run
    std::printf("    Fringe in the dark: area 4× white %.4f, 40× white %.4f\n", f4, f40);
    CHECK(f4 > 0.01);
    CHECK(f40 < 1.3 * f4);
}

// Cap downward: in an area far brighter than white, shifted dark no longer tears open a colored fringe
// (previously orange crescents in highlights); below white the fringe stays in the bright area.
TEST(lens_lateral_ca_capped_dark) {
    auto fringe = [&](float bright) {
        auto scene = grey(0.05f);
        for (int y = 0; y < H; ++y)
            for (int x = W / 2; x < W; ++x)
                for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * bright;
        Run run(scene);
        if (!run.ok) return -1.0;
        auto base = [](auto& s) { s.halation = 0.0f; s.adjacency = 0.0f; };
        const auto a = run.render(base);
        const auto b = run.render([&](auto& s) { base(s); s.lateral_ca = 40.0f; s.lateral_ca_center = 1.0f; });
        double d = 0.0;
        for (int x = W / 2 + 1; x < W / 2 + 10; ++x)
            for (int c = 0; c < 3; ++c) d += std::fabs(px(b, x, H / 2)[c] - px(a, x, H / 2)[c]);
        return d;
    };
    const double f1 = fringe(0.9f), f40 = fringe(40.0f);
    if (f1 < 0.0 || f40 < 0.0) return;
    std::printf("    Fringe in the bright area: 0.9× white %.4f, 40× white %.4f\n", f1, f40);
    CHECK(f1 > 0.01);
    CHECK(f40 < 0.2 * f1);
}

// Lens types (docs/33 §3.1): singlet red and blue opposed; achromat red and blue together against green
// (secondary spectrum, green/magenta fringes); apochromat clearly weaker than the achromat
TEST(lens_lateral_ca_types) {
    auto scene = grey(0.05f);
    for (int y = 0; y < H; ++y)
        for (int x = 225; x < W; ++x)
            for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * 1.0f;
    Run run(scene);
    if (!run.ok) return;
    const auto a = run.render([](auto&) {});
    auto delta = [&](float type, double d[3]) {
        const auto b = run.render([&](auto& s) { s.lateral_ca = 40.0f; s.lateral_ca_type = type; s.lateral_ca_profile = 0.5f; });
        for (int c = 0; c < 3; ++c) {
            d[c] = 0.0;
            for (int x = 214; x < 236; ++x) d[c] += px(b, x, H / 2)[c] - px(a, x, H / 2)[c];
        }
        double t = 0.0;
        for (int x = 214; x < 236; ++x)
            for (int c = 0; c < 3; ++c) t += std::fabs(px(b, x, H / 2)[c] - px(a, x, H / 2)[c]);
        return t;
    };
    double d0[3], d1[3], d2[3];
    delta(0.0f, d0);
    const double achro = delta(1.0f, d1), apo = delta(2.0f, d2);
    std::printf("    Singlet ΔR %.4f ΔB %.4f · Achromat ΔR %.4f ΔG %.4f ΔB %.4f (sum %.3f) · apochromat sum %.3f\n",
                d0[0], d0[2], d1[0], d1[1], d1[2], achro, apo);
    CHECK(d0[0] * d0[2] < 0.0);
    CHECK(d1[0] * d1[2] > 0.0);
    CHECK(apo < 0.7 * achro);
}

// Vignette: uniform gray, corner darker than center; center unchanged
TEST(lens_vignette) {
    Run run(grey(0.18f));
    if (!run.ok) return;
    const auto a = run.render([](auto&) {});
    const auto b = run.render([](auto& s) { s.vignette_ev = 1.0f; });
    const float c0 = lum(px(a, W / 2, H / 2)), c1 = lum(px(b, W / 2, H / 2));
    const float e0 = lum(px(a, 0, 0)), e1 = lum(px(b, 0, 0));
    std::printf("    Center %.4f → %.4f, corner %.4f → %.4f\n", c0, c1, e0, e1);
    CHECK(std::fabs(c0 - c1) < 1e-3f);
    CHECK(e1 < 0.8f * e0);
}

// Vignette with region (format, zoom; bug 2026-11-27): the corner of the region gets as dark as the corner of the
// whole image without a region. Previously the vignette referred to the whole input image and vanished in the crop.
TEST(lens_vignette_frame) {
    Run run(grey(0.18f));
    if (!run.ok) return;
    const auto whole = run.render([](auto& s) { s.vignette_ev = 1.0f; });
    const auto framed = run.render([](auto& s) {
        s.vignette_ev = 1.0f;
        s.frame_w = 0.5f;
        s.frame_h = 0.5f;
    });
    const float e_whole = lum(px(whole, 0, 0));
    const float e_framed = lum(px(framed, W / 4, H / 4));  // corner of the centered region
    const float c = lum(px(framed, W / 2, H / 2));
    std::printf("    Corner whole image %.4f, corner region %.4f, center %.4f\n", e_whole, e_framed, c);
    CHECK(std::fabs(e_framed - e_whole) < 0.03f * e_whole);
    CHECK(e_framed < 0.8f * c);
}

// Module vignette off (ev = 0; shape and region arbitrary): bit-identical to the golden image defaults (task 1 of the
// modular pipeline). The dispatcher skips the module, the image must not change by a single bit.
TEST(lens_vignette_off_is_identity) {
    const std::string root = "/data/local/tmp/nlg_data/";
    std::vector<float> golden, input;
    if (!nlg::test::read_floats(root + "golden/warm400_defaults.bin", golden)) {
        // Guard: without a golden image the test would pass silently
        CHECK_MSG(false, "Golden image golden/warm400_defaults.bin is missing on the device (lab/out/golden)");
        return;
    }
    nlg::json::Value info;
    std::string err;
    CHECK_MSG(nlg::test::read_json(root + "warm400/parity/parity.json", info, err), err);
    CHECK(nlg::test::read_floats(root + "warm400/parity/input.bin", input));
    const int h = static_cast<int>(info["shape"][0].num()), w = static_cast<int>(info["shape"][1].num());
    nlg::vk::Context ctx;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(root + "warm400", tables, err), err);
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.grain = 0.0f;  // like golden_pipeline
        s.vignette_ev = 0.0f;
        s.vignette_shape = 0.9f;
        s.frame_w = 0.8f;
        pass.update(s);
        std::vector<float> out;
        {
            nlg::preview::OffscreenRenderer r(ctx, pass);
            CHECK_MSG(r.set_input(input, w, h, err) && r.render(out, err), err);
        }
        size_t diff = out.size() == golden.size() ? 0 : out.size();
        for (size_t i = 0; i < out.size() && i < golden.size(); ++i)
            if (std::memcmp(&out[i], &golden[i], sizeof(float)) != 0) ++diff;
        std::printf("    differing values against golden/warm400_defaults: %zu of %zu\n", diff, golden.size());
        CHECK(diff == 0);
    }
    nlg::vk::destroy_context(ctx);
}

// Color fringing: a dark area next to a bright patch gets a violet fringe, farther away it does not
TEST(lens_fringe) {
    auto scene = grey(0.03f);
    for (int y = 0; y < H; ++y)
        for (int x = 120; x < W; ++x)
            for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * 8.0f;  // Gegenlicht
    Run run(scene);
    if (!run.ok) return;
    const auto a = run.render([](auto&) {});
    const auto b = run.render([](auto& s) { s.fringe = 1.0f; s.fringe_width_um = 1200.0f; s.fringe_hue = 285.0f; });
    const float* n0 = px(a, 118, H / 2);
    const float* n1 = px(b, 118, H / 2);
    const float* f0 = px(a, 20, H / 2);
    const float* f1 = px(b, 20, H / 2);
    std::printf("    next to the edge B/G %.3f → %.3f, far away %.3f → %.3f\n", n0[2] / n0[1], n1[2] / n1[1], f0[2] / f0[1],
                f1[2] / f1[1]);
    CHECK(n1[2] / n1[1] > 1.1f * n0[2] / n0[1]);  // more blue against green: violet
    for (int c = 0; c < 3; ++c) CHECK(std::fabs(f0[c] - f1[c]) < 1e-4f);
    // Strength up to 3: stronger than 1 (at the edge violet is already saturated: the fringe reaches further)
    const auto c3 = run.render([](auto& s) { s.fringe = 3.0f; s.fringe_width_um = 1200.0f; s.fringe_hue = 285.0f; });
    auto band = [&](const std::vector<float>& img) {
        double sum = 0;
        for (int x = 80; x < 120; ++x) sum += px(img, x, H / 2)[2] / px(img, x, H / 2)[1] - px(a, x, H / 2)[2] / px(a, x, H / 2)[1];
        return sum / 40.0;
    };
    const double s1 = band(b), s3 = band(c3);
    std::printf("    Strip in front of the edge: B/G gain strength 1 %.3f, strength 3 %.3f\n", s1, s3);
    CHECK(s3 > 1.5 * s1);
}

// Color crossover: shadows greenish, highlights magenta (gray wedge)
TEST(lens_crossover) {
    std::vector<float> scene(size_t(W) * H * 3);
    for (int y = 0; y < H; ++y)
        for (int x = 0; x < W; ++x) {
            const float v = 0.18f * std::exp2((float(x) / (W - 1)) * 8.0f - 5.0f);  // −5 … +3 EV
            for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * v;
        }
    Run run(scene);
    if (!run.ok) return;
    const auto a = run.render([](auto&) {});
    const auto b = run.render([](auto& s) {
        s.cross_shadow_hue = 120.0f; s.cross_shadow = 1.0f;  // green
        s.cross_high_hue = 300.0f; s.cross_high = 1.0f;      // magenta
    });
    auto green = [](const float* p) { return p[1] / std::max(0.5f * (p[0] + p[2]), 1e-6f); };
    const float s0 = green(px(a, 15, H / 2)), s1 = green(px(b, 15, H / 2));
    const float h0 = green(px(a, W - 15, H / 2)), h1 = green(px(b, W - 15, H / 2));
    std::printf("    Green/magenta shadows %.3f → %.3f, highlights %.3f → %.3f\n", s0, s1, h0, h1);
    CHECK(s1 > s0 * 1.03f);
    CHECK(h1 < h0 * 0.97f);
}

// Wave N2 (docs/33): register offset, fading, yellowing, paper texture, dust and scratches
TEST(n2_misregister_and_age) {
    auto scene = grey(0.05f);
    for (int y = 0; y < H; ++y)
        for (int x = 120; x < W; ++x)
            for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * 1.0f;
    Run run(scene);
    if (!run.ok) return;
    const auto a = run.render([](auto&) {});
    // Register offset: at the vertical edge red changes, far away nothing
    const auto m = run.render([](auto& s) { s.misreg_r_x_um = 2000.0f; });  // in the small test image ≈ a few px
    double dr = 0;
    for (int x = 112; x < 128; ++x) dr += std::fabs(px(m, x, H / 2)[0] - px(a, x, H / 2)[0]);
    std::printf("    Register offset: ΔRed at the edge %.4f\n", dr);
    CHECK(dr > 0.01);
    for (int c = 0; c < 3; ++c) CHECK(std::fabs(px(m, 30, H / 2)[c] - px(a, 30, H / 2)[c]) < 1e-4f);
    // Fading stored in the dark: red against green rises (red/magenta cast); in the light: green against red rises (magenta goes away)
    const auto fd = run.render([](auto& s) { s.fade = 1.0f; s.fade_light = 0.0f; });
    const auto fl = run.render([](auto& s) { s.fade = 1.0f; s.fade_light = 1.0f; });
    auto rg = [](const float* p) { return p[0] / std::max(p[1], 1e-6f); };
    auto bg = [](const float* p) { return p[2] / std::max(p[1], 1e-6f); };
    std::printf("    Fading R/G %.3f → dark %.3f, in the light %.3f\n", rg(px(a, 30, 30)), rg(px(fd, 30, 30)), rg(px(fl, 30, 30)));
    CHECK(rg(px(fd, 30, 30)) > 1.1f * rg(px(a, 30, 30)));
    CHECK(rg(px(fd, 30, 30)) < 5.0f * rg(px(a, 30, 30)));  // begrenzt
    CHECK(rg(px(fl, 30, 30)) < rg(px(a, 30, 30)));
    // Yellowing: less blue
    const auto ye = run.render([](auto& s) { s.yellowing = 1.0f; });
    CHECK(bg(px(ye, 30, 30)) < 0.9f * bg(px(a, 30, 30)));
}

TEST(n2_texture_dust_scratches) {
    Run run(grey(0.03f));
    if (!run.ok) return;
    auto spread = [](const std::vector<float>& o) {
        double s = 0, s2 = 0;
        for (int y = 10; y < H - 10; ++y)
            for (int x = 10; x < W - 10; ++x) {
                const double v = px(o, x, y)[1];
                s += v; s2 += v * v;
            }
        const double n = double(W - 20) * (H - 20);
        return std::sqrt(std::max(0.0, s2 / n - (s / n) * (s / n)));
    };
    const auto a = run.render([](auto&) {});
    const auto t = run.render([](auto& s) { s.paper_texture = 1.0f; s.texture_um = 400.0f; });
    std::printf("    Spread flat gray %.5f → paper texture %.5f\n", spread(a), spread(t));
    CHECK(spread(t) > spread(a) + 1e-4);
    // Dust (negative scan: bright) and scratches: bright pixels on dark gray
    auto bright = [](const std::vector<float>& o) {
        int n = 0;
        for (int y = 0; y < H; ++y)
            for (int x = 0; x < W; ++x) n += px(o, x, y)[1] > 0.5f;
        return n;
    };
    const auto d = run.render([](auto& s) { s.dust = 1.0f; s.dust_um = 300.0f; });
    const auto k = run.render([](auto& s) { s.scratches = 1.0f; });
    std::printf("    bright pixels: without %d, dust %d, scratches %d\n", bright(a), bright(d), bright(k));
    CHECK(bright(a) == 0);
    CHECK(bright(d) > 0);
}

// Scratches run vertically in the upright photo: along the columns of the film-pass image at EXIF orientation 1 and 3,
// along its rows at 6 and 8. Dust specks stay.
TEST(dust_scratches_follow_the_orientation) {
    Run run(grey(0.03f));
    if (!run.ok) return;
    auto scratched = [](auto& s) { s.scratches = 1.0f; };
    auto specks = [](auto& s) { s.dust = 1.0f; s.dust_um = 300.0f; };
    const auto clean = run.render([](auto&) {});
    const auto first = run.render(scratched), dust = run.render(specks);
    for (float exif : {1.0f, 3.0f, 6.0f, 8.0f}) {
        CHECK(run.pass->set_module_inputs("dust", "orientation", &exif, 1));
        const auto o = run.render(scratched);
        double along_x = 0.0, along_y = 0.0;  // change of the cover between neighbors in a row, in a column
        auto cover = [&](int x, int y) { return double(px(o, x, y)[1] - px(clean, x, y)[1]); };
        for (int y = 1; y < H; ++y)
            for (int x = 1; x < W; ++x) {
                along_x += std::fabs(cover(x, y) - cover(x - 1, y));
                along_y += std::fabs(cover(x, y) - cover(x, y - 1));
            }
        std::printf("    EXIF %.0f: change along the rows %.1f, along the columns %.1f\n", exif, along_x, along_y);
        CHECK(exif < 5.0f ? along_x > 3.0 * along_y : along_y > 3.0 * along_x);
        if (exif == 1.0f) CHECK(o == first);
        CHECK(run.render(specks) == dust);
    }
}

// Viewfinder (camera_input, precomputed samples in steps) against photo (samples at most 1 px apart): the same
// edge, once as scene XYZ, once sRGB-encoded like the camera image. The change through the
// lateral CA (with minus without) is compared, so that differences of the inputs drop out. Catches wrongly packed samples.
TEST(lens_lateral_ca_viewfinder_matches_photo) {
    auto scene = grey(0.05f);
    for (int y = 0; y < H; ++y)
        for (int x = 225; x < W; ++x)
            for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * 1.0f;
    const auto enc = camera_image(scene);
    double worst = 0.0, total = 0.0;
    for (float type : {0.0f, 1.0f}) {
        auto ca = [&](auto& s) { s.lateral_ca = 40.0f; s.lateral_ca_type = type; s.lateral_ca_profile = 0.5f; };
        std::vector<float> photo_a, photo_b, view_a, view_b;
        {
            Run run(scene);
            if (!run.ok) return;
            photo_a = run.render([](auto&) {});
            photo_b = run.render(ca);
        }
        {
            Run run(enc);
            if (!run.ok) return;
            view_a = run.render([](auto& s) { s.camera_input = true; });
            view_b = run.render([&](auto& s) { s.camera_input = true; ca(s); });
        }
        for (int x = 200; x < W; ++x)
            for (int c = 0; c < 3; ++c) {
                const double dp = px(photo_b, x, H / 2)[c] - px(photo_a, x, H / 2)[c];
                const double dv = px(view_b, x, H / 2)[c] - px(view_a, x, H / 2)[c];
                worst = std::max(worst, std::fabs(dv - dp));
                total = std::max(total, std::fabs(dp));
            }
    }
    std::printf("    Fringe in the photo up to %.4f, deviation viewfinder − photo at most %.4f\n", total, worst);
    CHECK(total > 0.02);
    CHECK(worst < 0.25 * total);
}

// Wet plate (modules/collodion) on a film with lateral CA: one emulsion, one image. Edges near the corner, neutral and
// colored, stay neutral in the photo and in the viewfinder; the plate itself is still displaced, and equally in both.
TEST(lens_collodion_no_color_fringes) {
    for (const auto& e : kEdges) {
        const auto scene = edge_scene(e);
        std::vector<float> shift[2];  // luminance with minus without lateral CA: photo, viewfinder
        for (int view = 0; view < 2; ++view) {
            Run run(view ? camera_image(scene) : scene);
            if (!run.ok) return;
            auto ca = [&](auto& s) {
                s.camera_input = view == 1;
                s.lateral_ca = 60.0f;
                s.lateral_ca_type = 1.0f;
                s.lateral_ca_profile = 0.5f;
            };
            auto plate = [&](auto& s) {
                ca(s);
                s.collodion_amount = 1.0f;
                s.collodion_edge = 0.0f;
            };
            const auto film = run.render(ca), full = run.render(plate);
            const auto half = run.render([&](auto& s) { plate(s); s.strength = 0.5f; });
            const auto still = run.render([&](auto& s) { plate(s); s.lateral_ca = 0.0f; });
            for (size_t i = 0; i < size_t(W) * H; ++i) shift[view].push_back(lum(&full[i * 3]) - lum(&still[i * 3]));
            std::printf("    %s: film %.1f, plate %.2f, plate at strength 0.5 %.2f\n", view ? "viewfinder" : "photo", spread(film),
                        spread(full), spread(half));
            CHECK(spread(film) > 10.0f);
            CHECK(spread(full) < 1.0f && spread(half) < 1.0f);
        }
        float total = 0.0f, worst = 0.0f;
        for (size_t i = 0; i < shift[0].size(); ++i) {
            total = std::max(total, std::fabs(shift[0][i]));
            worst = std::max(worst, std::fabs(shift[1][i] - shift[0][i]));
        }
        std::printf("    displaced plate: luminance up to %.4f, viewfinder − photo at most %.4f\n", total, worst);
        CHECK(total > 0.02f);
        CHECK(worst < 0.25f * total);
    }
}

// The other single emulsions (black-and-white infrared film, paper of the photo booth) on a film with lateral CA: no more
// color at an edge than without lateral CA (the even tint of the film or the paper), photo and viewfinder, also at half
// film strength. False color infrared has three layers and keeps its fringes.
TEST(lens_single_emulsion_no_color_fringes) {
    for (const auto& e : kEdges) {
        const auto scene = edge_scene(e);
        for (int view = 0; view < 2; ++view) {
            Run run(view ? camera_image(scene) : scene);
            if (!run.ok) return;
            for (int kind = 0; kind < 3; ++kind)  // infrared black-and-white, photo booth, infrared false color
                for (float strength : {1.0f, 0.5f}) {
                    auto out = [&](float ca) {
                        return spread(run.render([&](auto& s) {
                            s.camera_input = view == 1;
                            s.lateral_ca = ca;
                            s.lateral_ca_type = 1.0f;
                            s.lateral_ca_profile = 0.5f;
                            s.strength = strength;
                            if (kind == 1) {
                                s.sequence_interval_s = 1.0f;
                                s.sequence_kind = 4.0f;
                            } else {
                                s.infrared_amount = 1.0f;
                                s.infrared_kind = kind == 0 ? 1.0f : 0.0f;
                            }
                        }));
                    };
                    const float with = out(60.0f), without = out(0.0f);
                    std::printf("    %s, %s, strength %.1f: %.1f, without lateral CA %.1f\n", view ? "viewfinder" : "photo",
                                kind == 0 ? "infrared" : kind == 1 ? "booth" : "false color", strength, with, without);
                    if (kind < 2) CHECK(with < without + 1.0f);
                }
        }
    }
}

// Bloom (FilmSettings::bloom): glow around a bright patch grows with the control; switched on after the renderer
// was created (scene optics targets new) and off again = bit-identical to the image without bloom.
TEST(lens_bloom) {
    auto scene = grey(0.05f);
    for (int y = 70; y < 90; ++y)
        for (int x = 110; x < 130; ++x)
            for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * 8.0f;
    Run run(scene);
    if (!run.ok) return;
    const auto off = run.render([](auto&) {});
    const auto one = run.render([](auto& s) { s.bloom = 1.0f; s.bloom_highlights = 0.0f; });
    const auto two = run.render([](auto& s) { s.bloom = 2.0f; s.bloom_highlights = 0.0f; });
    const auto again = run.render([](auto& s) { s.bloom = 0.0f; });
    const float l0 = lum(px(off, 140, 80)), l1 = lum(px(one, 140, 80)), l2 = lum(px(two, 140, 80));
    std::printf("    Glow 10 px next to the patch: off %.4f, 100 %% %.4f, 200 %% %.4f\n", l0, l1, l2);
    CHECK(l1 > l0 * 1.05f);
    CHECK(l2 > l1 * 1.05f);
    CHECK(lum(px(two, 120, 80)) < lum(px(off, 120, 80)));  // energy leaves the patch
    CHECK(again == off);
}

// Bloom tint (bloom_tint, docs/39 §21): strength 0 = bit-identical to the untinted bloom; with warm orange (30°) the
// glow next to a white patch becomes warmer (R/B rises), the brightness stays about the same; the patch itself keeps its color.
TEST(lens_bloom_tint) {
    auto scene = grey(0.05f);
    for (int y = 70; y < 90; ++y)
        for (int x = 110; x < 130; ++x)
            for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * 8.0f;
    Run run(scene);
    if (!run.ok) return;
    auto bloom = [](auto& s) { s.bloom = 1.0f; s.bloom_highlights = 0.0f; };
    const auto plain = run.render(bloom);
    const auto zero = run.render([&](auto& s) { bloom(s); s.bloom_tint = 0.0f; s.bloom_tint_hue = 30.0f; });
    const auto warm = run.render([&](auto& s) { bloom(s); s.bloom_tint = 1.0f; s.bloom_tint_hue = 30.0f; });
    const auto again = run.render(bloom);
    const auto p = px(plain, 140, 80), w = px(warm, 140, 80);
    const float rb_p = p[0] / std::max(p[2], 1e-4f), rb_w = w[0] / std::max(w[2], 1e-4f);
    std::printf("    Glow 10 px next to the patch: R/B untinted %.3f, warm %.3f; brightness %.4f → %.4f\n", rb_p, rb_w,
                lum(p), lum(w));
    CHECK(zero == plain);
    CHECK(again == plain);  // fast path of the control resets the tint
    CHECK(rb_w > rb_p * 1.1f);
    CHECK(std::fabs(lum(w) - lum(p)) < 0.15f * lum(p));
    const auto fp = px(plain, 120, 80), fw = px(warm, 120, 80);  // center of the patch: hardly tinted
    CHECK(std::fabs(fw[0] / std::max(fw[2], 1e-4f) - fp[0] / std::max(fp[2], 1e-4f)) < 0.5f * (rb_w - rb_p));
}

// Neutral bloom (bloom_neutral): a violet light scatters violet at 0, at 1 in the white of the scene (glow as gray
// as a gray patch of the same scene and as bright as that of a gray light of the same brightness Y); 0 = bit-identical.
TEST(lens_bloom_neutral) {
    auto scene = grey(0.05f);
    const float violet[3] = {D65[0] * 1.3f, D65[1] * 0.7f, D65[2] * 1.8f};  // XYZ, more red and blue than green
    for (int y = 70; y < 90; ++y)
        for (int x = 110; x < 130; ++x)
            for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = violet[c] * 8.0f;
    Run run(scene);
    if (!run.ok) return;
    auto bloom = [](auto& s) { s.bloom = 1.0f; s.bloom_highlights = 0.0f; };
    const auto plain = run.render(bloom);
    const auto zero = run.render([&](auto& s) { bloom(s); s.bloom_neutral = 0.0f; });
    const auto neut = run.render([&](auto& s) { bloom(s); s.bloom_neutral = 1.0f; });
    auto off_grey = [&](const std::vector<float>& img, int x, int y) {  // distance of the color from that of the gray patch
        const auto p = px(img, x, y), g = px(img, 20, 20);
        const float lp = lum(p), lg = lum(g);
        float d = 0.0f;
        for (int c = 0; c < 3; ++c) d = std::max(d, std::fabs(p[c] / lp - g[c] / lg));
        return d;
    };
    const float dp = off_grey(plain, 140, 80), dn = off_grey(neut, 140, 80);
    std::printf("    Glow 10 px next to the light: distance from gray %.3f → %.3f; brightness %.4f → %.4f\n", dp, dn,
                lum(px(plain, 140, 80)), lum(px(neut, 140, 80)));
    CHECK(zero == plain);
    CHECK(dn < 0.5f * dp);
    // As bright as the glow of a gray light with the same brightness Y (only the color is scattered neutrally)
    auto grey_scene = grey(0.05f);
    for (int y = 70; y < 90; ++y)
        for (int x = 110; x < 130; ++x)
            for (int c = 0; c < 3; ++c) grey_scene[(size_t(y) * W + x) * 3 + c] = D65[c] * violet[1] / D65[1] * 8.0f;
    Run grun(grey_scene);
    const auto gref = grun.render(bloom);
    const float lg = lum(px(gref, 140, 80)), ln = lum(px(neut, 140, 80));
    std::printf("    Glow of a gray light of the same brightness %.4f, neutral bloom %.4f\n", lg, ln);
    CHECK(std::fabs(ln - lg) < 0.1f * lg);
}

// Highlights (FilmSettings::highlights): shoulder over the brightness. Mid-gray stays, a bright tone gets brighter with +
// and darker with −; 0 = bit-identical to the image without the control.
TEST(lens_highlights) {
    auto scene = grey(0.18f);
    for (int y = 70; y < 90; ++y)
        for (int x = 110; x < 130; ++x)
            for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * 0.9f;
    Run run(scene);
    if (!run.ok) return;
    const auto off = run.render([](auto&) {});
    const auto up = run.render([](auto& s) { s.highlights = 2.0f; });
    const auto down = run.render([](auto& s) { s.highlights = -2.0f; });
    const auto again = run.render([](auto& s) { s.highlights = 0.0f; });
    const float h0 = lum(px(off, 120, 80)), hu = lum(px(up, 120, 80)), hd = lum(px(down, 120, 80));
    const float g0 = lum(px(off, 20, 20)), gu = lum(px(up, 20, 20));
    std::printf("    bright tone: −2 %.4f, 0 %.4f, +2 %.4f; gray 0 %.4f, +2 %.4f\n", hd, h0, hu, g0, gu);
    CHECK(hu > h0 * 1.02f);
    CHECK(hd < h0 * 0.98f);
    CHECK(std::fabs(gu - g0) < 0.15f * std::fabs(hu - h0) + 1e-3f);  // midtone hardly touched
    CHECK(again == off);
}

// Bloom "highlights only" (bloom_highlights): at 100 % an edge below the threshold (Y 0.02 | 0.5) stays sharp, the
// glow around the bright patch (Y 8) stays; at 0 % the dark edge also becomes soft.
TEST(lens_bloom_highlights) {
    auto scene = grey(0.02f);
    for (int y = 0; y < H; ++y)
        for (int x = 60; x < 100; ++x)
            for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * 0.5f;
    for (int y = 70; y < 90; ++y)
        for (int x = 170; x < 190; ++x)
            for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * 8.0f;
    Run run(scene);
    if (!run.ok) return;
    const auto off = run.render([](auto&) {});
    const auto all = run.render([](auto& s) { s.bloom = 1.0f; s.bloom_highlights = 0.0f; });
    const auto hi = run.render([](auto& s) { s.bloom = 1.0f; s.bloom_highlights = 1.0f; });
    const float e0 = lum(px(off, 57, 20)), ea = lum(px(all, 57, 20)), eh = lum(px(hi, 57, 20));
    const float g0 = lum(px(off, 200, 80)), gh = lum(px(hi, 200, 80));
    std::printf("    next to the dark edge: off %.4f, whole light %.4f, highlights only %.4f; glow %.4f → %.4f\n",
                e0, ea, eh, g0, gh);
    CHECK(ea > e0 * 1.05f);                          // whole light: edge soft
    CHECK(std::fabs(eh - e0) < 0.25f * (ea - e0));  // highlights only: hardly touched
    CHECK(gh > g0 * 1.05f);                          // glow around the bright patch stays
}

// Bloom "highlights only" in the viewfinder (camera image, sRGB-encoded): with brightening the light source textures are
// prescaled by 2^EV (optics_prescale, modules/scene_optics); the threshold must move along. At ev = 3 the dark
// edge (Y 0.5, i.e. 4 after the brightening) therefore stays as untouched as at ev = 0, the glow around the bright patch stays.
TEST(lens_bloom_highlights_camera_prescale) {
    auto scene = grey(0.02f);
    for (int y = 0; y < H; ++y)
        for (int x = 60; x < 100; ++x)
            for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * 0.5f;
    for (int y = 70; y < 90; ++y)
        for (int x = 170; x < 190; ++x)
            for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * 8.0f;
    std::vector<float> enc(scene.size());  // as camera image: linear sRGB, sRGB-encoded (continued above 1)
    for (size_t i = 0; i < size_t(W) * H; ++i) {
        const float* p = &scene[i * 3];
        const float lin[3] = {3.2406f * p[0] - 1.5372f * p[1] - 0.4986f * p[2],
                              -0.9689f * p[0] + 1.8758f * p[1] + 0.0415f * p[2],
                              0.0557f * p[0] - 0.2040f * p[1] + 1.0570f * p[2]};
        for (int c = 0; c < 3; ++c) {
            const float v = std::max(lin[c], 0.0f);
            enc[i * 3 + c] = v <= 0.0031308f ? 12.92f * v : 1.055f * std::pow(v, 1.0f / 2.4f) - 0.055f;
        }
    }
    Run run(enc);
    if (!run.ok) return;
    float share[2] = {};
    for (int k = 0; k < 2; ++k) {
        const float ev = k == 0 ? 0.0f : 3.0f;
        auto base = [&](auto& s) { s.camera_input = true; s.ev = ev; };
        const auto off = run.render(base);
        const auto all = run.render([&](auto& s) { base(s); s.bloom = 1.0f; s.bloom_highlights = 0.0f; });
        const auto hi = run.render([&](auto& s) { base(s); s.bloom = 1.0f; s.bloom_highlights = 1.0f; });
        const float e0 = lum(px(off, 57, 20)), ea = lum(px(all, 57, 20)), eh = lum(px(hi, 57, 20));
        const float g0 = lum(px(off, 200, 80)), gh = lum(px(hi, 200, 80));
        share[k] = (eh - e0) / std::max(ea - e0, 1e-6f);
        std::printf("    ev %.0f: edge off %.4f, whole light %.4f, highlights only %.4f; glow %.4f → %.4f\n", ev, e0,
                    ea, eh, g0, gh);
        CHECK(ea > e0 * 1.05f);                          // whole light: edge soft
        CHECK(std::fabs(eh - e0) < 0.25f * (ea - e0));  // highlights only: hardly touched, also after the brightening
        CHECK(gh > g0 * 1.05f);                          // glow around the bright patch stays
    }
    std::printf("    Share at the edge (highlights only / whole light): ev 0 %.3f, ev 3 %.3f\n", share[0], share[1]);
    CHECK(std::fabs(share[1] - share[0]) < 0.1f);
}

// Split toning: blue in the shadows, gold in the highlights; brightness stays, strength 0 bit-identical to off, the balance
// shifts the transition (mid-gray with more highlights warmer)
TEST(lens_split_toning) {
    auto scene = grey(0.18f);
    for (int y = 70; y < 90; ++y)
        for (int x = 0; x < W; ++x)
            for (int c = 0; c < 3; ++c) scene[(size_t(y) * W + x) * 3 + c] = D65[c] * (x < W / 2 ? 0.02f : 0.6f);
    Run run(scene);
    if (!run.ok) return;
    const auto off = run.render([](auto&) {});
    const auto zero = run.render([](auto& s) { s.split_shadow_hue = 200.0f; s.split_high_hue = 10.0f; });
    auto toned = [&](float balance) {
        return run.render([balance](auto& s) {
            s.split_shadow = 1.0f; s.split_shadow_hue = 220.0f; s.split_high = 1.0f; s.split_high_hue = 45.0f;
            s.split_balance = balance;
        });
    };
    const auto t0 = toned(0.0f), tlo = toned(-2.0f), thi = toned(2.0f);
    const float* dk = px(t0, 40, 80);
    const float* br = px(t0, W - 40, 80);
    std::printf("    dark %.4f %.4f %.4f (off %.4f), bright %.4f %.4f %.4f (off %.4f)\n", dk[0], dk[1], dk[2],
                lum(px(off, 40, 80)), br[0], br[1], br[2], lum(px(off, W - 40, 80)));
    CHECK(zero == off);
    CHECK(dk[2] > dk[0] * 1.1f);  // shadows blue
    CHECK(br[0] > br[2] * 1.1f);  // highlights gold
    CHECK(std::fabs(lum(dk) - lum(px(off, 40, 80))) < 0.02f * lum(px(off, 40, 80)) + 1e-4f);
    CHECK(std::fabs(lum(br) - lum(px(off, W - 40, 80))) < 0.02f * lum(px(off, W - 40, 80)));
    auto warm = [](const float* p) { return p[0] - p[2]; };
    const float wl = warm(px(tlo, 20, 20)), wh = warm(px(thi, 20, 20));
    std::printf("    Mid-gray R − B: balance −2 %.4f, +2 %.4f\n", wl, wh);
    CHECK(wh > wl + 0.01f);
    // 100/0 or 0/100: the whole image in one color (highlights blue or shadows gold)
    const auto all_lo = toned(-2.5f), all_hi = toned(2.5f);
    const float* bl = px(all_lo, W - 40, 80);
    const float* dh = px(all_hi, 40, 80);
    std::printf("    100/0 bright %.4f %.4f %.4f; 0/100 dark %.4f %.4f %.4f\n", bl[0], bl[1], bl[2], dh[0], dh[1], dh[2]);
    CHECK(bl[2] > bl[0] * 1.1f);
    CHECK(dh[0] > dh[2] * 1.1f);
}

// Timing of bloom at viewfinder size (1440 × 1080, 25 µm per pixel): render time with and without bloom, output only.
TEST(bench_bloom) {
    constexpr int BW = 1440, BH = 1080;
    std::string err;
    if (!std::ifstream(std::string(kDir) + "/manifest.json")) SKIP("pack is missing");
    nlg::vk::Context ctx;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    nlg::preview::PreviewTables tables;
    CHECK_MSG(nlg::preview::load_from_directory(kDir, tables, err), err);
    {
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::OffscreenRenderer r(ctx, pass);
        std::vector<float> scene(size_t(BW) * BH * 3);
        for (int y = 0; y < BH; ++y)
            for (int x = 0; x < BW; ++x)
                for (int c = 0; c < 3; ++c)
                    scene[(size_t(y) * BW + x) * 3 + c] = D65[c] * (((x / 64 + y / 64) % 5 == 0) ? 6.0f : 0.1f);
        CHECK_MSG(r.set_input(scene, BW, BH, err), err);
        const uint16_t* half = nullptr;
        auto time = [&](float bloom) {
            nlg::preview::FilmSettings s = pass.defaults();
            s.bloom = bloom;
            pass.update(s);
            CHECK_MSG(r.render_half(half, err), err);  // warm-up, create targets
            const auto t0 = std::chrono::steady_clock::now();
            constexpr int N = 20;
            for (int i = 0; i < N; ++i) CHECK_MSG(r.render_half(half, err), err);  // without conversion on the CPU
            return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count() / N;
        };
        time(0.0f);  // ramp up the GPU clock
        double off = 1e9, on = 1e9;
        for (int k = 0; k < 4; ++k) {
            off = std::min(off, time(0.0f));
            on = std::min(on, time(1.0f));
        }
        std::printf("    %d × %d (best of 4 × 20): without bloom %.2f ms, with bloom %.2f ms, bloom costs %.2f ms\n",
                    BW, BH, off, on, on - off);
    }
    nlg::vk::destroy_context(ctx);
}
