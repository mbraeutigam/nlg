// Uniforms of dust and scratches (modules/dust/stage.glsl), formerly dust in the core (FilmPass::update):
// [0] = (an = dust > 0 ∨ scratches > 0, dust 0 … 1, size (µm), scratches 0 … 1);
// [1] = (light = output is not a slide, upright photo turned by 90° (input dust.orientation, EXIF 5 to 8), 0, 0): dust from the negative becomes light, on the slide dark.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_dust(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 2; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float dust = std::clamp(s.dust, 0.0f, 1.0f), scratches = std::clamp(s.scratches, 0.0f, 1.0f);
    if (!(dust > 0.0f || scratches > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = dust;
    v[0][2] = std::clamp(s.dust_um, kMin_dust_size_um, kMax_dust_size_um);  // radius > 0, at most the cell (600 µm)
    v[0][3] = scratches;
    v[1][0] = frame.tables->kind == OutputKind::Projection ? 0.0f : 1.0f;  // slide: dust dark, from the negative: light
    v[1][1] = std::lround(frame.inputs[kModule_dust].v[kInput_dust_orientation]) >= 5 ? 1.0f : 0.0f;
}

}  // namespace nlg::preview
