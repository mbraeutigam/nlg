// Graduated filter as a module: baking from the pack (bake_from_pack_graduated, site exposure), uniforms
// (modules/graduated/stage.glsl) and the baked texture graduated_a_lut (second table A with filter, formerly
// core binding 13 "a_lut_grad"). [0] = (on = selected ∧ table present ∧ texture bound, angle (rad), position (mm),
// width (mm)), [1] = (soft, reversed, 0, 0). All values come from the baked values (tables.modules[kModule_graduated]).
#include <string>
#include <vector>

#include "film/creative.h"
#include "film/film_pass.h"
#include "film/module.h"
#include "film/module_bake.h"
#include "film/pack.h"
#include "film/tables.h"

namespace nlg::preview {

// Second table A with filter, mask in the shader (13 §3.3); formerly the "graduated" branch in Pack::bake. Always sets
// all baked values so that a later gradient in the recipe completely replaces those of an earlier one.
bool bake_from_pack_graduated(const BakeContext& ctx, const json::Value& v, ModuleBakeOut& out, std::string& error) {
    const int nw = static_cast<int>(ctx.weights.size() / 3);  // wavelengths: 81 (380 … 780 nm in 5 nm steps)
    const Array& cmfs_all = ctx.basis_array("cmfs");          // (81, 3)
    std::vector<double> v_bar(static_cast<size_t>(nw));
    for (int i = 0; i < nw; ++i) v_bar[size_t(i)] = cmfs_all.data[size_t(i) * 3 + 1];
    const auto t = creative::tinted_density(v["stops"].num(), v["color"].str(), v_bar);
    std::vector<double> w2 = ctx.weights;
    for (int i = 0; i < nw; ++i)
        for (int k = 0; k < 3; ++k) w2[size_t(i) * 3 + k] *= t[size_t(i)];
    if (!out.put_table("a_lut_grad", ctx.a_shape, ctx.bake_a(w2), error)) return false;
    const double frame_h_mm = ctx.height_px * double(ctx.um_per_px) / 1000.0;
    const double n = ctx.f_number > 0 ? ctx.f_number : v["fNumberRef"].num(8.0);
    const bool soft = v["hardness"].str() == "weich";
    out.set("angle_deg", static_cast<float>(v["angleDeg"].num()));
    out.set("offset_mm", static_cast<float>(v["position"].num() * frame_h_mm / 2.0));
    out.set("width_mm", static_cast<float>((soft ? 0.30 : 0.02) * frame_h_mm +
                                           v["edgeBlurMm"].num() * v["focalLengthMm"].num() / n));
    out.set("soft", soft ? 1.0f : 0.0f);
    out.set("reverse", v["reverse"].flag() ? 1.0f : 0.0f);
    return true;
}

// Table a_lut_grad (3, n, n, n, 4) like a_lut: width shape[3], height shape[2], depth shape[0] · shape[1]
bool bake_graduated_a_lut(const PreviewTables& t, ModuleTextureData& out) {
    const Table* g = t.table("a_lut_grad");
    if (!g || g->shape.size() != 5) return false;
    out.width = uint32_t(g->shape[3]);
    out.height = uint32_t(g->shape[2]);
    out.depth = uint32_t(g->shape[0] * g->shape[1]);
    out.texels = g->data;
    return true;
}

void pack_graduated(const FilmSettings&, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 2; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const PreviewTables& t = *frame.tables;
    const ModuleBaked& b = t.modules[kModule_graduated];
    if (!b.selected || b.values.size() < size_t(kBakedSize_graduated) || !t.table("a_lut_grad") ||
        !frame.textures[kModuleTex_graduated_a_lut].bound)
        return;
    v[0][0] = 1.0f;
    v[0][1] = b.values[kBaked_graduated_angle_deg] * 3.14159265f / 180.0f;
    v[0][2] = b.values[kBaked_graduated_offset_mm];
    v[0][3] = b.values[kBaked_graduated_width_mm];
    v[1][0] = b.values[kBaked_graduated_soft] != 0.0f ? 1.0f : 0.0f;
    v[1][1] = b.values[kBaked_graduated_reverse] != 0.0f ? 1.0f : 0.0f;
}

}  // namespace nlg::preview
