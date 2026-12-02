"""nlg.op.projection: view a slide on the light table or projected (02, §2.7 C).

Per pixel: spectral transmission of the slide × viewing light → XYZ → chromatic
adaptation to the display white (CAT16, D65) → linear sRGB. The clear area of the film
(D-min, neutrally exposed) is mapped to display white, as the eye adapts to the light table.
A small share of stray light (viewing flare) limits the deepest black,
as in real viewing.
"""

from __future__ import annotations

import numpy as np

from ..spectral import cmfs, colour, illuminant, white_xyz
from .base import CHUNK, Param, Plugin

SRGB_FROM_XYZ = np.asarray(colour.RGB_COLOURSPACES["sRGB"].matrix_XYZ_to_RGB, dtype=float)


class Projection(Plugin):
    id = "nlg.op.projection"
    version = "0.1.0"
    title = "Slide viewing"
    domain_in = "film.density"
    domain_out = "output.linear"
    schema = {
        "viewingLight": Param("enum", "D50", choices=("D50", "D55", "D65", "3200K", "3400K", "xenon"),
                              doc="Leuchtpult (D50), Projektorlampe oder Kino-Xenonlampe (≈ Tageslicht 6000 K)"),
        "flare": Param("number", 0.004, unit="Anteil", range=(0.0, 0.05), level="expert",
                       doc="Streulicht bei der Betrachtung, begrenzt das Schwarz"),
        "brightnessEv": Param("number", 0.0, unit="EV", range=(-3.0, 3.0), doc="Helligkeit der Betrachtung"),
        "outputSpace": Param("enum", "srgb", choices=("srgb",), level="expert"),
    }

    def prepare(self, ctx) -> None:
        if ctx.dyes is None or ctx.reference_probe is None:
            raise RuntimeError(f"{self.id} needs exposure, development and dyes before it.")
        light = illuminant("6000K" if self.values["viewingLight"] == "xenon" else self.values["viewingLight"])
        self.weights = light[:, None] * cmfs()  # (81, 3)
        # White point: clear area (heavily overexposed, neutral) under the viewing light
        clear = ctx.reference_probe(np.full((1, 3), 10.0 ** 1.5))
        xyz_clear = (ctx.dyes.transmittance(clear, calibration=True) @ self.weights)[0]
        cat = colour.adaptation.matrix_chromatic_adaptation_VonKries(
            white_xyz(light), colour.xy_to_XYZ(colour.CCS_ILLUMINANTS["CIE 1931 2 Degree Standard Observer"]["D65"]),
            transform="CAT16",
        )
        self.to_rgb = SRGB_FROM_XYZ @ cat / xyz_clear[1]
        self.scale = 2.0 ** self.values["brightnessEv"]

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        h, w, _ = data.shape
        if ctx.extras.get("print_ev") is not None and ctx.extras.get("print_plugin") is None:
            ctx.note("Dodging and burning only take effect on the print or scan, not on the slide.")
        flat = data.reshape(-1, 3)
        out = np.empty((len(flat), 3))
        f = self.values["flare"]
        for start in range(0, len(flat), CHUNK):
            xyz = ctx.dyes.transmittance(flat[start : start + CHUNK]) @ self.weights
            out[start : start + CHUNK] = (xyz @ self.to_rgb.T) * self.scale
        return ((out + f) / (1.0 + f)).reshape(h, w, 3)
