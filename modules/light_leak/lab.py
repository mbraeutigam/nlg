"""Lab reference of the light leak (hook exposure.sum), same computation as modules/light_leak/stage.glsl, the baking
from the pack (bake_from_pack, like bake_from_pack_light_leak in engine.cpp) and the lab plugin nlg.op.light-leak
(exact path, schema from module.yaml).

Formerly the computation lived in preview.py (PreviewRenderer.render) and added before the logarithm. As a hook on
log10 H the same formula as in the shader applies: log10(10^log_h + leak · hWhite). The baking lived in
nlglab.pack_creative (bake site exposure), the plugin together with LEAK_BASE (share per anti-halation) in the plugin
package (creative_film); everything moved here unchanged.
"""

from __future__ import annotations

from types import SimpleNamespace

import numpy as np
from scipy import ndimage

from nlglab import masks
from nlglab.modkit import upsample
from nlglab.modules_schema import plugin_schema
from nlglab.pack_basis import illuminant_from_cct as pack_illuminant
from nlglab.plugin_base import Plugin
from nlglab.spectral import illuminant_from_cct

__all__ = ["LEAK_BASE", "LightLeak", "PLUGIN", "TABLE_LAYOUTS", "bake_exact", "bake_from_pack", "exposure_sum"]

# Light leak through the base per anti-halation: share that reaches the emulsion (estimate); used by the plugin and by
# baking
LEAK_BASE = {"none": 1.0, "grey-base": 0.35, "bw-grey-base": 0.35, "dye-layer": 0.25, "remjet": 0.02}


class LightLeak(Plugin):
    """Light leak through a leaky back, at the start of the film or at the front (bellows, mount) (13, §5.4)."""

    id = "nlg.op.light-leak"
    version = "0.1.0"
    title = "Light leak"
    domain_in = "film.exposure"
    domain_out = "film.exposure"
    spatial = True
    schema = plugin_schema("light_leak")

    def prepare(self, ctx) -> None:
        light = illuminant_from_cct(self.values["lightCctK"])
        self.layer = light @ ctx.extras["film_sensitivity"]  # neutral under the reference light of the film = 1

    def pattern(self, h: int, w: int, ctx) -> np.ndarray:
        v = self.values
        return masks.light_leak(h, w, ctx.um_per_px, kind=v["kind"], edge=v["edge"], size_mm=v["sizeMm"], seed=int(v["seed"]))

    def layer_weights(self, ctx) -> np.ndarray:
        v = self.values
        wts = self.layer.copy()
        if v["kind"] == "back":
            base = LEAK_BASE.get(ctx.extras.get("anti_halation", "grey-base"), 0.35)
            # Through the base first the red layer, behind it green and blue (attenuated)
            wts = wts * base * np.array([1.0, v["attenuation"]["green"], v["attenuation"]["blue"]])
        return wts

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        h, w, _ = data.shape
        # The light does not come through the lens: independent of aperture, time and exposure compensation.
        # The reference is the gray card at nominal sensitivity.
        peak = 10.0 ** ctx.film.log10_h_mid_box * 2.0 ** self.values["strengthEv"]
        return data + peak * self.pattern(h, w, ctx)[..., None] * self.layer_weights(ctx)


PLUGIN = LightLeak


def bake_from_pack(ctx, values: dict, out) -> None:
    """Baking from the pack (site exposure): table leak (3, h/4, w/4) relative to h_white.

    ctx: module_bake.BakeContext (pack, layer_response, log10_h_mid_box, h_white, anti_halation, image size); values:
    values of the block (creative.json with moduleValues); out: module_bake.BakeOut. No baked values (bake.out empty).
    """
    v = values
    h4, w4, um4 = ctx.quarter()
    wts = pack_illuminant(v["lightCctK"], ctx.pack) @ ctx.layer_response
    if v["kind"] == "back":
        wts = wts * LEAK_BASE.get(ctx.anti_halation, 0.35) * np.array([1.0, v["attenuation"]["green"], v["attenuation"]["blue"]])
    pat = masks.light_leak(h4, w4, um4, kind=v["kind"], edge=v["edge"], size_mm=v["sizeMm"], seed=int(v["seed"]))
    peak = 10.0 ** ctx.log10_h_mid_box * 2.0 ** v["strengthEv"]
    out.put_table("leak", peak * pat[None] * wts[:, None, None] / ctx.h_white)


def exposure_sum(log_h: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """log_h (h, w, 3) log10 H per layer; ctx: px pixel center (unused, the texture is stretched over the whole image).

    u: arrays (leak: (3, h/4, w/4) light leak relative to hWhite), manifest (modules.light_leak.selected,
    exposure.hWhite). Without selection or without table log_h is returned unchanged (like mod_light_leak[0].x = 0 in
    the shader).
    """
    sel = ((u.get("manifest") or {}).get("modules") or {}).get("light_leak")
    lk = (u.get("arrays") or {}).get("leak")
    if not (sel and sel.get("selected")) or lk is None:
        return log_h
    h, w = log_h.shape[:2]
    # stretched to the output image like quarter_coord in the shader (ndimage.zoom, corners to corners)
    leak = np.stack([upsample(lk[i], 1, h, w) if lk.shape[1:] == (h, w) else
                     ndimage.zoom(lk[i], (h / lk.shape[1], w / lk.shape[2]), order=1)[:h, :w]
                     for i in range(3)], axis=-1)
    lin = 10.0 ** log_h + leak * np.float32(u["manifest"]["exposure"]["hWhite"])
    return np.log10(np.maximum(lin, 1e-12))


# Layout of the table of the module in manifest.json (formerly preview.TABLE_LAYOUTS)
TABLE_LAYOUTS = {"leak": "[layer][y][x] light leak H / hWhite, ¼ resolution"}


def bake_exact(plugin, ctx, m: dict, out) -> None:
    """Exact path of preview.bake: light leak as table leak at ¼ resolution, relative to h_white at EV 0 (13,
    §5.4): H_leak = leak · hWhite, independent of the exposure compensation. Formerly in preview.bake.

    plugin: prepared lab plugin of the module; ctx: module_bake.BakeContext of the exact path (see
    preview.bake); m: manifest; out: module_bake.BakeOut of the module (None without bake).
    """
    lk = plugin
    h4, w4, um4 = ctx.quarter()
    peak = 10.0 ** ctx.log10_h_mid_box * 2.0 ** lk.values["strengthEv"]
    leak = (peak * lk.pattern(h4, w4, SimpleNamespace(um_per_px=um4))[None] * lk.layer_weights(ctx.context)[:, None, None]
            / ctx.h_white)
    out.put_table("leak", leak)
