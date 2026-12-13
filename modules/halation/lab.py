"""Lab reference of halation, same computation as the prepass (halation_src → halation_blur) and modules/halation/stage.glsl,
and the lab plugin nlg.op.halation (exact path, schema from module.yaml)."""

from __future__ import annotations

import numpy as np

from nlglab.modkit import blur, blur_downscaled, downsample, upsample
from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

LAYERS = ("red", "green", "blue")
# Film without anti-halation layer (frame entry base_glow, black-and-white infrared): share per layer and radius
BARE_SHARE = 0.25
BARE_RADIUS_UM = 230.0


class Halation(Plugin):
    """Light is reflected at the back of the base and exposes the layers again,
    most strongly the red layer at the bottom. Kernel: diffuse disc as a mix of two Gaussian kernels."""

    id = "nlg.op.halation"
    version = "0.1.0"
    title = "Halation"
    domain_in = "film.exposure"
    domain_out = "film.exposure"
    spatial = True
    schema = plugin_schema("halation")

    def prepare(self, ctx) -> None:
        ctx.extras["anti_halation"] = self.values["antiHalation"]  # also for the light leak (13, §5.4)

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        v = self.values
        if v["amount"] == 0:
            return data
        r = v["radiusUm"] / ctx.um_per_px
        src = data[..., 0]  # red light reaches the base most strongly
        halo = 0.6 * blur_downscaled(src, 0.5 * r) + 0.4 * blur_downscaled(src, r)
        out = data.copy()
        for i, k in enumerate(LAYERS):
            out[..., i] += v["amount"] * v["strength"][k] * halo
        return out


PLUGIN = Halation


def halo(red: np.ndarray, r_px: float) -> tuple[np.ndarray, int]:
    """Halo from the red layer H (h, w): downscaled by f (1, 2 or 4 depending on the radius), 0.6 · G(σ/2) + 0.4 · G(σ)."""
    factor = 4 if r_px >= 8 else (2 if r_px >= 4 else 1)
    small = downsample(red, factor)
    rs = r_px / factor
    return 0.6 * blur(small, 0.5 * rs) + 0.4 * blur(small, rs), factor


def exposure_logh(log_h: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """log_h (h, w, 3) log10 H per layer; ctx: px pixel center (unused; the halo needs the whole image).

    u: strength (factor on the halation of the film), manifest (modules.halation: selected, values amount, radius_um,
    strength per layer), um_per_px, state (dict between frames), prepass_source ("current" or "previous": halo
    from frame N or N−1, viewfinder approximation docs/08 §4), base_glow (0 … 1, default 0: share by which the film
    lacks an anti-halation layer; share per layer and radius move towards BARE_SHARE and BARE_RADIUS_UM).
    """
    entry = ((u.get("manifest") or {}).get("modules") or {}).get("halation")
    if not entry or not entry.get("selected"):
        return log_h
    hal = entry["values"]
    a = hal["amount"] * float(u["strength"])
    bare = float(u.get("base_glow", 0.0))
    if not a > 0 and not bare > 0:  # off: like the dispatcher in the shader (mod_halation[0].x = 0)
        return log_h
    share, radius_um = hal["strength"], hal["radius_um"]
    if bare > 0:
        share = [a * s + (BARE_SHARE - a * s) * bare for s in share]
        a, radius_um = 1.0, radius_um + (BARE_RADIUS_UM - radius_um) * bare
    h, w = log_h.shape[:2]
    halo_small, factor = halo(10.0 ** log_h[..., 0], radius_um / u["um_per_px"])
    state = u.get("state")
    state = {} if state is None else state
    prev = state.get("halation")
    src = halo_small if u.get("prepass_source", "current") == "current" or prev is None else prev
    state["halation"] = halo_small
    up = upsample(src, factor, h, w)
    lin = 10.0 ** log_h
    for i in range(3):
        lin[..., i] += a * share[i] * up
    # unrounded like halation_exposure_logh in the engine (float32); until R75 (Plan 5b, task 5) rounded to fp16
    return np.log10(np.maximum(lin, 1e-12))


def _set_values(out, sec: dict) -> None:
    """Baked values from a section like halation in film.json (amount, radiusUm, strength per layer)."""
    out.set("amount", sec["amount"])
    out.set("radius_um", sec["radiusUm"])
    out.set("strength", sec["strength"])


def bake_from_pack(ctx, values: dict, out) -> None:
    """Baking from the pack (site film, not selectable: on every bake): baked values amount, radius_um, strength (per
    layer) from the section halation in film.json; no table. Without the section the module is not selected.
    Until Plan 5b pack_bake wrote the key halation into the manifest.

    ctx: module_bake.BakeContext (film: film.json after the adjustments); values: empty (no block); out:
    module_bake.BakeOut.
    """
    sec = ctx.film.get("halation")
    if sec is None:
        out.clear()
        return
    _set_values(out, sec)


def bake_exact(plugin, ctx, m: dict, out) -> None:
    """Exact path of preview.bake: halation parameters via out (amount, radius_um, strength per layer), like
    bake_from_pack. Formerly in preview.bake.

    plugin: prepared lab plugin of the module; ctx: module_bake.BakeContext of the exact path (see
    preview.bake); m: manifest; out: module_bake.BakeOut of the module.
    """
    hv = plugin.values
    _set_values(out, {"amount": hv["amount"], "radiusUm": hv["radiusUm"],
                      "strength": [hv["strength"][k] for k in ("red", "green", "blue")]})
