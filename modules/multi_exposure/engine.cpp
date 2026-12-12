// Multiple exposure as a module: baking from the pack (bake_from_pack_multi_exposure, site exposure), uniforms
// (modules/multi_exposure/stage.glsl) and binding of the externally supplied texture multi_exposure_sum (formerly
// core binding 18 "multi").
// [0] = (on = selected, 2^ev_last · (1 + n)^(−p), log10 t of the further ones, texture bound ∧ n > 0),
// [1] = (weight of the earlier ones relative to the last, position on, 0, 0), [2] = inverse matrix, [3] = (offset px, center px).
// On/off comes from the selection, evEach, intermittency and time from the baked values (tables.modules[kModule_multi_exposure]),
// count, weighting and position from the named inputs (module.yaml inputs, assignment kInput_multi_exposure_<name>).
#include <algorithm>
#include <cmath>
#include <string>

#include "film/film_pass.h"
#include "film/module.h"
#include "film/module_bake.h"
#include "prepass/multi_exposure.h"
#include "film/tables.h"

namespace nlg::preview {
namespace {

constexpr const char* kId = "multi_exposure";

}  // namespace

// Baked values from the block; formerly the "multi-exposure" branch in Pack::bake. Always sets all baked values so that a
// later multiple exposure in the recipe completely replaces those of an earlier one. shutterS empty (null) = 0 = like the first.
bool bake_from_pack_multi_exposure(const BakeContext&, const json::Value& v, ModuleBakeOut& out, std::string&) {
    out.set("ev_each", static_cast<float>(v["evEach"].num(-1.0)));
    out.set("intermittency", static_cast<float>(v["intermittency"].num()));
    out.set("shutter_s", static_cast<float>(v["shutterS"].num(0.0)));
    return true;
}

void pack_multi_exposure(const FilmSettings&, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 4; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const PreviewTables& t = *frame.tables;
    const ModuleBaked& b = t.modules[kModule_multi_exposure];
    if (!b.selected || b.values.size() < size_t(kBakedSize_multi_exposure)) return;
    const float ev_each = b.values[kBaked_multi_exposure_ev_each];
    const float intermittency = b.values[kBaked_multi_exposure_intermittency];
    const float shutter_s = b.values[kBaked_multi_exposure_shutter_s];
    const float* in = frame.inputs[kModule_multi_exposure].v;
    const int n = static_cast<int>(in[kInput_multi_exposure_count]);
    // Weighting (docs/26): set when both EV are finite (default NaN); then the last exposure with ev_last,
    // earlier ones with ev_others, otherwise both evEach of the block
    const float in_last = in[kInput_multi_exposure_ev_last], in_others = in[kInput_multi_exposure_ev_others];
    const bool balanced = std::isfinite(in_last) && std::isfinite(in_others);
    const float ev_last = balanced ? in_last : ev_each;
    v[0][0] = 1.0f;
    v[0][1] = std::exp2(ev_last) * std::pow(float(1 + n), -intermittency);
    v[1][0] = balanced ? std::exp2(in_others - in_last) : 1.0f;
    // Position (docs/26 §6): on if not identity (matrix and offset), matrix invertible and size known
    const float* m = in + kInput_multi_exposure_matrix;
    const float* shift = in + kInput_multi_exposure_shift;
    const float* size = in + kInput_multi_exposure_image_px;
    const bool identity = m[0] == 1.0f && m[1] == 0.0f && m[2] == 0.0f && m[3] == 1.0f && shift[0] == 0.0f &&
                          shift[1] == 0.0f;
    const float det = m[0] * m[3] - m[1] * m[2];
    if (!identity && std::fabs(det) > 1e-6f && size[0] > 0.0f) {
        const float lon = std::max(size[0], size[1]);
        v[1][1] = 1.0f;
        v[2][0] = m[3] / det;
        v[2][1] = -m[1] / det;
        v[2][2] = -m[2] / det;
        v[2][3] = m[0] / det;
        v[3][0] = shift[0] * lon;
        v[3][1] = shift[1] * lon;
        v[3][2] = size[0] * 0.5f;
        v[3][3] = size[1] * 0.5f;
    }
    const float t2 = shutter_s > 0.0f ? shutter_s : (t.recip_time_s > 0.0f ? t.recip_time_s : 1.0f / 125.0f);
    v[0][2] = std::log10(t2);
    v[0][3] = frame.textures[kModuleTex_multi_exposure_sum].bound && n > 0 ? 1.0f : 0.0f;
}

// Descriptor write only with rebind (MultiExposure::bind decides per instance); with view = VK_NULL_HANDLE it unbinds the
// texture (placeholder, before destroying the target in MultiExposure::prepare). Without a view count 0 (texture off via
// mod_multi_exposure[0].w), as formerly set_multi(nullptr, 0).
void bind_multi_exposure(FilmPass& film, VkImageView view, int count, bool rebind) {
    if (rebind) film.set_module_texture(kId, view, ModuleTextureGeometry{});
    const float n = view != VK_NULL_HANDLE ? float(count) : 0.0f;
    film.set_module_inputs(kId, "count", &n, 1);
}

// Burst modes (docs/50 C1): the further exposures are frames of a burst while the multiple exposure is not selected
void burst_frame_weights(const FilmPass& film, int index, float w[4]) {
    if (film.tables().modules[kModule_multi_exposure].selected) {
        w[0] = w[1] = w[2] = 1.0f;
        w[3] = 0.0f;
        return;
    }
    for (int i = 0; i < 3; ++i) w[i] = i == index + 1 ? 1.0f : 0.0f;
    w[3] = 1.0f;
}

bool burst_shares_meter(const FilmPass& film) { return !film.tables().modules[kModule_multi_exposure].selected; }

}  // namespace nlg::preview
