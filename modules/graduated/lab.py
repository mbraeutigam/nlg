"""Lab reference of the graduated filter (hook exposure.model), same computation as modules/graduated/stage.glsl, the
baking from the pack (bake_from_pack, like bake_from_pack_graduated in engine.cpp) and the lab plugin nlg.op.graduated
(exact path, schema from module.yaml).

Previously the computation of the hook lived in preview.py (PreviewRenderer._expose_a), the baking in
nlglab.pack_creative (bake site exposure) and the plugin in plugins/filters.py; all moved here unchanged.
"""

from __future__ import annotations

import numpy as np

from nlglab import masks
from nlglab.modkit import Lut3D
from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin
from nlglab.spectral import WL, cmfs

__all__ = ["Graduated", "PLUGIN", "TABLE_LAYOUTS", "bake_exact", "bake_from_pack", "exposure_model", "mask",
           "tinted_density"]


# --- Transmission (until Plan 5b, task 5 in nlglab.modkit; body verbatim) ----------------------------------------

def tinted_density(stops: float, color: str, wl: np.ndarray | None = None,
                   v_bar: np.ndarray | None = None) -> np.ndarray:
    """Spectral transmission of a filter with `stops` stops of density, per wavelength of the grid wl (default WL:
    81 values, 380 … 780 nm).

    color: "neutral", "tabak" (more density in the blue) or "blau" (more in the red); the transmission weighted by
    luminous sensitivity with v_bar (V(λ) on wl, default cmfs()[:, 1]) is 2^−stops. The pack path (bake_from_pack of
    the gradient) passes the grid and V(λ) from its context.
    """
    # formerly nlglab.plugins.filters.tinted_density; since Plan 5a, task 8 also the pack path (formerly
    # pack_creative.tinted_density, same computation with wl and v_bar from the caller)
    wl = WL if wl is None else wl
    if color == "neutral" or stops == 0:
        return np.full(len(wl), 2.0 ** -stops)
    s = 1.0 / (1.0 + np.exp(-(wl - 560.0) / 35.0))  # 0 in the blue, 1 in the red
    shape = 1.5 - s if color == "tabak" else 0.5 + s  # tabak: more density in the blue; blau: more in the red
    v = cmfs()[:, 1] if v_bar is None else v_bar
    # Scale until the transmission weighted by luminous sensitivity is 2^−stops (bisection)
    lo, hi = 0.0, 10.0 * stops + 1.0
    for _ in range(60):
        k = 0.5 * (lo + hi)
        t = 2.0 ** (-k * shape)
        lo, hi = (k, hi) if (t * v).sum() / v.sum() > 2.0**-stops else (lo, k)
    return 2.0 ** (-0.5 * (lo + hi) * shape)


class Graduated(Plugin):
    """Graduated filter (gray, tobacco, blue) with physical edge blur."""

    id = "nlg.op.graduated"
    version = "0.1.0"
    title = "Graduated filter"
    domain_in = "scene.linear"
    domain_out = "scene.linear"
    schema = plugin_schema("graduated")

    def prepare(self, ctx) -> None:
        v = self.values
        self.t = tinted_density(v["stops"], v["color"])
        ctx.extras.setdefault("masked_mods", {})[id(self)] = {"t": self.t, "mask": self.mask, "id": self.id}

    def width_mm(self, ctx, frame_h_mm: float) -> float:
        v = self.values
        n = ctx.camera.f_number or v["fNumberRef"]
        pupil = v["focalLengthMm"] / n
        base = 0.30 * frame_h_mm if v["hardness"] == "weich" else 0.02 * frame_h_mm
        return base + v["edgeBlurMm"] * pupil

    def mask(self, h: int, w: int, ctx) -> np.ndarray:
        v = self.values
        frame_h = h * ctx.um_per_px / 1000.0
        return masks.gradient(h, w, ctx.um_per_px, angle_deg=v["angleDeg"], offset_mm=v["position"] * frame_h / 2.0,
                              width_mm=self.width_mm(ctx, frame_h), soft=v["hardness"] == "weich", reverse=v["reverse"])

    def apply(self, data, ctx):
        return data


PLUGIN = Graduated


def bake_from_pack(ctx, values: dict, out) -> None:
    """Baking from the pack (site exposure): table A with filter (a_lut_grad) and the values of the mask.

    ctx: module_bake.BakeContext (wl, cmfs, refl, weights, scale, f_number, image size); values: values of the block
    (creative.json with moduleValues); out: module_bake.BakeOut. Always sets all baked values so that a later gradient
    in the recipe completely replaces those of an earlier one.
    """
    v = values
    t = tinted_density(v["stops"], v["color"], ctx.wl, ctx.cmfs[:, 1])  # pack path: grid and V(λ) from ctx
    h = (ctx.refl @ (ctx.weights * t[:, None])) * ctx.scale[..., None]
    lut = np.zeros(h.shape[:-1] + (4,))
    lut[..., :3] = np.log(np.maximum(h, 1e-30))
    out.put_table("a_lut_grad", lut)
    n = ctx.f_number or v["fNumberRef"]
    base = (0.30 if v["hardness"] == "weich" else 0.02) * ctx.frame_h_mm
    out.set("angle_deg", v["angleDeg"])
    out.set("offset_mm", v["position"] * ctx.frame_h_mm / 2.0)
    out.set("width_mm", base + v["edgeBlurMm"] * v["focalLengthMm"] / n)
    out.set("soft", 1.0 if v["hardness"] == "weich" else 0.0)
    out.set("reverse", 1.0 if v["reverse"] else 0.0)


