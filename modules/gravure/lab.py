"""Lab reference of the gravure (hook print.color): photogravure, collotype and rotogravure, same computation as
modules/gravure/stage.glsl and pack_gravure (modules/gravure/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["print_color", "pack", "value_noise", "PAPER", "DMAX", "KINDS"]

KINDS = ("photogravure", "collotype", "rotogravure")  # kind 0 … 2
PAPER = np.array([0.88, 0.86, 0.80])  # soft printing paper without optical brightener
DMAX = np.array([1.9, 1.6, 1.7])  # at a grain of 20 µm
# Relative ink density per channel: cool and warm end per process
INK = np.array([[[1.02, 1.0, 0.98], [0.82, 1.0, 1.25]],
                [[1.0, 1.0, 1.0], [0.75, 1.0, 1.40]],
                [[1.25, 0.90, 1.15], [0.70, 1.0, 1.45]]])
MARGIN_UM = 1500.0
GRAIN = 0.6
COLLO_CELL = 0.6
COLLO_MEAN = 0.357  # mean of |2n − 1| of the value noise
COLLO_GAIN = 1.4
WALL = 0.12
TONE = 0.05
LINE = 0.3
LINE_UM = 60.0
LUM = np.array([0.2126, 0.7152, 0.0722])
MASK = 0xFFFFFFFF


def pack(u: dict) -> dict:
    """Values of pack_gravure: kind, Dmax, grain cell (µm), ink density s per channel (· log2 10), plate_mark, margin."""
    kind = int(np.floor(float(np.clip(u.get("kind", 0.0), 0.0, 2.0)) + 0.5))
    grain = float(np.clip(u.get("grain_um", 20.0), 10.0, 40.0))
    warmth = float(np.clip(u.get("warmth", 0.5), 0.0, 1.0))
    mark = float(np.clip(u.get("plate_mark", 0.5), 0.0, 1.0))
    ink = INK[kind, 0] + (INK[kind, 1] - INK[kind, 0]) * warmth
    return {"kind": kind, "dmax": DMAX[kind] * (1.0 - np.exp(-grain / 10.0)) / (1.0 - np.exp(-2.0)), "cell": grain,
            "s": ink / (ink @ LUM) * 3.32192809, "mark": mark, "margin": MARGIN_UM * mark}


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


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (N, 2) pixel centers. u: amount (0 = off), kind (0 … 2), grain_um,
    warmth, plate_mark, um_per_px (like f.geo.z), width, height, frame_w, frame_h (crop, default 1)."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_gravure[0].x = 0
        return c
    p = pack(u)
    x = np.asarray(c, np.float64)
    y = np.maximum(x @ LUM, 1e-4)
    dmax = p["dmax"]
    d = dmax * np.tanh(np.maximum(-np.log10(y), 0.0) / dmax)
    upp = float(u["um_per_px"])
    px = np.asarray(ctx["px"], np.float64)
    um = px * upp
    cell = p["cell"]
    if p["kind"] == 0:
        a = GRAIN * float(_smoothstep(0.75, 2.0, cell / upp))
        d = d * (1.0 + a * (1.0 - 2.0 * value_noise(um / cell, 91)))
    elif p["kind"] == 1:
        cc = COLLO_CELL * cell
        a = GRAIN * float(_smoothstep(0.75, 2.0, cc / upp))
        r = np.abs(2.0 * value_noise(um / cc, 93) - 1.0)
        d = d * (1.0 + COLLO_GAIN * a * (COLLO_MEAN - r))
    else:
        cpx = cell / upp
        a = GRAIN * float(_smoothstep(0.75, 2.0, cpx))
        q = np.stack([um[:, 0] + um[:, 1], um[:, 1] - um[:, 0]], axis=-1) * (0.70710678 / cell)
        g = np.abs(q - np.floor(q) - 0.5)
        aa = 0.5 / max(cpx, 1e-3)
        wall = _smoothstep(0.5 - WALL - aa, 0.5 - WALL + aa, g.max(axis=1))
        t = d / dmax
        d = d * (1.0 + (t * t - 1.0) * (a * wall))
    geo = np.array([float(u["width"]), float(u["height"])])
    frame = np.array([float(np.clip(u.get("frame_w", 1.0), 1e-3, 1.0)), float(np.clip(u.get("frame_h", 1.0), 1e-3, 1.0))])
    e = 0.5 * geo * frame - np.abs(px - 0.5 * geo)
    de = e.min(axis=1) * upp - p["margin"]
    inside = np.clip(de / upp + 0.5, 0.0, 1.0)
    lw = max(LINE_UM, upp)
    line = np.exp(-(de * de) / (lw * lw)) if p["mark"] > 0.0 else 0.0
    dt = inside * (d + TONE * p["mark"]) + LINE * p["mark"] * line
    o = PAPER * np.exp2(-dt[:, None] * p["s"])
    out = x + (o - x) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
