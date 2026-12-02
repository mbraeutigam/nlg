// Uniforms of the highlights (modules/highlights/stage.glsl): [0] = (on = amount ≠ 0, k = 0.3 · clamp(amount, −3, 3),
// 0, 0). Formerly out_kind.w in the core (FilmPass::update).
#include <algorithm>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

namespace {
constexpr float kHighlightsGain = 0.3f;  // highlights: bend k per step (±3 → ±0.9, curve stays increasing)
}

void pack_highlights(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 4; ++k) v[0][k] = 0.0f;
    const float k = kHighlightsGain * std::clamp(s.highlights, -3.0f, 3.0f);
    if (k == 0.0f) return;
    v[0][0] = 1.0f;
    v[0][1] = k;
}

}  // namespace nlg::preview
