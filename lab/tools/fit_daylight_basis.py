"""Fits the daylight basis S0, S1, S2 as polynomials (docs/36 C6).

The script reads the CIE table from colour-science only for this one fit. App and lab afterwards use
only the coefficients in nlglab/cie_approx.py, not the table.
Output: a Python tuple to paste into cie_approx.py.

    lab/.venv/bin/python lab/tools/fit_daylight_basis.py
"""

import warnings

import numpy as np

with warnings.catch_warnings():
    warnings.simplefilter("ignore")
    import colour

DEGREE = 8
WL = np.arange(380.0, 781.0, 5.0)
basis = colour.colorimetry.SDS_BASIS_FUNCTIONS_CIE_ILLUMINANT_D_SERIES
shape = colour.SpectralShape(380, 780, 5)
t = (WL - 580.0) / 200.0
vander = np.vander(t, DEGREE + 1)
print("DAYLIGHT_BASIS = (")
for name in ("S0", "S1", "S2"):
    values = np.array(basis[name].copy().align(shape).values)
    coeffs = np.linalg.lstsq(vander, values, rcond=None)[0]
    rms = float(np.sqrt(np.mean((vander @ coeffs - values) ** 2)))
    print(f"    ({', '.join(f'{c:.6g}' for c in coeffs)}),  # {name}, RMS {rms:.2f}")
print(")")
