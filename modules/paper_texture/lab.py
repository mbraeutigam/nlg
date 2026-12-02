"""Lab reference of the paper texture (hook aging.color), same computation as pack_paper_texture
(modules/paper_texture/engine.cpp) and modules/paper_texture/stage.glsl, with hash12/vnoise in float32
(nlglab.masks). The GPU rounds the sine hash differently; parity is therefore statistical (factor_stats: mean,
standard deviation and autocorrelation of the factor c'/c). Until Plan 2b only the engine computed this (aged in the core)."""

from __future__ import annotations

import numpy as np

from nlglab.masks import vnoise

__all__ = ["STAT_LAGS", "aging_color", "factor", "factor_stats", "parity_info", "stats_mismatch"]

# Offsets (dx, dy) in pixels for the autocorrelation of the factor (parity, factor_stats): 1 px horizontal and vertical
# measures the size of the structure, the diagonals (3, 3) and (3, −3) the direction of the relief (light from the top
# left or mirrored). The engine reads them from parity.json ("lags").
STAT_LAGS = ((1, 0), (0, 1), (3, 3), (3, -3))


def parity_info(case: str, manifest: dict) -> dict:
    """Further data of the parity cases (cli._write_parity): offsets of the autocorrelation (lags, STAT_LAGS)."""
    return {"lags": [list(v) for v in STAT_LAGS]}


def factor(um: np.ndarray, amount: float, size_um: float, dtype=np.float32, offset=(-0.3, -0.3)) -> np.ndarray:
    """Factor of the relief per position um (N, 2) in µm on the film: 1 + 0.12 · strength · (h(um) − h(um − 0.3 · s)) with
    h = 0.65 · vnoise(um / s) + 0.35 · vnoise(um / (0.37 · s)), s = max(size, 5) (light from the top left).
    offset: offset of the second sampling point in units of s (change only for counter-checks in the tests)."""
    um = np.asarray(um, dtype)
    s = dtype(max(size_um, 5.0))

    def height(q):
        return vnoise(q / s, dtype) * dtype(0.65) + vnoise(q / (dtype(0.37) * s), dtype) * dtype(0.35)

    h0 = height(um)
    h1 = height(um + np.array(offset, dtype) * s)
    return dtype(1.0) + dtype(amount) * dtype(0.12) * (h0 - h1)


def aging_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear); ctx: px (N, 2) pixel centers in the whole output image. u: amount (0 … 1), size_um
    (structure size in µm), um_per_px (µm per pixel, like f.geo.z). Strength 0: c unchanged (like mod_paper_texture[0].x
    = 0)."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0:
        return c
    um = np.asarray(ctx["px"], np.float32) * np.float32(u["um_per_px"])
    return (c * factor(um, amount, float(u["size_um"]))[:, None]).astype(c.dtype)


def factor_stats(out: np.ndarray, base: np.ndarray, h: int, w: int, lags=STAT_LAGS) -> dict:
    """Statistics of the factor f = Σ output / Σ output(base) per pixel (sum of the three channels; the paper texture acts
    on all equally) over all pixels with Σ output(base) > 0.003, like check_parity_stats in
    engine/tests/test_film_pass.cpp. Result: mean, sd and ac (autocorrelation of f − mean per offset from lags over
    all pairs of valid pixels, divided by the variance)."""
    o = np.asarray(out, np.float64).reshape(h, w, 3).sum(axis=2)
    b = np.asarray(base, np.float64).reshape(h, w, 3).sum(axis=2)
    ok = b > 3e-3
    f = o / np.where(ok, b, 1.0)
    mean, sd = f[ok].mean(), f[ok].std()
    d = np.where(ok, f - mean, 0.0)
    ac = []
    for dx, dy in lags:
        ys0, ys1 = slice(max(0, -dy), h - max(0, dy)), slice(max(0, dy), h - max(0, -dy))
        xs0, xs1 = slice(max(0, -dx), w - max(0, dx)), slice(max(0, dx), w - max(0, -dx))
        pair = ok[ys0, xs0] & ok[ys1, xs1]
        ac.append(float((d[ys0, xs0] * d[ys1, xs1])[pair].mean() / (sd * sd)))
    return {"mean": float(mean), "sd": float(sd), "ac": ac}


def stats_mismatch(eng: dict, lab: dict, tol_sd: float, tol_ac: float, tol_mean: float = 0.1) -> list[str]:
    """Deviations between two factor_stats (empty = equal), like check_parity_stats: mean per side at most
    tol_mean standard deviations from 1 (plausibility: the relief raises and lowers equally), standard deviation
    relative at most tol_sd from the engine, every autocorrelation at most tol_ac in absolute value."""
    bad = [f"Mean {name}" for name, st in (("Engine", eng), ("Lab", lab))
           if abs(st["mean"] - 1.0) > tol_mean * st["sd"]]
    if abs(lab["sd"] - eng["sd"]) > tol_sd * eng["sd"]:
        bad.append("Standard deviation")
    bad += [f"Autocorrelation {i}" for i, (a, b) in enumerate(zip(eng["ac"], lab["ac"])) if abs(a - b) > tol_ac]
    return bad
