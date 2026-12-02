"""Black-and-white paper with variable grade and reflected-light viewing (13, §6.1).

Physics:
- Two emulsions: a hard, blue-sensitive-only one and a soft one that is additionally green-sensitized.
  The enlarger exposes through the negative (spectral transmission) and a filter: yellow (grade 00)
  removes the blue, only the soft emulsion works; magenta (grade 5) removes the green, the hard
  emulsion dominates. Every grade in between is a split of the exposure between the two filters, as in the
  split-grade method; this keeps the grade a pure time parameter.
- Density: D = D_max · (1 − e^(−(D_hard + D_soft) / D_max)), one logistic characteristic curve in log H per emulsion.
  Slopes from the exposure range per ISO 6846: grade 00 ≈ 1.7, grade 5 ≈ 0.5 log H.
- Callier effect: a condenser enlarger scatters less; silver negatives print harder (Q ≈ 1.3–1.5).
- Auto mode: the gray card of the negative (standard processing) is printed to paper density 0.75 (≈ 18 % reflectance).
  Exposure correction in EV, split grade with separate times.
- Reflected light: R(λ) = R_paper(λ) · 10^(−D · ε_silver(λ)), surface reflection r limits the black
  (glossy ≈ 0.4 %, matte ≈ 2 %). Paper white becomes display white (02, §2.8).

Curve shapes and sensitivities are physically motivated estimates; the data sheet curves per
grade (internal references) replace them as soon as they are digitized.
"""

from __future__ import annotations

import numpy as np

from ..context import DyeModel
from ..spectral import WL, cmfs, colour, illuminant, illuminant_from_cct, white_xyz
from .base import CHUNK, Param, Plugin

SRGB_FROM_XYZ = np.asarray(colour.RGB_COLOURSPACES["sRGB"].matrix_XYZ_to_RGB, dtype=float)
TARGET_GRAY = 0.745  # paper density of the gray card (18 % reflectance)
LOG_RANGE = {"hard": 0.5, "soft": 1.7}  # exposure range of the emulsions (log H)
TONES = {"neutral": 0.0, "warm": 0.28, "cold": -0.10}  # rise of the silver density toward blue (grain shape)


def _logistic_gamma(log_range: float) -> float:
    """Slope of the logistic curve whose range 4 % … 90 % of D_max spans log_range."""
    return (np.log10(0.9 / 0.1) + np.log10(0.96 / 0.04)) / log_range


def silver_tone(tone: str) -> np.ndarray:
    return 1.0 + TONES[tone] * (550.0 - WL) / 170.0


def filter_transmission(grade_filter: str) -> np.ndarray:
    """Yellow (00): blue removed; magenta (5): green removed. Density 1.5 in the blocking band."""
    if grade_filter == "00":
        d = 1.0 / (1.0 + np.exp((WL - 505.0) / 8.0))
    else:
        d = np.exp(-0.5 * ((WL - 545.0) / 28.0) ** 2)
    return 10.0 ** (-1.5 * d)


