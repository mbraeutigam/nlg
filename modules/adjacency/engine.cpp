// Adjacency effects as a module: baking from the pack (bake_from_pack_adjacency, site film, not selectable), uniforms
// (modules/adjacency/stage.glsl) and factory of the prepass TileBlurPrepass (engine/src/film/tile_blur_prepass.h) with
// the configuration from prepass/adjacency.cpp: adjacency_src → adj_blur, texture adjacency_blurred.
// [0] = (an, a_r · s, a_g · s, a_b · s). The prepass reports a per layer as the input amount (0 where σ < 0.5 pixel, and
// entirely 0 while it does not compute); s is the control adjacency.strength.
#include <memory>
#include <string>

#include "film/film_pass.h"
#include "film/module.h"
#include "film/module_bake.h"
#include "film/prepass.h"
#include "film/tile_blur_prepass.h"
#include "util/json.h"

namespace nlg::preview {

// Amount (already multiplied by the preset scale in film.json, Pack::adjust_film) and radius per layer from film.json
// (section adjacency); not selected without the section. Until Plan 5b the block "adjacency" in Pack::bake.
bool bake_from_pack_adjacency(const BakeContext& ctx, const json::Value&, ModuleBakeOut& out, std::string&) {
    const auto* aj = ctx.film.find("adjacency");
    if (!aj) return out.clear(), true;
    float amount[3], radius_um[3];
    for (size_t k = 0; k < 3; ++k) {
        amount[k] = static_cast<float>((*aj)["amount"][k].num());
        radius_um[k] = static_cast<float>((*aj)["radiusUm"][k].num());
    }
    out.set("amount", amount, 3);
    out.set("radius_um", radius_um, 3);
    return true;
}

void pack_adjacency(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int k = 0; k < 4; ++k) v[0][k] = 0.0f;
    const float* a = frame.inputs[kModule_adjacency].v + kInput_adjacency_amount;
    if (!frame.textures[kModuleTex_adjacency_blurred].bound || !(s.adjacency > 0.0f)) return;
    v[0][0] = 1.0f;
    for (int i = 0; i < 3; ++i) v[0][1 + i] = a[i] * s.adjacency;
}

// Configuration of the prepass (prepass/adjacency.cpp)
const TileBlurConfig& tile_blur_config_adjacency();

std::unique_ptr<Prepass> make_prepass_adjacency(const vk::Context& ctx, FilmPass& film) {
    return std::make_unique<TileBlurPrepass>(ctx, film, tile_blur_config_adjacency());
}

}  // namespace nlg::preview
