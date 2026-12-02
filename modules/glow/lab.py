"""Lab reference of the glow: baking from the pack (bake_from_pack, like bake_from_pack_glow in engine.cpp) and the lab plugin
nlg.op.glow (exact path, schema from module.yaml). Pure bake module without hooks: it appends an entry to
sceneOptics (scene_ops), which the PreviewRenderer (hook scene.source, modules/scene_optics) computes like the prepass SceneOptics of the
engine.

Light sources in the slot OPTICS (13, §3.1; 03, §5.3): energy-preserving convolution PSF = (1 − a) · δ + a · K with ∫K = 1 in
scene.linear with HDR values, so visibly only real lights glow. Radii in µm on the film.

Until Plan 3 the plugin lived in plugins/optics_scene.py and the baking in nlglab.pack_creative (bake site exposure);
both moved here unchanged. The blur scene_blur comes from nlglab.modkit.
"""

from __future__ import annotations

from nlglab.modkit import scene_blur
from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

__all__ = ["Glow", "PLUGIN", "bake_exact", "bake_from_pack"]


class Glow(Plugin):
    """Undercorrected spherical aberration: sharp core plus halo that shrinks when stopping down."""

    id = "nlg.op.glow"
    version = "0.1.0"
    title = "Glow"
    domain_in = "scene.linear"
    domain_out = "scene.linear"
    spatial = True
    schema = plugin_schema("glow")

    def effective(self, ctx) -> tuple[float, float]:
        """Share η and radius w at the aperture of the virtual camera: w ∝ N⁻³, η ∝ N⁻² (never above the reference value)."""
        v = self.values
        n = ctx.camera.f_number or v["fNumberRef"]
        q = min(1.0, v["fNumberRef"] / n)
        return v["amount"] * q**2, v["radiusUm"] * q**3

    def apply(self, data, ctx):
        eta, w_um = self.effective(ctx)
        if eta <= 0:
            return data
        r = w_um / ctx.um_per_px
        halo = 0.6 * scene_blur(data, 0.5 * r) + 0.4 * scene_blur(data, r)
        return (1.0 - eta) * data + eta * halo


PLUGIN = Glow


def bake_from_pack(ctx, values: dict, out) -> None:
    """Baking from the pack (site exposure): one entry {"op": "glow", "amount", "radiusUm"} in sceneOptics, at the
    aperture of the camera (ctx.f_number, None = reference aperture): share · q², radius · q³. No baked values.

    ctx: module_bake.BakeContext; values: values of the block (creative.json with moduleValues);
    out: module_bake.BakeOut.
    """
    v = values
    q = min(1.0, v["fNumberRef"] / (ctx.f_number or v["fNumberRef"]))
    out.scene_ops.append({"op": "glow", "amount": v["amount"] * q**2, "radiusUm": v["radiusUm"] * q**3})


def bake_exact(plugin, ctx, m: dict, out) -> None:
    """Exact path of preview.bake: entry in scene_ops (m["sceneOptics"]) with share and radius at the aperture of the
    virtual camera, in the order of the chain. It used to live in preview.bake (light sources on the scene light).

    plugin: prepared lab plugin of the module; ctx: module_bake.BakeContext of the exact path (see
    preview.bake); m: manifest; out: module_bake.BakeOut of the module (None without bake).
    """
    eta, w_um = plugin.effective(ctx.context)
    out.scene_ops.append({"op": "glow", "amount": eta, "radiusUm": w_um})