class PaperBW(Plugin):
    id = "nlg.op.paper-bw"
    version = "0.1.0"
    title = "Black-and-white paper"
    domain_in = "film.density"
    domain_out = "print.density"
    schema = {
        "grade": Param("number", 2.0, unit="Gradation", range=(-1.0, 5.0), doc="−1 = 00 (weich) … 5 (hart)"),
        "split": Param("bool", False, doc="Splitgrade: getrennte Belichtung mit 00 und 5"),
        "softEv": Param("number", -1.0, unit="EV", range=(-4.0, 3.0), doc="Splitgrade: weiche Belichtung (00)"),
        "hardEv": Param("number", -1.0, unit="EV", range=(-4.0, 3.0), doc="Splitgrade: harte Belichtung (5)"),
        "exposureEv": Param("number", 0.0, unit="EV", range=(-4.0, 4.0), doc="Belichtung des Abzugs"),
        "enlarger": Param("enum", "diffusor", choices=("diffusor", "kondensor"), doc="Lichtquelle des Vergrößerers"),
        "callierQ": Param("number", 1.4, range=(1.0, 2.0), level="expert", doc="Callier-Faktor des Kondensors"),
        "lampCctK": Param("number", 3000.0, unit="K", range=(2500.0, 6500.0), level="expert", doc="Vergrößererlampe"),
        "dmax": Param("number", 2.3, unit="D", range=(1.5, 2.8), level="expert", doc="höchste Dichte der Emulsion"),
        "tone": Param("enum", "neutral", choices=tuple(TONES), doc="Bildton (Kornform des Silbers)"),
    }

    def prepare(self, ctx) -> None:
        if ctx.dyes is None or ctx.reference_probe is None or ctx.film is None:
            raise RuntimeError(f"{self.id} needs a developed negative before it.")
        v = self.values
        self.negative = ctx.dyes
        lamp = illuminant_from_cct(v["lampCctK"])
        s_hard = np.exp(-0.5 * ((WL - 440.0) / 28.0) ** 2) * (WL < 520)
        s_soft = np.exp(-0.5 * ((WL - 450.0) / 35.0) ** 2) + 0.9 * np.exp(-0.5 * ((WL - 540.0) / 22.0) ** 2)
        kernels = []
        for f in ("00", "5"):
            for s in (s_hard, s_soft):
                k = lamp * filter_transmission(f) * s
                kernels.append(k / (lamp * s).sum())  # clear area without filter → H = 1
        self.kernels = np.stack(kernels, axis=1)  # (81, 4): 00 hart, 00 weich, 5 hart, 5 weich
        self.q = v["callierQ"] if v["enlarger"] == "kondensor" else 1.0
        self.gamma = {e: _logistic_gamma(r) for e, r in LOG_RANGE.items()}
        gray = ctx.reference_probe(np.full((1, 3), 10.0 ** ctx.film.log10_h_mid_box))
        self.gray_exposures = self.exposures(gray)[0]
        self.k = self._auto_scale()
        ctx.extras["paper"] = self
        ctx.dyes = paper_model(v["tone"])

    def times(self) -> tuple[float, float]:
        """Relative exposure times through filter 00 and 5 (before auto mode and correction)."""
        v = self.values
        if v["split"]:
            return 2.0 ** v["softEv"], 2.0 ** v["hardEv"]
        w5 = (v["grade"] + 1.0) / 6.0
        return 1.0 - w5, w5

    def exposures(self, neg_amounts: np.ndarray) -> np.ndarray:
        """Exposures per filter and emulsion at time 1 (N, 4)."""
        t = self.negative.transmittance(neg_amounts)
        if self.q != 1.0:
            t = t**self.q
        return t @ self.kernels

    def density(self, ex: np.ndarray, t00, t5) -> np.ndarray:
        """Paper density from the four exposures and the times (times may differ per pixel)."""
        dm = self.values["dmax"]
        h_hard = ex[:, 0] * t00 + ex[:, 2] * t5
        h_soft = ex[:, 1] * t00 + ex[:, 3] * t5
        d_h = dm / (1.0 + 10.0 ** (-self.gamma["hard"] * np.log10(np.maximum(h_hard, 1e-12))))
        d_s = dm / (1.0 + 10.0 ** (-self.gamma["soft"] * np.log10(np.maximum(h_soft, 1e-12))))
        return dm * (1.0 - np.exp(-(d_h + d_s) / dm))

    def _auto_scale(self) -> float:
        """Time factor with which the gray card of the negative reaches the target density (bisection in log). For split
        grade for the base split ½ + ½; the soft/hard times then act as a correction on top (test strip)."""
        t00, t5 = (0.5, 0.5) if self.values["split"] else self.times()
        lo, hi = -8.0, 8.0
        for _ in range(80):
            mid = 0.5 * (lo + hi)
            d = self.density(self.gray_exposures[None], t00 * 10**mid, t5 * 10**mid)[0]
            lo, hi = (lo, mid) if d > TARGET_GRAY else (mid, hi)
        return 10.0 ** (0.5 * (lo + hi))

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        h, w, _ = data.shape
        flat = data.reshape(-1, 3)
        t00, t5 = self.times()
        scale = self.k * 2.0 ** self.values["exposureEv"]
        dodge = ctx.extras.get("print_ev")
        is_image = (h, w) == tuple(ctx.extras.get("image_shape", ()))
        ev_soft = ev_hard = 0.0
        if dodge is not None and is_image:  # split grade: strokes can affect only one exposure
            ev_soft = dodge.ev_map(h, w, ctx, "soft").reshape(-1)
            ev_hard = dodge.ev_map(h, w, ctx, "hard").reshape(-1)
        out = np.zeros_like(flat)
        for start in range(0, len(flat), CHUNK):
            sl = slice(start, start + CHUNK)
            ex = self.exposures(flat[sl])
            a = t00 * scale * 2.0 ** (ev_soft[sl] if np.ndim(ev_soft) else ev_soft)
            b = t5 * scale * 2.0 ** (ev_hard[sl] if np.ndim(ev_hard) else ev_hard)
            out[sl, 0] = self.density(ex, a, b)
        return out.reshape(h, w, 3)


