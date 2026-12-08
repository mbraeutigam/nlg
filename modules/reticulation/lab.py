"""Lab reference of the reticulation (hook negative.density), same computation as modules/reticulation/stage.glsl and
pack_reticulation (modules/reticulation/engine.cpp). The integer hash gives the same cells as on the GPU."""

from __future__ import annotations

import numpy as np

__all__ = ["negative_density", "network", "hash_u32", "rand_cell"]

GAIN = 0.5
LINE = 0.06  # half width of the line as a fraction of the cell
MASK = 0xFFFFFFFF


def hash_u32(x: np.ndarray) -> np.ndarray:
    """lowbias32 on uint32 (wraps like uint in GLSL)."""
    x = np.asarray(x, np.uint32).copy()
    x ^= x >> np.uint32(16)
    x *= np.uint32(0x7FEB352D)
    x ^= x >> np.uint32(15)
    x *= np.uint32(0x846CA68B)
    x ^= x >> np.uint32(16)
    return x


def _u32(c: np.ndarray) -> np.ndarray:
    """int cell index → uint32 with the bit pattern of uint(int) in GLSL."""
    return (np.asarray(c, np.int64) & MASK).astype(np.uint32)


def rand_cell(cx: np.ndarray, cy: np.ndarray, s: int) -> np.ndarray:
    """Random number in (0, 1) per cell (cx, cy) and stream s, like reticulation_rand."""
    hs = hash_u32(np.array([s], np.uint32))[0]
    h = hash_u32((_u32(cx) * np.uint32(73856093)) ^ (_u32(cy) * np.uint32(19349663)) ^ hs)
    return ((h >> np.uint32(8)).astype(np.float64) + 0.5) / 16777216.0


def _smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def network(um: np.ndarray, cell: float, s: int, um_per_px: float) -> np.ndarray:
    """Line weight 0 … 1 of the network with cell size cell (µm) at the locations um (..., 2) in µm, like
    reticulation_net: border distance (F2 − F1) / 2, half width 0.06 · cell, at least 0.7 px."""
    q = np.asarray(um, np.float64) / cell
    ci = np.floor(q).astype(np.int64)
    f1 = np.full(q.shape[:-1], 1e9)
    f2 = np.full(q.shape[:-1], 1e9)
    for j in (-1, 0, 1):
        for i in (-1, 0, 1):
            cx, cy = ci[..., 0] + i, ci[..., 1] + j
            pt = np.stack([cx + rand_cell(cx, cy, s), cy + rand_cell(cx, cy, s + 1)], axis=-1)
            d = np.sqrt(((q - pt) ** 2).sum(axis=-1))
            closer = d < f1
            f2 = np.where(closer, f1, np.minimum(f2, d))
            f1 = np.where(closer, d, f1)
    e = 0.5 * (f2 - f1) * cell
    w0 = LINE * cell
    w = max(w0, 0.7 * um_per_px)
    return w0 / w * (1.0 - _smoothstep(0.0, w, e))


def negative_density(dens: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """dens (h, w, 3) density after negative.develop; ctx: px (h, w, 2) pixel centers in the output image.
    u: amount (0 … 1), cell_um (30 … 400 µm), um_per_px (like f.geo.z). Off (amount 0): dens unchanged."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_reticulation[0].x = 0
        return dens
    cell = float(np.clip(u["cell_um"], 30.0, 400.0))
    um_px = float(u["um_per_px"])
    um = np.asarray(ctx["px"], np.float64) * um_px
    b = network(um, cell, 1, um_px) + 0.5 * network(um, 0.43 * cell, 3, um_px)
    out = np.asarray(dens, np.float64) * (1.0 + GAIN * amount * b)[..., None]
    return out.astype(np.result_type(dens, np.float32), copy=False)
