// Uniforms of the gum print (modules/gum_print/stage.glsl): [0] = (on = amount > 0, amount, mode = 0 gum bichromate,
// 1 bromoil (kind in (0.5, 1.5]), 2 carbon (kind > 1.5), number of coats n = round(c)), c = coats for gum bichromate,
// 1 for bromoil and carbon; [1] = (paper r, g, b, brush; 0 for carbon),
// [2] = (cos, sin of the brush direction, half width 0.5 / (c + 1) of the tone step, 0.25 · (coats − 1) for carbon),
// [3 + k] = coat k: (log2 transmission r, g, b of the pigment layer, threshold 1 − (k + 1) / (c + 1)).
// The thresholds follow the unrounded c, so a fractional coats value moves the tone steps continuously.
// Pigment: HSL (pigment hue, saturation and lightness by rank) → sRGB → linear. Same as modules/gum_print/lab.py.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

namespace {
constexpr float kGumPrintPaper[3] = {0.86f, 0.85f, 0.80f};
// HSL (saturation, lightness) of the coats by rank, for 1, 2 or 3 coats; bromoil ink and carbon tissue in the last rows
constexpr float kGumPrintCoat[5][3][2] = {{{0.55f, 0.25f}, {0.0f, 0.0f}, {0.0f, 0.0f}},
                                          {{0.60f, 0.50f}, {0.50f, 0.36f}, {0.0f, 0.0f}},
                                          {{0.60f, 0.60f}, {0.50f, 0.46f}, {0.40f, 0.38f}},
                                          {{0.35f, 0.12f}, {0.0f, 0.0f}, {0.0f, 0.0f}},
                                          {{0.45f, 0.05f}, {0.0f, 0.0f}, {0.0f, 0.0f}}};
constexpr float kGumPrintPi = 3.14159265358979f;
constexpr float kGumPrintCarbonExtra = 0.25f;

float gum_print_decode(float v) {
    return v <= 0.04045f ? v / 12.92f : std::pow((v + 0.055f) / 1.055f, 2.4f);
}

void gum_print_hsl(float hue_deg, float sat, float l, float* rgb) {
    const float h = std::fmod(hue_deg, 360.0f) / 60.0f;
    const float c = (1.0f - std::fabs(2.0f * l - 1.0f)) * sat;
    const float x = c * (1.0f - std::fabs(std::fmod(h, 2.0f) - 1.0f));
    const float m = l - 0.5f * c;
    float r = 0.0f, g = 0.0f, b = 0.0f;
    if (h < 1.0f) {
        r = c;
        g = x;
    } else if (h < 2.0f) {
        r = x;
        g = c;
    } else if (h < 3.0f) {
        g = c;
        b = x;
    } else if (h < 4.0f) {
        g = x;
        b = c;
    } else if (h < 5.0f) {
        r = x;
        b = c;
    } else {
        r = c;
        b = x;
    }
    rgb[0] = std::log2(gum_print_decode(r + m));
    rgb[1] = std::log2(gum_print_decode(g + m));
    rgb[2] = std::log2(gum_print_decode(b + m));
}
}  // namespace

void pack_gum_print(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 6; ++k)
        for (int i = 0; i < 4; ++i) v[k][i] = 0.0f;
    const float amount = std::clamp(s.gum_print_amount, kMin_gum_print_amount, kMax_gum_print_amount);
    if (!(amount > 0.0f)) return;
    const float kind = std::clamp(s.gum_print_kind, kMin_gum_print_kind, kMax_gum_print_kind);
    const int mode = kind > 1.5f ? 2 : kind > 0.5f ? 1 : 0;  // gum bichromate, bromoil, carbon
    const float cf = mode ? 1.0f : std::clamp(s.gum_print_coats, kMin_gum_print_coats, kMax_gum_print_coats);
    const int n = static_cast<int>(std::floor(cf + 0.5f));
    const float hue = std::clamp(s.gum_print_pigment, kMin_gum_print_pigment, kMax_gum_print_pigment);
    const float angle =
        std::clamp(s.gum_print_angle_deg, kMin_gum_print_angle_deg, kMax_gum_print_angle_deg) * kGumPrintPi / 180.0f;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = static_cast<float>(mode);
    v[0][3] = static_cast<float>(n);
    for (int c = 0; c < 3; ++c) v[1][c] = kGumPrintPaper[c];
    v[1][3] = mode == 2 ? 0.0f : std::clamp(s.gum_print_brush, kMin_gum_print_brush, kMax_gum_print_brush);
    v[2][0] = std::cos(angle);
    v[2][1] = std::sin(angle);
    v[2][2] = 0.5f / (cf + 1.0f);
    // carbon: each further tissue in register adds 0.25 · tone² (deeper shadows)
    if (mode == 2)
        v[2][3] = kGumPrintCarbonExtra *
                  (std::clamp(s.gum_print_coats, kMin_gum_print_coats, kMax_gum_print_coats) - 1.0f);
    const int row = mode == 2 ? 4 : mode == 1 ? 3 : n - 1;
    for (int k = 0; k < n; ++k) {
        gum_print_hsl(hue, kGumPrintCoat[row][k][0], kGumPrintCoat[row][k][1], v[3 + k]);
        v[3 + k][3] = 1.0f - static_cast<float>(k + 1) / (cf + 1.0f);
    }
}

}  // namespace nlg::preview