def paper_model(tone: str) -> DyeModel:
    """Components of the print: silver (image tone), toning product, fog/stain (13 §6.3); base = paper white."""
    base_reflectance = np.full(len(WL), 0.88)  # baryta layer, neutral (without optical brighteners)
    return DyeModel(dyes=np.stack([silver_tone(tone), np.zeros(len(WL)), np.zeros(len(WL))]),
                    base=-np.log10(base_reflectance), names=("silver", "toner", "stain"))


class Reflection(Plugin):
    """View the print in reflected light: reflectance under D50, surface reflection, paper white = display white."""

    id = "nlg.op.reflection"
    version = "0.1.0"
    title = "Viewing the print"
    domain_in = "print.density"
    domain_out = "output.linear"
    schema = {
        "viewingLight": Param("enum", "D50", choices=("D50", "D65", "3200K"), doc="Licht bei der Betrachtung"),
        "surface": Param("enum", "glanz", choices=("glanz", "matt", "seidenmatt"), doc="Oberfläche des Papiers"),
        "brightnessEv": Param("number", 0.0, unit="EV", range=(-2.0, 2.0), doc="Helligkeit der Betrachtung"),
    }
    SURFACE = {"glanz": 0.004, "seidenmatt": 0.010, "matt": 0.020}

    def prepare(self, ctx) -> None:
        light = illuminant(self.values["viewingLight"])
        self.weights = light[:, None] * cmfs()
        self.r_surface = self.SURFACE[self.values["surface"]]
        white = (10.0 ** -ctx.dyes.base) @ self.weights
        cat = colour.adaptation.matrix_chromatic_adaptation_VonKries(
            white_xyz(light), colour.xy_to_XYZ(colour.CCS_ILLUMINANTS["CIE 1931 2 Degree Standard Observer"]["D65"]),
            transform="CAT16")
        self.to_rgb = SRGB_FROM_XYZ @ cat / (white[1] * (1 - self.r_surface) + self.r_surface * self.weights[:, 1].sum())
        self.scale = 2.0 ** self.values["brightnessEv"]

    def reflectance_xyz(self, densities: np.ndarray, ctx) -> np.ndarray:
        r = ctx.dyes.transmittance(densities)  # 10^(−Σ D·ε − base) = reflectance
        r = r * (1.0 - self.r_surface) + self.r_surface  # surface reflection
        return r @ self.weights

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        h, w, _ = data.shape
        flat = data.reshape(-1, 3)
        out = np.empty((len(flat), 3))
        for start in range(0, len(flat), CHUNK):
            out[start : start + CHUNK] = self.reflectance_xyz(flat[start : start + CHUNK], ctx) @ self.to_rgb.T
        return (out * self.scale).reshape(h, w, 3)
