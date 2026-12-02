// Light leak as a module: baking from the pack (bake_from_pack_light_leak, site exposure), uniforms
// (modules/light_leak/stage.glsl) and baked texture light_leak_leak (¼ resolution, formerly core binding 14 "leak").
// [0] = (on = selected ∧ table present ∧ texture bound, h_white, width, height of the texture).
#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

#include "film/creative.h"
#include "film/film_pass.h"
#include "film/module.h"
#include "film/module_bake.h"
#include "film/tables.h"

namespace nlg::preview {

// Texture at ¼ resolution, relative to h_white (13 §5.4); formerly the "light-leak" branch in Pack::bake. No baked values.
bool bake_from_pack_light_leak(const BakeContext& ctx, const json::Value& v, ModuleBakeOut& out, std::string& error) {
    auto wts = ctx.layer_light(v["lightCctK"].num(5500.0));
    const std::string leak_kind = v["kind"].str();
    if (leak_kind == "back") {
        const json::Value& ahv = ctx.film["halation"]["antiHalation"];
        const std::string ah = ahv.is_null() ? "grey-base" : ahv.str();
        const double base = ah == "none" ? 1.0 : ah == "dye-layer" ? 0.25 : ah == "remjet" ? 0.02 : 0.35;
        wts[0] *= base;
        wts[1] *= base * v["attenuation"]["green"].num(0.35);
        wts[2] *= base * v["attenuation"]["blue"].num(0.12);
    }
    const int h4 = std::max(1, ctx.height_px / 4), w4 = std::max(1, ctx.width_px / 4);
    const double um4 = double(ctx.um_per_px) * ctx.width_px / w4;
    const auto pat = creative::light_leak(h4, w4, um4, leak_kind, v["edge"].str(), v["sizeMm"].num(),
                                          static_cast<uint64_t>(std::clamp(v["seed"].num(1.0), 0.0, 4294967295.0)));
    const double peak = ctx.h_mid_box * std::exp2(v["strengthEv"].num());
    std::vector<double> leak(size_t(3) * h4 * w4);
    for (int k = 0; k < 3; ++k)
        for (size_t p = 0; p < pat.size(); ++p)  // at most the fp16 maximum: otherwise infinite at very high EV
            leak[size_t(k) * pat.size() + p] = std::min(peak * pat[p] * wts[k] / ctx.h_white, 65504.0);
    return out.put_table("leak", {3, h4, w4}, leak, error);
}

// Table leak (3, h, w), one plane per layer → RGBA (alpha 0)
bool bake_light_leak_leak(const PreviewTables& t, ModuleTextureData& out) {
    const Table* lk = t.table("leak");
    if (!lk || lk->shape.size() != 3) return false;
    const size_t n = size_t(lk->shape[1]) * size_t(lk->shape[2]);
    out.width = uint32_t(lk->shape[2]);
    out.height = uint32_t(lk->shape[1]);
    out.depth = 1;
    out.texels.assign(n * 4, 0);
    for (size_t i = 0; i < n; ++i)
        for (size_t k = 0; k < 3; ++k) out.texels[i * 4 + k] = lk->data[k * n + i];
    return true;
}

void pack_light_leak(const FilmSettings&, const ModuleFrame& frame, float (*v)[4]) {
    for (int k = 0; k < 4; ++k) v[0][k] = 0.0f;
    const PreviewTables& t = *frame.tables;
    const Table* lk = t.modules[kModule_light_leak].selected ? t.table("leak") : nullptr;
    if (!lk || !frame.textures[kModuleTex_light_leak_leak].bound) return;
    v[0][0] = 1.0f;
    v[0][1] = t.h_white;
    v[0][2] = static_cast<float>(lk->shape[2]);
    v[0][3] = static_cast<float>(lk->shape[1]);
}

}  // namespace nlg::preview
