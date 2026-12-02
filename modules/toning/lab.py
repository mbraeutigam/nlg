"""Lab reference of the toning of the black-and-white print: baking from the pack (bake_from_pack, like bake_from_pack_toning
in engine.cpp) and the lab plugin nlg.op.toning (exact path, schema from module.yaml). Pure bake module without hooks: it
recomputes the table paper_view.

Toning (13, §6.3): silver is converted into another compound with its own spectrum. Which areas tone first
depends on the chemistry:

- Selenium: silver → silver selenide, dense areas first: f(D) = 1 − e^(−k·t·D). Shadows turn purple-brown,
  D_max rises (selenide covers somewhat more strongly).
- Sepia (bleaching + sulfur): the bleach dissolves thin silver first; partial bleaching tones only the highlights and
  midtones (brown), the shadows stay black. Silver sulfide is yellow-brown and covers somewhat less.
- Iron blue: silver → Prussian blue, uniformly, with intensification (×1.3) and a slightly blue paper white.

Spectra of the compounds are approximations after literature data (absorption curve), normalized to 1 at 550 nm.

Until Plan 3 the plugin including SPECTRA and COVER lived in plugins/toning.py, the baking in
nlglab.pack_creative (bake site output); all moved here unchanged. toner_spectra and toning_components
(pack path, spectra on the grid of the pack) lived in nlglab.pack_creative until Plan 5b, task 5; likewise moved here
verbatim.
"""

from __future__ import annotations

import numpy as np

from nlglab.modules_schema import plugin_schema
from nlglab.pack_basis import N_D
from nlglab.plugin_base import Plugin
from nlglab.spectral import WL

__all__ = ["COVER", "PLUGIN", "SPECTRA", "TONER_COVER", "Toning", "bake_exact", "bake_from_pack", "toner_spectra",
           "toning_components"]


def _norm(e: np.ndarray) -> np.ndarray:
    return e / np.interp(550.0, WL, e)


SPECTRA = {
    "selen": _norm(0.95 + 0.12 * np.exp(-(((WL - 560.0) / 60.0) ** 2)) + 0.08 * (550.0 - WL) / 170.0),
    "sepia": _norm(0.45 + 1.4 * np.exp(-(WL - 400.0) / 110.0)),
    "eisenblau": _norm(0.12 + 1.2 * np.exp(-(((WL - 640.0) / 115.0) ** 2))),  # broad band: orange to green
}
COVER = {"selen": 1.15, "sepia": 0.9, "eisenblau": 1.3}  # density of the product per density of converted silver


class Toning(Plugin):
    id = "nlg.op.toning"
    version = "0.1.0"
    title = "Toning"
    domain_in = "print.density"
    domain_out = "print.density"
    schema = plugin_schema("toning")

    def prepare(self, ctx) -> None:
        if ctx.dyes is None or ctx.dyes.names[:2] != ("silver", "toner"):
            raise RuntimeError(f"{self.id} needs a black-and-white paper before it.")
        toner = self.values["toner"]
        ctx.dyes.dyes[1] = SPECTRA[toner]
        ctx.dyes.dyes[2] = SPECTRA["eisenblau"]  # tint of the paper white (iron blue only)

    def converted(self, d: np.ndarray) -> np.ndarray:
        """Share of the silver that is converted, per silver density."""
        v = self.values
        s = v["strength"]
        if s <= 0:
            return np.zeros_like(d)
        if v["toner"] == "selen":
            return 1.0 - np.exp(-3.0 * s * np.maximum(d, 0.0))
        if v["toner"] == "sepia":
            d0 = 0.08 + 4.0 * v["bleach"] ** 2  # bleach depth: thin silver first
            return s * np.exp(-np.maximum(d, 0.0) / d0) if v["bleach"] < 1.0 else np.full_like(d, s)
        return np.full_like(d, s)  # iron blue converts uniformly

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        d = data[..., 0]
        f = self.converted(d)
        out = np.zeros_like(data)
        out[..., 0] = d * (1.0 - f)
        out[..., 1] = d * f * COVER[self.values["toner"]]
        out[..., 2] = 0.02 * self.values["strength"] if self.values["toner"] == "eisenblau" else 0.0
        return out


