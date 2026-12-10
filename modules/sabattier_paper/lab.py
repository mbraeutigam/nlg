"""Lab reference of the Sabattier on black-and-white paper (hook print.paper), same computation as
modules/sabattier_paper/stage.glsl with the Mackie lines of the prepass (sabattier_paper_src → adj_blur), the baking from
the pack (bake_from_pack, like bake_from_pack_sabattier_paper in engine.cpp) and the lab plugin
nlg.op.second-exposure-paper (exact path, schema from module.yaml).

Until Plan 2b the computation of the hook lived in preview.py (PreviewRenderer._sabattier_paper), the baking in
nlglab.pack_creative (bake site output), the plugin in plugins/sabattier.py (deleted); all moved here unchanged.
The parts shared with modules/sabattier_film (sabattier_partial, sabattier_remaining, mackie) come from
nlglab.effects.sabattier (until Plan 5b, task 5 from nlglab.modkit). paper_density (pack path) lived in
nlglab.pack_creative until Plan 5b, task 5 and was moved here verbatim.
"""

from __future__ import annotations

import numpy as np

from nlglab.effects.sabattier import mackie, mackie_source, sabattier_partial, sabattier_remaining
from nlglab.modkit import frame_prepass
from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

__all__ = ["PLUGIN", "SecondExposurePaper", "bake_exact", "bake_from_pack", "paper_density", "print_paper"]


class SecondExposurePaper(Plugin):
    """Sabattier on paper (classic in the darkroom)."""

    id = "nlg.op.second-exposure-paper"
    version = "0.1.0"
    title = "Sabattier (paper)"
    domain_in = "print.density"
    domain_out = "print.density"
    spatial = True
    schema = plugin_schema("sabattier_paper")

    def prepare(self, ctx) -> None:
        paper = ctx.extras.get("paper")
        if paper is None:
            raise RuntimeError(f"{self.id} needs a black-and-white paper before it.")
        self.paper = paper
        self.p = sabattier_partial(self.values["tau"])
        self.q = sabattier_remaining(self.values["tau"])
        t00, t5 = paper.times()
        self.t = (t00 * paper.k, t5 * paper.k)
        clear = paper.kernels.sum(axis=0)  # exposure without negative (clear area) at time 1
        # Flash that alone would give the gray-card density, then changed by strengthEv
        lo, hi = -8.0, 8.0
        for _ in range(80):
            mid = 0.5 * (lo + hi)
            dd = paper.density((clear * 10**mid)[None], *self.t)[0]
            lo, hi = (lo, mid) if dd > 0.745 else (mid, hi)
        self.flash = clear * 10 ** (0.5 * (lo + hi)) * 2.0 ** self.values["strengthEv"]

    def apply(self, data, ctx):
        dm = self.paper.values["dmax"]
        d = np.clip(data[..., 0], 0.0, dm)
        d1t = self.p * d
        damp = 10.0 ** (-d1t) * np.maximum(1.0 - d1t / dm, 0.0)
        ex = damp.reshape(-1, 1) * self.flash[None]
        d2 = self.q * self.paper.density(ex, *self.t).reshape(d.shape)
        d2 = mackie(d2, d1t, self.values["mackie"], self.values["mackieUm"] / ctx.um_per_px)
        out = data.copy()
        out[..., 0] = np.minimum(d + d2, dm)
        return out


PLUGIN = SecondExposurePaper


# --- Pack path (until Plan 5b, task 5 in nlglab.pack_creative; body verbatim) -------------------------------

def paper_density(ex: np.ndarray, t00: float, t5: float, p: dict) -> np.ndarray:
    dm = p["dmax"]
    h_hard = ex[:, 0] * t00 + ex[:, 2] * t5
    h_soft = ex[:, 1] * t00 + ex[:, 3] * t5
    d_h = dm / (1.0 + 10.0 ** (-p["gammaHard"] * np.log10(np.maximum(h_hard, 1e-12))))
    d_s = dm / (1.0 + 10.0 ** (-p["gammaSoft"] * np.log10(np.maximum(h_soft, 1e-12))))
    return dm * (1.0 - np.exp(-(d_h + d_s) / dm))


