// Uniforms of the light rays (modules/light_rays/stage.glsl): [0] = (on = amount > 0, amount, threshold, length),
// [1] = (sun position in uv of the scene image, 0, 0). The sun is given in the upright image crop (sun_x, sun_y); the
// EXIF orientation comes from the input haze.orientation, which the app sets in the development and the viewfinder
// (light_rays has no input of its own). Same as modules/light_rays/lab.py.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

// Position in the scene image (uv) of the point (x, y) of the upright image crop (0 … 1, y down), for the EXIF
// orientation o (1, 3, 6, 8; others as 1); the inverse of up_axis for both axes
static void light_rays_scene_uv(float x, float y, int o, float fw, float fh, float out[2]) {
    if (o == 3) {
        out[0] = 0.5f - (x - 0.5f) * fw, out[1] = 0.5f - (y - 0.5f) * fh;
    } else if (o == 6) {  // top of the photo at the left of the image, right of the photo at the top
        out[0] = 0.5f + (y - 0.5f) * fw, out[1] = 0.5f - (x - 0.5f) * fh;
    } else if (o == 8) {  // top of the photo at the right of the image, right of the photo at the bottom
        out[0] = 0.5f - (y - 0.5f) * fw, out[1] = 0.5f + (x - 0.5f) * fh;
    } else {
        out[0] = 0.5f + (x - 0.5f) * fw, out[1] = 0.5f + (y - 0.5f) * fh;
    }
}

void pack_light_rays(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 2; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float amount = std::clamp(s.light_rays_amount, kMin_light_rays_amount, kMax_light_rays_amount);
    if (!(amount > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::clamp(s.light_rays_threshold, kMin_light_rays_threshold, kMax_light_rays_threshold);
    v[0][3] = std::clamp(s.light_rays_length, kMin_light_rays_length, kMax_light_rays_length);
    const int o = static_cast<int>(std::lround(frame.inputs[kModule_haze].v[kInput_haze_orientation]));
    light_rays_scene_uv(std::clamp(s.light_rays_sun_x, kMin_light_rays_sun_x, kMax_light_rays_sun_x),
                        std::clamp(s.light_rays_sun_y, kMin_light_rays_sun_y, kMax_light_rays_sun_y), o,
                        std::clamp(frame.frame_w, 1e-3f, 1.0f), std::clamp(frame.frame_h, 1e-3f, 1.0f), v[1]);
}

}  // namespace nlg::preview
