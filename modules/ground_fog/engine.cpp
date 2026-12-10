// Uniforms of the ground fog (modules/ground_fog/stage.glsl):
// [0] = (on = density > 0, horizon y_h in the upright image crop, β = density, thickness in units of the camera
//       height);
// [1] = (airlight in XYZ: white of the scene light with Y = 0.18 · 2^brightness, camera height
//       h_c = max(1 − y_h, 0.05));
// [2] = (cx, cy, c, 0): height in the upright crop y = cx · p.x + cy · p.y + c from the EXIF orientation (input
//       ground_fog.orientation) and the crop frame_w, frame_h.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"
#include "film/tables.h"

namespace nlg::preview {

void pack_ground_fog(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 3; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float density = std::clamp(s.ground_fog_density, kMin_ground_fog_density, kMax_ground_fog_density);
    if (!(density > 0.0f)) return;
    const float yh = std::clamp(s.ground_fog_horizon, kMin_ground_fog_horizon, kMax_ground_fog_horizon);
    v[0][0] = 1.0f;
    v[0][1] = yh;
    v[0][2] = density;
    v[0][3] = std::clamp(s.ground_fog_thickness, kMin_ground_fog_thickness, kMax_ground_fog_thickness);
    // Airlight: the fog scatters the light of the scene, so its color is the white of the scene light (from the pack;
    // the viewfinder gets the camera image already white-balanced to D65), like haze. Brightness: middle grey of the
    // scene (Y 0.18) times 2^brightness.
    const bool d65 = frame.camera_input || !frame.tables;
    const float w[3] = {d65 ? 0.95047f : frame.tables->scene_white_xyz[0], 1.0f,
                        d65 ? 1.08883f : frame.tables->scene_white_xyz[2]};
    const float wy = d65 ? 1.0f : std::max(frame.tables->scene_white_xyz[1], 1e-6f);
    const float y = 0.18f * std::exp2(std::clamp(s.ground_fog_brightness, kMin_ground_fog_brightness,
                                                 kMax_ground_fog_brightness));
    v[1][0] = y * w[0] / wy;
    v[1][1] = y;
    v[1][2] = y * w[2] / wy;
    v[1][3] = std::max(1.0f - yh, 0.05f);
    up_axis(frame, static_cast<int>(std::lround(frame.inputs[kModule_ground_fog].v[kInput_ground_fog_orientation])), v[2]);
}

}  // namespace nlg::preview
