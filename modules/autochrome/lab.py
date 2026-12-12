"""Lab reference of the Autochrome plate (hook print.color), same computation as modules/autochrome/stage.glsl and
pack_autochrome (modules/autochrome/engine.cpp). The mosaic uses an integer hash in uint32 and float32 geometry like
the shader, so the grain layout matches the GPU exactly (exact parity)."""

from __future__ import annotations

import numpy as np

__all__ = ["print_color", "average", "grain_cells", "screen_cells", "FILTERS", "WHITE_GAIN", "CARBON_GAIN"]

# Broad, overlapping filter colors of the starch grains in linear sRGB (orange-red, green, blue-violet); analytic
# approximation, not measured
FILTERS = np.array([[0.85, 0.35, 0.10], [0.25, 0.75, 0.25], [0.30, 0.20, 0.85]])
WHITE_GAIN = 1.0 / FILTERS.mean(axis=0)  # per channel: the mosaic average of white stays white
CARBON_GAIN = 1.24  # 1 / mean grain coverage 0.807 (carbon black in the gaps, measured on this mosaic)
EDGE_LO, EDGE_HI = 0.04, 0.12  # gap: d2 − d1 in cell units
KINDS = 2  # 0 random grains, 1 line screen, 2 grid screen


def _hash(cx: np.ndarray, cy: np.ndarray, seed: int) -> np.ndarray:
    """uint32 hash of the cell (cx, cy) (int, may be negative) and seed, like autochrome_hash in the shader (finalizer of
    MurmurHash3, public domain)."""
    with np.errstate(over="ignore"):
        h = (cx.astype(np.int64).astype(np.uint32) * np.uint32(0x9E3779B1)
             + cy.astype(np.int64).astype(np.uint32) * np.uint32(0x85EBCA77) + np.uint32(seed) * np.uint32(0xC2B2AE3D))
        h ^= h >> np.uint32(16)
        h *= np.uint32(0x85EBCA6B)
        h ^= h >> np.uint32(13)
        h *= np.uint32(0xC2B2AE35)
        h ^= h >> np.uint32(16)
    return h


def _unit(h: np.ndarray) -> np.ndarray:
    return (h >> np.uint32(8)).astype(np.float32) * np.float32(1.0 / 16777216.0)


def _smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def grain_cells(um: np.ndarray, cell_um: float) -> tuple[np.ndarray, np.ndarray]:
    """Grain index k (N,) 0 … 2 and grain coverage (N,) 0 … 1 (0 = carbon black in the gap) at the places um (N, 2) in
    µm on the film. Jittered grid of cells cell_um, nearest grain center among the 3 × 3 neighbors."""
    q = np.asarray(um, np.float32) / np.float32(cell_um)
    ci = np.floor(q).astype(np.int64)
    n = len(q)
    d1 = np.full(n, np.float32(1e9))
    d2 = np.full(n, np.float32(1e9))
    k1 = np.zeros(n, np.int64)
    for j in (-1, 0, 1):
        for i in (-1, 0, 1):
            cx, cy = ci[:, 0] + i, ci[:, 1] + j
            pos = np.stack([cx.astype(np.float32) + _unit(_hash(cx, cy, 1)), cy.astype(np.float32) + _unit(_hash(cx, cy, 2))], axis=1)
            d = np.sqrt(((q - pos) ** 2).sum(axis=1, dtype=np.float32))
            k = (_hash(cx, cy, 3) % np.uint32(3)).astype(np.int64)
            closer = d < d1
            d2 = np.where(closer, d1, np.where(d < d2, d, d2))
            k1 = np.where(closer, k, k1)
            d1 = np.where(closer, d, d1)
    cov = _smoothstep(EDGE_LO, EDGE_HI, (d2 - d1).astype(np.float64))
    return k1, cov


def screen_cells(um: np.ndarray, cell_um: float, kind: int) -> np.ndarray:
    """Filter index (N,) 0 … 2 of a regular screen at the places um (N, 2) in µm, like autochrome_screen in the shader
    (float32): kind 1 lines of width cell_um at 45° (red, green, blue in turn), kind 2 rows of red lines (width w) and
    rows of green and blue squares (2w), period 3w. Each filter covers a third of the area."""
    q = np.asarray(um, np.float32) / np.float32(cell_um)
    if kind == 1:
        return np.floor((q[:, 0] + q[:, 1]) * np.float32(0.70710678)).astype(np.int64) % 3
    g = q + np.array([0.371, 0.618], np.float32)  # phase: no cell edge exactly on a pixel center
    row = np.floor(g[:, 1]).astype(np.int64)
    return np.where(row % 3 == 0, 0, 1 + np.floor(g[:, 0] * np.float32(0.5)).astype(np.int64) % 2)


def average(c: np.ndarray) -> np.ndarray:
    """Mosaic average (N, 3): WHITE_GAIN · (1/3) Σ_k F_k · dot(F_k, c) / dot(F_k, 1); white stays white."""
    out = np.zeros_like(c, dtype=np.float64)
    for f in FILTERS:
        out += f * ((c @ f) / f.sum())[:, None]
    return WHITE_GAIN * out / 3.0


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (N, 2) pixel centers in the whole output image. u: amount (0 … 1, 0 = off),
    grain_um (5 … 300, grain size on the film), kind (0 … 2 rounded: grains, line screen, grid screen), um_per_px (like
    f.geo.z), viewfinder (True: only the average)."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_autochrome[0].x = 0
        return c
    cell = float(np.clip(u["grain_um"], 5.0, 300.0))
    x = np.asarray(c, np.float64)
    ac = average(x)
    b = 0.0 if u.get("viewfinder") or ctx.get("grey_reference") else float(_smoothstep(1.5, 3.0, np.float32(cell) / np.float32(u["um_per_px"])))
    kind = int(np.floor(float(np.clip(u.get("kind", 0.0), 0.0, KINDS)) + 0.5))
    if b > 0.0 and kind > 0:
        f = FILTERS[screen_cells(np.asarray(ctx["px"], np.float32) * np.float32(u["um_per_px"]), cell, kind)]
        line = WHITE_GAIN * f * ((x * f).sum(axis=1) / f.sum(axis=1))[:, None]
        ac = ac + (line - ac) * b
    elif b > 0.0:
        k, cov = grain_cells(np.asarray(ctx["px"], np.float32) * np.float32(u["um_per_px"]), cell)
        f = FILTERS[k]
        grain = (CARBON_GAIN * cov)[:, None] * WHITE_GAIN * f * ((x * f).sum(axis=1) / f.sum(axis=1))[:, None]
        ac = ac + (grain - ac) * b
    out = x + (ac - x) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
