"""nlg.op.neutral-view: neutral output without color simulation for the film "Standard" (docs/45).

Per pixel: dye amount per layer → back to log H via the gradation curve (standard processing, nominal exposure)
→ XYZ of the scene (the layers expose with x̄, ȳ, z̄) → CAT16 from the scene light to D65 → linear sRGB → brightness
→ neutral tone curve f(c) = a·c / (1 + a·c). Gray stays gray, grain, halation and adjacency effects stay visible,
because they change the densities before these are converted back.
"""

from __future__ import annotations

import numpy as np

from .. import neutral
from ..spectral import white_xyz
from ..upsampling import model_setup
from .base import CHUNK, Param, Plugin

N_CURVE = 1024  # sampling of the curves like in the pack (pack.N_D)


class NeutralView(Plugin):
    id = "nlg.op.neutral-view"
    version = "0.1.0"
    title = "Neutral output"
    domain_in = "film.density"
    domain_out = "output.linear"
    schema = {
        "brightnessEv": Param("number", 0.0, unit="EV", range=(-3.0, 3.0), doc="Helligkeit vor der Tonkurve"),
        "midGrey": Param("number", 0.18, unit="linear", range=(0.05, 0.5), level="expert",
                         doc="Wert von Mittelgrau nach der Tonkurve f(c) = a·c / (1 + a·c), a = g / (1 − g)"),
        "outputSpace": Param("enum", "srgb", choices=("srgb",), level="expert"),
        "toneContrast": Param("number", 1.0, unit="Gamma", range=(0.6, 2.5),
                              doc="Steilheit der Tonkurve an der Graukarte (1 = sanft, Steigung 1 − midGrey)"),
        "hueKeep": Param("number", 1.0, unit="Anteil", range=(0.0, 1.0), level="expert",
                         doc="Farbton sehr gesättigter Farben in der Schulter erhalten (hue.py), 0 = kanalweise Kurve"),
    }

    def prepare(self, ctx) -> None:
        stage = ctx.extras.get("exposure_stage") or []
        dev = ctx.extras.get("develop")
        if not stage or dev is None or ctx.film is None:
            raise RuntimeError(f"{self.id} needs exposure and development before it.")
        fe = stage[0]
        if fe.values["sensitivityModel"] != "cie1931":
            raise RuntimeError(f"{self.id} only works with layers based on the standard spectral values (sensitivityModel cie1931).")
        self.curves = np.stack([dev.curves[i](np.linspace(*dev.range[i], N_CURVE)) for i in range(3)])
        self.ranges = [tuple(r) for r in dev.range]
        self.log10_h_mid = ctx.film.log10_h_mid_box
        _a, d65_white, _m = model_setup()
        self.matrix = neutral.to_srgb(white_xyz(ctx.illuminant), d65_white, fe.xyz_white)

    def log_rel(self, amounts: np.ndarray) -> np.ndarray:
        """Dye amounts (N, 3) → log10 of the relative exposure per layer."""
        return neutral.log_rel(amounts, self.curves, self.ranges, self.log10_h_mid)

    def rel_table(self, amount_max) -> np.ndarray:
        """Preview table (3, 1024): relative exposure over the density 0 … amount_max per layer."""
        return neutral.rel_table(self.curves, self.ranges, self.log10_h_mid, amount_max, N_CURVE)

    def linear(self, amounts: np.ndarray) -> np.ndarray:
        """Dye amounts (N, 3) → linear sRGB without brightness and tone curve."""
        out = np.empty((len(amounts), 3))
        for start in range(0, len(amounts), CHUNK):
            sl = slice(start, start + CHUNK)
            out[sl] = neutral.from_log_rel(self.log_rel(amounts[sl]), self.matrix)
        return out

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        h, w, _ = data.shape
        if ctx.extras.get("print_ev") is not None:
            ctx.note("Dodging and burning only take effect on the print or scan, not on the neutral output.")
        lin = self.linear(data.reshape(-1, 3)) * 2.0 ** self.values["brightnessEv"]
        g = self.values["midGrey"]
        out = neutral.tone_keep_hue(lin, g, self.values["hueKeep"], self.values["toneContrast"])
        return out.reshape(h, w, 3)
