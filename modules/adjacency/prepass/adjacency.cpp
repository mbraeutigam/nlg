// Configuration of the prepass TileBlurPrepass for the adjacency effects (docs/02 §2.4, docs/12 M4): adjacency_src
// computes the density in strip size (chain up to negative.develop, with halation and film Sabattier), adj_blur blurs it
// per layer (σ = radius / pixel size), texture adjacency_blurred. As in the lab only for σ ≥ 0.5 pixel; the prepass
// reports the amount a per layer as the input amount (0 where σ < 0.5 pixel). make_prepass_adjacency in ../engine.cpp.
#include <algorithm>
#include <array>

#include "adjacency_src_frag.h"
#include "film/film_pass.h"
#include "film/tables.h"
#include "film/tile_blur_prepass.h"

namespace nlg::preview {

namespace {
constexpr float kMinSigmaPx = 0.5f;  // like MIN_SIGMA_PX in the lab: a smaller blur is not visible

// Amount a per layer: 0 where σ < 0.5 pixel; entirely 0 without adjacency effects in the film or with control 0
// (docs/33 §4)
std::array<float, 3> amount(const FilmSettings& s, const ModuleBaked& b, float um_per_px) {
    std::array<float, 3> a{};
    if (!b.selected || !(s.adjacency > 0.0f)) return a;
    for (int i = 0; i < 3; ++i) {
        const float sigma = b.values[size_t(kBaked_adjacency_radius_um + i)] / um_per_px;
        a[i] = sigma >= kMinSigmaPx ? b.values[size_t(kBaked_adjacency_amount + i)] : 0.0f;
    }
    return a;
}

bool active(const FilmSettings& s, const ModuleBaked& b, float um_per_px, std::array<float, 3>& sigma_px) {
    if (!b.selected || !(s.adjacency > 0.0f)) return false;
    for (int i = 0; i < 3; ++i) sigma_px[i] = b.values[size_t(kBaked_adjacency_radius_um + i)] / um_per_px;
    const std::array<float, 3> a = amount(s, b, um_per_px);
    return a[0] > 0.0f || a[1] > 0.0f || a[2] > 0.0f;
}

// ceil(max 4σ) over the layers as soon as the film has adjacency effects (also with control 0)
int margin_px(const FilmSettings&, const ModuleBaked& b, float um_per_px) {
    float m = 0.0f;
    if (b.selected)
        for (int i = 0; i < 3; ++i) m = std::max(m, 4.0f * b.values[size_t(kBaked_adjacency_radius_um + i)] / um_per_px);
    return tile_blur_margin(m);
}

// a per layer as the input amount (pack_adjacency); 0 after an error on creation
void after_prepare(FilmPass& film, const FilmSettings& s, const ModuleBaked& b, float um_per_px, bool ok) {
    const std::array<float, 3> a = ok ? amount(s, b, um_per_px) : std::array<float, 3>{};
    film.set_module_inputs("adjacency", "amount", a.data(), 3);
}

const TileBlurConfig kConfig{"adjacency", "blurred", shader_adjacency_src_frag, shader_adjacency_src_frag_size,
                             &active,     &margin_px, &after_prepare};
}  // namespace

const TileBlurConfig& tile_blur_config_adjacency() { return kConfig; }

}  // namespace nlg::preview