def bake_from_pack(ctx, values: dict, out) -> None:
    """Baking from the pack (site output): baked values p, q, flash (4 exposures), t (times 00 and 5 with
    auto-scaling), mackie, mackie_um; no table.

    ctx: module_bake.BakeContext (kind, oinfo, oarr, pair and so_far: the manifest baked so far with the
    paper times output.times); values: values of the block (creative.json with moduleValues); out: module_bake.BakeOut.
    An error without black-and-white paper, as in the engine.
    """
    if ctx.kind != "paper":
        raise ValueError(f"{out.module_id} needs a black-and-white paper.")
    v = values
    p = ctx.oinfo["paper"]
    times = ctx.so_far["output"]["times"]
    t = (times[0] * ctx.pair["autoScale"], times[1] * ctx.pair["autoScale"])
    clear = np.asarray(ctx.oarr("kernels")).sum(axis=0)
    lo, hi = -8.0, 8.0
    for _ in range(80):
        mid = 0.5 * (lo + hi)
        dd = paper_density((clear * 10**mid)[None], *t, p)[0]
        lo, hi = (lo, mid) if dd > 0.745 else (mid, hi)
    flash = clear * 10 ** (0.5 * (lo + hi)) * 2.0 ** v["strengthEv"]
    out.set("p", sabattier_partial(v["tau"]))
    out.set("q", sabattier_partial(1.0 - v["tau"]))
    out.set("flash", flash)
    out.set("t", list(t))
    out.set("mackie", v["mackie"])
    out.set("mackie_um", v["mackieUm"])


def print_paper(d: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """d (N,) paper density per pixel (N = height · width, row by row); ctx: px (unused).

    u: manifest (modules.sabattier_paper: selected, values p, q, flash (4 exposures), t (times 00 and 5), mackie,
    mackie_um; output: dmax, gammaHard, gammaSoft), width, height, um_per_px. Without selection d is returned unchanged
    (like mod_sabattier_paper[0].x = 0 in the shader).
    """
    m = u.get("manifest") or {}
    sel = (m.get("modules") or {}).get("sabattier_paper")
    if not (sel and sel.get("selected")):
        return d
    sab = sel["values"]
    om = m["output"]
    h, w = int(u["height"]), int(u["width"])
    d = d.reshape(h, w)
    dm = om["dmax"]
    d1t = sab["p"] * d
    damp = (10.0 ** (-d1t) * np.maximum(1.0 - d1t / dm, 0.0)).reshape(-1, 1)
    ex = damp * np.asarray(sab["flash"], np.float32)[None]
    t00, t5 = sab["t"]
    h_hard = ex[:, 0] * t00 + ex[:, 2] * t5
    h_soft = ex[:, 1] * t00 + ex[:, 3] * t5
    d_h = dm / (1.0 + np.maximum(h_hard, 1e-12) ** -om["gammaHard"])
    d_s = dm / (1.0 + np.maximum(h_soft, 1e-12) ** -om["gammaSoft"])
    d2 = (sab["q"] * dm * (1.0 - np.exp(-(d_h + d_s) / dm))).reshape(d.shape)
    sigma = sab["mackie_um"] / u["um_per_px"]
    # Source of the Mackie lines from the main image (prepass sabattier_paper_src of the engine, frame_prepass)
    around = None
    if ctx.get("grey_reference"):  # gray reference of the strength: no Mackie lines (MOD-05)
        return np.minimum(d + d2, dm).reshape(-1)
    if sab["mackie"] > 0 and sigma >= 0.3:
        around = frame_prepass(u, "sabattier_paper", lambda: mackie_source(d1t, sigma))
    d2 = mackie(d2, d1t, sab["mackie"], sigma, around=around)
    return np.minimum(d + d2, dm).reshape(-1)


def bake_exact(plugin, ctx, m: dict, out) -> None:
    """Exact path of preview.bake: baked values like bake_from_pack from the prepared plugin. Formerly in preview.bake
    (block "Sabattier").

    plugin: prepared lab plugin of the module; ctx: module_bake.BakeContext of the exact path (see
    preview.bake); m: manifest; out: module_bake.BakeOut of the module (None without bake).
    """
    sp = plugin
    out.set("p", sp.p)
    out.set("q", sp.q)
    out.set("flash", sp.flash)
    out.set("t", list(sp.t))
    out.set("mackie", sp.values["mackie"])
    out.set("mackie_um", sp.values["mackieUm"])
