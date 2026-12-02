// Light sources, bloom and viewfinder bokeh as a module: uniforms (modules/scene_optics/stage.glsl), prescaling of the
// texture and factory of the prepass SceneOptics (prepass/scene_optics.cpp: scene_optics_src → bokeh → blocks,
// texture scene_optics_light). [0] = (on = texture bound, prescale, 0, 0). The prepass binds its result only as long
// as it draws something (light sources, bloom or visible bokeh); otherwise the film reads the scene light itself.
#include <algorithm>
#include <cmath>
#include <memory>

#include "film/film_pass.h"
#include "film/module.h"
#include "prepass/scene_optics.h"
#include "film/prepass.h"

namespace nlg::preview {

// Prescaling of the texture (fp16): camera image with brightening (viewfinder) by 2^EV so that dark values do not
// become subnormal (blue spots in the dark viewfinder, 2026-11-20); otherwise 1 (bit-identical to before).
float optics_prescale(const FilmSettings& s) {
    return s.camera_input && s.ev > 0.0f ? std::exp2(std::min(s.ev, 12.0f)) : 1.0f;
}

void pack_scene_optics(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    v[0][0] = frame.textures[kModuleTex_scene_optics_light].bound ? 1.0f : 0.0f;
    v[0][1] = optics_prescale(s);  // also when unbound: scene_optics_src reads it when writing the texture
    v[0][2] = 0.0f;
    v[0][3] = 0.0f;
}

std::unique_ptr<Prepass> make_prepass_scene_optics(const vk::Context& ctx, FilmPass& film) {
    return std::make_unique<SceneOptics>(ctx, film);
}

}  // namespace nlg::preview
