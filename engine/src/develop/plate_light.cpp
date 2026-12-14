#include "develop/plate_light.h"

#include <algorithm>
#include <cmath>

#include "develop/raw.h"
#include "film/film_pass.h"

namespace nlg::develop {

LightGrid light_grid(const std::vector<float>& xyz, int width, int height, double crop) {
    // XYZ -> linear sRGB D65, like XYZ_TO_SRGB_L in film_common.glsl
    constexpr double kM[3][3] = {{3.2406, -1.5372, -0.4986}, {-0.9689, 1.8758, 0.0415}, {0.0557, -0.2040, 1.0570}};
    LightGrid g;
    if (width <= 0 || height <= 0 || xyz.size() < size_t(width) * height * 3) return g;
    std::array<std::vector<float>, 3> c;
    for (int i = 0; i < 3; ++i) c[i] = luma_grid(xyz.data() + i, 3, width, height, crop, g.w, g.h);
    g.rgb.resize(c[0].size() * 3);
    for (size_t k = 0; k < c[0].size(); ++k)
        for (int r = 0; r < 3; ++r) g.rgb[k * 3 + r] = float(kM[r][0] * c[0][k] + kM[r][1] * c[1][k] + kM[r][2] * c[2][k]);
    return g;
}

double plate_dim_ev(const LightGrid& grid, const preview::PlateWeights& w) {
    const size_t n = size_t(std::max(grid.w, 0)) * size_t(std::max(grid.h, 0));
    if (n == 0 || grid.rgb.size() != n * 3) return 0.0;
    std::vector<float> v(n);
    auto ev = [&](const preview::PlateWeights& c) {
        for (size_t i = 0; i < n; ++i) {
            const float* p = &grid.rgb[i * 3];
            v[i] = float(std::max(c[0] * p[0] + c[1] * p[1] + c[2] * p[2], 0.0));
        }
        return std::log2(std::max(grid_meter(v, grid.w, grid.h), 1e-12));
    };
    return std::log2(0.18) + ev({0.2126, 0.7152, 0.0722}) - 2.0 * ev(w);
}

PlateUse plate_use(const preview::FilmSettings& s) {
    if (s.collodion_amount > 0.0f)
        return {s.collodion_auto_exposure > 0.0f, false, preview::plate_weights(std::clamp(s.collodion_ortho, 0.0f, 1.0f))};
    if (s.sequence_interval_s > 0.0f && s.sequence_kind >= 3.5f)
        return {s.sequence_auto_exposure > 0.0f, true, preview::kPlateOrtho};
    return {};
}

void set_plate_dim(preview::FilmPass& pass, const PlateUse& use, double dim) {
    const float collodion = use.on && !use.sequence ? float(dim) : 0.0f, sequence = use.on && use.sequence ? float(dim) : 0.0f;
    pass.set_module_inputs("collodion", "dim_ev", &collodion, 1);
    pass.set_module_inputs("sequence", "dim_ev", &sequence, 1);
}

void set_plate_light(preview::FilmPass& pass, const preview::FilmSettings& s, const LightGrid& grid) {
    const PlateUse use = plate_use(s);
    set_plate_dim(pass, use, use.on ? plate_dim_ev(grid, use.w) : 0.0);
}

}  // namespace nlg::develop
