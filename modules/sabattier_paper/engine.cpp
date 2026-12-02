// Sabattier on black-and-white paper as a module: baking from the pack (bake_from_pack_sabattier_paper, site output),
// uniforms (modules/sabattier_paper/stage.glsl) and factory of the prepass TileBlurPrepass
// (engine/src/film/tile_blur_prepass.h) with the configuration from prepass/sabattier_paper.cpp:
// sabattier_paper_src → adj_blur, texture sabattier_paper_mackie.
// [0] = (on = selected, p, q, Mackie strength or 0 without texture), [1] = flash (4 exposures),
// [2] = (t00, t5, paper D-max, 0). p, q, flash, times and Mackie strength from the baked values
// (tables.modules[kModule_sabattier_paper]), D-max from the core.
#include <algorithm>
#include <cmath>
#include <memory>
#include <string>

#include "film/creative.h"
#include "film/film_pass.h"
#include "film/module.h"
#include "film/module_bake.h"
#include "film/pack.h"
#include "film/prepass.h"
#include "film/tile_blur_prepass.h"
#include "film/tables.h"

namespace nlg::preview {

// Sabattier on paper (13 §6.4); formerly the block for second-exposure-paper in the branch kind == "paper" of
// Pack::bake. Flash = exposure of the clear area · f, f such that the flash alone would give the gray-card density,
// then · 2^strengthEv. Paper times from what has been baked so far (so_far.paper_times) times autoScale of the pair.
bool bake_from_pack_sabattier_paper(const BakeContext& ctx, const json::Value& v, ModuleBakeOut& out,
                                    std::string& error) {
    if (ctx.kind != "paper") return error = "Toning and Sabattier on paper need a black-and-white paper", false;
    const json::Value& p = (*ctx.output)["paper"];
    const double dm = p["dmax"].num();
    const Array& kern = ctx.output_array("kernels");  // (81, 4)
    const double auto_scale = (*ctx.pair)["autoScale"].num(1.0);
    const double tt[2] = {double(ctx.so_far.paper_times[0]) * auto_scale, double(ctx.so_far.paper_times[1]) * auto_scale};
    double clear[4] = {0, 0, 0, 0};  // exposure without negative (clear area) at time 1
    for (int i = 0; i < kern.shape[0]; ++i)
        for (int k = 0; k < 4; ++k) clear[k] += kern.data[size_t(i) * 4 + k];
    double lo = -8.0, hi = 8.0;  // flash that alone would give the gray-card density
    for (int it = 0; it < 80; ++it) {
        const double mid = 0.5 * (lo + hi), f = std::pow(10.0, mid);
        const double ex[4] = {clear[0] * f, clear[1] * f, clear[2] * f, clear[3] * f};
        if (creative::paper_density(ex, tt[0], tt[1], dm, p["gammaHard"].num(), p["gammaSoft"].num()) > 0.745) hi = mid;
        else lo = mid;
    }
    const double f = std::pow(10.0, 0.5 * (lo + hi)) * std::exp2(v["strengthEv"].num());
    float flash[4];
    for (int k = 0; k < 4; ++k) flash[k] = static_cast<float>(clear[k] * f);
    const float t[2] = {static_cast<float>(tt[0]), static_cast<float>(tt[1])};
    out.set("p", static_cast<float>(creative::develop_partial(v["tau"].num())));
    out.set("q", static_cast<float>(creative::develop_partial(1.0 - v["tau"].num())));
    out.set("flash", flash, 4);
    out.set("t", t, 2);
    out.set("mackie", static_cast<float>(v["mackie"].num()));
    // range of module.yaml: the blur prepass has no radius cap of its own
    out.set("mackie_um", std::clamp(static_cast<float>(v["mackieUm"].num(70.0)), kMin_sabattier_paper_mackie_um,
                                    kMax_sabattier_paper_mackie_um));
    return true;
}

void pack_sabattier_paper(const FilmSettings&, const ModuleFrame& frame, float (*v)[4]) {
    for (int i = 0; i < 3; ++i)
        for (int k = 0; k < 4; ++k) v[i][k] = 0.0f;
    const PreviewTables& t = *frame.tables;
    const ModuleBaked& b = t.modules[kModule_sabattier_paper];
    if (!b.selected) return;
    const float* s = b.values.data();
    v[0][0] = 1.0f;
    v[0][1] = s[kBaked_sabattier_paper_p];
    v[0][2] = s[kBaked_sabattier_paper_q];
    v[0][3] = frame.textures[kModuleTex_sabattier_paper_mackie].bound ? s[kBaked_sabattier_paper_mackie] : 0.0f;
    for (int i = 0; i < 4; ++i) v[1][i] = s[kBaked_sabattier_paper_flash + i];
    v[2][0] = s[kBaked_sabattier_paper_t];
    v[2][1] = s[kBaked_sabattier_paper_t + 1];
    v[2][2] = t.paper_dmax;
}

// Configuration of the prepass (prepass/sabattier_paper.cpp)
const TileBlurConfig& tile_blur_config_sabattier_paper();

std::unique_ptr<Prepass> make_prepass_sabattier_paper(const vk::Context& ctx, FilmPass& film) {
    return std::make_unique<TileBlurPrepass>(ctx, film, tile_blur_config_sabattier_paper());
}

}  // namespace nlg::preview
