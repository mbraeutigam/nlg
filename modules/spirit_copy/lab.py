"""Lab reference of the spirit duplicator copy (hook aging.color), same computation as modules/spirit_copy/stage.glsl
and pack_spirit_copy (modules/spirit_copy/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["aging_color", "load", "sheet_position", "value_noise", "PAPER", "DYE"]

PAPER = np.array([0.86, 0.85, 0.80])  # duplicator paper, slightly warm (own choice, README)
DYE = np.array([0.20, 0.04, 0.45])  # full layer of the violet dye on that paper
TINT = 0.015  # dye that the spirit spreads over the whole sheet
LUMA = np.array([0.2126, 0.7152, 0.0722])
MASK = 0xFFFFFFFF


def _hash(x: np.ndarray) -> np.ndarray:
    """lowbias32 on uint32 (hash_u32 of the core)."""
    x = np.asarray(x, np.uint32).copy()
    x ^= x >> np.uint32(16)
    x *= np.uint32(0x7FEB352D)
    x ^= x >> np.uint32(15)
    x *= np.uint32(0x846CA68B)
    x ^= x >> np.uint32(16)
    return x


def _rand_cell(cx: np.ndarray, cy: np.ndarray, s: int) -> np.ndarray:
    hs = _hash(np.array([s], np.uint32))[0]
    ux = (np.asarray(cx, np.int64) & MASK).astype(np.uint32)
    uy = (np.asarray(cy, np.int64) & MASK).astype(np.uint32)
    h = _hash((ux * np.uint32(73856093)) ^ (uy * np.uint32(19349663)) ^ hs)
    return ((h >> np.uint32(8)).astype(np.float64) + 0.5) / 16777216.0


def value_noise(q: np.ndarray, s: int) -> np.ndarray:
    """value_noise of the core: 0 … 1, smooth interpolation between the grid points of rand_cell."""
    q = np.asarray(q, np.float64)
    fl = np.floor(q)
    i = fl.astype(np.int64)
    t = q - fl
    t = t * t * (3.0 - 2.0 * t)
    a, b = _rand_cell(i[:, 0], i[:, 1], s), _rand_cell(i[:, 0] + 1, i[:, 1], s)
    c, d = _rand_cell(i[:, 0], i[:, 1] + 1, s), _rand_cell(i[:, 0] + 1, i[:, 1] + 1, s)
    ab = a + (b - a) * t[:, 0]
    cd = c + (d - c) * t[:, 0]
    return ab + (cd - ab) * t[:, 1]


def _smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def sheet_position(px: np.ndarray, u: dict) -> np.ndarray:
    """Position along the sheet (N,) at the pixel centers px (N, 2): 0 at the top of the upright photo, 1 at its bottom.
    u: width, height, orientation (EXIF code of the photo: 1, 3, 6, 8, others as 1; default 1). The film pass runs
    on the unrotated image, like up_axis of the module haze."""
    o = int(round(u.get("orientation", 1)))
    v = px[:, 0] / float(u["width"]) if o in (6, 8) else px[:, 1] / float(u["height"])
    return np.clip(1.0 - v if o in (3, 8) else v, 0.0, 1.0)


def load(px: np.ndarray, u: dict, run: float, fade: float) -> np.ndarray:
    """Dye load L (N,) of the copy at the pixel centers px (N, 2): run, fade along the sheet (sheet_position) and the
    uneven moistening. u: um_per_px, width, height, orientation."""
    px = np.asarray(px, np.float64).reshape(-1, 2)
    v = sheet_position(px, u)
    n = value_noise(px * float(u["um_per_px"]) / 1500.0, 91)
    return (1.0 - 0.75 * run) * (1.0 - 0.6 * fade * v) * (1.0 + 0.25 * (1.0 + run) * (2.0 * n - 1.0))


def aging_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (N, 2) pixel centers in the output image. u: amount (0 = off), run
    (0 … 1), fade (0 … 1), um_per_px, width, height, orientation (EXIF code of the photo, default 1). Copy = PAPER ·
    (DYE / PAPER)^(L · (m + TINT)), m = smoothstep(0.3, 1.2, density of the print), mixed with amount."""
    amount = float(np.float32(np.clip(u["amount"], 0.0, 1.0)))
    if not amount > 0.0:  # off: like mod_spirit_copy[0].x = 0
        return c
    run = float(np.float32(np.clip(u["run"], 0.0, 1.0)))
    fade = float(np.float32(np.clip(u["fade"], 0.0, 1.0)))
    x = np.asarray(c, np.float64)
    d = np.maximum(-np.log10(np.maximum(x @ LUMA, 1e-4)), 0.0)
    m = _smoothstep(0.3, 1.2, d) + TINT
    e = (load(ctx["px"], u, run, fade) * m)[:, None]
    pr = PAPER * np.power(DYE / PAPER, e)
    out = x + (pr - x) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
