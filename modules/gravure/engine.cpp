// Uniforms of the gravure (modules/gravure/stage.glsl): [0] = (on = amount > 0, amount, kind 0 … 2 (rounded), Dmax),
// [1] = (paper r, g, b, grain cell µm on the film), [2] = (relative ink density r, g, b · log2(10), plate_mark),
// [3] = (frame_w, frame_h, plate margin µm = 1500 · plate_mark, 0).
// Dmax = Dmax of the process · (1 − exp(−grain / 10 µm)) / (1 − exp(−2)): a coarser grain holds more ink. Ink:
// mix(cool, warm, warmth) of the process, scaled to luminance weight 1. Same as modules/gravure/lab.py.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

namespace {
constexpr float kGravurePaper[3] = {0.88f, 0.86f, 0.80f};
constexpr float kGravureDmax[3] = {1.9f, 1.6f, 1.7f};  // photogravure, collotype, rotogravure at 20 µm
// Relative ink density per channel (before scaling): cool and warm end per process
constexpr float kGravureInk[3][2][3] = {{{1.02f, 1.0f, 0.98f}, {0.82f, 1.0f, 1.25f}},
                                        {{1.0f, 1.0f, 1.0f}, {0.75f, 1.0f, 1.40f}},
                                        {{1.25f, 0.90f, 1.15f}, {0.70f, 1.0f, 1.45f}}};
constexpr float kGravureMarginUm = 1500.0f;
}  // namespace

void pack_gravure(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int k = 0; k < 4; ++k)
        for (int i = 0; i < 4; ++i) v[k][i] = 0.0f;
    const float amount = std::clamp(s.gravure_amount, kMin_gravure_amount, kMax_gravure_amount);
    if (!(amount > 0.0f)) return;
    const int kind =
        static_cast<int>(std::floor(std::clamp(s.gravure_kind, kMin_gravure_kind, kMax_gravure_kind) + 0.5f));
    const float grain = std::clamp(s.gravure_grain_um, kMin_gravure_grain_um, kMax_gravure_grain_um);
    const float warmth = std::clamp(s.gravure_warmth, kMin_gravure_warmth, kMax_gravure_warmth);
    const float mark = std::clamp(s.gravure_plate_mark, kMin_gravure_plate_mark, kMax_gravure_plate_mark);
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = static_cast<float>(kind);
    v[0][3] = kGravureDmax[kind] * (1.0f - std::exp(-grain / 10.0f)) / (1.0f - std::exp(-2.0f));
    float ink[3];
    for (int c = 0; c < 3; ++c) {
        v[1][c] = kGravurePaper[c];
        ink[c] = kGravureInk[kind][0][c] + (kGravureInk[kind][1][c] - kGravureInk[kind][0][c]) * warmth;
    }
    v[1][3] = grain;
    const float lum = 0.2126f * ink[0] + 0.7152f * ink[1] + 0.0722f * ink[2];
    for (int c = 0; c < 3; ++c) v[2][c] = ink[c] / lum * 3.32192809f;
    v[2][3] = mark;
    v[3][0] = std::clamp(frame.frame_w, 1e-3f, 1.0f);
    v[3][1] = std::clamp(frame.frame_h, 1e-3f, 1.0f);
    v[3][2] = kGravureMarginUm * mark;
}

}  // namespace nlg::preview
