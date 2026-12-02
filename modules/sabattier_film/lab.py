"""Lab reference of the Sabattier on film (hook negative.develop), same computation as modules/sabattier_film/stage.glsl
with the Mackie lines of the prepass (sabattier_film_src → adj_blur), the baking from the pack (bake_from_pack, like
bake_from_pack_sabattier_film in engine.cpp) and the lab plugin nlg.op.second-exposure (exact path, schema from
module.yaml).

Until Plan 2b the computation of the hook lived in preview.py (PreviewRenderer._sabattier_film), the baking in
nlglab.pack_creative.apply_film, the plugin in plugins/sabattier.py (deleted); all moved here unchanged. The parts shared
with modules/sabattier_paper (sabattier_partial, sabattier_remaining, mackie) come from
nlglab.effects.sabattier (until Plan 5b, task 5 from nlglab.modkit).
"""

from __future__ import annotations

import numpy as np

from nlglab.effects.sabattier import mackie, mackie_source, sabattier_partial, sabattier_remaining
from nlglab.modkit import frame_prepass, lerp1d
from nlglab.modules_schema import plugin_schema
from nlglab.pack_basis import illuminant_from_cct as pack_illuminant
from nlglab.plugin_base import Plugin
from nlglab.spectral import illuminant_from_cct

__all__ = ["PLUGIN", "SecondExposure", "bake_exact", "bake_from_pack", "negative_develop"]


class SecondExposure(Plugin):
    """Sabattier on film (color: per layer, light color of the second exposure)."""

    id = "nlg.op.second-exposure"
    version = "0.1.0"
    title = "Sabattier (film)"
    domain_in = "film.density"
    domain_out = "film.density"
    spatial = True
    changes_film = "Sabattier"
    schema = plugin_schema("sabattier_film")

    def prepare(self, ctx) -> None:
        dev = ctx.extras.get("develop")
        if dev is None:
            raise RuntimeError(f"{self.id} needs development before it.")
        v = self.values
        light = illuminant_from_cct(v["lightCctK"]) @ ctx.extras["film_sensitivity"]
        self.h2 = 10.0 ** ctx.film.log10_h_mid_box * 2.0 ** v["strengthEv"] * light
        self.p = sabattier_partial(v["tau"])
        self.q = sabattier_remaining(v["tau"])
        self.dev = dev

    def pointwise(self, dens: np.ndarray) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
        """(d total without Mackie, d₁τ, d₂) per layer from the normally developed density."""
        dev = self.dev
        fog = np.array(dev.fog)
        span = np.maximum(np.array(dev.dmax) - fog, 1e-3)
        d = np.clip(dens - fog, 0.0, span)
        d1t = self.p * d
        h2 = self.h2 * 10.0 ** (-d1t) * np.maximum(1.0 - d1t / span, 0.0)
        log_h2 = np.log10(np.maximum(h2, 1e-12))
        c2 = np.empty_like(d)
        for i in range(3):
            lo, hi = dev.range[i]
            c2[..., i] = dev.curve_value(i, np.clip(log_h2[..., i], lo, hi)) - fog[i]
        d2 = self.q * np.clip(c2, 0.0, None)
        return d, d1t, d2

    def apply(self, data, ctx):
        fog = np.array(self.dev.fog)
        span = np.maximum(np.array(self.dev.dmax) - fog, 1e-3)
        d, d1t, d2 = self.pointwise(data)
        sig = self.values["mackieUm"] / ctx.um_per_px
        for i in range(3):
            d2[..., i] = mackie(d2[..., i], d1t[..., i], self.values["mackie"], sig)
        return fog + np.minimum(d + d2, span)


PLUGIN = SecondExposure


def bake_from_pack(ctx, values: dict, out) -> None:
    """Baking from the pack (site film): baked values p, q, h2 (per layer), mackie, mackie_um; no table.

    ctx: module_bake.BakeContext (pack, layer_response, log10_h_mid_box); values: values of the block (creative.json
    with moduleValues); out: module_bake.BakeOut. H₂ = H_mid,box · 2^strengthEv · layer exposure under lightCctK.
    """
    v = values
    light = pack_illuminant(v["lightCctK"], ctx.pack) @ ctx.layer_response
    h2 = 10.0 ** ctx.log10_h_mid_box * 2.0 ** v["strengthEv"] * light
    out.set("p", sabattier_partial(v["tau"]))
    out.set("q", sabattier_partial(1.0 - v["tau"]))
    out.set("h2", h2)
    out.set("mackie", v["mackie"])
    out.set("mackie_um", v["mackieUm"])


def negative_develop(dens: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """dens (h, w, 3) developed density; ctx: log_h, px (unused).

    u: manifest (modules.sabattier_film: selected, values p, q, h2 per layer, mackie, mackie_um; develop: fog, dmax,
    range), arrays (d_curves), um_per_px. Without selection dens is returned unchanged (like mod_sabattier_film[0].x = 0
    in the shader).
    """
    m = u.get("manifest") or {}
    sel = (m.get("modules") or {}).get("sabattier_film")
    if not (sel and sel.get("selected")):
        return dens
    sab = sel["values"]
    dv = m["develop"]
    fog, dmax = np.asarray(dv["fog"], np.float32), np.asarray(dv["dmax"], np.float32)
    span = np.maximum(dmax - fog, 1e-3)
    d = np.clip(dens - fog, 0.0, span)
    d1t = sab["p"] * d
    h2 = np.asarray(sab["h2"], np.float32) * 10.0 ** (-d1t) * np.maximum(1.0 - d1t / span, 0.0)
    sigma = sab["mackie_um"] / u["um_per_px"]
    # Source of the Mackie lines per layer from the main image (prepass sabattier_film_src of the engine); the gray reference
    # of the strength in the same render reads it again (frame_prepass) instead of computing it from the gray area
    around = None
    if sab["mackie"] > 0 and sigma >= 0.3:
        around = frame_prepass(u, "sabattier_film", lambda: [mackie_source(d1t[..., i], sigma) for i in range(3)])
    out = np.empty_like(dens)
    for i in range(3):
        lo, hi = dv["range"][i]
        c2 = lerp1d(u["arrays"]["d_curves"][i], (np.log10(np.maximum(h2[..., i], 1e-12)) - lo) / (hi - lo)) - fog[i]
        d2 = mackie(sab["q"] * np.clip(c2, 0.0, None), d1t[..., i], sab["mackie"], sigma,
                    around=None if around is None else around[i])
        out[..., i] = fog[i] + np.minimum(d[..., i] + d2, span[i])
    return out


def bake_exact(plugin, ctx, m: dict, out) -> None:
    """Exact path of preview.bake: baked values like bake_from_pack from the prepared plugin (pointwise via the
    curves, Mackie downscaled). Formerly in preview.bake (block "Sabattier").

    plugin: prepared lab plugin of the module; ctx: module_bake.BakeContext of the exact path (see
    preview.bake); m: manifest; out: module_bake.BakeOut of the module (None without bake).
    """
    se = plugin
    out.set("p", se.p)
    out.set("q", se.q)
    out.set("h2", se.h2)
    out.set("mackie", se.values["mackie"])
    out.set("mackie_um", se.values["mackieUm"])
