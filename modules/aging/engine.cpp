// Uniforms of fading and yellowing (modules/aging/stage.glsl), formerly age and age2.x in the core
// (FilmPass::update): [0] = (an = fading > 0 ∨ yellowing > 0, fading, yellowing, 0);
// [1] = (share per dye cyan, magenta, yellow, 0) according to the storage (fade_light ≥ 0.5: in light).
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_aging(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int i = 0; i < 2; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float fade = std::clamp(s.fade, 0.0f, 1.0f), yellowing = std::clamp(s.yellowing, 0.0f, 1.0f);
    if (!(fade > 0.0f || yellowing > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = fade;
    v[0][2] = yellowing;
    // Stored in the dark, cyan and yellow go (red/magenta cast); in light, magenta goes (green/cyan cast)
    const bool light = s.fade_light >= 0.5f;
    v[1][0] = light ? 0.4f : 1.0f;   // Cyan
    v[1][1] = light ? 1.0f : 0.35f;  // Magenta
    v[1][2] = light ? 0.8f : 0.9f;   // yellow
}

}  // namespace nlg::preview
