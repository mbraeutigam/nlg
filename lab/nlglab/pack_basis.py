"""Basics of the pack path without renderer and plugins: density axis of the tables (N_D) and illuminants from basis.json.

Until Plan 5b, task 5 in nlglab.pack_bake; moved here verbatim (pack_bake passes the names on) so that the
modules can use them without a late import (modules_schema.ALLOWED_LAB_IMPORTS, R68). pack_bake loads the renderer and
through it the registry of the modules; this file imports only numpy and nlglab.cie_approx.
"""

from __future__ import annotations

import numpy as np

from .cie_approx import daylight_weights, planck

__all__ = ["N_D", "d_series", "illuminant_from_cct", "wavelengths"]

N_D = 1024  # sample points of the density axis (tables D and paper_view)


# --- Illuminants like spectral.illuminant_from_cct ------------------------------------------------------------


def wavelengths(basis) -> np.ndarray:
    lo, hi, step = basis["wavelengths"]
    return np.arange(lo, hi + step / 2, step)


def d_series(t: float, s: np.ndarray) -> np.ndarray:
    """CIE daylight from the color temperature (CIE 15): M1, M2 via the formula (cie_approx), then S0 + M1·S1 + M2·S2."""
    m1, m2 = daylight_weights(t)
    return s[0] + m1 * s[1] + m2 * s[2]


def illuminant_from_cct(cct: float, pack) -> np.ndarray:
    """Illuminant for the color temperature cct on the grid of the pack, normalized to Y = 1. pack: pack_bake.Pack."""
    cmfs = pack.basis_array("cmfs")
    sd = planck(wavelengths(pack.basis), cct) if cct < 4500 else d_series(cct, pack.basis_array("d_series"))
    sd = np.clip(sd, 0.0, None)
    return sd / float(sd @ cmfs[:, 1])
