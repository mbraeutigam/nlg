#pragma once

// Light that a plate with one emulsion is missing (control auto_exposure of the modules collodion and sequence kind 4),
// measured on the whole scene for the module input dim_ev. Development and viewfinder measure the same way, like
// lab/nlglab/effects/plate.py dim_ev.
#include <array>
#include <vector>

#include "film/plate.h"

namespace nlg::preview {
class FilmPass;
struct FilmSettings;
}  // namespace nlg::preview

namespace nlg::develop {

// Brightness grid of a scene (luma_grid per channel) in linear sRGB; empty = not measured
struct LightGrid {
    std::vector<float> rgb;  // w * h * 3
    int w = 0, h = 0;
};
// From scene XYZ; region 1/crop around the center (zoom), so size and tiles of the image do not matter
LightGrid light_grid(const std::vector<float>& xyz, int width, int height, double crop);

// log2(0.18 / P) + log2(Y / P) with the center-weighted geometric means P and Y of the light that the plate and the eye
// see. The second term counts the color of the light once more: the metering already lifts a night photo to mid gray for
// the eye, so the first term alone hardly sees the lamp light. 0 without a grid.
double plate_dim_ev(const LightGrid& grid, const preview::PlateWeights& w);

// Which module of the settings uses the control: weights of its plate; on = false: none. Only the first single emulsion in
// the order of the hook exposure.light (collodion, sequence), the others get its light.
struct PlateUse {
    bool on = false, sequence = false;
    preview::PlateWeights w{};
};
PlateUse plate_use(const preview::FilmSettings& s);

// Inputs dim_ev of both modules: dim for the module in use, 0 for the other one
void set_plate_dim(preview::FilmPass& pass, const PlateUse& use, double dim);
// The same with the measurement of a photo, before FilmPass::update(s)
void set_plate_light(preview::FilmPass& pass, const preview::FilmSettings& s, const LightGrid& grid);

}  // namespace nlg::develop
