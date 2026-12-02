"""Spectral upsampling after Jakob & Hanika (2019), own vectorized implementation.

Model: R(λ) = S(c0·l² + c1·l + c2) with S(x) = ½ + x / (2·√(1 + x²)) and the normalized
wavelength l = (λ − 380) / 400. For a grid of linear BT.2020 values (white D65 = 1)
the coefficients are fitted in CIELAB by Levenberg-Marquardt and stored as a table in the
cache. Queries interpolate the coefficients linearly, as in the original paper.

Grid layout as in Jakob & Hanika: per largest component m (R, G or B) a lattice
over brightness s = max(rgb) and the two normalized other components.
"""

from __future__ import annotations

import threading
from functools import lru_cache
from pathlib import Path

import numpy as np
from scipy.interpolate import RegularGridInterpolator

from . import LAB_ROOT
from .masks import smoothstep
from .spectral import WL, cmfs, colour, illuminant

L_NORM = (WL - 380.0) / 400.0
TABLE_VERSION = 1
CACHE_DIR = LAB_ROOT / "cache"
# Spectral shape of a color at fixed brightness (model RGB, brightest channel), afterwards only scaled: the exposure
# of each layer grows linearly with the light. Formerly the shape applied at the color's own brightness; bright skies
# then tipped toward white from s ≈ 0.8 (arc in the sky, 2026-11-14). 0.30 keeps the color chart closest to the old state.
# Same value in engine/shaders/film_common.glsl (S_FORM).
SHAPE_S = 0.30


def setup_hash() -> str:
    """Fingerprint of `model_setup()` (A, white, matrix). The values are rounded to 10 decimal places so that
    rounding noise does not change the hash."""
    import hashlib

    h = hashlib.sha256()
    for arr in model_setup():
        h.update(np.round(np.ascontiguousarray(arr, dtype=np.float64), 10).tobytes())
    return h.hexdigest()


def fit_hash() -> str:
    """Fingerprint of the fit algorithm: the source of the functions that build the table (tolerances, iteration
    counts, s_min, start values, grid). A change there makes the cached table stale."""
    import hashlib
    import inspect

    src = "".join(inspect.getsource(f) for f in (reflectance, xyz_to_lab, _lab_of, _fit, build_table, smoothstep))
    return hashlib.sha256(src.encode("utf-8")).hexdigest()


def reflectance(coeffs: np.ndarray) -> np.ndarray:
    """Reflectance spectra from coefficients, shape (..., 3) → (..., 81)."""
    c = np.asarray(coeffs, dtype=float)
    u = c[..., 0:1] * L_NORM**2 + c[..., 1:2] * L_NORM + c[..., 2:3]
    return 0.5 + u / (2.0 * np.sqrt(1.0 + u * u))


def xyz_to_lab(xyz: np.ndarray, white: np.ndarray) -> np.ndarray:
    t = xyz / white
    d = 6.0 / 29.0
    f = np.where(t > d**3, np.cbrt(np.maximum(t, 0.0)), t / (3.0 * d * d) + 4.0 / 29.0)
    return np.stack(
        [116.0 * f[..., 1] - 16.0, 500.0 * (f[..., 0] - f[..., 1]), 200.0 * (f[..., 1] - f[..., 2])],
        axis=-1,
    )


@lru_cache(maxsize=1)
def model_setup() -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    """Weights A (81×3) for XYZ = R @ A under D65, white point and BT.2020→XYZ matrix.

    The matrix is scaled minimally so that RGB (1, 1, 1) gives exactly the spectrally
    integrated D65 white. This keeps gray exactly gray in the model.
    """
    e = illuminant("D65")
    a = e[:, None] * cmfs()
    white = a.sum(axis=0)
    m = np.asarray(colour.RGB_COLOURSPACES["ITU-R BT.2020"].matrix_RGB_to_XYZ, dtype=float)
    m = np.diag(white / (m @ np.ones(3))) @ m
    return a, white, m


def _lab_of(c: np.ndarray, a: np.ndarray, white: np.ndarray) -> np.ndarray:
    return xyz_to_lab(reflectance(c) @ a, white)


