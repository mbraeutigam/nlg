"""nlg.op.scan: virtual scanner with documented inversion (02, §2.7 B, "neutral scan").

Sequence per pixel:
1. Spectral transmission of the negative from the dye model.
2. Scanner channels R, G, B (spectral sensitivity × light) → scan densities.
3. Inversion: e = (D − D_gray) / γ per channel. D_gray and γ come from a neutral
   exposure series of the film under its reference light (gray card at nominal speed).
   e is thus the reconstructed log10 exposure relative to the gray card; toe and
   shoulder of the film are preserved.
4. Output curve (paper-like, logistic in log exposure): gray card → 18 %,
   slope in the middle = contrast, black = blackDensity.
5. The channels count as primaries of the output space (like a simple scanner inversion).

For the comparison with real rolls (reference A), the same inversion is applied to linear scans
of real negatives; the comparison is made in scan densities.
"""

from __future__ import annotations

import numpy as np

from ..hue import keep_hue_log, look_spread, scan_gamma
from ..spectral import load_spectrum
from ..tone import ALGORITHMS, SHARPEN, dehalo, dynamics_delta, sharpen
from .base import CHUNK, Param, Plugin

CHANNELS = ("red", "green", "blue")
D_MID = -np.log10(0.18)
LOOK_WEIGHTS = np.array([0.25, 0.5, 0.25])  # brightness for the saturation (like the dynamics)
# Light cast in the lab character (docs/10, 2026-11-20): share of the cast that remains after contrast and saturation of
# the scanLook. 1 = as strong as without scanLook (the look no longer amplifies the cast).
CAST_KEEP = 1.0
CAST_LUMA = np.array([0.2126, 0.7152, 0.0722])


def look_cast_delta(cast: np.ndarray, e_matrix: np.ndarray, contrast: float, keep: float = CAST_KEEP) -> np.ndarray:
    """Offset on e so that the scanLook (contrast · saturation) does not also amplify a fixed light cast.

    cast: log10 of the layer exposure of white under the scene light (0 under the film balance); only the colored
    part counts (brightness subtracted per LOOK_WEIGHTS). The look turns the cast into contrast · E · cast,
    the goal is keep · cast. Only for cool casts; the offset is made brightness-neutral per CAST_LUMA. Same as
    engine/src/film/pack.cpp (baking b_lut)."""
    c = np.asarray(cast, float) - LOOK_WEIGHTS @ np.asarray(cast, float)
    if c[2] <= c[0]:  # only cool casts (blue above red); warm ones stay amplified as before (like light_correction)
        return np.zeros(3)
    d = keep * c - contrast * (np.asarray(e_matrix) @ c)
    return d - CAST_LUMA @ d  # brightness stays (output weights, Rec. 709)


