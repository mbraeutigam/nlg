// Uniforms of the atmospheric haze (modules/haze/stage.glsl):
// [0] = (on = density > 0, horizon y_h in the upright image crop, 0, 0);
// [1] = (airlight in linear sRGB: white of the scene light with Y = 0.18 · 2^airlight, 0);
// [2] = (β per channel = density · (550 / λ)^blue with λ = 610, 550, 465 nm, 0);
// [3] = (cx, cy, c, 0): height in the upright crop y = cx · p.x + cy · p.y + c from the EXIF orientation (input
//       haze.orientation) and the crop frame_w, frame_h.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"
#include "film/tables.h"

namespace nlg::preview {

void pack_haze(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 4; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float density = std::clamp(s.haze_density, kMin_haze_density, kMax_haze_density);
    if (!(density > 0.0f)) return;
    v[0][0] = 1.0f;
    v[0][1] = std::clamp(s.haze_horizon, kMin_haze_horizon, kMax_haze_horizon);
    // Airlight: the air scatters the light of the scene, so its color is the white of the scene light (from the pack;
    // the viewfinder gets the camera image already white-balanced to D65). Brightness: middle grey of the scene (Y 0.18
    // exposes the film to its middle grey at EV 0) times 2^airlight.
    const bool d65 = frame.camera_input || !frame.tables;
    const float w[3] = {d65 ? 0.95047f : frame.tables->scene_white_xyz[0], 1.0f,
                        d65 ? 1.08883f : frame.tables->scene_white_xyz[2]};
    const float wy = d65 ? 1.0f : std::max(frame.tables->scene_white_xyz[1], 1e-6f);
    const float y = 0.18f * std::exp2(std::clamp(s.haze_airlight, kMin_haze_airlight, kMax_haze_airlight));
    // XYZ → linear sRGB (rows; the 4-decimal matrix of film_common.glsl and the lab)
    constexpr float m[3][3] = {{3.2406f, -1.5372f, -0.4986f}, {-0.9689f, 1.8758f, 0.0415f}, {0.0557f, -0.2040f, 1.0570f}};
    const float x[3] = {y * w[0] / wy, y, y * w[2] / wy};
    const float k = std::clamp(s.haze_blue, kMin_haze_blue, kMax_haze_blue);
    const float lambda[3] = {610.0f, 550.0f, 465.0f};
    for (int c = 0; c < 3; ++c) {
        v[1][c] = m[c][0] * x[0] + m[c][1] * x[1] + m[c][2] * x[2];
        v[2][c] = density * std::pow(550.0f / lambda[c], k);
    }
    // Up axis: the film pass runs on the unrotated image (sensor orientation), the photo is turned upright only at the
    // output (EXIF orientation 1, 3, 6, 8; others as 1)
    const float fw = std::clamp(frame.frame_w, 1e-3f, 1.0f), fh = std::clamp(frame.frame_h, 1e-3f, 1.0f);
    const int o = static_cast<int>(std::lround(frame.inputs[kModule_haze].v[kInput_haze_orientation]));
    float cx = 0.0f, cy = 1.0f / fh, c = 0.5f - 0.5f / fh;                        // 1: top of the photo at the top
    if (o == 3) cx = 0.0f, cy = -1.0f / fh, c = 0.5f + 0.5f / fh;                 // 180°: top at the bottom
    else if (o == 6) cx = 1.0f / fw, cy = 0.0f, c = 0.5f - 0.5f / fw;             // 90° clockwise: top at the left
    else if (o == 8) cx = -1.0f / fw, cy = 0.0f, c = 0.5f + 0.5f / fw;            // 90° counterclockwise: top at the right
    v[3][0] = cx;
    v[3][1] = cy;
    v[3][2] = c;
}

}  // namespace nlg::preview
