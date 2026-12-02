"""Lab reference of the veil: baking from the pack (bake_from_pack, like bake_from_pack_veil in engine.cpp) and the
lab plugin nlg.op.veil (exact path, schema from module.yaml). Pure bake module without hooks: it appends an entry to
sceneOptics (scene_ops), which the PreviewRenderer (hook scene.source, modules/scene_optics) computes like the
SceneOptics prepass of the engine.

Light sources in the slot OPTIK (13, §3.1; 03, §5.3): energy-conserving convolution PSF = (1 − a) · δ + a · K with
∫K = 1 in scene.linear. Radii in µm on the film.

Until Plan 3 the plugin lived in plugins/optics_scene.py, the baking in nlglab.pack_creative (bake site exposure);
both moved here unchanged. The blur scene_blur comes from nlglab.modkit.
"""

from __future__ import annotations

from nlglab.modkit import scene_blur
from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

__all__ = ["PLUGIN", "Veil", "bake_exact", "bake_from_pack"]


class Veil(Plugin):
    """Veil from stray light in the lens (coating): very wide kernel, lifts shadows, lowers contrast."""

    id = "nlg.op.veil"
    version = "0.1.0"
    title = "Veil"
    domain_in = "scene.linear"
    domain_out = "scene.linear"
    spatial = True
    schema = plugin_schema("veil")

    def apply(self, data, ctx):
        g = self.values["amount"]
        if g <= 0:
            return data
        return (1.0 - g) * data + g * scene_blur(data, self.values["radiusUm"] / ctx.um_per_px)


PLUGIN = Veil


def bake_from_pack(ctx, values: dict, out) -> None:
    """Baking from the pack (site exposure): one entry {"op": "veil", "amount", "radiusUm"} in sceneOptics. No baked
    values.

    ctx: module_bake.BakeContext (unused); values: values of the block (creative.json with moduleValues);
    out: module_bake.BakeOut.
    """
    out.scene_ops.append({"op": "veil", "amount": values["amount"], "radiusUm": values["radiusUm"]})


def bake_exact(plugin, ctx, m: dict, out) -> None:
    """Exact path of preview.bake: entry in scene_ops (m["sceneOptics"]) with share and radius, in the order of the
    chain. Formerly in preview.bake (light sources on the scene light).

    plugin: prepared lab plugin of the module; ctx: module_bake.BakeContext of the exact path (see
    preview.bake); m: manifest; out: module_bake.BakeOut of the module (None without bake).
    """
    out.scene_ops.append({"op": "veil", "amount": plugin.values["amount"], "radiusUm": plugin.values["radiusUm"]})
