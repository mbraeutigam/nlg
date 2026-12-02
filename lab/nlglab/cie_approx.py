"""Standard spectral values and illuminants as own formulas instead of CIE tables (docs/36 C6, decision of 2026-11-09).

- Standard spectral values (2°): multi-lobe approximation by Wyman, Sloan and Shirley (2013), JCGT 2(2).
- Daylight: S0, S1, S2 as degree-8 polynomials in t = (λ − 580 nm) / 200 nm, own fit
  (lab/tools/fit_daylight_basis.py). The weights M1, M2 follow from the color temperature by the formula from CIE 15.
- Illuminant A and incandescent light: Planck radiator.

Deviation from the table (ColorChecker, ΔE2000): 0.13 to 0.23 on average, 0.76 at most (illuminant A).
"""

from __future__ import annotations

import numpy as np

# Per lobe: weight, center, σ left, σ right (center and σ in nm)
_LOBES = (
    ((1.056, 599.8, 37.9, 31.0), (0.362, 442.0, 16.0, 26.7), (-0.065, 501.1, 20.4, 26.2)),  # x̄
    ((0.821, 568.8, 46.9, 40.5), (0.286, 530.9, 16.3, 31.1)),  # ȳ
    ((1.217, 437.0, 11.8, 36.0), (0.681, 459.0, 26.0, 13.8)),  # z̄
)

# Coefficients for numpy.polyval (highest degree first)
DAYLIGHT_BASIS = (
    (78.7365, 17.6657, -109.486, 19.1264, -32.1263, 9.05618, 31.2847, -43.2029, 94.5992),  # S0
    (31.7652, -35.2716, -97.6421, 90.2674, 55.9292, -48.6931, 25.6505, -29.714, -3.17585),  # S1
    (-30.9172, 14.9878, 87.5736, -18.4307, -76.7356, -8.51563, 23.7361, 14.3937, 1.16729),  # S2
)

# Nominal color temperatures of the D illuminants (with the c₂ correction 1.4388/1.438 from CIE 15)
DAYLIGHT_CCT = {"D50": 5003.0, "D55": 5503.0, "D65": 6504.0, "D75": 7504.0}


def _lobe(wl: np.ndarray, mu: float, s1: float, s2: float) -> np.ndarray:
    s = np.where(wl < mu, s1, s2)
    return np.exp(-0.5 * ((wl - mu) / s) ** 2)


def cmfs(wl: np.ndarray) -> np.ndarray:
    """Standard spectral values x̄, ȳ, z̄ (2°) at the wavelengths [wl] in nm, shape (n, 3)."""
    wl = np.asarray(wl, dtype=float)
    return np.stack([sum(w * _lobe(wl, mu, s1, s2) for w, mu, s1, s2 in ch) for ch in _LOBES], axis=1)


def daylight_basis(wl: np.ndarray) -> np.ndarray:
    """Daylight basis S0, S1, S2 at the wavelengths [wl] in nm, shape (3, n)."""
    t = (np.asarray(wl, dtype=float) - 580.0) / 200.0
    return np.stack([np.polyval(c, t) for c in DAYLIGHT_BASIS])


def daylight_weights(cct: float) -> tuple[float, float]:
    """M1, M2 for the color temperature (CIE 15, rounded to three places, like the engine)."""
    t = float(cct)
    if t <= 7000:
        x = -4.6070e9 / t**3 + 2.9678e6 / t**2 + 0.09911e3 / t + 0.244063
    else:
        x = -2.0064e9 / t**3 + 1.9018e6 / t**2 + 0.24748e3 / t + 0.237040
    y = -3.000 * x * x + 2.870 * x - 0.275
    m = 0.0241 + 0.2562 * x - 0.7341 * y
    return round((-1.3515 - 1.7703 * x + 5.9114 * y) / m, 3), round((0.0300 - 31.4424 * x + 30.0717 * y) / m, 3)


def daylight(wl: np.ndarray, cct: float) -> np.ndarray:
    """Daylight spectrum for the color temperature (not normalized), from the basis and the weights M1, M2."""
    m1, m2 = daylight_weights(cct)
    s = daylight_basis(wl)
    return s[0] + m1 * s[1] + m2 * s[2]


def planck(wl: np.ndarray, t: float, c2: float = 1.4388e-2) -> np.ndarray:
    """Planck radiator (not normalized); c₂ per ITS-90, like in the engine."""
    lam = np.asarray(wl, dtype=float) * 1e-9
    return 3.741771e-16 / lam**5 / np.expm1(c2 / (lam * t))


def illuminant_a(wl: np.ndarray) -> np.ndarray:
    """Illuminant A: Planck radiator at 2856 K with c₂ = 1.435·10⁻² m·K (definition of A)."""
    return planck(wl, 2856.0, c2=1.435e-2)
