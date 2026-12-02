"""Sandwich of two negatives (13, §4): lab plugin nlg.op.sandwich (exact path) and the call site negative.second
of the preview (module sandwich, lab only; schema from module.yaml).

Two negatives on top of each other in the darkroom. The densities add up, including the base and mask twice.
The second negative is a separate capture on the same film, developed normally.

Until Plan 5a, task 7 the plugin lived in nlglab/plugins/capture.py, the preview computation in
preview.PreviewRenderer.render and _film_and_output and the manifest entry in preview.bake; everything moved here
unchanged.
"""

from __future__ import annotations

import copy

import numpy as np
from scipy import ndimage

from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

__all__ = ["PLUGIN", "Sandwich", "bake_exact", "negative_second"]


class Sandwich(Plugin):
    id = "nlg.op.sandwich"
    version = "0.1.0"
    title = "Sandwich"
    domain_in = "film.density"
    domain_out = "film.density"
    spatial = True
    schema = plugin_schema("sandwich")

    def prepare(self, ctx) -> None:
        if ctx.dyes is None or "develop" not in ctx.extras:
            raise RuntimeError(f"{self.id} needs development and dyes before it.")
        self.dev = ctx.extras["develop"]
        ctx.dyes = copy.copy(ctx.dyes)
        ctx.dyes.base = 2.0 * ctx.dyes.base  # two bases (with mask) in the light path

    def apply(self, data, ctx):
        scenes = ctx.sources.get("sandwich", [])
        if not scenes:
            raise RuntimeError(f"{self.id}: no second negative (ctx.sources['sandwich']) present.")
        second = np.asarray(scenes[0], dtype=float)
        h, w, _ = data.shape
        if second.shape[:2] != (h, w):
            second = np.stack([ndimage.zoom(second[..., i], (h / second.shape[0], w / second.shape[1]), order=1)[:h, :w]
                               for i in range(3)], axis=-1)
        e = second
        sub = copy.copy(ctx)
        for p in ctx.extras["exposure_stage"]:
            e = p.apply(e, sub)
        e = e * 2.0 ** self.values["secondEv"]
        return data + self.dev.apply(e, ctx)  # densities add up (Lambert-Beer)


PLUGIN = Sandwich


def bake_exact(plugin, ctx, m: dict, out) -> None:
    """Exact path of preview.bake: exposure of the second negative for the manifest (m["sandwich"]: secondEv). The
    double base is already contained in B (prepare doubles the base in the dye model).

    plugin: prepared plugin; ctx: module_bake.BakeContext (unused); m: manifest; out: None (no bake).
    """
    m["sandwich"] = {"secondEv": plugin.values["secondEv"]}


def negative_second(dens: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """Call site negative.second of the preview (after negative.density): adds the density of the second negative.

    dens: density (h, w, 3); ctx["sandwich"]: scene of the second negative (h, w, 3) in XYZ. u: frame data
    (FRAME_KEYS) with manifest, width, height and the core functions expose (A and reciprocity, like the main
    exposure) and develop (gradation D with push and contrast). Exposure offset by secondEv and rounded to fp16 like
    the main exposure. Without m["sandwich"] in the manifest dens is returned unchanged; with it but without a scene
    it is a ValueError.
    """
    sw = (u.get("manifest") or {}).get("sandwich")
    if sw is None:
        return dens
    scene = ctx.get("sandwich")
    if scene is None:
        raise ValueError("Sandwich: second negative is missing (sandwich=…).")
    h, w = int(u["height"]), int(u["width"])
    ev2 = sw["secondEv"] * np.log10(2.0)
    # deliberately keep the fp16 rounding: the sandwich is lab_only and has no counterpart in the engine (R75)
    second = np.asarray(u["expose"](scene) + np.float32(ev2), np.float16).astype(np.float32).reshape(h, w, 3)
    return dens + u["develop"](second)
