"""Lab plugin of cross processing nlg.op.cross-process (module cross_process, lab only; schema from module.yaml).

Slide film in the negative process or negative film in the slide process (13, §5.2): activity of the foreign process and
additional fog per layer (ctx.extras["cross"], read by develop.mod_values). Until Plan 5a, task 7 the code lived in
nlglab/plugins/creative_process.py; moved here unchanged.
"""

from __future__ import annotations

import numpy as np

from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

__all__ = ["CrossProcess", "LAYERS", "PLUGIN"]

LAYERS = ("red", "green", "blue")


class CrossProcess(Plugin):
    """Cross processing: slide film in the negative process or negative film in the slide process (13, §5.2; estimate)."""

    id = "nlg.op.cross-process"
    version = "0.1.0"
    title = "Cross processing"
    domain_in = "film.exposure"
    domain_out = "film.exposure"
    changes_film = "cross-entwickelt"
    schema = plugin_schema("cross_process")

    def prepare(self, ctx) -> None:
        v = self.values
        ctx.extras["cross"] = {"activity": v["activity"], "fog": np.array([v["fog"][k] for k in LAYERS])}

    def apply(self, data, ctx):
        return data


PLUGIN = CrossProcess
