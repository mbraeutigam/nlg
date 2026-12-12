// Uniforms of the anthotype (modules/anthotype/stage.glsl): [0] = (on = amount > 0, amount, sun, 0),
// [1] = (paper r, g, b, 0), [2] = (log2(dye / paper) r, g, b, 0). kind selects the dye; a fractional kind mixes paper
// and log2(dye / paper) of the two neighbouring dyes linearly. Colors in linear sRGB, own choices (README), same as
// modules/anthotype/lab.py.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

namespace {
constexpr int kAnthotypeKinds = 5;  // beetroot, turmeric, spinach, blueberry, diazo
constexpr float kPaper[kAnthotypeKinds][3] = {
    {0.88f, 0.86f, 0.80f}, {0.88f, 0.86f, 0.80f}, {0.88f, 0.86f, 0.80f}, {0.88f, 0.86f, 0.80f},
    {0.87f, 0.87f, 0.85f}};
constexpr float kDye[kAnthotypeKinds][3] = {
    {0.40f, 0.10f, 0.20f}, {0.62f, 0.42f, 0.04f}, {0.12f, 0.22f, 0.05f}, {0.20f, 0.09f, 0.32f},
    {0.07f, 0.045f, 0.22f}};
}  // namespace

void pack_anthotype(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 3; ++k)
        for (int i = 0; i < 4; ++i) v[k][i] = 0.0f;
    const float amount = std::clamp(s.anthotype_amount, kMin_anthotype_amount, kMax_anthotype_amount);
    if (!(amount > 0.0f)) return;
    const float kind = std::clamp(s.anthotype_kind, kMin_anthotype_kind, kMax_anthotype_kind);
    const int a = std::min(static_cast<int>(std::floor(kind)), kAnthotypeKinds - 1);
    const int b = std::min(a + 1, kAnthotypeKinds - 1);
    const float w = kind - static_cast<float>(a);
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.anthotype_sun, kMin_anthotype_sun, kMax_anthotype_sun);
    for (int i = 0; i < 3; ++i) {
        const float la = std::log2(kDye[a][i] / kPaper[a][i]);
        const float lb = std::log2(kDye[b][i] / kPaper[b][i]);
        v[1][i] = kPaper[a][i] + (kPaper[b][i] - kPaper[a][i]) * w;
        v[2][i] = la + (lb - la) * w;
    }
}

}  // namespace nlg::preview
