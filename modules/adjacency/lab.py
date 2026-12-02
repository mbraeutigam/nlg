"""Lab reference of the adjacency effects (hook negative.density), same computation as the prepass (adjacency_src →
adj_blur) and modules/adjacency/stage.glsl. It used to live in preview.py (PreviewRenderer._film_and_output). Also the
lab plugin nlg.op.adjacency (exact path, schema from module.yaml)."""

from __future__ import annotations

import numpy as np

from nlglab.modkit import blur_downscaled
from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

__all__ = ["Adjacency", "PLUGIN", "bake_exact", "bake_from_pack", "negative_density"]

MIN_SIGMA_PX = 0.5  # like kMinSigmaPx of the prepass: a smaller blur is not visible in the viewfinder
LAYERS = ("red", "green", "blue")


class Adjacency(Plugin):
    """Adjacency effects of development (inhibitor diffusion): raise the MTF at low
    frequencies above 100 %. D' = D + a · (D − G_s ⊛ D), fitted to the data-sheet MTF."""

    id = "nlg.op.adjacency"
    version = "0.1.0"
    title = "Adjacency effects"
    domain_in = "film.density"
    domain_out = "film.density"
    spatial = True
    schema = plugin_schema("adjacency")

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        out = data.copy()
        for i, k in enumerate(LAYERS):
            a = self.values["amount"][k] * self.values["scale"]
            if a > 0:
                blurred = blur_downscaled(data[..., i], self.values["radiusUm"][k] / ctx.um_per_px)
                out[..., i] = np.maximum(data[..., i] + a * (data[..., i] - blurred), 0.0)
        return out


PLUGIN = Adjacency


def negative_density(dens: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """dens (h, w, 3) density after negative.develop; ctx: log_h, px (unused; the blur needs the whole
    image).

    u: strength (factor on the adjacency effects of the film), manifest (modules.adjacency: selected, values amount,
    radius_um per layer),
    um_per_px, dens_src (density after negative.develop, intermediate value of the core from the renderer; like
    adjacency_src.frag of the engine without the color crossover before it in the same hook). D' = max(D + a · s ·
    (D − G_σ ⊛ D_src), 0) per layer with σ = radiusUm / um_per_px; only where a · s > 0 and σ ≥ 0.5 pixel. Without
    dens_src (or in a different size) it blurs dens itself. Without adjacency effects dens comes back unchanged (like
    mod_adjacency[0].x = 0 in the shader).
    """
    from scipy import ndimage

    entry = ((u.get("manifest") or {}).get("modules") or {}).get("adjacency")
    if not entry or not entry.get("selected"):
        return dens
    adj = entry["values"]
    s = float(u["strength"])
    src = u.get("dens_src")
    if src is None or np.shape(src) != np.shape(dens):
        src = dens
    out = dens
    for i in range(3):
        sig = adj["radius_um"][i] / u["um_per_px"]
        a_i = adj["amount"][i] * s
        if a_i > 0 and sig >= MIN_SIGMA_PX:
            if out is dens:
                out = dens.copy()
            blurred = ndimage.gaussian_filter(src[..., i], sig, mode="nearest")
            out[..., i] = np.maximum(out[..., i] + a_i * (out[..., i] - blurred), 0.0)
    return out


def _set_values(out, sec: dict) -> None:
    """Baked values from a section like adjacency in film.json (amount, radiusUm per layer)."""
    out.set("amount", sec["amount"])
    out.set("radius_um", sec["radiusUm"])


def bake_from_pack(ctx, values: dict, out) -> None:
    """Baking from the pack (site film, not selectable: on every bake): baked values amount (per layer, in film.json
    already times preset scale scale) and radius_um (per layer) from the section adjacency in film.json; no table.
    Without the section the module is not selected. Until Plan 5b pack_bake wrote the key adjacency into the
    manifest.

    ctx: module_bake.BakeContext (film: film.json after the adjustments); values: empty (no block); out:
    module_bake.BakeOut.
    """
    sec = ctx.film.get("adjacency")
    if sec is None:
        out.clear()
        return
    _set_values(out, sec)


def bake_exact(plugin, ctx, m: dict, out) -> None:
    """Exact path of preview.bake: characteristics of the adjacency effects via out (amount · scale and radius_um per
    layer), like bake_from_pack. It used to live in preview.bake.

    plugin: prepared lab plugin of the module; ctx: module_bake.BakeContext of the exact path (see
    preview.bake); m: manifest; out: module_bake.BakeOut of the module.
    """
    av = plugin.values
    _set_values(out, {"amount": [av["amount"][k] * av["scale"] for k in ("red", "green", "blue")],
                      "radiusUm": [av["radiusUm"][k] for k in ("red", "green", "blue")]})
