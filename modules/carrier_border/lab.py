"""Lab reference of the filed negative carrier (hook aging.color), same computation as modules/carrier_border/stage.glsl
and pack_carrier_border (modules/carrier_border/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["aging_color", "masks", "value_noise", "BLACK", "PAPER"]

BLACK = 0.0126  # clear film printed through: density 1.9 of a glossy print
PAPER = 0.88  # paper white under the easel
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


def masks(px: np.ndarray, u: dict, width_um: float, rough: float) -> tuple[np.ndarray, np.ndarray]:
    """Shares (N,) of white paper and of the black border at the pixel centers px (N, 2). u: width, height,
    um_per_px, frame_w, frame_h (crop; swapped when scene and output orientation differ, as in projector)."""
    w, h = float(u["width"]), float(u["height"])
    fr = np.array([np.clip(u.get("frame_w", 1.0), 1e-3, 1.0), np.clip(u.get("frame_h", 1.0), 1e-3, 1.0)], np.float64)
    upp = float(u["um_per_px"])
    size = np.array([w, h])
    q = (np.asarray(px, np.float64).reshape(-1, 2) - 0.5 * size) * upp
    hf = 0.5 * size * fr * upp
    e = np.minimum(hf[0] - np.abs(q[:, 0]), hf[1] - np.abs(q[:, 1]))
    ef = width_um * (0.35 + 0.3 * rough * (2.0 * value_noise(q / 2000.0, 101) - 1.0)) + \
        0.12 * width_um * rough * (2.0 * value_noise(q / 250.0, 102) - 1.0)
    a = 0.7 * upp
    paper = 1.0 - _smoothstep(ef - a, ef + a, e)
    black = (1.0 - paper) * (1.0 - _smoothstep(width_um - a, width_um + a, e))
    return paper, black


def aging_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (N, 2) pixel centers in the output image. u: amount (0 = off), width_mm,
    rough, um_per_px, width, height, frame_w, frame_h. Black border between the filed edge and the film gate, white
    paper outside, mixed with amount."""
    amount = float(np.float32(np.clip(u["amount"], 0.0, 1.0)))
    if not amount > 0.0:  # off: like mod_carrier_border[0].x = 0
        return c
    width_um = float(np.float32(1000.0) * np.float32(np.clip(u["width_mm"], 0.3, 3.0)))
    rough = float(np.float32(np.clip(u["rough"], 0.0, 1.0)))
    paper, black = masks(ctx["px"], u, width_um, rough)
    x = np.asarray(c, np.float64)
    o = x + (BLACK - x) * (amount * black)[:, None]
    o = o + (PAPER - o) * (amount * paper)[:, None]
    return o.astype(np.result_type(c, np.float32), copy=False)
