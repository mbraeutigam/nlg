// Uniforms of Newton's rings (modules/newton/stage.glsl):
// [0] = (on = amount > 0, visibility V, count, 0); [1] = (crop frame_w, frame_h, 0, 0);
// [2 … 5] per contact patch: (x, y as a fraction of the half frame, radius r_p (µm), 1 / (2R) (1/µm)).
// Patches from a fixed integer LCG seeded by the control seed (same in modules/newton/lab.py).
#include <algorithm>
#include <cmath>
#include <cstdint>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_newton(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 6; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float amount = std::clamp(s.newton_amount, kMin_newton_amount, kMax_newton_amount);
    if (!(amount > 0.0f)) return;
    const float count = std::round(std::clamp(s.newton_count, kMin_newton_count, kMax_newton_count));
    const float size_um = 1000.0f * std::clamp(s.newton_size_mm, kMin_newton_size_mm, kMax_newton_size_mm);
    const uint32_t seed = uint32_t(std::lround(std::clamp(s.newton_seed, kMin_newton_seed, kMax_newton_seed)));
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = count;
    v[1][0] = std::clamp(frame.frame_w, 1e-3f, 1.0f);
    v[1][1] = std::clamp(frame.frame_h, 1e-3f, 1.0f);
    uint32_t st = 12345u + 7919u * seed;
    auto next = [&st] {
        st = st * 1664525u + 1013904223u;
        return float(st >> 8) * (1.0f / 16777216.0f);
    };
    for (int i = 0; i < 4; ++i) {
        const float x = 0.75f * (2.0f * next() - 1.0f), y = 0.75f * (2.0f * next() - 1.0f);
        const float r = size_um * (0.6f + 0.4f * next());
        v[2 + i][0] = x;
        v[2 + i][1] = y;
        v[2 + i][2] = r;
        v[2 + i][3] = 12.0f * 0.550f / (2.0f * r * r);  // 1 / (2R) with R = r² / (12 · 0.55 µm)
    }
}

}  // namespace nlg::preview
