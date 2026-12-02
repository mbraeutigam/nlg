"""Lab reference of the multiple exposure (hook exposure.sum), same computation as modules/multi_exposure/stage.glsl,
the baking from the pack (bake_from_pack, like bake_from_pack_multi_exposure in engine.cpp) and the lab plugin
nlg.op.multi-exposure (exact path, schema from module.yaml).

Formerly the computation of the hook lived in preview.py (PreviewRenderer.render), the baking in
nlglab.pack_creative (bake site exposure), the plugin in plugins/creative_film.py; everything moved here unchanged.
The module computes the further partial exposures itself via the core function u["expose"] of the renderer (without
light sources and lens, with its own time for the reciprocity, like multi_exposure_src in the engine) from the scenes
u["extra_scenes"] (render(exposures=…)) and sums them like the texture multi_exposure_sum. Weighting and position of
the double exposure (docs/26) exist only in the engine; the lab computes with evEach.
"""

from __future__ import annotations

import copy

import numpy as np
from scipy import ndimage

from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

__all__ = ["MultiExposure", "PLUGIN", "bake_exact", "bake_from_pack", "exposure_sum"]


class MultiExposure(Plugin):
    """Several exposures on the same image: H = Σ Hₖ, each with its own reciprocity (13, §4.1)."""

    id = "nlg.op.multi-exposure"
    version = "0.1.0"
    title = "Multiple exposure"
    domain_in = "film.exposure"
    domain_out = "film.exposure"
    spatial = True  # needs the second images; not in the film probe
    schema = plugin_schema("multi_exposure")

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        scenes = ctx.sources.get("exposures", [])
        if not scenes:
            raise RuntimeError(f"{self.id}: no further exposures (ctx.sources['exposures']) present.")
        stage = ctx.extras["exposure_stage"]
        sub = copy.copy(ctx)
        sub.camera = copy.copy(ctx.camera)
        if self.values["shutterS"]:
            sub.camera.shutter_s = self.values["shutterS"]
        total = data.copy()
        h, w, _ = data.shape
        for scene in scenes:
            scene = np.asarray(scene, dtype=float)
            if scene.shape[:2] != (h, w):
                scene = np.stack([ndimage.zoom(scene[..., i], (h / scene.shape[0], w / scene.shape[1]), order=1)[:h, :w]
                                  for i in range(3)], axis=-1)
                ctx.note("Second image scaled to the image size.")
            e = scene
            for p in stage:  # exposure and reciprocity of the partial exposure
                e = p.apply(e, sub)
            total += e
        n = 1 + len(scenes)
        return total * 2.0 ** self.values["evEach"] * n ** (-self.values["intermittency"])


PLUGIN = MultiExposure


def bake_from_pack(ctx, values: dict, out) -> None:
    """Baking from the pack (site exposure): baked values ev_each, intermittency, shutter_s; no table.

    values: values of the block (creative.json with moduleValues); out: module_bake.BakeOut. An empty shutterS
    (None) becomes 0 = "like the first", like v["shutterS"].num(0.0) in the engine. ctx stays unused.
    """
    out.set("ev_each", values["evEach"])
    out.set("intermittency", values["intermittency"])
    out.set("shutter_s", values["shutterS"] or 0.0)


def exposure_sum(log_h: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """log_h (h, w, 3) log10 H of the main exposure; ctx: px pixel center (unused, without position).

    u: manifest (modules.multi_exposure: selected, values ev_each, intermittency, shutter_s), extra_scenes (list of the
    further scenes (h, w, 3) in XYZ, n entries), expose (core function expose(scene_xyz, shutter_s=None) -> log10 H
    (N, 3)). Each further scene is exposed with the time shutter_s (0 = like the first, i.e. None).
    H = (H₁ + Σ Hₖ) · 2^evEach · (1 + n)^(−intermittency). Without selection log_h is returned unchanged (like
    mod_multi_exposure[0].x = 0 in the shader); selected without further scenes is a ValueError.
    """
    me = ((u.get("manifest") or {}).get("modules") or {}).get("multi_exposure")
    if not (me and me.get("selected")):
        return log_h
    v = me["values"]
    scenes = u.get("extra_scenes") or []
    if not scenes:
        raise ValueError("Multiple exposure: further exposures are missing (exposures=…).")
    h, w = log_h.shape[:2]
    t = v["shutter_s"] or None  # 0 = like the first
    extras = [(10.0 ** u["expose"](scene, t)).reshape(h, w, 3) for scene in scenes]
    lin = 10.0 ** log_h
    for extra in extras:
        lin = lin + extra
    lin = lin * np.float32(2.0 ** v["ev_each"] * (1 + len(extras)) ** (-v["intermittency"]))
    return np.log10(np.maximum(lin, 1e-12))


def bake_exact(plugin, ctx, m: dict, out) -> None:
    """Exact path of preview.bake: baked values like bake_from_pack from the values of the plugin (shutterS empty = 0 =
    like the first). Formerly in preview.bake (block "Multiple exposure").

    plugin: prepared lab plugin of the module; ctx: module_bake.BakeContext of the exact path (see
    preview.bake); m: manifest; out: module_bake.BakeOut of the module (None without bake).
    """
    bake_from_pack(ctx, plugin.values, out)
