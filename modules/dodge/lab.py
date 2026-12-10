"""Lab reference of dodge and burn (hook print.ev), same computation as modules/dodge/stage.glsl, the baking
from the pack (bake_from_pack, like bake_from_pack_dodge in engine.cpp) and the lab plugin nlg.op.dodge-burn (exact
path, schema from module.yaml).

Until Plan 2b the computation of the hook lived in preview.py (PreviewRenderer._film_and_output), the baking in
nlglab.pack_creative.apply_dodge, the plugin in plugins/darkroom.py; everything moved here unchanged.

Dodging and burning change the exposure of the print locally: H' = 2^EV(x) · H. The curve of the paper
or print film acts afterwards, as in the darkroom. +EV means more light on the paper
(burning, darker for the negative), −EV less (dodging, lighter). For the scan the same acts on the
reconstructed exposure so that the result looks the same.
"""

from __future__ import annotations

from types import SimpleNamespace

import numpy as np
from scipy import ndimage

from nlglab import masks
from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

__all__ = ["DodgeBurn", "PLUGIN", "TABLE_LAYOUTS", "bake_exact", "bake_from_pack", "print_ev"]


class DodgeBurn(Plugin):
    """Dodge and burn (13, §6.2): edge falloff and brush strokes as EV on the print."""

    id = "nlg.op.dodge-burn"
    version = "0.1.0"
    title = "Dodge and burn"
    domain_in = "film.density"
    domain_out = "film.density"
    spatial = True
    schema = plugin_schema("dodge")

    def prepare(self, ctx) -> None:
        ctx.extras["print_ev"] = self

    def ev_map(self, h: int, w: int, ctx, part: str = "both") -> np.ndarray:
        """Change of the print exposure in EV per pixel. part: soft/hard for split grade (13, §6.2)."""
        v = self.values
        out = np.zeros((h, w))
        if v["edgeEv"] != 0:  # edge falloff acts on every exposure
            out += v["edgeEv"] * masks.edge_falloff(h, w, ctx.um_per_px, width_mm=v["edgeWidthMm"], edges=v["edges"])
        for s in v["strokes"]:
            which = s.get("exposure", "both")
            if part not in ("both", "all") and which not in ("both", part):
                continue
            out += float(s.get("ev", 0.5)) * masks.stroke(h, w, ctx.um_per_px, points=s["points"],
                                                        radius_mm=float(s.get("radiusMm", 3.0)),
                                                        edge_mm=float(s.get("edgeMm", 2.0)))
        return out

    def apply(self, data, ctx):
        return data  # acts when exposing the print or on the scan (ctx.extras["print_ev"])


PLUGIN = DodgeBurn


def bake_from_pack(ctx, values: dict, out) -> None:
    """Baking from the pack (site output): table print_ev (1, h/4, w/4) in EV.

    ctx: module_bake.BakeContext (image size); values: values of the block (creative.json with moduleValues); out:
    module_bake.BakeOut. No baked values (bake.out empty).
    """
    v = values
    h4, w4, um4 = ctx.quarter()
    ev = np.zeros((h4, w4))
    if v["edgeEv"] != 0:
        ev += v["edgeEv"] * masks.edge_falloff(h4, w4, um4, width_mm=v["edgeWidthMm"], edges=v["edges"])
    for s in v["strokes"]:
        ev += float(s.get("ev", 0.5)) * masks.stroke(h4, w4, um4, points=s["points"],
                                                     radius_mm=float(s.get("radiusMm", 3.0)),
                                                     edge_mm=float(s.get("edgeMm", 2.0)))
    out.put_table("print_ev", ev[None])


def print_ev(ev: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """ev (N, 1) EV on the print (start 0); ctx: px pixel centers (unused, the texture is stretched over the whole image).

    u: arrays (print_ev: (1, h/4, w/4) in EV), manifest (modules.dodge.selected), width, height. Without selection or
    without a table ev comes back unchanged (like mod_dodge[0].x = 0 in the shader).

    Returns (N, 1): ev + value of the table, stretched onto the output image like quarter_coord (ndimage.zoom, corners on
    corners).
    """
    sel = ((u.get("manifest") or {}).get("modules") or {}).get("dodge")
    pe = (u.get("arrays") or {}).get("print_ev")
    if not (sel and sel.get("selected")) or pe is None or ctx.get("grey_reference"):  # gray reference: no map (MOD-05)
        return ev
    h, w = int(u["height"]), int(u["width"])
    pe = pe[0]
    pe = pe if pe.shape == (h, w) else ndimage.zoom(pe, (h / pe.shape[0], w / pe.shape[1]), order=1)[:h, :w]
    return ev + pe.reshape(-1, 1)


# Layout of the module's table in manifest.json (formerly preview.TABLE_LAYOUTS)
TABLE_LAYOUTS = {"print_ev": "[0][y][x] dodge and burn in EV, ¼ resolution"}


def bake_exact(plugin, ctx, m: dict, out) -> None:
    """Exact path of preview.bake: dodge and burn as table print_ev in EV, ¼ resolution (13, §6.2); on
    black-and-white paper a note if split-grade strokes apply to only one exposure. It used to live in preview.bake.

    plugin: prepared lab plugin of the module; ctx: module_bake.BakeContext of the exact path (see
    preview.bake); m: manifest; out: module_bake.BakeOut of the module (None without bake).
    EV on the exposure of the print; scan: e − EV · log10 2.
    """
    h4, w4, um4 = ctx.quarter()
    out.put_table("print_ev", plugin.ev_map(h4, w4, SimpleNamespace(um_per_px=um4))[None])
    if ctx.output_kind == "paper" and any(s.get("exposure", "both") != "both" for s in plugin.values["strokes"]):
        ctx.notes.append("Split-grade strokes for only one exposure act on both in the preview.")