PLUGIN = Toning


# --- Pack path (until Plan 5b, task 5 in nlglab.pack_creative; bodies verbatim) ------------------------------

TONER_COVER = {"selen": 1.15, "sepia": 0.9, "eisenblau": 1.3}


def toner_spectra(wl: np.ndarray) -> dict[str, np.ndarray]:
    def norm(e):
        return e / np.interp(550.0, wl, e)

    return {"selen": norm(0.95 + 0.12 * np.exp(-(((wl - 560.0) / 60.0) ** 2)) + 0.08 * (550.0 - wl) / 170.0),
            "sepia": norm(0.45 + 1.4 * np.exp(-(wl - 400.0) / 110.0)),
            "eisenblau": norm(0.12 + 1.2 * np.exp(-(((wl - 640.0) / 115.0) ** 2)))}


def toning_components(v: dict, d: np.ndarray) -> np.ndarray:
    """Silver density → (silver, toning, blue cast of the paper white) like Toning.apply (modules/toning/lab.py)."""
    s = v["strength"]
    if s <= 0:
        f = np.zeros_like(d)
    elif v["toner"] == "selen":
        f = 1.0 - np.exp(-3.0 * s * np.maximum(d, 0.0))
    elif v["toner"] == "sepia":
        d0 = 0.08 + 4.0 * v["bleach"] ** 2
        f = s * np.exp(-np.maximum(d, 0.0) / d0) if v["bleach"] < 1.0 else np.full_like(d, s)
    else:
        f = np.full_like(d, s)
    out = np.zeros((len(d), 3))
    out[:, 0] = d * (1.0 - f)
    out[:, 1] = d * f * TONER_COVER[v["toner"]]
    out[:, 2] = 0.02 * s if v["toner"] == "eisenblau" else 0.0
    return out


def bake_from_pack(ctx, values: dict, out) -> None:
    """Baking from the pack (site output): table paper_view (3, N_D) completely anew, with the spectra of the toning
    instead of the defaults (row 1 toning, row 2 tint of the paper white); no baked values.

    ctx: module_bake.BakeContext (kind, oinfo, oarr, wl); values: values of the block (creative.json with moduleValues);
    out: module_bake.BakeOut. An error without black-and-white paper, as in the engine.
    """
    if ctx.kind != "paper":
        raise ValueError(f"{out.module_id} needs a black-and-white paper.")
    v = values
    p = ctx.oinfo["paper"]
    d_axis = np.linspace(0.0, p["dmax"] * 1.05, N_D)
    dyes = np.array(ctx.oarr("paper_dyes"), dtype=float)
    sp = toner_spectra(ctx.wl)
    dyes[1], dyes[2] = sp[v["toner"]], sp["eisenblau"]
    refl = 10.0 ** -(toning_components(v, d_axis) @ dyes + ctx.oarr("paper_base"))
    refl = refl * (1.0 - p["rSurface"]) + p["rSurface"]
    out.put_table("paper_view", ((refl @ ctx.oarr("view_weights")) @ np.asarray(p["toRgb"]).T).T)


def bake_exact(plugin, ctx, m: dict, out) -> None:
    """Exact path of preview.bake: table paper_view (density → color of the black-and-white paper) with toning, only for the
    output "paper"; without toning the core writes it itself. Formerly in preview.bake and preview._paper_components.

    plugin: prepared lab plugin of the module; ctx: module_bake.BakeContext of the exact path (see
    preview.bake); m: manifest; out: module_bake.BakeOut of the module (None without bake).
    """
    if ctx.output_kind != "paper":
        return
    pa, rf = ctx.plugins["paper-bw"], ctx.plugins["reflection"]
    d_axis = np.linspace(0.0, pa.values["dmax"] * 1.05, ctx.n_d)
    dens = np.zeros((ctx.n_d, 3))
    dens[:, 0] = d_axis
    dens = plugin.apply(dens[:, None, :], ctx.context)[:, 0, :]
    out.put_table("paper_view", (rf.reflectance_xyz(dens, ctx.context) @ rf.to_rgb.T).T)
