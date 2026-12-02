// Uniforms of the color fringing (modules/fringe/stage.glsl):
// [0] = (an = strength > 0, strength clamp(strength, 0, 3), width as a fraction of the long side, threshold 0.18 · 2^EV),
// [1] = (mode: 0 highlights, 1 all edges, 0, 0), [2] = (color of the fringe: linear sRGB with brightness 1, 0).
#include <algorithm>
#include <array>
#include <cmath>

#include "film/film_pass.h"
#include "film/hue.h"
#include "film/module.h"

namespace nlg::preview {
namespace {

std::array<float, 3> hue_y1(float deg) {  // hue → linear sRGB, brightness 1
    std::array<float, 3> c = hue_rgb(deg);
    const float y = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2];
    for (float& v : c) v /= std::max(y, 1e-3f);
    return c;
}

}  // namespace

void pack_fringe(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    const float strength = std::clamp(s.fringe, 0.0f, 3.0f);
    v[0][0] = strength > 0.0f ? 1.0f : 0.0f;
    v[0][1] = strength;
    // Fraction of the long side (36 mm); a strength above 1 (up to 3) makes the fringe correspondingly wider: the color is
    // already full at the edge at 1, it only looks stronger if it reaches further
    const float width_um = std::clamp(s.fringe_width_um, kMin_fringe_width_um, kMax_fringe_width_um);
    v[0][2] = width_um * std::max(strength, 1.0f) / 36000.0f;
    // threshold > 0 and finite: smoothstep(th, 2 th) needs distinct edges
    v[0][3] = 0.18f * std::exp2(std::clamp(s.fringe_threshold_ev, kMin_fringe_threshold_ev, kMax_fringe_threshold_ev));
    v[1][0] = std::clamp(s.fringe_mode, kMin_fringe_mode, kMax_fringe_mode);
    v[1][1] = v[1][2] = v[1][3] = 0.0f;
    const auto fc = hue_y1(s.fringe_hue);
    for (int i = 0; i < 3; ++i) v[2][i] = fc[i];
    v[2][3] = 0.0f;
}

}  // namespace nlg::preview
