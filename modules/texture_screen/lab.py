"""Lab reference of the texture screen (hook print.ev), same computation as modules/texture_screen/stage.glsl and
pack_texture_screen (modules/texture_screen/engine.cpp)."""

from __future__ import annotations

import numpy as np

__all__ = ["print_ev", "structure", "value_noise"]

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


def _s(v: np.ndarray) -> np.ndarray:
    """sin(π v) with the argument reduced by fract, like texture_screen_s."""
    h = 0.5 * v
    return np.sin(2.0 * np.pi * (h - np.floor(h)))


def _weave(g: np.ndarray, wx, wy) -> np.ndarray:
    sx, sy = _s(g[:, 0]), _s(g[:, 1])
    o = 0.5 + 0.5 * sx * sy
    return sx * sx * wx * (0.5 + 0.5 * o) + sy * sy * wy * (1.0 - 0.5 * o) - 0.75


def structure(k: int, q: np.ndarray, pitch: float) -> np.ndarray:
    """Density structure t (N,) of kind k (0 canvas, 1 linen, 2 etching) at q (N, 2) in µm on the film."""
    if k == 0:
        return _weave(q / pitch, 1.0, 1.0)
    if k == 1:
        g = q / (0.6 * pitch)
        nx = value_noise(np.stack([g[:, 0], g[:, 1] / 6.0], axis=-1), 91)
        ny = value_noise(np.stack([g[:, 0] / 6.0, g[:, 1]], axis=-1), 92)
        return _weave(g, 0.6 + 0.8 * nx, 0.6 + 0.8 * ny)
    g = q / pitch
    n = value_noise(g / 4.0, 93)
    a = _s((g[:, 0] + g[:, 1]) * 0.70710678 + 0.5 * n) ** 2
    b = _s((g[:, 0] - g[:, 1]) * 0.70710678 + 0.5 * n) ** 2
    return a * a + b * b - 0.75


def _smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def print_ev(ev: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """ev (N, 1) EV onto the print; ctx: px (N, 2) pixel centers, grey_reference. u: amount (0 = off), kind (0 … 2),
    pitch_mm, um_per_px (like f.geo.z). ev − amount · att · t, att = smoothstep(1.5, 3, P / µm per pixel)."""
    amount = float(np.float32(np.clip(u["amount"], 0.0, 1.0)))
    if not amount > 0.0 or ctx.get("grey_reference"):  # off, or gray reference without structure (MOD-05)
        return ev
    kind = float(np.float32(np.clip(u["kind"], 0.0, 2.0)))
    pitch = float(np.float32(1000.0) * np.float32(np.clip(u["pitch_mm"], 0.1, 1.0)))
    upp = float(u["um_per_px"])
    att = float(_smoothstep(1.5, 3.0, pitch / upp))
    if not att > 0.0:
        return ev
    q = np.asarray(ctx["px"], np.float64).reshape(-1, 2) * upp
    k0 = min(int(np.floor(kind)), 1)
    w = kind - k0
    t = (1.0 - w) * structure(k0, q, pitch)
    if w > 0.0:
        t = t + w * structure(k0 + 1, q, pitch)
    out = np.asarray(ev, np.float64) - (amount * att * t)[:, None]
    return out.astype(np.result_type(ev, np.float32), copy=False)
