// Strength of the preset (docs/27 §7): full film unchanged, 0 % neutral with the same mid-gray, smooth transition.
#include <algorithm>
#include <cmath>
#include <fstream>

#include "film/film_pass.h"
#include "nlg_test.h"
#include "vk/context.h"

namespace {

const char* kRoot = "/data/local/tmp/nlg_data/pack_ref/";

// Scene (XYZ): row 0 gray ramp Y = 0.18 · 2^(i/4 − 6) (i = 24 → mid-gray), rows 1–3 colors
constexpr int W = 40, H = 4, kGreyIndex = 24;
const float D65[3] = {0.9505f, 1.0f, 1.089f};

std::vector<float> scene() {
    std::vector<float> xyz(size_t(W) * H * 3);
    for (int x = 0; x < W; ++x) {
        const float y = 0.18f * std::exp2(float(x) / 4.0f - 6.0f);
        for (int c = 0; c < 3; ++c) xyz[size_t(x) * 3 + c] = D65[c] * y;
        // Colors: red, green, blue-like in XYZ, the same brightness ramp
        const float rgbish[3][3] = {{0.41f, 0.21f, 0.02f}, {0.36f, 0.72f, 0.12f}, {0.18f, 0.07f, 0.95f}};
        for (int r = 1; r < H; ++r)
            for (int c = 0; c < 3; ++c) xyz[(size_t(r) * W + x) * 3 + c] = rgbish[r - 1][c] * y * 2.0f;
    }
    return xyz;
}

float srgb(float v) { v = std::max(v, 0.0f); return v <= 0.0031308f ? 12.92f * v : 1.055f * std::pow(v, 1.0f / 2.4f) - 0.055f; }
float lum(const std::vector<float>& o, int x, int y) {
    const float* p = &o[(size_t(y) * W + x) * 3];
    return 0.2126f * p[0] + 0.7152f * p[1] + 0.0722f * p[2];
}

}  // namespace

TEST(strength_full_zero_monotonic) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    for (const char* name : {"warm400_neutral", "warm400_abzug", "cinemanight400_cinema", "bwneutral400_baryt"}) {
        const std::string dir = std::string(kRoot) + name;
        if (!std::ifstream(dir + "/manifest.json")) {
            ::nlg::test::skip(std::string(name) + " is missing");
            continue;
        }
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(dir, tables, err), err);
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::OffscreenRenderer r(ctx, pass);
        CHECK_MSG(r.set_input(scene(), W, H, err), err);
        auto render = [&](float strength) {
            nlg::preview::FilmSettings s = pass.defaults();
            s.grain = 0.0f;  // without grain: values comparable
            s.strength = strength;
            pass.update(s);
            std::vector<float> out;
            CHECK_MSG(r.render(out, err), err);
            return out;
        };
        const auto base = [&] {  // as before: default values without strength field
            nlg::preview::FilmSettings s = pass.defaults();
            s.grain = 0.0f;
            pass.update(s);
            std::vector<float> out;
            CHECK_MSG(r.render(out, err), err);
            return out;
        }();
        const auto full = render(1.0f), zero = render(0.0f);
        // 100 % bit-identical to the previous output
        bool same = full.size() == base.size();
        for (size_t i = 0; same && i < full.size(); ++i) same = full[i] == base[i];
        CHECK_MSG(same, std::string(name) + ": 100 % differs");
        // 0 %: mid-gray as bright as in the film (± 2 %), gray neutral (channels ± 2 %)
        const float gf = lum(full, kGreyIndex, 0), gz = lum(zero, kGreyIndex, 0);
        const float* p = &zero[size_t(kGreyIndex) * 3];
        const float spread = (std::max({p[0], p[1], p[2]}) - std::min({p[0], p[1], p[2]})) / std::max(gz, 1e-6f);
        std::printf("    %-22s Mid-gray film %.4f, neutral %.4f, color cast neutral %.3f\n", name, gf, gz, spread);
        CHECK_MSG(std::fabs(gz / gf - 1.0f) < 0.02f, std::string(name) + ": mid-gray jumps");
        CHECK_MSG(spread < 0.02f, std::string(name) + ": reference not neutral");
        // Uniform: mean distance to the reference (encoded) grows roughly linearly with the strength
        double prev = -1.0;
        double at[9]{};
        for (int k = 0; k <= 8; ++k) {  // up to 200 %
            const auto o = render(0.25f * k);
            double d = 0.0;
            for (size_t i = 0; i < o.size(); ++i) d += std::fabs(srgb(o[i]) - srgb(zero[i]));
            at[k] = d / double(o.size());
            CHECK_MSG(at[k] >= prev - 1e-6, std::string(name) + ": not monotonic");
            prev = at[k];
        }
        std::printf("    %-22s Distance 0/25/50/75/100/150/200 %%: %.4f %.4f %.4f %.4f %.4f %.4f %.4f\n", name, at[0], at[1], at[2], at[3], at[4], at[6], at[8]);
        CHECK_MSG(std::fabs(at[2] / std::max(at[4], 1e-9) - 0.5) < 0.05, std::string(name) + ": 50 % not in the middle");
        // Above 100 %: look amplified, 200 % clearly further from the reference (clipping at 0 and 1 slows it a little)
        CHECK_MSG(at[8] > 1.5 * at[4], std::string(name) + ": 200 % barely stronger");
    }
    nlg::vk::destroy_context(ctx);
}

// MOD-05: the gray reference of the strength is measured without position-dependent print modules. Autochrome with
// 300 µm grains at 79 µm per pixel (456 px on 36 mm, mosaic visible in the film): at 0 % a uniform mid-gray scene stays uniform; before,
// the gray reference went through the mosaic and the carbon gaps darkened the neutral image.
TEST(strength_zero_hides_autochrome_mosaic) {
    const std::string dir = std::string(kRoot) + "warm400_neutral";
    if (!std::ifstream(dir + "/manifest.json")) {
        ::nlg::test::skip("warm400_neutral is missing");
        return;
    }
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(dir, tables, err), err);
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        constexpr int N = 456;  // 36 mm / 456 px = 79 µm per pixel
        nlg::preview::OffscreenRenderer r(ctx, pass);
        std::vector<float> grey(size_t(N) * N * 3);
        for (size_t i = 0; i < grey.size(); ++i) grey[i] = D65[i % 3] * 0.18f;
        CHECK_MSG(r.set_input(grey, N, N, err), err);
        auto spread = [&](float strength) {
            nlg::preview::FilmSettings s = pass.defaults();
            s.grain = 0.0f;
            s.autochrome_amount = 1.0f;
            s.autochrome_grain_um = 300.0f;
            s.strength = strength;
            pass.update(s);
            std::vector<float> out;
            CHECK_MSG(r.render(out, err), err);
            float lo = 1e9f, hi = -1e9f;
            double sum = 0.0;
            for (size_t i = 0; i + 2 < out.size(); i += 3) {
                const float l = 0.2126f * out[i] + 0.7152f * out[i + 1] + 0.0722f * out[i + 2];
                lo = std::min(lo, l);
                hi = std::max(hi, l);
                sum += l;
            }
            return (hi - lo) / float(std::max(sum / double(out.size() / 3), 1e-6));
        };
        const float film = spread(1.0f), zero = spread(0.0f);
        std::printf("    luminance spread: film %.3f, 0 %% %.4f\n", film, zero);
        CHECK_MSG(film > 0.2f, "no mosaic in the film");
        CHECK_MSG(zero < 0.01f, "mosaic in the neutral reference");
    }
    nlg::vk::destroy_context(ctx);
}
