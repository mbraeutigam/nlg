// Sabattier on film as a module: baking from the pack (bake_from_pack_sabattier_film, site film), uniforms
// (modules/sabattier_film/stage.glsl) and factory of the prepass TileBlurPrepass (engine/src/film/tile_blur_prepass.h)
// with the configuration from prepass/sabattier_film.cpp: sabattier_film_src → adj_blur, texture
// sabattier_film_mackie.
// [0] = (on = selected, p, q, Mackie strength or 0 without texture), [1] = (H₂ per layer, 0), [2] = (D-max per layer, 0).
// p, q, H₂ and Mackie strength from the baked values (tables.modules[kModule_sabattier_film]), D-max from the core.
#include <algorithm>
#include <cmath>
#include <memory>
#include <string>

#include "film/creative.h"
#include "film/film_pass.h"
#include "film/module.h"
#include "film/module_bake.h"
#include "film/prepass.h"
#include "film/tile_blur_prepass.h"
#include "film/tables.h"

namespace nlg::preview {

// Sabattier on film (13 §6.4); formerly the block for second-exposure in Pack::bake. H₂ = H_mid,box ·
// 2^strengthEv · layer exposure under lightCctK; the width of the Mackie lines is limited to the range of module.yaml.
bool bake_from_pack_sabattier_film(const BakeContext& ctx, const json::Value& v, ModuleBakeOut& out, std::string&) {
    const auto light = ctx.layer_light(v["lightCctK"].num(3200.0));
    const double h2 = ctx.h_mid_box * std::exp2(v["strengthEv"].num());
    float h2k[3];
    for (int k = 0; k < 3; ++k) h2k[k] = static_cast<float>(h2 * light[size_t(k)]);
    out.set("p", static_cast<float>(creative::develop_partial(v["tau"].num())));
    out.set("q", static_cast<float>(creative::develop_partial(1.0 - v["tau"].num())));
    out.set("h2", h2k, 3);
    out.set("mackie", static_cast<float>(v["mackie"].num()));
    // range of module.yaml: the blur prepass has no radius cap of its own
    out.set("mackie_um", std::clamp(static_cast<float>(v["mackieUm"].num(70.0)), kMin_sabattier_film_mackie_um,
                                    kMax_sabattier_film_mackie_um));
    return true;
}

void pack_sabattier_film(const FilmSettings&, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 3; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const PreviewTables& t = *frame.tables;
    const ModuleBaked& b = t.modules[kModule_sabattier_film];
    if (!b.selected) return;
    const float* s = b.values.data();
    v[0][0] = 1.0f;
    v[0][1] = s[kBaked_sabattier_film_p];
    v[0][2] = s[kBaked_sabattier_film_q];
    v[0][3] = frame.textures[kModuleTex_sabattier_film_mackie].bound ? s[kBaked_sabattier_film_mackie] : 0.0f;
    for (int i = 0; i < 3; ++i) {
        v[1][i] = s[kBaked_sabattier_film_h2 + i];
        v[2][i] = t.dmax[size_t(i)];
    }
}

// Configuration of the prepass (prepass/sabattier_film.cpp)
const TileBlurConfig& tile_blur_config_sabattier_film();

std::unique_ptr<Prepass> make_prepass_sabattier_film(const vk::Context& ctx, FilmPass& film) {
    return std::make_unique<TileBlurPrepass>(ctx, film, tile_blur_config_sabattier_film());
}

}  // namespace nlg::preview
