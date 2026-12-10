// Uniforms of the vignette (modules/vignette/stage.glsl):
// [0] = (on, ev, shape 1 + 2 · clamp(shape, 0, 1), 0), [1] = (frame_w, frame_h, 0, 0) with the image crop from
// ModuleFrame (format, zoom; in the viewfinder the same crop as in the photo).
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_vignette(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    v[0][0] = std::isfinite(s.vignette_ev) && s.vignette_ev != 0.0f ? 1.0f : 0.0f;  // NaN: off (MOD-15)
    v[0][1] = std::clamp(s.vignette_ev, kMin_vignette_ev, kMax_vignette_ev);  // exp2 stays finite
    v[0][2] = 1.0f + 2.0f * std::clamp(s.vignette_shape, 0.0f, 1.0f);
    v[0][3] = 0.0f;
    v[1][0] = std::clamp(frame.frame_w, 1e-3f, 1.0f);
    v[1][1] = std::clamp(frame.frame_h, 1e-3f, 1.0f);
    v[1][2] = 0.0f;
    v[1][3] = 0.0f;
}

}  // namespace nlg::preview
