"""nlg.op.dyes: spectral dye densities and base (02, §2.5).

Changes no pixels. The plugin puts the dye model into the context so that grain,
print and scan can compute the spectral transmittance T(λ) = 10^−(Σ D_k·ε_k(λ) + D_base(λ)).
"""

from __future__ import annotations

import numpy as np

from ..context import DyeModel
from ..spectral import load_spectrum
from .base import Param, Plugin

DYES = ("cyan", "magenta", "yellow")  # form in the layers red, green, blue


class Dyes(Plugin):
    id = "nlg.op.dyes"
    version = "0.1.0"
    title = "Dyes"
    domain_in = "film.density"
    domain_out = "film.density"
    schema = {
        **{k: Param("spectrum", None, level="expert", doc=f"spektrale Dichte {k}, Maximum 1") for k in DYES},
        "base": Param("spectrum", None, level="expert", doc="Unterlage + Maske, absolute Dichte"),
        "normalize": Param("bool", True, level="expert", doc="Farbstoffkurven auf Maximum 1 normieren (aus bei neutralem Silberbild)"),
    }

    def prepare(self, ctx) -> None:
        dyes = []
        for k in DYES:
            eps = load_spectrum(self.asset(self.values[k]))
            dyes.append(eps / eps.max() if self.values["normalize"] else eps)
        base = load_spectrum(self.asset(self.values["base"]), fill=None)
        ctx.dyes = DyeModel(dyes=np.stack(dyes), base=base, names=DYES)

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        return data
