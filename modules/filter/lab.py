"""Lab plugin of the lens filter nlg.mod.filter (module filter, lab only; schema from module.yaml).

Lens filters as spectral modifiers (13, §3.2–3.3; 01, §4 slot SPECTRAL). Until Plan 5a, task 7 the code lived
in nlglab/plugins/filters.py; moved here unchanged.

A filter does not change pixels but the exposure integral: S'ᵢ(λ) = T(λ) · Sᵢ(λ). The plugins
register their transmission in the context; `film-exposure` folds it into the weights (and the preview into
table A). A graduated filter acts only on a part of the image: because the exposure is linear in the spectrum,
exactly H = (1 − m) · H_without + m · H_filter holds with the gradient mask m. The plugin of the graduated filter
(nlg.op.graduated) is in modules/graduated/lab.py, as is its transmission tinted_density (until Plan 5b,
task 5 in nlglab.modkit).
"""

from __future__ import annotations

import numpy as np

from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin
from nlglab.spectral import WL, read_csv_table

__all__ = ["EDGES", "FilterMod", "PLUGIN", "T_REF_K", "transmission"]

# Edge filters for black and white, named by effect (06): edge position (50 % of the maximum transmission) in nm
EDGES = {"gelb": 495.0, "orange": 545.0, "rot": 595.0, "dunkelrot": 630.0}
T_REF_K = 5500.0  # reference for conversion filters in mired


def _planck(wl_nm: np.ndarray, t_k: float) -> np.ndarray:
    lam = wl_nm * 1e-9
    return 1.0 / (lam**5 * (np.exp(1.4388e-2 / (lam * t_k)) - 1.0))


def transmission(kind: str, *, edge_nm: float | None = None, width_nm: float = 9.0, t_max: float = 0.9,
                 mired: float = 0.0, stops: float = 0.0, curve: np.ndarray | None = None) -> np.ndarray:
    """Spectral transmission (81 values, 380 … 780 nm)."""
    if kind in EDGES or (kind == "kante"):
        e = edge_nm if edge_nm is not None else EDGES[kind]
        t = 0.002 + (t_max - 0.002) / (1.0 + np.exp(-(WL - e) / width_nm))
    elif kind == "gruen":  # broad green with a small red passband like typical green filters
        t = 0.02 + 0.68 * np.exp(-0.5 * ((WL - (edge_nm or 530.0)) / 42.0) ** 2) + 0.12 / (1 + np.exp(-(WL - 690.0) / 12.0))
    elif kind == "blau":
        t = 0.02 + 0.6 * np.exp(-0.5 * ((WL - (edge_nm or 450.0)) / 38.0) ** 2)
    elif kind == "neutral":
        t = np.full(len(WL), 2.0 ** -stops)
    elif kind == "konversion":
        # Mired shift exactly as the ratio of two Planck spectra: +mired warms (absorbs blue)
        t2 = 1.0 / (1.0 / T_REF_K + mired * 1e-6)
        ratio = _planck(WL, t2) / _planck(WL, T_REF_K)
        t = 0.95 * ratio / ratio.max()
    elif kind == "kurve":
        if curve is None:
            raise ValueError("Filter 'kurve' needs a transmission curve.")
        t = curve
    else:
        raise ValueError(f"Unknown filter '{kind}'.")
    return np.clip(t, 0.0, 1.0)


class FilterMod(Plugin):
    """Color, gray or conversion filter in front of the lens."""

    id = "nlg.mod.filter"
    version = "0.1.0"
    title = "Lens filter"
    domain_in = "scene.linear"
    domain_out = "scene.linear"
    schema = plugin_schema("filter")

    def prepare(self, ctx) -> None:
        v = self.values
        curve = None
        if v["kind"] == "kurve":
            table = read_csv_table(self.asset(v["curve"]))
            curve = np.interp(WL, table[:, 0], table[:, 1], left=0.0, right=0.0)
        self.t = transmission(v["kind"], edge_nm=v["edgeNm"], width_nm=v["widthNm"], mired=v["mired"],
                              stops=v["stops"], curve=curve)
        ctx.extras.setdefault("spectral_mods", {})[id(self)] = {"t": self.t, "compensate": v["compensate"], "id": self.id}

    def apply(self, data, ctx):
        return data


PLUGIN = FilterMod
