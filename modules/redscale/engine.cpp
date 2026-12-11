// Uniforms of the redscale (modules/redscale/stage.glsl): [0] = (on = amount > 0, 0, 0, 0),
// [1] = (k_r − 1, k_g − 1, k_b − 1, 0), k = 2^(amount · (log2 T + ev)) per band. T = transmission in front of the layer
// when exposed through the base, divided by the transmission in front of it at normal loading (README). Same as
// modules/redscale/lab.py.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

namespace {
constexpr double kRedscaleScatter = 0.7;      // neutral transmission of one emulsion layer (scattering by the grains)
constexpr double kRedscaleHalideBlue = 0.3;   // blue transmission of a red- or green-sensitive layer (own blue absorption)
constexpr double kRedscaleYellowD = 1.0;      // blue density of the yellow filter layer
constexpr double kRedscaleAntiHalationD = 0.5;  // neutral density of base and anti-halation layer

// log2 of T per band (R, G, B): reversed loading / normal loading
void redscale_log2_t(double out[3]) {
    const double ah = std::pow(10.0, -kRedscaleAntiHalationD);
    const double yellow = std::pow(10.0, -kRedscaleYellowD);
    const double hb = kRedscaleScatter * kRedscaleHalideBlue;
    const double rev[3] = {ah, ah * kRedscaleScatter, ah * hb * hb * yellow};
    const double norm[3] = {kRedscaleScatter * kRedscaleScatter, kRedscaleScatter, 1.0};
    for (int i = 0; i < 3; ++i) out[i] = std::log2(rev[i] / norm[i]);
}
}  // namespace

void pack_redscale(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 2; ++k)
        for (int i = 0; i < 4; ++i) v[k][i] = 0.0f;
    const float amount = std::clamp(s.redscale_amount, kMin_redscale_amount, kMax_redscale_amount);
    if (!(amount > 0.0f)) return;
    const float ev = std::clamp(s.redscale_ev, kMin_redscale_ev, kMax_redscale_ev);
    double lt[3];
    redscale_log2_t(lt);
    v[0][0] = 1.0f;
    for (int i = 0; i < 3; ++i) v[1][i] = static_cast<float>(std::exp2(double(amount) * (lt[i] + double(ev))) - 1.0);
}

}  // namespace nlg::preview