def _selected(u: dict) -> dict | None:
    """Baked values of the gradient from the manifest (modules.graduated.values), None without selection."""
    g = ((u.get("manifest") or {}).get("modules") or {}).get("graduated")
    return g["values"] if g and g.get("selected") else None


def mask(px: np.ndarray, u: dict) -> np.ndarray:
    """Gradient mask (masks.gradient) at the pixel centers px (N, 2) → (N, 1) float32; 1 on the dense side."""
    g = u["manifest"]["modules"]["graduated"]["values"]
    h, w = int(u["height"]), int(u["width"])
    full = masks.gradient(h, w, float(u["um_per_px"]), angle_deg=g["angle_deg"], offset_mm=g["offset_mm"],
                          width_mm=g["width_mm"], soft=bool(g["soft"]), reverse=bool(g["reverse"]))
    px = np.asarray(px).reshape(-1, 2)
    ix = np.clip(np.floor(px[:, 0]).astype(int), 0, w - 1)
    iy = np.clip(np.floor(px[:, 1]).astype(int), 0, h - 1)
    return full[iy, ix].reshape(-1, 1).astype(np.float32)


def _table(arr: np.ndarray, u: dict):
    """Table A with filter as Lut3D; built once per table in the renderer state."""
    state = u.get("state")
    cached = state.get("graduated") if state is not None else None
    if cached is None or cached[0] is not arr:
        cached = (arr, Lut3D(arr))
        if state is not None:
            state["graduated"] = cached
    return cached[1]


def exposure_model(ln_h: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """ln_h (N, 3) ln H from the A-LUT; ctx: lut (N, 3) coordinate in the A-LUT as in the shader (tc(c2), tc(c1),
    position in the grid per brightest channel), px (N, 2) pixel centers.

    u: manifest (modules.graduated: selected, values angle_deg, offset_mm, width_mm, soft, reverse), arrays
    (a_lut_grad: table A with filter), state, width, height, um_per_px. Without selection or without a table ln_h is
    returned unchanged (like mod_graduated[0].x = 0 in the shader).

    Returns: ln H = ln((1 − m) · H(A) + m · H(A with filter)).
    """
    g = _selected(u)
    arr = (u.get("arrays") or {}).get("a_lut_grad")
    if g is None or arr is None:
        return ln_h
    # coordinate back onto the axes of the table (uu, c1, c2 in 0 … 1, grid mi), as Lut3D expects them
    lut = np.asarray(ctx["lut"], np.float64).reshape(-1, 3)
    c2 = (lut[:, 0] * 33.0 - 0.5) / 32.0
    c1 = (lut[:, 1] * 33.0 - 0.5) / 32.0
    z = lut[:, 2] * 99.0
    mi = np.clip(np.floor(z / 33.0), 0, 2)
    uu = (z - mi * 33.0 - 0.5) / 32.0
    h1 = np.exp(ln_h)
    h2 = np.exp(_table(arr, u)(uu, c1, c2, mi)[:, :3])
    return np.log(np.maximum(h1 + mask(ctx["px"], u) * (h2 - h1), 1e-30))


# Layout of the module's table in manifest.json (formerly preview.TABLE_LAYOUTS)
TABLE_LAYOUTS = {"a_lut_grad": "like a_lut, with graduated filter"}


def bake_exact(plugin, ctx, m: dict, out) -> None:
    """Exact path of preview.bake: second table A with filter (ctx.a_masked[0], mixed with the mask, 13 §3.3)
    and baked values as in bake_from_pack. Formerly in preview.bake (block "Graduated filter" and check in _plugins).

    plugin: prepared lab plugin of the module; ctx: module_bake.BakeContext of the exact path (see
    preview.bake); m: manifest; out: module_bake.BakeOut of the module (None without bake).
    H = (1 − m) · H(a_lut) + m · H(a_lut_grad). At most one graduated filter in the chain (otherwise ValueError).
    """
    if sum(p.short == plugin.short for p in ctx.chain) > 1:
        raise ValueError("Preview: at most one graduated filter.")
    if not ctx.a_masked:
        return
    out.put_table("a_lut_grad", ctx.a_masked[0])
    frame_h = ctx.frame_h_mm
    gv = plugin.values
    out.set("angle_deg", gv["angleDeg"])
    out.set("offset_mm", gv["position"] * frame_h / 2.0)
    out.set("width_mm", plugin.width_mm(ctx.context, frame_h))
    out.set("soft", 1.0 if gv["hardness"] == "weich" else 0.0)
    out.set("reverse", 1.0 if gv["reverse"] else 0.0)
