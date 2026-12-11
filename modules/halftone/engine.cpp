// Uniforms of the halftone print (modules/halftone/stage.glsl):
// [0] = (on = amount > 0, amount, screen cell on the film (µm), kind 0 … 5),
// [1] = (paper r, g, b, dot gain at this ruling),
// [2 + i] = ink slot i (C, M, Y, K): (reflectance r, g, b = 10^-density, screen angle (rad)),
// [6] = (offset of ink 0 x, y, ink 1 x, y), [7] = (ink 2 x, y, ink 3 x, y): register error in screen cells.
// Print = film frame × kHalftoneEnlarge, so the cell on the film is 25.4 mm / lpi / kHalftoneEnlarge. Kind tables:
// own choices (README), same as modules/halftone/lab.py.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

namespace {
constexpr float kHalftoneEnlarge = 7.0f;  // print long side / film long side (36 mm → 252 mm)
constexpr int kHalftoneKinds = 6;         // magazine, newspaper, duotone, mezzotint, lines, comic
constexpr float kHalftoneLpi[kHalftoneKinds] = {150.0f, 85.0f, 133.0f, 120.0f, 65.0f, 50.0f};
constexpr float kHalftonePaper[kHalftoneKinds][3] = {
    {0.90f, 0.90f, 0.88f}, {0.80f, 0.78f, 0.70f}, {0.90f, 0.89f, 0.85f},
    {0.88f, 0.87f, 0.83f}, {0.88f, 0.87f, 0.83f}, {0.84f, 0.80f, 0.68f}};
// Density of a full ink layer per channel (linear sRGB); slots C, M, Y, K. Density 0 = slot unused.
constexpr float kHalftoneDensity[kHalftoneKinds][4][3] = {
    {{1.40f, 0.40f, 0.15f}, {0.12f, 1.30f, 0.50f}, {0.03f, 0.10f, 1.00f}, {1.60f, 1.60f, 1.60f}},
    {{0.0f, 0.0f, 0.0f}, {0.0f, 0.0f, 0.0f}, {0.0f, 0.0f, 0.0f}, {1.00f, 1.00f, 1.00f}},
    {{0.35f, 0.45f, 0.60f}, {0.0f, 0.0f, 0.0f}, {0.0f, 0.0f, 0.0f}, {1.60f, 1.60f, 1.60f}},
    {{0.0f, 0.0f, 0.0f}, {0.0f, 0.0f, 0.0f}, {0.0f, 0.0f, 0.0f}, {1.40f, 1.40f, 1.40f}},
    {{0.0f, 0.0f, 0.0f}, {0.0f, 0.0f, 0.0f}, {0.0f, 0.0f, 0.0f}, {1.40f, 1.40f, 1.40f}},
    {{1.40f, 0.40f, 0.15f}, {0.12f, 1.30f, 0.50f}, {0.03f, 0.10f, 1.00f}, {1.10f, 1.10f, 1.10f}}};
constexpr float kHalftoneAngleDeg[kHalftoneKinds][4] = {
    {15.0f, 75.0f, 0.0f, 45.0f}, {0.0f, 0.0f, 0.0f, 45.0f}, {75.0f, 0.0f, 0.0f, 45.0f},
    {0.0f, 0.0f, 0.0f, 0.0f},    {0.0f, 0.0f, 0.0f, 45.0f}, {15.0f, 75.0f, 0.0f, 45.0f}};
// Direction of the register error per slot (black is the reference)
constexpr float kHalftoneDir[4][2] = {{1.0f, 0.0f}, {0.0f, 1.0f}, {-0.70710678f, -0.70710678f}, {0.0f, 0.0f}};
}  // namespace

void pack_halftone(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 8; ++k)
        for (int i = 0; i < 4; ++i) v[k][i] = 0.0f;
    const float amount = std::clamp(s.halftone_amount, kMin_halftone_amount, kMax_halftone_amount);
    if (!(amount > 0.0f)) return;
    const int kind = static_cast<int>(
        std::floor(std::clamp(s.halftone_kind, kMin_halftone_kind, kMax_halftone_kind) + 0.5f));
    const float lpi_in = std::clamp(s.halftone_lpi, kMin_halftone_lpi, kMax_halftone_lpi);
    const float lpi = lpi_in > 0.0f ? std::max(lpi_in, 40.0f) : kHalftoneLpi[kind];
    const float cell_um = 25400.0f / lpi / kHalftoneEnlarge;
    const float reg = std::clamp(s.halftone_register_um, kMin_halftone_register_um, kMax_halftone_register_um) /
                      kHalftoneEnlarge / cell_um;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = cell_um;
    v[0][3] = static_cast<float>(kind);
    for (int c = 0; c < 3; ++c) v[1][c] = kHalftonePaper[kind][c];
    // Dot gain grows with the dot perimeter per area, i.e. with the ruling: dot_gain holds at the ruling of the kind
    v[1][3] = std::min(std::clamp(s.halftone_dot_gain, kMin_halftone_dot_gain, kMax_halftone_dot_gain) * lpi /
                           kHalftoneLpi[kind], 0.5f);
    for (int i = 0; i < 4; ++i) {
        for (int c = 0; c < 3; ++c) v[2 + i][c] = std::pow(10.0f, -kHalftoneDensity[kind][i][c]);
        v[2 + i][3] = kHalftoneAngleDeg[kind][i] * 0.017453293f;
        v[6 + i / 2][2 * (i % 2)] = kHalftoneDir[i][0] * reg;
        v[6 + i / 2][2 * (i % 2) + 1] = kHalftoneDir[i][1] * reg;
    }
}

}  // namespace nlg::preview
