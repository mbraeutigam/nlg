// Configuration of the prepass TileBlurPrepass for the Mackie lines of the Sabattier on film (docs/13 §6.4):
// sabattier_film_src delivers the first image d₁τ from the developed density, adj_blur blurs it
// (σ = mackieUm / pixel size, from 0.3 pixels), texture sabattier_film_mackie. No inputs to the module.
// make_prepass_sabattier_film in ../engine.cpp.
#include <array>

#include "film/film_pass.h"
#include "film/tables.h"
#include "film/tile_blur_prepass.h"
#include "sabattier_film_src_frag.h"

namespace nlg::preview {

namespace {
constexpr float kMackieMinSigmaPx = 0.3f;  // like plugins.sabattier.mackie

// Mackie lines on: module selected and strength > 0
bool mackie_on(const ModuleBaked& b) { return b.selected && b.values[size_t(kBaked_sabattier_film_mackie)] > 0.0f; }

bool active(const FilmSettings&, const ModuleBaked& b, float um_per_px, std::array<float, 3>& sigma_px) {
    const float sigma = b.selected ? b.values[size_t(kBaked_sabattier_film_mackie_um)] / um_per_px : 0.0f;
    sigma_px = {sigma, sigma, sigma};
    return mackie_on(b) && sigma >= kMackieMinSigmaPx;
}

// ceil(4σ) as soon as the Sabattier has Mackie lines; from the baked values only
int margin_px(const FilmSettings&, const ModuleBaked& b, float um_per_px) {
    return mackie_on(b) ? tile_blur_margin(4.0f * b.values[size_t(kBaked_sabattier_film_mackie_um)] / um_per_px) : 0;
}

const TileBlurConfig kConfig{"sabattier_film", "mackie",   shader_sabattier_film_src_frag,
                             shader_sabattier_film_src_frag_size, &active, &margin_px, nullptr};
}  // namespace

const TileBlurConfig& tile_blur_config_sabattier_film() { return kConfig; }

}  // namespace nlg::preview
