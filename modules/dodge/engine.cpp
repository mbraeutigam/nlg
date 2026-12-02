// Dodge and burn as a module: baking from the pack (bake_from_pack_dodge, site output), uniforms
// (modules/dodge/stage.glsl) and baked texture dodge_ev (¼ resolution, formerly core binding 15 "print_ev").
// [0] = (an = selected ∧ table present ∧ texture bound, 0, width, height of the texture).
#include <algorithm>
#include <array>
#include <string>
#include <vector>

#include "film/creative.h"
#include "film/film_pass.h"
#include "film/module.h"
#include "film/module_bake.h"
#include "film/tables.h"

namespace nlg::preview {

// Dodge and burn in EV, ¼ resolution (13 §6.2); formerly the block for dodge-burn in Pack::bake. No
// baked values: edge falloff (edgeEv, edgeWidthMm, edges) and brush strokes (strokes) make up the table print_ev.
bool bake_from_pack_dodge(const BakeContext& ctx, const json::Value& v, ModuleBakeOut& out, std::string& error) {
    const int h4 = std::max(1, ctx.height_px / 4), w4 = std::max(1, ctx.width_px / 4);
    const double um4 = double(ctx.um_per_px) * ctx.width_px / w4;
    std::vector<double> ev(size_t(h4) * w4, 0.0);
    if (v["edgeEv"].num() != 0.0) {
        const auto e = creative::edge_falloff(h4, w4, um4, v["edgeWidthMm"].num(6.0), v["edges"].str());
        for (size_t i = 0; i < ev.size(); ++i) ev[i] += v["edgeEv"].num() * e[i];
    }
    for (const auto& s : v["strokes"].array) {
        std::vector<std::array<double, 2>> pts;
        for (const auto& pt : s["points"].array) pts.push_back({pt[0].num(), pt[1].num()});
        const auto e = creative::stroke(h4, w4, um4, pts, s["radiusMm"].num(3.0), s["edgeMm"].num(2.0));
        for (size_t i = 0; i < ev.size(); ++i) ev[i] += s["ev"].num(0.5) * e[i];
    }
    return out.put_table("print_ev", {1, h4, w4}, ev, error);
}

// Table print_ev (1, h, w) in EV: width shape[2], height shape[1], one plane
bool bake_dodge_ev(const PreviewTables& t, ModuleTextureData& out) {
    const Table* pe = t.table("print_ev");
    if (!pe || pe->shape.size() != 3) return false;
    out.width = uint32_t(pe->shape[2]);
    out.height = uint32_t(pe->shape[1]);
    out.depth = 1;
    out.texels = pe->data;
    return true;
}

void pack_dodge(const FilmSettings&, const ModuleFrame& frame, float (*v)[4]) {
    for (int k = 0; k < 4; ++k) v[0][k] = 0.0f;
    const PreviewTables& t = *frame.tables;
    const Table* pe = t.modules[kModule_dodge].selected ? t.table("print_ev") : nullptr;
    if (!pe || !frame.textures[kModuleTex_dodge_ev].bound) return;
    v[0][0] = 1.0f;
    v[0][2] = static_cast<float>(pe->shape[2]);
    v[0][3] = static_cast<float>(pe->shape[1]);
}

}  // namespace nlg::preview
