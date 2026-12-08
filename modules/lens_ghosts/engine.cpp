// Uniforms of the lens ghosts (modules/lens_ghosts/stage.glsl):
// [0] = (on = amount > 0, 0, 0, 0);
// [1 + k] = (tint of ghost k in linear sRGB incl. amount, disk radius as a fraction of the long side), k = 0 … 4.
// Tint = R_a(λ) · R_b(λ) of the two reflecting surfaces: quarter-wave MgF2 layer (n 1.38) on glass (n 1.7) with its own
// design wavelength, mixed towards bare glass by `coating`; scaled so that a ghost of bare glass has 1 % of the light.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {
namespace {

constexpr float kLensGhostsLambdaUm[3] = {0.610f, 0.545f, 0.465f};  // wavelength per channel (R, G, B)
// Per ghost: design wavelengths (µm) of the two coated surfaces and disk radius relative to the others
constexpr float kLensGhostsGhost[5][3] = {
    {0.53f, 0.53f, 1.0f}, {0.40f, 0.75f, 1.4f}, {0.55f, 0.55f, 0.6f}, {0.45f, 0.66f, 0.5f}, {0.50f, 0.56f, 1.8f}};
constexpr float kLensGhostsN1 = 1.38f, kLensGhostsN2 = 1.7f;

// Reflectance of one surface at normal incidence (thin film, Hecht): coated, mixed towards bare glass by `coating`
float lens_ghosts_surface_r(float lam, float lam0, float coating) {
    const float r01 = (1.0f - kLensGhostsN1) / (1.0f + kLensGhostsN1);
    const float r12 = (kLensGhostsN1 - kLensGhostsN2) / (kLensGhostsN1 + kLensGhostsN2);
    const float c = 2.0f * r01 * r12 * std::cos(3.14159265f * lam0 / lam);
    const float rc = (r01 * r01 + r12 * r12 + c) / (1.0f + r01 * r01 * r12 * r12 + c);
    const float rb = (kLensGhostsN2 - 1.0f) * (kLensGhostsN2 - 1.0f) / ((kLensGhostsN2 + 1.0f) * (kLensGhostsN2 + 1.0f));
    return rc + coating * (rb - rc);
}

}  // namespace

void pack_lens_ghosts(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int i = 0; i < 6; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const float amount = std::clamp(s.lens_ghosts_amount, kMin_lens_ghosts_amount, kMax_lens_ghosts_amount);
    if (!(amount > 0.0f)) return;
    const float coating = std::clamp(s.lens_ghosts_coating, kMin_lens_ghosts_coating, kMax_lens_ghosts_coating);
    const float blur = std::clamp(s.lens_ghosts_blur, kMin_lens_ghosts_blur, kMax_lens_ghosts_blur);
    const float rb = (kLensGhostsN2 - 1.0f) * (kLensGhostsN2 - 1.0f) / ((kLensGhostsN2 + 1.0f) * (kLensGhostsN2 + 1.0f));
    const float gain = amount * 0.01f / (rb * rb);
    v[0][0] = 1.0f;
    for (int k = 0; k < 5; ++k) {
        for (int c = 0; c < 3; ++c)
            v[1 + k][c] = gain * lens_ghosts_surface_r(kLensGhostsLambdaUm[c], kLensGhostsGhost[k][0], coating) *
                          lens_ghosts_surface_r(kLensGhostsLambdaUm[c], kLensGhostsGhost[k][1], coating);
        v[1 + k][3] = blur * 0.03f * kLensGhostsGhost[k][2];
    }
}

}  // namespace nlg::preview
