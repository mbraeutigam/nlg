// Uniforms of the motion blur (modules/motion_blur/stage.glsl):
// [0] = (on = length > 0, flash share at the end of the path, parallax 0 … 1, 0);
// [1] = (length · cos(angle), length · sin(angle) as a fraction of the long side, 0, 0).
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

void pack_motion_blur(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int i = 0; i < 2; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float length = std::clamp(s.motion_blur_length, kMin_motion_blur_length, kMax_motion_blur_length);
    if (!(length > 0.0f)) return;
    const float a = std::clamp(s.motion_blur_angle, kMin_motion_blur_angle, kMax_motion_blur_angle) * 3.14159265f / 180.0f;
    v[0][0] = 1.0f;
    v[0][1] = std::clamp(s.motion_blur_flash, kMin_motion_blur_flash, kMax_motion_blur_flash);
    v[0][2] = std::clamp(s.motion_blur_parallax, kMin_motion_blur_parallax, kMax_motion_blur_parallax);
    v[1][0] = length * std::cos(a);
    v[1][1] = length * std::sin(a);
}

}  // namespace nlg::preview
