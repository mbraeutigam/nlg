// Cell grain as a module: baking from the pack (bake_from_pack_grain, site film, not selectable) and uniforms
// (modules/grain/stage.glsl, docs/11 §3.1): characteristics per layer, the grains arise in the shader.
// [0] = (an, strength, monochrome, grain size), [1] = (image number, 0, 0, 0), [2 … 4] per layer (D-max coarse/fine,
// mass coarse/fine), [5] split coarse/fine (low, high, scale, reversal film + 2 · same grains per layer),
// [6] scale (µm per pixel, clump radius, cloud radius, grains per clump), [7] shared share of the color layers.
// All values except µm per pixel come from the baked values (tables.modules[kModule_grain]).
#include <algorithm>
#include <array>
#include <string>

#include "film/film_pass.h"
#include "film/module.h"
#include "film/module_bake.h"
#include "util/json.h"

namespace nlg::preview {

namespace {

template <size_t N>
void fill(std::array<float, N>& dst, const json::Value& v) {
    const auto nums = v.numbers();
    for (size_t i = 0; i < N && i < nums.size(); ++i) dst[i] = static_cast<float>(nums[i]);
}

// Characteristics of the cell grain from the object "grain" (film.json); until Plan 5b in film/tables.cpp. Always three
// layers with two sub-layers each (coarse, fine): if the film has fewer (black and white), the last one repeats, as before
// in pack_grain.
void read_grain(const json::Value& g, ModuleBakeOut& out) {
    out.set("strength", static_cast<float>(g["strength"].num()));
    out.set("animate", g["animate"].flag(true) ? 1.0f : 0.0f);
    out.set("monochrome", g["monochrome"].flag(false) ? 1.0f : 0.0f);
    const auto& layers = g["layers"].array;
    float dmax[6], mass[6];
    for (size_t i = 0; i < 3; ++i) {
        std::array<float, 2> d{}, m{};
        const json::Value& l = layers[std::min(i, layers.size() - 1)];
        fill(d, l["dmax"]);
        fill(m, l["mass"]);
        for (size_t s = 0; s < 2; ++s) {
            dmax[i * 2 + s] = d[s];
            mass[i * 2 + s] = m[s];
        }
    }
    out.set("layer_dmax", dmax, 6);
    out.set("layer_mass", mass, 6);
    out.set("n", static_cast<float>(g["n"].num(1.0)));
    out.set("clump_um", static_cast<float>(g["clumpUm"].num()));
    out.set("cloud_um", static_cast<float>(g["cloudUm"].num()));
    out.set("size_factor", static_cast<float>(g["sizeFactor"].num(1.0)));
    std::array<float, 3> split{};
    fill(split, g["split"]);
    out.set("split", split.data(), 3);
    out.set("reversal", g["reversal"].flag(false) ? 1.0f : 0.0f);
    out.set("shared", g["sharedPattern"].flag(false) ? 1.0f : 0.0f);
    out.set("layer_share", static_cast<float>(std::clamp(g["layerShare"].num(0.0), 0.0, 1.0)));
}

}  // namespace

// Characteristics from film.json (section grain); not selected without the section or without layers. Until Plan 5b
// read_grain in Pack::bake; the axis of B (allDensityMax) is still set by Pack::bake.
bool bake_from_pack_grain(const BakeContext& ctx, const json::Value&, ModuleBakeOut& out, std::string&) {
    const json::Value* g = ctx.film.find("grain");
    if (!g || (*g)["layers"].array.empty()) return out.clear(), true;
    read_grain(*g, out);
    return true;
}

void pack_grain(const FilmSettings& s, const ModuleFrame& frame, float (*v)[4]) {
    for (int k = 0; k < 8; ++k)
        for (int i = 0; i < 4; ++i) v[k][i] = 0.0f;
    const ModuleBaked& b = frame.tables->modules[kModule_grain];
    if (!b.selected) return;
    const auto g = [&](int i) { return b.values[size_t(i)]; };
    const bool mono = g(kBaked_grain_monochrome) != 0.0f;
    // Monochrome: one silver image; with color, three independent layers average in brightness to ≈ 1/√3,
    // so black and white acts equally strongly with 1/√3 of the strength. The strength acts on the grain mass (mass × strength²),
    // not as a blend.
    const float strength = g(kBaked_grain_strength) * s.grain * (mono ? 0.57735f : 1.0f);
    v[0][0] = strength > 0.0f ? 1.0f : 0.0f;
    v[0][1] = strength;
    v[0][2] = mono ? 1.0f : 0.0f;
    v[0][3] = g(kBaked_grain_size_factor);
    v[1][0] = static_cast<float>((g(kBaked_grain_animate) != 0.0f ? s.frame : 0u) % 65536u);
    for (int i = 0; i < 3; ++i) {
        v[2 + i][0] = g(kBaked_grain_layer_dmax + 2 * i);
        v[2 + i][1] = g(kBaked_grain_layer_dmax + 2 * i + 1);
        v[2 + i][2] = g(kBaked_grain_layer_mass + 2 * i);
        v[2 + i][3] = g(kBaked_grain_layer_mass + 2 * i + 1);
    }
    v[5][0] = g(kBaked_grain_split);
    v[5][1] = g(kBaked_grain_split + 1);
    v[5][2] = g(kBaked_grain_split + 2);
    v[5][3] = (g(kBaked_grain_reversal) != 0.0f ? 1.0f : 0.0f) + (g(kBaked_grain_shared) != 0.0f ? 2.0f : 0.0f);
    v[6][0] = frame.um_per_px;  // s.um_per_px, otherwise the value of the film
    v[6][1] = g(kBaked_grain_clump_um);
    v[6][2] = g(kBaked_grain_cloud_um);
    v[6][3] = g(kBaked_grain_n);
    v[7][0] = g(kBaked_grain_layer_share);
}

}  // namespace nlg::preview
