"""Lab plugin of the film aging nlg.op.aging (module film_aging, lab only; schema from module.yaml).

Expired film (13, §5.3): the aging changes fog, speed and contrast of the development
(ctx.extras["aging"], read by develop.mod_values). The ID film_aging distinguishes the module from the shader module aging
(fading, yellowing). Until Plan 5a, task 7 the code lived in nlglab/plugins/creative_film.py; moved
here unchanged. STORAGE_C and GAS_R are also read by the pack export (pack.export_creative, constants of the engine).
"""

from __future__ import annotations

import numpy as np

from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

__all__ = ["Aging", "GAS_R", "LAYERS", "PLUGIN", "STORAGE_C"]

LAYERS = ("red", "green", "blue")
STORAGE_C = {"freezer": -18.0, "fridge": 5.0, "room": 20.0, "attic": 30.0, "glovebox": 45.0}
GAS_R = 8.314e-3  # kJ/(mol·K)


class Aging(Plugin):
    """Expired film: fog, loss of speed and contrast per layer (13, §5.3; estimate)."""

    id = "nlg.op.aging"
    version = "0.1.0"
    title = "Expired film"
    domain_in = "film.exposure"
    domain_out = "film.exposure"
    changes_film = "gealtert"
    schema = plugin_schema("film_aging")

    def prepare(self, ctx) -> None:
        v = self.values
        t = STORAGE_C[v["storage"]] + 273.15
        arrhenius = np.exp(-v["activationKJ"] / GAS_R * (1.0 / t - 1.0 / 293.15))
        iso = ctx.film.iso if ctx.film else 400.0
        rate = np.array([v["fogRate"][k] for k in LAYERS]) * arrhenius + v["radiationRate"] * v["radiation"] * iso / 400.0
        self.dfog = rate * v["years"]
        ctx.extras["aging"] = {"dfog": self.dfog, "speed": v["speedLossPerD"], "contrast": v["contrastLossPerD"]}

    def apply(self, data, ctx):
        return data


PLUGIN = Aging
