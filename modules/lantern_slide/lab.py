"""Lab reference of the glass lantern slide (hook aging.color), same computation as modules/lantern_slide/stage.glsl and
pack_lantern_slide (modules/lantern_slide/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["aging_color", "shares", "value_noise", "SHORT_MM", "PAPER_MASK", "TAPE"]

SHORT_MM = 82.55  # short side of the slide: 3 1/4 inch
PAPER_MASK = 0.012  # black paper under the cover glass
TAPE = 0.035  # black binding tape on the glass, lit from the front
FIBRE_MM = np.array([1.4, 0.12])  # length, width of the fibres
DIRS = ((0.87758256, 0.47942554, 142), (0.82533561, -0.56464247, 143))  # cos and sin of 0.5 and -0.6 rad, seed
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


def shares(px: np.ndarray, u: dict, mask_mm: float, corner: float, tape_mm: float):
    """Shares (N,) of the paper mask and of the binding tape and the brightness of the tape at the pixel centers px
    (N, 2). u: width, height, frame_w, frame_h (crop fractions along the axes of the output; the shader swaps them with
    frame_turned in the rotated viewfinder, the lab always renders in the orientation of the scene)."""
    size = np.array([float(u["width"]), float(u["height"])])
    fr = np.array([np.clip(u.get("frame_w", 1.0), 1e-3, 1.0), np.clip(u.get("frame_h", 1.0), 1e-3, 1.0)], np.float64)
    hp = 0.5 * size * fr
    s = 0.5 * SHORT_MM / hp.min()  # mm on the slide per pixel
    q = (np.asarray(px, np.float64).reshape(-1, 2) - 0.5 * size) * s
    aq, hf = np.abs(q), hp * s
    b = hf - mask_mm
    r = corner * b.min()
    d = aq - b + r
    o = np.hypot(*np.maximum(d, 0.0).T) + np.minimum(d.max(axis=1), 0.0) - r
    e = (hf - aq).min(axis=1) + 0.3 * (2.0 * value_noise(q / 15.0, 141) - 1.0)
    a = 0.7 * s
    g = 0.4 * min(1.0, FIBRE_MM[1] / s)
    n = 0.5 * sum(value_noise(np.stack([q @ (dx, dy), q @ (-dy, dx)], axis=-1) / FIBRE_MM, seed)
                  for dx, dy, seed in DIRS)
    fibre = 1.0 + g * (2.0 * n - 1.0)
    return _smoothstep(-a, a, o), 1.0 - _smoothstep(tape_mm - a, tape_mm + a, e), TAPE * fibre


def aging_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (N, 2) pixel centers in the output image. u: amount (0 = off), mask_mm,
    corner, tape_mm, width, height, frame_w, frame_h. Paper mask, then binding tape over it, mixed with amount."""
    amount = float(np.float32(np.clip(u["amount"], 0.0, 1.0)))
    if not amount > 0.0:  # off: like mod_lantern_slide[0].x = 0
        return c
    mask_mm = float(np.float32(np.clip(u["mask_mm"], 4.0, 20.0)))
    corner = float(np.float32(np.clip(u["corner"], 0.0, 1.0)))
    tape_mm = float(np.float32(np.clip(u["tape_mm"], 2.0, 10.0)))
    mask, tape, tone = shares(ctx["px"], u, mask_mm, corner, tape_mm)
    x = np.asarray(c, np.float64)
    o = x + (PAPER_MASK - x) * (amount * mask)[:, None]
    o = o + (tone[:, None] - o) * (amount * tape)[:, None]
    return o.astype(np.result_type(c, np.float32), copy=False)
