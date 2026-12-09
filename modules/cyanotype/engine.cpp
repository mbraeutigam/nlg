// Uniforms of the cyanotype (modules/cyanotype/stage.glsl): [0] = (on = amount > 0, amount, contrast / kDmax, 0),
// [1] = (paper r, g, b, 0), [2] = (log2(blue / paper) r, g, b, 0). Paper and blue at Dmax mixed toward the tea-toned
// colors with tea. Colors in linear sRGB, own choices (README), same as modules/cyanotype/lab.py.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

namespace {
constexpr float kCyanotypeDmax = 1.4f;  // luminance density of the blue at Dmax over the paper (≈ 1.38)
constexpr float kPaper[3] = {0.94f, 0.93f, 0.89f};
constexpr float kBlue[3] = {0.007f, 0.038f, 0.141f};
constexpr float kTeaPaper[3] = {0.85f, 0.76f, 0.58f};
constexpr float kTeaDark[3] = {0.045f, 0.028f, 0.042f};
}  // namespace

void pack_cyanotype(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 3; ++k)
        for (int i = 0; i < 4; ++i) v[k][i] = 0.0f;
    const float amount = std::clamp(s.cyanotype_amount, kMin_cyanotype_amount, kMax_cyanotype_amount);
    if (!(amount > 0.0f)) return;
    const float contrast = std::clamp(s.cyanotype_contrast, kMin_cyanotype_contrast, kMax_cyanotype_contrast);
    const float tea = std::clamp(s.cyanotype_tea, kMin_cyanotype_tea, kMax_cyanotype_tea);
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = contrast / kCyanotypeDmax;
    for (int i = 0; i < 3; ++i) {
        const float paper = kPaper[i] + (kTeaPaper[i] - kPaper[i]) * tea;
        const float blue = kBlue[i] + (kTeaDark[i] - kBlue[i]) * tea;
        v[1][i] = paper;
        v[2][i] = std::log2(blue / paper);
    }
}

}  // namespace nlg::preview