class Scan(Plugin):
    id = "nlg.op.scan"
    version = "0.1.0"
    title = "Virtual scanner"
    domain_in = "film.density"
    domain_out = "output.linear"
    schema = {
        "channels": Param(
            "object",
            fields={k: Param("spectrum", None, level="expert", doc=f"Kanalempfindlichkeit {k} (inkl. Licht)") for k in CHANNELS},
            level="expert",
        ),
        "grayBalance": Param(
            "enum",
            "film-reference",
            choices=("film-reference", "integrate-to-gray"),
            doc="film-reference: neutral unter dem Referenzlicht des Films (Lichtstiche bleiben). "
            "integrate-to-gray: Labor-Automatik, Bildmittel wird neutral.",
        ),
        "contrast": Param("number", 1.25, unit="Gamma", range=(0.6, 2.5), doc="Steigung der Ausgabekurve an der Graukarte"),
        "blackDensity": Param("number", 2.3, unit="D", range=(1.2, 3.5), level="expert", doc="Dichte des tiefsten Schwarz"),
        "brightnessEv": Param("number", 0.0, unit="EV", range=(-6.0, 6.0), doc="Helligkeit des Scans"),
        "filtration": Param(
            "object",
            fields={k: Param("number", 0.0, unit="CC", range=(-100.0, 100.0)) for k in ("c", "m", "y")},
            doc="Farbfilterung wie am Vergrößerer: Farbe des Stichs zugeben, um ihn zu entfernen",
        ),
        "look": Param("object", fields={
            "saturation": Param("number", 1.0, unit="Faktor", range=(0.3, 2.5),
                                doc="Farbsättigung um die Graukarte (wie Zwischenschichteffekte), Grau bleibt grau"),
            "contrast": Param("number", 1.0, unit="Faktor", range=(0.5, 2.0), doc="Kontrast des Films an der Graukarte"),
            "tint": Param("object", fields={k: Param("number", 0.0, unit="CC", range=(-50.0, 50.0)) for k in ("c", "m", "y")},
                          doc="Grundton: zugegebene Farbe in CC"),
        }, doc="Labor-Charakter des Films im Scan (aus dem Film-Preset, scanLook)"),
        "outputSpace": Param("enum", "srgb", choices=("srgb",), level="expert"),
        "hueKeep": Param("number", 1.0, unit="Anteil", range=(0.0, 1.0), level="expert",
                         doc="Farbton sehr gesättigter Farben in der Schulter erhalten (hue.py), 0 = kanalweise Kurve"),
        "opticsUm": Param("number", 5.0, unit="µm", range=(0.0, 50.0), level="expert",
                          doc="Unschärfe der Scanner-Optik auf dem Film (Gauß-σ)"),
        "dynamics": Param("object", fields={
            "algorithm": Param("enum", "exposure-fusion", choices=ALGORITHMS, doc="Verfahren (docs/10, §3.2)"),
            "strength": Param("number", 0.0, unit="Anteil", range=(0.0, 1.0), doc="0 = nur Filmkurve"),
            "dehalo": Param("number", 1.0, unit="Anteil", range=(0.0, 1.0), doc="De-Halo (docs/10, §5)"),
        }, doc="Dynamik-Abbildung wie Abwedeln bzw. Scanner-Dynamik"),
        "sharpen": Param("object", fields={
            "algorithm": Param("enum", "none", choices=SHARPEN),
            "amount": Param("number", 0.0, unit="Faktor", range=(0.0, 3.0)),
            "radiusUm": Param("number", 12.0, unit="µm", range=(1.0, 200.0), level="expert"),
        }, doc="Scan-Schärfung (docs/10, §4)"),
    }

    def prepare(self, ctx) -> None:
        if ctx.dyes is None or ctx.film is None or ctx.reference_probe is None:
            raise RuntimeError(f"{self.id} needs exposure, development and dyes before it.")
        resp = np.stack([load_spectrum(self.asset(self.values["channels"][k])) for k in CHANNELS])
        self.response = resp / resp.sum(axis=1, keepdims=True)  # clear film → density 0

        # Neutral exposure series under the reference light: all layers exposed equally
        self.ramp_log_h = np.arange(-4.5, 2.5001, 0.01)
        amounts = ctx.reference_probe(np.repeat(10.0 ** self.ramp_log_h[:, None], 3, axis=1))
        self.ramp_density = self.scan_density(amounts, ctx, calibration=True)
        mid = ctx.film.log10_h_mid_box
        self.d_gray = np.array([np.interp(mid, self.ramp_log_h, self.ramp_density[:, i]) for i in range(3)])
        silver = getattr(ctx.dyes, "silver", None)
        if silver is not None and silver.compensate:  # scan exposure onto the denser gray card (13, §5.1)
            gray = ctx.reference_probe(np.full((1, 3), 10.0**mid))
            self.d_gray = self.scan_density(gray, ctx, calibration="gray")[0]
        lo = np.array([np.interp(mid - 0.6, self.ramp_log_h, self.ramp_density[:, i]) for i in range(3)])
        hi = np.array([np.interp(mid + 0.6, self.ramp_log_h, self.ramp_density[:, i]) for i in range(3)])
        self.gamma = (hi - lo) / 1.2
        if np.any(self.gamma <= 0.05):
            raise ValueError(f"{self.id}: film has hardly any contrast at the gray card (γ = {self.gamma}).")
        # Lab character of the film (scanLook): contrast, base tone, saturation around the gray card
        lk = self.values["look"]
        self.gamma = self.gamma / lk["contrast"]
        tint = np.array([lk["tint"][k] for k in ("c", "m", "y")])
        self.d_gray = self.d_gray + 0.01 * tint * self.gamma  # added cyan lowers red, etc.
        s = lk["saturation"]
        self.e_matrix = s * np.eye(3) + (1.0 - s) * np.outer(np.ones(3), LOOK_WEIGHTS)
        self.look_contrast = float(lk["contrast"])
        # Light cast of the scene light (white per layer, with lab compensation, without front filter): do not amplify
        self.cast_delta = np.zeros(3)
        stage = ctx.extras.get("exposure_stage") or []
        if stage and getattr(stage[0], "layer_response", None) is not None and ctx.illuminant is not None:
            from .film_exposure import light_correction

            fe = stage[0]
            g = (np.asarray(ctx.illuminant)[:, None] * fe.layer_response
                 * light_correction(ctx.illuminant, fe.layer_response, fe.values["lightCorrection"])).sum(axis=0)
            self.cast_delta = look_cast_delta(np.log10(np.maximum(g, 1e-12)), self.e_matrix, self.look_contrast)

        # Output curve D(e) = Dmax / (1 + 10^(k·(e − e0))) with D(0) = D_MID and |D'(0)| = contrast
        dmax = self.values["blackDensity"]
        g = dmax / D_MID - 1.0
        self.k = self.values["contrast"] * (1.0 + g) ** 2 / (dmax * np.log(10.0) * g)
        self.e0 = -np.log10(g) / self.k

    def scan_density(self, amounts: np.ndarray, ctx, calibration: bool = False) -> np.ndarray:
        out = np.empty((len(amounts), 3))
        for start in range(0, len(amounts), CHUNK):
            t = ctx.dyes.transmittance(amounts[start : start + CHUNK], calibration)
            out[start : start + CHUNK] = -np.log10(np.maximum(t @ self.response.T, 1e-12))
        return out

    def invert(self, density: np.ndarray) -> np.ndarray:
        """Scan density → log10 exposure relative to the gray card (before filtration/brightness)."""
        e = (density - self.d_gray) / self.gamma
        if not np.allclose(self.e_matrix, np.eye(3)):
            e = e @ self.e_matrix.T
        return e + self.cast_delta

    def output_curve(self, e: np.ndarray) -> np.ndarray:
        dmax = self.values["blackDensity"]
        d = dmax / (1.0 + 10.0 ** (self.k * (e - self.e0)))
        return 10.0**-d

    def inverse_curve(self, y: np.ndarray) -> np.ndarray:
        """Inverse of the output curve: output value → log exposure e."""
        dmax = self.values["blackDensity"]
        d = np.clip(-np.log10(np.clip(y, 1e-12, 1.0)), 1e-5, dmax - 1e-5)
        return self.e0 + np.log10(dmax / d - 1.0) / self.k

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        h, w, _ = data.shape
        sigma = self.values["opticsUm"] / ctx.um_per_px
        if sigma > 0.15:  # scanner optics (acts on the transmission, approximated here on the densities)
            from scipy import ndimage

            data = np.stack([ndimage.gaussian_filter(data[..., i], sigma, mode="nearest") for i in range(3)], axis=-1)
        e = self.invert(self.scan_density(data.reshape(-1, 3), ctx))
        f = self.values["filtration"]
        cc = np.array([f["c"], f["m"], f["y"]])
        e = e + 0.01 * cc / self.gamma + self.values["brightnessEv"] * np.log10(2.0)
        if self.values["grayBalance"] == "integrate-to-gray":
            lo, hi = np.percentile(e, [2, 98], axis=0)
            means = np.array([e[(e[:, i] >= lo[i]) & (e[:, i] <= hi[i]), i].mean() for i in range(3)])
            e = e - (means - means.mean())
        dodge = ctx.extras.get("print_ev")
        if dodge is not None:  # dodging/burning: +EV = more paper light = darker (13, §6.2)
            e = e - dodge.ev_map(h, w, ctx).reshape(-1, 1) * np.log10(2.0)
        e = e.reshape(h, w, 3)
        dyn = self.values["dynamics"]
        if dyn["strength"] > 0 and dyn["algorithm"] != "none" and min(h, w) >= 16:
            lum = e @ np.array([0.25, 0.5, 0.25])
            delta, r_base = dynamics_delta(lum, dyn["algorithm"], self.output_curve, self.inverse_curve)
            delta = dehalo(lum, delta, r_base, dyn["dehalo"])
            e = e + dyn["strength"] * delta[..., None]
        out = self.output_curve(e)
        out = keep_hue_log(out, e, self.output_curve, scan_gamma(self.values["blackDensity"], self.k, self.e0),
                           self.values["hueKeep"], look_spread(self.e_matrix))
        sh = self.values["sharpen"]
        if sh["algorithm"] != "none" and sh["amount"] > 0 and min(h, w) >= 16:
            lum = out @ np.array([0.2126, 0.7152, 0.0722])
            sharp = sharpen(lum, sh["algorithm"], sh["amount"], sh["radiusUm"] / ctx.um_per_px, ctx.extras.get("density_mean"))
            out = out * (sharp / np.maximum(lum, 1e-9))[..., None]
        return out
