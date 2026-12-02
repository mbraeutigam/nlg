"""Spatial film plugin irradiation (MTF, 02 §2.3): lab plugin nlg.op.irradiation of the module irradiation (lab
only; schema from module.yaml). Until Plan 5a, task 7 the code lived in nlglab/plugins/optics_film.py; moved here
unchanged. Halation and adjacency effects are separate modules (modules/halation, modules/adjacency); the
blur blur_downscaled lives for all of them in nlglab.modkit.

All radii are given in µm on the virtual film and are converted to pixels via the frame geometry
(ctx.um_per_px). This keeps the effect the same at every output size.
"""

from __future__ import annotations

import numpy as np

from nlglab.modkit import blur_downscaled
from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

__all__ = ["Irradiation", "LAYERS", "PLUGIN"]

LAYERS = ("red", "green", "blue")


class Irradiation(Plugin):
    """Light scattering in the emulsion: Gaussian kernel per layer, fitted to the MTF of the data sheet."""

    id = "nlg.op.irradiation"
    version = "0.1.0"
    title = "Irradiation (film sharpness)"
    domain_in = "film.exposure"
    domain_out = "film.exposure"
    spatial = True
    schema = plugin_schema("irradiation")

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        out = data.copy()
        for i, k in enumerate(LAYERS):
            out[..., i] = blur_downscaled(data[..., i], self.values["sigmaUm"][k] / self.values["sharpness"] / ctx.um_per_px)
        return out


PLUGIN = Irradiation
