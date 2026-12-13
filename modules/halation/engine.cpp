// Halation as a module: baking from the pack (bake_from_pack_halation, site film, not selectable), uniforms
// (modules/halation/stage.glsl) and factory of the prepass Halation (modules/halation/prepass/halation.cpp:
// halation_src → halation_blur, texture halation_halo).
// [0] = (on, strength a · strength, downscale f, 0), [1] = (share per layer r, g, b, 0),
// [2] = (size of the small image w, h, size of the output image w, h). a and the shares are baked
// (tables.modules[kModule_halation]), f and the sizes are reported by the prepass with its texture
// (ModuleFrame::textures). As long as the prepass has bound nothing, everything stays 0 (off).
#include <memory>
#include <string>

#include "film/film_pass.h"
#include "prepass/halation.h"
#include "film/module.h"
#include "film/module_bake.h"
#include "film/prepass.h"
#include "film/tables.h"
#include "util/json.h"

namespace nlg::preview {

// Strength, radius and shares per layer from film.json (section halation); not selected without the section. Until
// Plan 5b the "halation" block in Pack::bake.
bool bake_from_pack_halation(const BakeContext& ctx, const json::Value&, ModuleBakeOut& out, std::string&) {
    const auto* hl = ctx.film.find("halation");
    if (!hl) return out.clear(), true;
    out.set("amount", static_cast<float>((*hl)["amount"].num()));
    out.set("radius_um", static_cast<float>((*hl)["radiusUm"].num()));
    float strength[3];
    for (size_t k = 0; k < 3; ++k) strength[k] = static_cast<float>((*hl)["strength"][k].num());
    out.set("strength", strength, 3);
    return true;
}

void pack_halation(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 3; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const ModuleBaked& b = frame.tables->modules[kModule_halation];
    const ModuleTextureState& tex = frame.textures[kModuleTex_halation_halo];
    if (!b.selected || !tex.bound) return;
    const float a = b.values[kBaked_halation_amount] * s.halation;
    v[0][0] = a > 0.0f ? 1.0f : 0.0f;
    v[0][1] = a;
    v[0][2] = tex.geo.factor;
    for (int i = 0; i < 3; ++i) v[1][i] = b.values[size_t(kBaked_halation_strength + i)];
    const float bare = halation_base_glow(s);
    if (bare > 0.0f) {  // film without anti-halation layer (infrared kind 1): v[1] already holds shares times amount a
        v[0][0] = v[0][1] = 1.0f;
        for (int i = 0; i < 3; ++i) v[1][i] = a * v[1][i] + (kBareShare - a * v[1][i]) * bare;
    }
    v[2][0] = tex.geo.width;
    v[2][1] = tex.geo.height;
    v[2][2] = tex.geo.full_w;
    v[2][3] = tex.geo.full_h;
}

std::unique_ptr<Prepass> make_prepass_halation(const vk::Context& ctx, FilmPass& film) {
    return std::make_unique<Halation>(ctx, film);
}

}  // namespace nlg::preview
