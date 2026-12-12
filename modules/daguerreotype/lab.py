"""Lab reference of the daguerreotype (hook print.color), same computation as modules/daguerreotype/stage.glsl and
pack_daguerreotype (modules/daguerreotype/engine.cpp). The blue sensitivity of the plate is shared with collodion
(nlglab.effects.plate)."""

from __future__ import annotations

import numpy as np

from nlglab.effects.plate import plate_weights

__all__ = ["print_color", "tarnish_factor", "value_noise", "MIRROR", "SILVER"]

MIRROR = np.array([0.010, 0.013, 0.022])  # bare polished silver reflecting a dark room: blue-black
SILVER = np.array([0.78, 0.80, 0.82])  # diffuse silver-mercury particles: cool neutral
LAMBDA_UM = np.array([0.610, 0.550, 0.465])
OPD_UM = 0.4
BAND = 0.12
FRONT_UM = 2500.0
VIS = 0.6
ABSORB = 0.25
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


def tarnish_factor(t: np.ndarray) -> np.ndarray:
    """Reflectance factor (N, 3) of a tarnish film of relative thickness t (N,): two-beam interference
    1 − 0.6 sin²(π OPD / λ), mean over λ · (0.95, 1, 1.05), OPD = 0.4 µm · t, times the absorption 1 − 0.25 t."""
    opd = OPD_UM * np.asarray(t, np.float64)[:, None]
    r = sum(1.0 - VIS * np.sin(np.pi * opd / (LAMBDA_UM * (1.0 + 0.05 * k))) ** 2 for k in (-1, 0, 1))
    return r / 3.0 * (1.0 - ABSORB * np.asarray(t, np.float64))[:, None]


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (N, 2) pixel centers. u: amount (0 = off), tarnish (0 … 1), um_per_px,
    width, height, frame_w, frame_h (crop, default 1)."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_daguerreotype[0].x = 0
        return c
    x = np.asarray(c, np.float64)
    s = np.clip(x @ plate_weights(0.0), 0.0, 1.0)
    o = MIRROR + (SILVER - MIRROR) * s[:, None]
    tarnish = float(np.clip(u.get("tarnish", 0.3), 0.0, 1.0))
    if tarnish > 0.0:
        px = np.asarray(ctx["px"], np.float64)
        geo = np.array([float(u["width"]), float(u["height"])])
        frame = np.array([float(np.clip(u.get("frame_w", 1.0), 1e-3, 1.0)),
                          float(np.clip(u.get("frame_h", 1.0), 1e-3, 1.0))])
        hf = 0.5 * geo * frame
        e = np.clip((hf - np.abs(px - 0.5 * geo)).min(axis=1) / max(hf.min(), 1.0), 0.0, 1.0)
        n = value_noise(px * float(u["um_per_px"]) / FRONT_UM, 101)
        o = o * tarnish_factor(tarnish * np.exp(-e / BAND) * (0.75 + 0.5 * n))
    out = x + (o - x) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
