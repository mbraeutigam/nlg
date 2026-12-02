"""Spectral basics: wavelength grid, standard spectral values, illuminants, CSV spectra."""

from __future__ import annotations

import warnings
from functools import lru_cache
from pathlib import Path

import numpy as np

from . import cie_approx

with warnings.catch_warnings():
    warnings.simplefilter("ignore")
    import colour

WL = np.arange(380.0, 781.0, 5.0)
SHAPE = colour.SpectralShape(380, 780, 5)


@lru_cache(maxsize=1)
def cmfs() -> np.ndarray:
    """Standard spectral values (2°) on the grid, shape (81, 3); approximation, no CIE table (docs/36 C6)."""
    return cie_approx.cmfs(WL)


def normalize_illuminant(sd: np.ndarray) -> np.ndarray:
    """Scales an illuminant so that an ideal white reflector has Y = 1."""
    return sd / float(sd @ cmfs()[:, 1])


def white_xyz(sd: np.ndarray) -> np.ndarray:
    """XYZ of an ideal white reflector under the illuminant (Y = 1)."""
    return normalize_illuminant(sd) @ cmfs()


def illuminant_from_cct(cct: float) -> np.ndarray:
    """Planckian radiator below 4500 K, otherwise daylight (D series as an approximation, docs/36 C6)."""
    sd = cie_approx.planck(WL, cct) if cct < 4500 else cie_approx.daylight(WL, cct)
    return normalize_illuminant(np.clip(sd, 0.0, None))


def illuminant(spec) -> np.ndarray:
    """Normalized illuminant from a name ('D50', 'D55', 'D65', 'D75', 'A') or color temperature (3200 / '3200K')."""
    if isinstance(spec, (int, float)):
        return illuminant_from_cct(float(spec))
    text = str(spec).strip()
    number = text[:-1] if text.upper().endswith("K") else None
    if number and number.replace(".", "", 1).isdigit():
        return illuminant_from_cct(float(number))
    if text in cie_approx.DAYLIGHT_CCT:
        return normalize_illuminant(np.clip(cie_approx.daylight(WL, cie_approx.DAYLIGHT_CCT[text]), 0.0, None))
    if text == "A":
        return normalize_illuminant(cie_approx.illuminant_a(WL))
    raise ValueError(f"Unknown illuminant '{text}'. Possible: D50, D55, D65, D75, A or a color temperature like 3200K.")


def xy_to_cct(xy) -> float:
    """Correlated color temperature (Ohno 2013) for a chromaticity coordinate pair xy."""
    uv = colour.xy_to_UCS_uv(np.asarray(xy, dtype=float))
    cct, _duv = colour.temperature.uv_to_CCT_Ohno2013(uv)
    return float(cct)


def read_csv_table(path: Path) -> np.ndarray:
    """Reads a two-column CSV file; comment lines (#) and header lines before the first data row are skipped."""
    rows = []
    for n, line in enumerate(Path(path).read_text(encoding="utf-8").splitlines(), 1):
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        try:
            rows.append([float(p) for p in line.split(",")])
        except ValueError:
            if rows:
                raise ValueError(f"{path}, line {n}: not a number row: {line!r}") from None
            continue  # header line
    table = np.asarray(rows, dtype=float)
    if table.ndim != 2 or table.shape[1] < 2 or len(table) < 2:
        raise ValueError(f"{path}: expected at least two rows with two columns.")
    return table


def load_spectrum(path: Path, *, log: bool = False, fill: float | None = 0.0) -> np.ndarray:
    """Interpolate a spectrum onto the grid. log=True: the file contains log10 values (data sheet format)."""
    table = read_csv_table(path)
    wl, values = table[:, 0], table[:, 1]
    if not np.all(np.diff(wl) > 0):
        raise ValueError(f"{path}: wavelengths are not strictly increasing.")
    if log:
        values = 10.0**values
    if fill is None:
        return np.interp(WL, wl, values)
    return np.interp(WL, wl, values, left=fill, right=fill)


def is_placeholder(path: Path) -> bool:
    """True if the file is marked as a synthetic placeholder."""
    head = Path(path).read_text(encoding="utf-8")[:400]
    return "PLATZHALTER" in head
