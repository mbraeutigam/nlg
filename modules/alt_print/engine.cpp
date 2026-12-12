// Uniforms of the alternative print (modules/alt_print/stage.glsl): [0] = (on = amount > 0, amount, contrast / Dmax, 0),
// [1] = (paper r, g, b, 0), [2] = (log2(metal / paper) r, g, b, 0). kind 0 … 7 selects the process; a fractional kind
// mixes paper, log2(metal / paper) and Dmax of the two neighbouring processes linearly. Colors in linear sRGB, own choices
// (README), same as modules/alt_print/lab.py.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

namespace {
constexpr int kAltPrintKinds = 8;  // platinum, palladium, salt, vandyke, kallitype, chrysotype, albumen, lumen
constexpr float kPaper[kAltPrintKinds][3] = {
    {0.92f, 0.90f, 0.84f}, {0.92f, 0.90f, 0.84f}, {0.92f, 0.89f, 0.81f},
    {0.91f, 0.88f, 0.80f}, {0.92f, 0.90f, 0.83f}, {0.92f, 0.90f, 0.85f}, {0.90f, 0.85f, 0.68f},
    {0.92f, 0.91f, 0.89f}};
constexpr float kMetal[kAltPrintKinds][3] = {
    {0.026f, 0.028f, 0.034f}, {0.050f, 0.034f, 0.022f}, {0.085f, 0.038f, 0.022f},
    {0.040f, 0.020f, 0.010f}, {0.026f, 0.017f, 0.011f}, {0.070f, 0.030f, 0.085f}, {0.022f, 0.011f, 0.016f},
    {0.19f, 0.07f, 0.10f}};

// Luminance density of the metal at Dmax over the paper: log10(Y_paper / Y_metal)
float alt_print_dmax(int k) {
    auto y = [](const float* c) { return 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]; };
    return std::log10(y(kPaper[k]) / y(kMetal[k]));
}
}  // namespace

void pack_alt_print(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 3; ++k)
        for (int i = 0; i < 4; ++i) v[k][i] = 0.0f;
    const float amount = std::clamp(s.alt_print_amount, kMin_alt_print_amount, kMax_alt_print_amount);
    if (!(amount > 0.0f)) return;
    const float kind = std::clamp(s.alt_print_kind, kMin_alt_print_kind, kMax_alt_print_kind);
    const float contrast = std::clamp(s.alt_print_contrast, kMin_alt_print_contrast, kMax_alt_print_contrast);
    const int a = std::min(static_cast<int>(std::floor(kind)), kAltPrintKinds - 2);
    const float w = kind - static_cast<float>(a);
    v[0][0] = 1.0f;
    v[0][1] = amount;
    const float da = alt_print_dmax(a), db = alt_print_dmax(a + 1);
    v[0][2] = contrast / (da + (db - da) * w);
    for (int i = 0; i < 3; ++i) {
        const float la = std::log2(kMetal[a][i] / kPaper[a][i]);
        const float lb = std::log2(kMetal[a + 1][i] / kPaper[a + 1][i]);
        v[1][i] = kPaper[a][i] + (kPaper[a + 1][i] - kPaper[a][i]) * w;
        v[2][i] = la + (lb - la) * w;
    }
}

}  // namespace nlg::preview
