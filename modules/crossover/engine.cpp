// Uniforms of the color crossover (modules/crossover/stage.glsl):
// [0] = (an, density offset shadows r, g, b), [1] = (density offset highlights r, g, b, 0).
// Hue → direction in RGB, then density per layer (red → cyan layer …). Negative (scan, print): more density in the
// layer → more of that color in the positive; slide: the other way round. Black-and-white paper: no color layers, off.
#include <algorithm>
#include <array>

#include "film/film_pass.h"
#include "film/hue.h"
#include "film/module.h"

namespace nlg::preview {

void pack_crossover(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int k = 0; k < 2; ++k)
        for (int i = 0; i < 4; ++i) v[k][i] = 0.0f;
    const PreviewTables& t = *frame.tables;
    if (t.kind == OutputKind::Paper || !(s.cross_shadow > 0.0f || s.cross_high > 0.0f)) return;
    auto hue_y1 = [](float deg) {  // hue → linear sRGB, brightness 1
        std::array<float, 3> c = hue_rgb(deg);
        const float y = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2];
        for (float& x : c) x /= std::max(y, 1e-3f);
        return c;
    };
    const float sign = t.kind == OutputKind::Projection ? -1.0f : 1.0f;
    auto offs = [&](float hue, float amount, float* out) {
        const auto c = hue_y1(hue);
        const float m = (c[0] + c[1] + c[2]) / 3.0f;
        for (int i = 0; i < 3; ++i)
            out[i] = sign * 0.12f * std::clamp(amount, 0.0f, 1.0f) * (c[i] - m) / std::max(m, 1e-3f);
    };
    v[0][0] = 1.0f;
    offs(s.cross_shadow_hue, s.cross_shadow, &v[0][1]);
    offs(s.cross_high_hue, s.cross_high, v[1]);
}

}  // namespace nlg::preview
