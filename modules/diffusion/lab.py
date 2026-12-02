"""Lab reference of the diffusion filter: baking from the pack (bake_from_pack, like bake_from_pack_diffusion in
engine.cpp) and the lab plugin nlg.op.diffusion (exact path, schema from module.yaml). Pure bake module without hooks: it
appends an entry to sceneOptics (scene_ops), which the PreviewRenderer (hook scene.source, modules/scene_optics)
computes like the prepass SceneOptics of the engine.

Light sources in the slot OPTICS (13, §3.1; 03, §5.3): energy-preserving convolution PSF = (1 − a) · δ + a · K with
∫K = 1 in scene.linear. Radii in µm on the film.

Until Plan 3 the plugin lived in plugins/optics_scene.py and the baking in nlglab.pack_creative (bake site exposure);
both moved here unchanged. The blur multi_scale comes from nlglab.modkit.
"""

from __future__ import annotations

import numpy as np

from nlglab.modkit import multi_scale
from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

__all__ = ["Diffusion", "PLUGIN", "bake_exact", "bake_from_pack"]


class Diffusion(Plugin):
    """Diffusion filter in front of the lens: power-law tail as a sum of Gaussian kernels (flou)."""

    id = "nlg.op.diffusion"
    version = "0.1.0"
    title = "Diffusion filter"
    domain_in = "scene.linear"
    domain_out = "scene.linear"
    spatial = True
    schema = plugin_schema("diffusion")

    def kernel(self) -> tuple[list[float], np.ndarray]:
        v = self.values
        scale = v["focalLengthMm"] / 50.0
        radii = [v["radiusUm"] * scale * 3.0**i for i in range(int(v["levels"]))]
        w = np.array([r ** (2.0 - v["tail"]) for r in radii])  # energy per scale ∝ r^(2−k)
        return radii, w / w.sum()

    def apply(self, data, ctx):
        s = self.values["strength"]
        if s <= 0:
            return data
        radii, w = self.kernel()
        return (1.0 - s) * data + s * multi_scale(data, [r / ctx.um_per_px for r in radii], w)


PLUGIN = Diffusion


def bake_from_pack(ctx, values: dict, out) -> None:
    """Baking from the pack (site exposure): one entry {"op": "diffusion", "amount", "radiiUm", "weights"} in
    sceneOptics; radii radiusUm · f/50 mm · 3^i, weights ∝ r^(2 − tail) with sum 1. No baked values.

    ctx: module_bake.BakeContext (unused); values: values of the block (creative.json with moduleValues);
    out: module_bake.BakeOut.
    """
    v = values
    sc = v["focalLengthMm"] / 50.0
    radii = [v["radiusUm"] * sc * 3.0**i for i in range(int(v["levels"]))]
    w = np.array([r ** (2.0 - v["tail"]) for r in radii])
    out.scene_ops.append({"op": "diffusion", "amount": v["strength"], "radiiUm": radii,
                          "weights": (w / w.sum()).tolist()})


def bake_exact(plugin, ctx, m: dict, out) -> None:
    """Exact path of preview.bake: entry in scene_ops (m["sceneOptics"]) with strength, radii and weights of the
    kernels, in the order of the chain. It used to live in preview.bake (light sources on the scene light).

    plugin: prepared lab plugin of the module; ctx: module_bake.BakeContext of the exact path (see
    preview.bake); m: manifest; out: module_bake.BakeOut of the module (None without bake).
    """
    radii, wts = plugin.kernel()
    out.scene_ops.append({"op": "diffusion", "amount": plugin.values["strength"], "radiiUm": radii,
                          "weights": wts.tolist()})
