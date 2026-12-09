// Uniforms of the slide projection (modules/projector/stage.glsl):
// [0] = (on = amount > 0, amount, hotspot h = hotspot · amount, 0); [1] = (gain r, g, b of the lamp, 0);
// [2] = (crop frame_w, frame_h, 0, 0).
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

namespace {

// ln of the white of a Planck radiator at 3200 K relative to D65 in linear sRGB, luminance 1 (LAMP_LOG_GAIN in lab.py)
constexpr float kProjectorLampLogGain[3] = {0.51024f, -0.13894f, -1.12460f};

}  // namespace

void pack_projector(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 3; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float amount = std::clamp(s.projector_amount, kMin_projector_amount, kMax_projector_amount);
    if (!(amount > 0.0f)) return;
    const float hotspot = std::clamp(s.projector_hotspot, kMin_projector_hotspot, kMax_projector_hotspot);
    const float warmth = std::clamp(s.projector_warmth, kMin_projector_warmth, kMax_projector_warmth);
    // Incomplete adaptation: the share amount · warmth of the lamp color remains; luminance stays 1
    float g[3];
    for (int i = 0; i < 3; ++i) g[i] = std::exp(amount * warmth * kProjectorLampLogGain[i]);
    const float y = 0.2126f * g[0] + 0.7152f * g[1] + 0.0722f * g[2];
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = hotspot * amount;
    v[1][0] = g[0] / y;
    v[1][1] = g[1] / y;
    v[1][2] = g[2] / y;
    v[2][0] = std::clamp(frame.frame_w, 1e-3f, 1.0f);
    v[2][1] = std::clamp(frame.frame_h, 1e-3f, 1.0f);
}

}  // namespace nlg::preview
