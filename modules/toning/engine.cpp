// Toning of the black-and-white print as a pure bake module: bake_from_pack_toning (site output) recomputes the core
// table paper_view with the spectra of the toning. No uniforms, no hooks; the film pass reads paper_view as without
// toning.
#include <array>
#include <cmath>
#include <string>
#include <vector>

#include "film/creative.h"
#include "film/module_bake.h"
#include "film/pack.h"
#include "util/mat3.h"

namespace nlg::preview {

// Toning (13 §6.3); until Plan 3 a part of the paper branch (kind == "paper") of Pack::bake. The spectra of the
// compounds replace the defaults (row 1 toning, row 2 coloring of the paper white, only for iron blue), the silver
// density is split per support point into (silver, toning, paper white). Reflectance with surface reflection
// r · (1 − s) + s, then XYZ via view_weights and RGB via toRgb, like the core.
bool bake_from_pack_toning(const BakeContext& ctx, const json::Value& v, ModuleBakeOut& out, std::string& error) {
    if (ctx.kind != "paper") return error = "Toning and Sabattier on paper need a black-and-white paper", false;
    const json::Value& p = (*ctx.output)["paper"];
    const double dm = p["dmax"].num(), rs = p["rSurface"].num();
    Array pd = ctx.output_array("paper_dyes");  // (3, 81): silver, toning, coloring of the paper white
    // Axes as in the core: wavelengths from paper_dyes, density support points from the already baked paper_view
    const Table* base = ctx.so_far.table("paper_view");
    if (!base || base->shape.size() != 2 || pd.shape.size() != 2)
        return error = "Toning: paper_view or paper_dyes is missing", false;
    const int nw = pd.shape[1], nd = base->shape[1];
    const std::string toner = v["toner"].str();
    const auto st = creative::toner_spectrum(toner);
    const auto sb = creative::toner_spectrum("eisenblau");
    for (int i = 0; i < nw; ++i) {
        pd.data[size_t(nw) + i] = st[i];
        pd.data[size_t(2 * nw) + i] = sb[i];
    }
    const Array& pb = ctx.output_array("paper_base");
    const Array& vw = ctx.output_array("view_weights");
    develop::Mat3 to_rgb{};
    for (size_t i = 0; i < 3; ++i)
        for (size_t j = 0; j < 3; ++j) to_rgb[i][j] = p["toRgb"][i][j].num();
    std::vector<double> pv(3 * nd);
    for (int j = 0; j < nd; ++j) {
        const double d = dm * 1.05 * j / (nd - 1);
        const std::array<double, 3> comp =
            creative::toning_components(toner, v["strength"].num(), v["bleach"].num(1.0), d);
        std::array<double, 3> xyz{};
        for (int i = 0; i < nw; ++i) {
            const double dens = comp[0] * pd.data[i] + comp[1] * pd.data[size_t(nw) + i] +
                                comp[2] * pd.data[size_t(2 * nw) + i];
            const double r = std::pow(10.0, -(dens + pb.data[i])) * (1.0 - rs) + rs;
            for (int k = 0; k < 3; ++k) xyz[k] += r * vw.data[i * 3 + k];
        }
        const auto rgb = develop::mul(to_rgb, xyz);
        for (int c = 0; c < 3; ++c) pv[size_t(c) * nd + j] = rgb[c];
    }
    return out.put_table("paper_view", {3, nd}, pv, error);
}

}  // namespace nlg::preview
