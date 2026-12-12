"""Lab reference of the paper texture (hook aging.color), same computation as pack_paper_texture
(modules/paper_texture/engine.cpp) and modules/paper_texture/stage.glsl, with hash12/vnoise in float32
(nlglab.masks). The GPU rounds the sine hash differently; parity is therefore statistical (factor_stats: mean,
standard deviation and autocorrelation of the factor c'/c). Until Plan 2b only the engine computed this (aged in the core)."""

from __future__ import annotations

import numpy as np

from nlglab.masks import vnoise

__all__ = ["STAT_LAGS", "aging_color", "factor", "factor_stats", "fibres", "height", "parity_info", "stats_mismatch",
           "weave"]

# Offsets (dx, dy) in pixels for the autocorrelation of the factor (parity, factor_stats): 1 px horizontal and vertical
# measures the size of the structure, the diagonals (3, 3) and (3, −3) the direction of the relief (light from the top
# left or mirrored). The engine reads them from parity.json ("lags").
STAT_LAGS = ((1, 0), (0, 1), (3, 3), (3, -3))


KINDS = 3  # 0 photo paper, 1 watercolour paper, 2 Japanese paper, 3 canvas
# Fibre directions (cos, sin of 0.3, 2.3944 and 4.4888 rad, 120° apart) and the mean fibre cover (measured on 2 · 10⁵
# random points, see test_fibre_mean), like PAPER_TEXTURE_DIRS and PAPER_TEXTURE_FIBRE_MEAN in stage.glsl
DIRS = np.array([[0.95534, 0.29552], [-0.73369, 0.67948], [-0.22165, -0.97513]], np.float32)
FIBRE_MEAN = 0.183


def _smoothstep(e0, e1, x, dtype=np.float32):
    t = np.clip((x - dtype(e0)) / dtype(e1 - e0), dtype(0.0), dtype(1.0))
    return t * t * (dtype(3.0) - dtype(2.0) * t)


def fibres(um: np.ndarray, s: float, dtype=np.float32) -> np.ndarray:
    """Fibre cover 0 … 1 at um (N, 2) in µm: three layers of value noise stretched along three directions (cells 6 s
    along and 0.5 s across, bent by a slow noise), thresholded with smoothstep(0.75, 0.92), summed and clipped to 1."""
    um = np.asarray(um, dtype)
    s = dtype(s)
    out = np.zeros(len(um), dtype)
    for i, d in enumerate(DIRS.astype(dtype)):
        o = dtype(i)
        bend = dtype(1.5) * vnoise(um / (dtype(6.0) * s) + dtype(31.0) * o, dtype)
        q = np.stack([(um @ d) / (dtype(6.0) * s), (d[0] * um[:, 1] - d[1] * um[:, 0]) / (dtype(0.5) * s) + bend], -1)
        out += _smoothstep(0.75, 0.92, vnoise(q + dtype(17.0) * o, dtype), dtype)
    return np.minimum(out, dtype(1.0))


def weave(um: np.ndarray, s: float, dtype=np.float32) -> np.ndarray:
    """Height 0 … 1.2 of a plain weave with thread spacing s at um (N, 2): in cells with even i + j the vertical thread
    lies on top (sin profile across, rising and falling along), otherwise the horizontal one; thickness varies slowly
    (0.8 + 0.4 · vnoise(um / 5 s))."""
    um = np.asarray(um, dtype)
    q = um / dtype(s)
    i = np.floor(q)
    t = q - i
    sx, sy = np.sin(dtype(3.14159265) * t[:, 0]), np.sin(dtype(3.14159265) * t[:, 1])
    warp = np.mod(i[:, 0] + i[:, 1], dtype(2.0)) < dtype(0.5)
    h = np.where(warp, sx * (dtype(0.4) + dtype(0.6) * sy), sy * (dtype(0.4) + dtype(0.6) * sx))
    return h * (dtype(0.8) + dtype(0.4) * vnoise(um / (dtype(5.0) * dtype(s)), dtype))


def height(um: np.ndarray, s: float, kind: int, dtype=np.float32) -> np.ndarray:
    """Height of the paper of kind 1 … 3 (watercolour, Japanese, canvas) at um (N, 2), like paper_texture_height."""
    if kind == 1:
        um = np.asarray(um, dtype)
        return vnoise(um / dtype(s), dtype) * dtype(0.7) + vnoise(um / (dtype(0.45) * dtype(s)), dtype) * dtype(0.3)
    if kind == 2:
        return fibres(um, s, dtype)
    return weave(um, s, dtype)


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
    (structure size in µm), kind (0 … 3 rounded: photo paper, watercolour, Japanese paper, canvas), um_per_px (µm per pixel, like f.geo.z). Strength 0: c unchanged (like mod_paper_texture[0].x
    = 0)."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0:
        return c
    um = np.asarray(ctx["px"], np.float32) * np.float32(u["um_per_px"])
    kind = int(np.floor(float(np.clip(u.get("kind", 0.0), 0.0, KINDS)) + 0.5))
    if kind > 0:
        f32 = np.float32
        a = f32(amount)
        s = f32(max(float(u["size_um"]), 5.0))
        h0 = height(um, s, kind)
        h1 = height(um + np.array([-0.3, -0.3], f32) * s, s, kind)
        if kind == 1:
            e = f32(1.0) + f32(0.4) * a * (f32(0.5) - h0)
            out = np.power(np.maximum(c, 0.0).astype(f32), e[:, None]) * (f32(1.0) + a * f32(0.18) * (h0 - h1))[:, None]
        elif kind == 2:
            out = c * ((f32(1.0) + a * f32(0.12) * (h0 - h1)) * (f32(1.0) + a * f32(0.15) * (h0 - f32(FIBRE_MEAN))))[:, None]
        else:
            out = c * (f32(1.0) + a * f32(0.3) * (h0 - h1))[:, None]
        return out.astype(c.dtype)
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
