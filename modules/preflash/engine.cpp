// Uniforms of the pre-exposure (modules/preflash/stage.glsl): [0] = (on = amount > 0, 0, 0, 0), [1] = (flash XYZ, 0).
// Flash XYZ = amount · 0.18 · 2^ev · XYZ of a black body at light_cct_k (Y = 1, Planck curve after Krystek 1985). The
// viewfinder gets the camera image already white-balanced to D65: there the flash is adapted by D65 / scene white (von
// Kries in XYZ), so it keeps its color relative to the scene. Same as modules/preflash/lab.py.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"
#include "film/tables.h"

namespace nlg::preview {

namespace {
// XYZ (Y = 1) of a black body at t kelvin: CIE 1960 uv after Krystek (1985), then xy
void preflash_planck_xyz(double t, float out[3]) {
    const double u = (0.860117757 + 1.54118254e-4 * t + 1.28641212e-7 * t * t) /
                     (1.0 + 8.42420235e-4 * t + 7.08145163e-7 * t * t);
    const double v = (0.317398726 + 4.22806245e-5 * t + 4.20481691e-8 * t * t) /
                     (1.0 - 2.89741816e-5 * t + 1.61456053e-7 * t * t);
    const double d = 2.0 * u - 8.0 * v + 4.0;
    const double x = 3.0 * u / d, y = 2.0 * v / d;
    out[0] = static_cast<float>(x / y);
    out[1] = 1.0f;
    out[2] = static_cast<float>((1.0 - x - y) / y);
}
}  // namespace

void pack_preflash(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int k = 0; k < 2; ++k)
        for (int i = 0; i < 4; ++i) v[k][i] = 0.0f;
    const float amount = std::clamp(s.preflash_amount, kMin_preflash_amount, kMax_preflash_amount);
    if (!(amount > 0.0f)) return;
    const float ev = std::clamp(s.preflash_ev, kMin_preflash_ev, kMax_preflash_ev);
    const float cct = std::clamp(s.preflash_light_cct_k, kMin_preflash_light_cct_k, kMax_preflash_light_cct_k);
    float xyz[3];
    preflash_planck_xyz(cct, xyz);
    if (frame.camera_input && frame.tables) {  // viewfinder: camera image balanced to D65
        const float d65[3] = {0.95047f, 1.0f, 1.08883f};
        const auto& w = frame.tables->scene_white_xyz;
        for (int i = 0; i < 3; ++i) xyz[i] *= d65[i] / std::max(w[size_t(i)] / std::max(w[1], 1e-6f), 1e-6f);
    }
    const float y = amount * 0.18f * std::exp2(ev);
    v[0][0] = 1.0f;
    for (int i = 0; i < 3; ++i) v[1][i] = y * xyz[i];
}

}  // namespace nlg::preview
