// Diffusion filter as a pure bake module: bake_from_pack_diffusion (site exposure) appends an entry "diffusion"
// with several Gaussian kernels to the list scene_ops. The prepass SceneOptics (module scene_optics) computes it on the
// scene light. No uniforms, no hooks.
#include <algorithm>
#include <cmath>
#include <string>
#include <utility>
#include <vector>

#include "film/module_bake.h"

namespace nlg::preview {

// Diffusion (13 §3.1); formerly the branch plugin == "diffusion" in the loop "creative blocks" of Pack::bake.
// Radii radiusUm · f/50 mm · 3^i, weights ∝ r^(2 − tail), normalized to sum 1.
bool bake_from_pack_diffusion(const BakeContext&, const json::Value& v, ModuleBakeOut& out, std::string& error) {
    std::vector<PreviewTables::SceneOp>* ops = out.scene_ops(error);
    if (!ops) return false;
    PreviewTables::SceneOp op{"diffusion", static_cast<float>(v["strength"].num()), {}, {}};
    const double sc = v["focalLengthMm"].num(50.0) / 50.0;
    double sum = 0.0;
    std::vector<double> wts;
    // Block values can come from third-party recipes: limit levels and radii
    const int levels = static_cast<int>(std::clamp(v["levels"].num(5), 1.0, double(kMaxModuleLevels)));
    for (int i = 0; i < levels; ++i) {
        const double r = std::clamp(v["radiusUm"].num() * sc * std::pow(3.0, i), 1.0, kMaxModuleRadiusUm);
        op.radii_um.push_back(static_cast<float>(r));
        wts.push_back(std::pow(r, 2.0 - v["tail"].num()));
        sum += wts.back();
    }
    if (!(sum > 0.0) || !std::isfinite(sum)) return error = "diffusion: invalid weights", false;
    for (double x : wts) op.weights.push_back(static_cast<float>(x / sum));
    ops->push_back(std::move(op));
    return true;
}

}  // namespace nlg::preview