def _fit(target: np.ndarray, c_init: np.ndarray, a, white, iterations: int, tol: float = 1e-3):
    """Levenberg-Marquardt per entry, vectorized. Returns coefficients and ΔE76 residual."""
    c = np.array(c_init, dtype=float, copy=True)
    r = _lab_of(c, a, white) - target
    err = np.einsum("ni,ni->n", r, r)
    mu = np.full(len(c), 1e-3)
    eye = np.eye(3)
    for _ in range(iterations):
        act = np.nonzero((err > tol * tol) & (mu < 1e12))[0]
        if act.size == 0:
            break
        ca = c[act]
        h = 1e-5 * np.maximum(1.0, np.abs(ca))
        jac = np.empty((act.size, 3, 3))
        for j in range(3):
            step = np.zeros_like(ca)
            step[:, j] = h[:, j]
            jac[:, :, j] = (_lab_of(ca + step, a, white) - _lab_of(ca - step, a, white)) / (2.0 * h[:, j : j + 1])
        jtj = np.einsum("nki,nkj->nij", jac, jac)
        jtr = np.einsum("nki,nk->ni", jac, r[act])
        lhs = jtj + mu[act, None, None] * (jtj * eye + 1e-9 * eye)
        dc = np.linalg.solve(lhs, -jtr[..., None])[..., 0]
        cn = np.clip(ca + dc, -1e5, 1e5)
        rn = _lab_of(cn, a, white) - target[act]
        en = np.einsum("ni,ni->n", rn, rn)
        better = en < err[act]
        idx = act[better]
        c[idx], r[idx], err[idx] = cn[better], rn[better], en[better]
        mu[idx] *= 0.3
        mu[act[~better]] *= 8.0
    return c, np.sqrt(err)


class JakobHanikaTable:
    """Coefficient table for linear BT.2020 values (D65), white = 1."""

    def __init__(self, s_grid: np.ndarray, coeffs: np.ndarray, residual: np.ndarray):
        self.s_grid = s_grid
        self.coeffs = coeffs
        self.residual = residual
        self.x_grid = np.linspace(0.0, 1.0, coeffs.shape[2])
        self._interp = [
            RegularGridInterpolator((s_grid, self.x_grid, self.x_grid), coeffs[m], method="linear")
            for m in range(3)
        ]
        self._reach = [
            RegularGridInterpolator((self.x_grid, self.x_grid), self._reachable_map(m), method="linear")
            for m in range(3)
        ]

    def _reachable_map(self, m: int, tol: float = 0.3) -> np.ndarray:
        """Highest brightness s per color ratio that a reflectance can still reach (residual < tol, ΔE76).
        Reachability is monotonic in s; the boundary is searched linearly between two grid steps."""
        r = self.residual[m]  # (s, c1, c2)
        n = r.shape[0]
        ok = r < tol
        out = np.full(r.shape[1:], float(self.s_grid[0]))
        any_ok = ok.any(axis=0)
        k = n - 1 - np.argmax(ok[::-1], axis=0)  # highest reachable index
        for i, j in zip(*np.nonzero(any_ok)):
            kk = k[i, j]
            if kk >= n - 1:
                out[i, j] = float(self.s_grid[-1])
                continue
            r0, r1 = r[kk, i, j], r[kk + 1, i, j]
            frac = np.clip((tol - r0) / max(r1 - r0, 1e-9), 0.0, 1.0)
            out[i, j] = float(self.s_grid[kk] + frac * (self.s_grid[kk + 1] - self.s_grid[kk]))
        return out

    def reachable_s(self, rgb: np.ndarray) -> np.ndarray:
        """Highest brightness reachable with a reflectance for the color ratios of rgb (N, 3)."""
        rgb = np.asarray(rgb, dtype=float)
        i_m = np.argmax(rgb, axis=1)
        s = np.maximum(rgb[np.arange(len(rgb)), i_m], 1e-12)
        chroma = np.clip(rgb / s[:, None], 0.0, 1.0)
        out = np.empty(len(rgb))
        for m in range(3):
            sel = i_m == m
            if np.any(sel):
                out[sel] = self._reach[m](np.stack([chroma[sel, (m + 2) % 3], chroma[sel, (m + 1) % 3]], axis=1))
        return out

    @property
    def s_min(self) -> float:
        return float(self.s_grid[0])

    def coefficients(self, rgb: np.ndarray) -> np.ndarray:
        """Coefficients for RGB values with max(rgb) in [s_min, 1], shape (N, 3)."""
        rgb = np.asarray(rgb, dtype=float)
        i_m = np.argmax(rgb, axis=1)
        s = rgb[np.arange(len(rgb)), i_m]
        chroma = np.clip(rgb / s[:, None], 0.0, 1.0)
        s = np.clip(s, self.s_grid[0], self.s_grid[-1])  # do not treat rounding (e.g. 1 + 2e-16) as "outside"
        out = np.empty((len(rgb), 3))
        for m in range(3):
            sel = i_m == m
            if np.any(sel):
                pts = np.stack([s[sel], chroma[sel, (m + 2) % 3], chroma[sel, (m + 1) % 3]], axis=1)
                out[sel] = self._interp[m](pts)
        return out

    def fit_rgb(self, rgb: np.ndarray, tol: float = 0.05, iterations: int = 40):
        """Coefficients with an exact refit where the interpolation is inaccurate.

        Near the gamut boundary the table averages between reachable and unreachable
        grid points. There each value is refitted (start: table, otherwise c = 0).
        Returns coefficients and the remaining ΔE76 error (large = outside the
        reflectance gamut, best possible approximation).
        """
        a, white, m = model_setup()
        rgb = np.asarray(rgb, dtype=float)
        c = self.coefficients(rgb)
        target = xyz_to_lab(rgb @ m.T, white)
        err = np.linalg.norm(_lab_of(c, a, white) - target, axis=1)
        bad = np.nonzero(err > tol)[0]
        if bad.size:
            c1, e1 = _fit(target[bad], c[bad], a, white, iterations, tol=tol * 0.5)
            still = e1 > tol
            if np.any(still):
                c2, e2 = _fit(target[bad[still]], np.zeros((int(still.sum()), 3)), a, white, 3 * iterations, tol=tol * 0.5)
                use = e2 < e1[still]
                sub = np.nonzero(still)[0][use]
                c1[sub], e1[sub] = c2[use], e2[use]
            c[bad], err[bad] = c1, e1
        return c, err

    def save(self, path: Path) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)
        np.savez_compressed(path, version=TABLE_VERSION, setup=setup_hash(), fit=fit_hash(), s_grid=self.s_grid,
                            coeffs=self.coeffs, residual=self.residual)

    @classmethod
    def load(cls, path: Path) -> "JakobHanikaTable | None":
        if not path.exists():
            return None
        data = np.load(path)
        if int(data["version"]) != TABLE_VERSION or "setup" not in data or str(data["setup"]) != setup_hash():
            return None  # different model (weights, white, matrix): the table no longer fits, refit
        if "fit" not in data or str(data["fit"]) != fit_hash():
            return None  # different fit algorithm (or a table from before the fingerprint): refit
        return cls(data["s_grid"], data["coeffs"], data["residual"])


