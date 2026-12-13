// Uniforms of the distortion (modules/distortion/stage.glsl): [0] = (on = amount or shift ≠ 0, k = 0.25 · amount, kind,
// th), [1] = (shift s.x, s.y, shift on, 0). Without amount the kind is 0 (shift alone); without shift [1] is 0.
// kind 0 … 3 (rounded); th = |amount| · 80° in radians, the half-diagonal field angle of the scene for kind > 0
// (0 for kind 0, so the uniforms of kind 0 stay as before).
// The fill scale depends on the aspect ratio of the scene image and is computed in the shader (lens_aspect()).
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

// Convergence per long side of the scene at |shift| = 1: tan(30°) / 0.72, a tilt of 30° with a lens of 26 mm on 36 mm
constexpr float kShiftMax = 0.8f;

void pack_distortion(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 2; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float sv = std::clamp(s.distortion_shift_v, kMin_distortion_shift_v, kMax_distortion_shift_v);
    const float sh = std::clamp(s.distortion_shift_h, kMin_distortion_shift_h, kMax_distortion_shift_h);
    if (sv != 0.0f || sh != 0.0f) {
        float ax[3];  // height in the upright photo: (ax[0], ax[1]) points down in the scene image, along one axis
        up_axis(frame, static_cast<int>(std::lround(frame.inputs[kModule_distortion].v[kInput_distortion_orientation])), ax);
        const float dx = ax[0] > 0.0f ? 1.0f : ax[0] < 0.0f ? -1.0f : 0.0f;
        const float dy = ax[1] > 0.0f ? 1.0f : ax[1] < 0.0f ? -1.0f : 0.0f;
        v[0][0] = 1.0f;
        v[1][0] = kShiftMax * (sh * dy - sv * dx);  // up = (−dx, −dy), right of the photo = (dy, −dx)
        v[1][1] = kShiftMax * (-sh * dx - sv * dy);
        v[1][2] = 1.0f;
    }
    const float amount = std::clamp(s.distortion_amount, kMin_distortion_amount, kMax_distortion_amount);
    if (amount == 0.0f) return;
    v[0][0] = 1.0f;
    v[0][1] = 0.25f * amount;
    const int kind = static_cast<int>(std::lround(std::clamp(s.distortion_kind, kMin_distortion_kind, kMax_distortion_kind)));
    if (kind == 0) return;
    v[0][2] = static_cast<float>(kind);
    v[0][3] = std::fabs(amount) * 80.0f * 3.14159265f / 180.0f;
}

}  // namespace nlg::preview
