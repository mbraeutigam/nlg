// Glow through spherical aberration as a pure bake module: bake_from_pack_glow (site exposure) appends an
// entry "glow" to the list scene_ops. The prepass SceneOptics (module scene_optics) computes it on the scene light.
// No uniforms, no hooks.
#include <algorithm>
#include <string>
#include <vector>

#include "film/module_bake.h"

namespace nlg::preview {

// Glow (13 §3.1); formerly the branch plugin == "glow" in the loop "creative blocks" of Pack::bake. The halo
// shrinks when stopping down: q = min(1, reference aperture / aperture), share · q², radius · q³ (limited to
// kMaxModuleRadiusUm); two kernels 0.6 · r/2 + 0.4 · r.
bool bake_from_pack_glow(const BakeContext& ctx, const json::Value& v, ModuleBakeOut& out, std::string& error) {
    std::vector<PreviewTables::SceneOp>* ops = out.scene_ops(error);
    if (!ops) return false;
    const double ref = v["fNumberRef"].num(2.8);
    const double q = std::min(1.0, ref / (ctx.f_number > 0 ? ctx.f_number : ref));
    const float r = static_cast<float>(std::clamp(v["radiusUm"].num() * q * q * q, 0.0, kMaxModuleRadiusUm));
    ops->push_back({"glow", static_cast<float>(v["amount"].num() * q * q), {0.5f * r, r}, {0.6f, 0.4f}});
    return true;
}

}  // namespace nlg::preview
