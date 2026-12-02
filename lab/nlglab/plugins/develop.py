"""nlg.op.develop: exposure → dye density per layer via the gradation curves (02, §2.4)."""

from __future__ import annotations

import numpy as np
from scipy.interpolate import PchipInterpolator

from ..spectral import read_csv_table
from .base import Param, Plugin

LAYERS = ("red", "green", "blue")

# Push/pull: table per stop and layer with speed gain (log H), contrast factor and
# fog change (dye amount). Films with push characteristic curves in the data sheet get their own table
# fitted from them; otherwise the default table calibrated on Warm 800 (EI 1600/3200) applies.
PUSH_DEFAULT = "asset:data/develop/push_default.csv"


class Develop(Plugin):
    id = "nlg.op.develop"
    version = "0.1.0"
    title = "Development"
    domain_in = "film.exposure"
    domain_out = "film.density"
    schema = {
        "pushPull": Param("number", 0.0, unit="Blenden", range=(-2.0, 3.0), doc="Entwicklung länger (+) oder kürzer (−)"),
        "pushTable": Param("curve", PUSH_DEFAULT, level="expert",
                           doc="Push/Pull je Stufe: Spalten Blenden, Verschiebung R/G/B (log H), Kontrast R/G/B, Schleier R/G/B"),
        "contrast": Param("number", 1.0, unit="Faktor", range=(0.5, 2.0), doc="Faktor auf das Gamma aller Schichten"),
        "curves": Param(
            "object",
            fields={k: Param("curve", None, level="expert", doc=f"Gradationskurve Schicht {k}") for k in LAYERS},
            level="expert",
        ),
    }

    def prepare(self, ctx) -> None:
        self.curves = []
        self.fog = []
        self.range = []
        for k in LAYERS:
            table = read_csv_table(self.asset(self.values["curves"][k]))
            x, d = table[:, 0], table[:, 1]
            rising, falling = np.all(np.diff(d) >= -1e-9), np.all(np.diff(d) <= 1e-9)
            if not (rising or falling):
                raise ValueError(f"{self.id}: curve {k} is not monotonic.")
            self.curves.append(PchipInterpolator(x, d, extrapolate=False))
            self.fog.append(float(d.min()))  # D-min: fog (negative) or clear area (reversal film)
            self.range.append((float(x[0]), float(x[-1])))
        table = read_csv_table(self.asset(self.values["pushTable"]))
        if table.shape[1] != 10 or not np.all(np.diff(table[:, 0]) > 0):
            raise ValueError(f"{self.id}: push table needs 10 columns and rising stop values.")
        self.push_table = table
        self.reversal = bool(np.all(np.diff(read_csv_table(self.asset(self.values["curves"]["green"]))[:, 1]) <= 1e-9))
        self.dmax = [float(np.nanmax(c(np.linspace(*r, 64)))) for c, r in zip(self.curves, self.range)]
        # Cross processing (13, §5.2): dye forms from the part of the halide that the other process
        # would have removed. For both directions a'(H) = a_max + a_min − a(H) holds. Also applies to calibration:
        # the lab measures the crossed film as it is now.
        self.cross = ctx.extras.get("cross") if ctx is not None else None
        if ctx is not None:
            ctx.extras["develop"] = self
        if self.cross:
            self.reversal = not self.reversal

    def curve_value(self, i: int, x: np.ndarray) -> np.ndarray:
        """Characteristic curve of layer i at log H = x (in range), mirrored for cross processing."""
        d = self.curves[i](x)
        return (self.dmax[i] + self.fog[i]) - d if self.cross else d

    def mod_values(self, ctx) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
        """All creative blocks of the development together (aging, process activity for cross processing):
        shift (log H), contrast factor and fog per layer – in the preview uniform values like push."""
        shift, gain, dfog = self.aging_values(ctx)
        if self.cross and not (ctx is not None and ctx.extras.get("reference", False)):
            gain = gain * self.cross["activity"]
            dfog = dfog + self.cross["fog"]
        return shift, gain, dfog

    def aging_values(self, ctx) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
        """Shift (log H), contrast factor and fog per layer due to aging (13, §5.3).
        Negative: fog rises, speed and contrast drop. Reversal film: fog in the first developer
        acts like extra exposure, the image gets lighter and flatter, D-max drops."""
        age = (ctx.extras.get("aging") if ctx is not None else None) or None
        if age is None or ctx.extras.get("reference", False):
            return np.zeros(3), np.ones(3), np.zeros(3)
        df = np.asarray(age["dfog"], dtype=float)
        if self.reversal:
            span = np.maximum(np.array(self.dmax) - np.array(self.fog), 0.1)
            return 0.5 * age["speed"] * df, np.clip(1.0 - df / span - age["contrast"] * df, 0.2, 1.0), np.zeros(3)
        return -age["speed"] * df, np.clip(1.0 - age["contrast"] * df, 0.2, 1.0), df

    def push_values(self, push: float) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
        """Shift (log H), contrast factor and fog change per layer for a push step."""
        t = self.push_table
        row = np.array([np.interp(push, t[:, 0], t[:, j]) for j in range(1, 10)])
        return row[0:3], row[3:6], row[6:9]

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        reference = ctx is not None and ctx.extras.get("reference", False)  # standard processing (calibration)
        push = 0.0 if reference else self.values["pushPull"]
        contrast = 1.0 if reference else self.values["contrast"]
        shift, gain, dfog = self.push_values(push)
        a_shift, a_gain, a_fog = self.mod_values(ctx)
        shift, gain, dfog = shift + a_shift, gain * a_gain, dfog + a_fog
        log_h = np.log10(np.maximum(data, 1e-12))
        out = np.empty_like(data)
        for i in range(len(self.curves)):
            lo, hi = self.range[i]
            x = np.clip(log_h[..., i] + shift[i], lo, hi)  # outside: fog or maximum density
            out[..., i] = self.fog[i] + dfog[i] + (self.curve_value(i, x) - self.fog[i]) * gain[i] * contrast
        return out
