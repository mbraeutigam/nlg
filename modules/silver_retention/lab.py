"""Lab plugin of the silver retention on the negative nlg.op.silver-retention (module silver_retention, lab only;
schema from module.yaml).

Bleach bath skipped (13, §5.1): the silver stays in the film next to the dyes. Spectrum and installation into the dye
model (silver_spectrum, install_silver) are shared by the module with silver_retention_print via
nlglab.effects.silver (until Plan 5b, task 5 via nlglab.modkit). Until
Plan 5a, task 7 the code lived in nlglab/plugins/creative_process.py (_SilverBase, SilverRetention); moved here
unchanged.
"""

from __future__ import annotations

import numpy as np

from nlglab.effects.silver import install_silver
from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

__all__ = ["PLUGIN", "SilverRetention"]


class SilverRetention(Plugin):
    """Bleach bath skipped on the negative or slide: silver stays in the film next to the dyes."""

    id = "nlg.op.silver-retention"
    version = "0.1.0"
    title = "Silver retention (negative)"
    domain_in = "film.density"
    domain_out = "film.density"
    changes_film = "Silberrückhalt"
    schema = plugin_schema("silver_retention")

    def prepare(self, ctx) -> None:
        fog = ctx.reference_probe(np.full((1, 3), 1e-6))[0]  # dye amount without exposure (fog)
        install_silver(ctx, self.values, fog, self.id)

    def apply(self, data, ctx):
        return data  # the silver is in the dye model (component), the dye amounts stay


PLUGIN = SilverRetention
