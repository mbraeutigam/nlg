// Veil from stray light in the lens as a pure bake module: bake_from_pack_veil (site exposure) appends an
// entry "veil" with a wide kernel to the list scene_ops. The prepass SceneOptics (module scene_optics) applies
// it to the scene light. No uniforms, no hooks.
#include <algorithm>
#include <string>
#include <vector>

#include "film/module_bake.h"

namespace nlg::preview {

// Veil (13 §3.1); formerly the branch plugin == "veil" in the loop "creative blocks" of Pack::bake. One kernel
// with weight 1, radius limited to kMaxModuleRadiusUm.
bool bake_from_pack_veil(const BakeContext&, const json::Value& v, ModuleBakeOut& out, std::string& error) {
    std::vector<PreviewTables::SceneOp>* ops = out.scene_ops(error);
    if (!ops) return false;
    ops->push_back({"veil", static_cast<float>(v["amount"].num()),
                    {static_cast<float>(std::clamp(v["radiusUm"].num(), 0.0, kMaxModuleRadiusUm))}, {1.0f}});
    return true;
}

}  // namespace nlg::preview
