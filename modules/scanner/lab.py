"""Lab reference of the film scanner (hook aging.color), same computation as modules/scanner/stage.glsl and pack_scanner
(modules/scanner/engine.cpp). The integer hash gives the same streaks and the same noise as on the GPU."""

from __future__ import annotations

import numpy as np

__all__ = ["aging_color", "gauss", "long_side_is_x", "read_noise", "streak_gain"]

STREAK = 0.04  # streak amplitude at streaks = amount = 1
SHADOW = 0.005  # read noise in transmittance at shadow_noise = amount = 1
BAND_UM = 300.0  # grid of the bands across the scan direction (on the film)
TWO_PI = 6.2831853  # as in the shader
MASK = 0xFFFFFFFF
GOLDEN = 0x9E3779B9


def _hash(x: np.ndarray) -> np.ndarray:
    """lowbias32 on uint32 (wraps like uint in GLSL)."""
    x = np.asarray(x, np.uint32).copy()
    x ^= x >> np.uint32(16)
    x *= np.uint32(0x7FEB352D)
    x ^= x >> np.uint32(15)
    x *= np.uint32(0x846CA68B)
    x ^= x >> np.uint32(16)
    return x


def _unit(h: np.ndarray) -> np.ndarray:
    return ((h >> np.uint32(8)).astype(np.float64) + 0.5) / 16777216.0


def _uint(i) -> np.ndarray:
    return (np.asarray(i, np.int64) & MASK).astype(np.uint32)


def _rand(i: np.ndarray, s: int) -> np.ndarray:
    """Random number in (0, 1) of the sensor cell i, like scanner_rand."""
    hs = _hash(np.array([s], np.uint32))[0]
    return _unit(_hash((_uint(i) * np.uint32(73856093)) ^ hs))


def _noise(a: np.ndarray, s: int) -> np.ndarray:
    """1D value noise 0 … 1 at a in grid units, like scanner_noise."""
    a = np.asarray(a, np.float64)
    fl = np.floor(a)
    i = fl.astype(np.int64)
    t = a - fl
    t = t * t * (3.0 - 2.0 * t)
    r0, r1 = _rand(i, s), _rand(i + 1, s)
    return r0 + (r1 - r0) * t


def _next(st: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    st = _hash(st + np.uint32(GOLDEN))
    return st, _unit(st)


def long_side_is_x(size: tuple[float, float], frame: tuple[float, float], scene: tuple[float, float]) -> bool:
    """True if the long side of the frame (crop of the output) is horizontal. With a different orientation of scene and
    output (rotated viewfinder) the crop fractions swap axes."""
    fr = np.array(frame, np.float64)
    if (scene[0] >= scene[1]) != (size[0] >= size[1]):
        fr = fr[::-1]
    return bool(size[0] * fr[0] >= size[1] * fr[1])


def streak_gain(px: np.ndarray, size: tuple[float, float], um_per_px: float, wide: bool, amp: float) -> np.ndarray:
    """Gain (N,) 1 + amp · (½ · cell + ½ · band), constant along the long side: cell = random gain of the sensor cell
    (pixel index across), band = 1D value noise on 300 µm across, both −1 … 1."""
    across = np.asarray(px, np.float64)[:, 1 if wide else 0]
    a = (across - 0.5 * size[1 if wide else 0]) * um_per_px / BAND_UM
    cell = 2.0 * _rand(np.floor(across).astype(np.int64), 11) - 1.0
    band = 2.0 * _noise(a, 13) - 1.0
    return 1.0 + amp * (0.5 * cell + 0.5 * band)


def gauss(px: np.ndarray) -> np.ndarray:
    """Standard normal numbers (N, 3) per pixel (Box–Muller from four hashed uniforms), like in scanner_aging_color."""
    ip = np.floor(np.asarray(px, np.float64)).astype(np.int64)
    hs = _hash(np.array([17], np.uint32))[0]
    st = _hash((_uint(ip[:, 0]) * np.uint32(73856093)) ^ (_uint(ip[:, 1]) * np.uint32(19349663)) ^ hs)
    st, u1 = _next(st)
    st, u2 = _next(st)
    st, u3 = _next(st)
    st, u4 = _next(st)
    r1, r2 = np.sqrt(-2.0 * np.log(u1)), np.sqrt(-2.0 * np.log(u3))
    return np.stack([r1 * np.cos(TWO_PI * u2), r1 * np.sin(TWO_PI * u2), r2 * np.cos(TWO_PI * u4)], axis=1)


def read_noise(o: np.ndarray, z: np.ndarray, s: float) -> np.ndarray:
    """o (N, 3) with read noise s (transmittance) as a log-normal factor exp(σ z − σ²/2), σ = s / max(o, s)."""
    sig = s / np.maximum(o, s)
    return o * np.exp(sig * z - 0.5 * sig * sig)


def aging_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (N, 2) pixel centers in the output image. u: amount, streaks,
    shadow_noise (0 … 1), um_per_px, frame_w, frame_h (crop), width, height. Off (amount 0): c unchanged."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_scanner[0].x = 0
        return c
    amp = STREAK * float(np.clip(u["streaks"], 0.0, 1.0)) * amount
    s = SHADOW * float(np.clip(u["shadow_noise"], 0.0, 1.0)) * amount
    size = (float(u["width"]), float(u["height"]))
    frame = (float(np.clip(u.get("frame_w", 1.0), 1e-3, 1.0)), float(np.clip(u.get("frame_h", 1.0), 1e-3, 1.0)))
    px = ctx["px"]
    o = np.asarray(c, np.float64)
    if amp > 0.0:
        o = o * streak_gain(px, size, float(u["um_per_px"]), long_side_is_x(size, frame, size), amp)[:, None]
    if s > 0.0:
        o = read_noise(o, gauss(px), s)
    return o.astype(np.result_type(c, np.float32), copy=False)