def build_table(res: int = 32, s_min: float = 0.01, log=print) -> JakobHanikaTable:
    """Fits the table. Start at brightness ≈ 0.2 with c = 0, then continue upward and downward."""
    a, white, m_rgb2xyz = model_setup()
    s_grid = s_min + (1.0 - s_min) * smoothstep(np.linspace(0.0, 1.0, res))
    x = np.linspace(0.0, 1.0, res)
    gx, gy = np.meshgrid(x, x, indexing="ij")
    coeffs = np.zeros((3, res, res, res, 3))
    residual = np.zeros((3, res, res, res))

    def targets(s: float) -> np.ndarray:
        rgb = np.zeros((3, res, res, 3))
        for m in range(3):
            rgb[m, :, :, m] = s
            rgb[m, :, :, (m + 2) % 3] = s * gx
            rgb[m, :, :, (m + 1) % 3] = s * gy
        return rgb.reshape(-1, 3)

    def solve(k: int, init: np.ndarray, iterations: int) -> np.ndarray:
        lab = xyz_to_lab(targets(s_grid[k]) @ m_rgb2xyz.T, white)
        c, err = _fit(lab, init, a, white, iterations)
        coeffs[:, k] = c.reshape(3, res, res, 3)
        residual[:, k] = err.reshape(3, res, res)
        return c

    k0 = int(np.argmin(np.abs(s_grid - 0.2)))
    log(f"Fitting Jakob-Hanika table {res}³ …")
    c0 = solve(k0, np.zeros((3 * res * res, 3)), 400)
    c = c0
    for k in range(k0 + 1, res):
        c = solve(k, c, 150)
    c = c0
    for k in range(k0 - 1, -1, -1):
        c = solve(k, c, 150)
    table = JakobHanikaTable(s_grid, coeffs, residual)
    log(
        "Residual ΔE76: median {:.4f}, 95 % {:.3f}, maximum {:.2f} (maximum concerns colors outside "
        "the reflectance gamut)".format(*np.percentile(residual, [50, 95, 100]))
    )
    return table


_lock = threading.Lock()
_table: JakobHanikaTable | None = None


def table_path(res: int) -> Path:
    """Cache file. "_approx" has been in the name since the approximation of the standard spectral values (docs/36 C6); older tables are no longer loaded."""
    return CACHE_DIR / f"jakob_hanika_bt2020_d65_approx_r{res}.npz"


def get_table(res: int = 64, log=print) -> JakobHanikaTable:
    """Load the table from the cache or generate it once."""
    global _table
    with _lock:
        if _table is not None and _table.coeffs.shape[1] == res:
            return _table
        path = table_path(res)
        table = JakobHanikaTable.load(path)
        if table is None:
            table = build_table(res, log=log)
            table.save(path)
        _table = table
        return table
