"""Lab reference of the uneven development (hook negative.density), same computation as modules/uneven_dev/stage.glsl and
pack_uneven_dev (modules/uneven_dev/engine.cpp). The integer hash gives the same noise as on the GPU."""

from __future__ import annotations

import numpy as np

__all__ = ["negative_density", "factor", "frame_position", "noise"]

MOTTLE = 0.15
SURGE = 0.25
PITCH_UM = 4750.0  # perforation pitch of 135 film
MASK = 0xFFFFFFFF


def _hash(x: np.ndarray) -> np.ndarray:
    """lowbias32 on uint32 (wraps like uint in GLSL)."""
    x = np.asarray(x, np.uint32).copy()
    x ^= x >> np.uint32(16)
    x *= np.uint32(0x7FEB352D)
    x ^= x >> np.uint32(15)
    x *= np.uint32(0x846CA68B)
    x ^= x >> np.uint32(16)
    return x


def _rand(cx: np.ndarray, cy: np.ndarray, s: int) -> np.ndarray:
    """Random number in (0, 1) per grid point, like uneven_dev_rand (uint(int) keeps the bit pattern)."""
    hs = _hash(np.array([s], np.uint32))[0]
    ux = (np.asarray(cx, np.int64) & MASK).astype(np.uint32)
    uy = (np.asarray(cy, np.int64) & MASK).astype(np.uint32)
    h = _hash((ux * np.uint32(73856093)) ^ (uy * np.uint32(19349663)) ^ hs)
    return ((h >> np.uint32(8)).astype(np.float64) + 0.5) / 16777216.0


def noise(q: np.ndarray, s: int) -> np.ndarray:
    """Value noise 0 … 1 at q (..., 2) in grid units, like uneven_dev_noise."""
    q = np.asarray(q, np.float64)
    fl = np.floor(q)
    i = fl.astype(np.int64)
    t = q - fl
    t = t * t * (3.0 - 2.0 * t)
    x, y = i[..., 0], i[..., 1]
    a, b = _rand(x, y, s), _rand(x + 1, y, s)
    c, d = _rand(x, y + 1, s), _rand(x + 1, y + 1, s)
    tx, ty = t[..., 0], t[..., 1]
    return (a + (b - a) * tx) + ((c + (d - c) * tx) - (a + (b - a) * tx)) * ty


def frame_position(px: np.ndarray, size: tuple[float, float], um_per_px: float, frame: tuple[float, float],
                   scene: tuple[float, float]) -> tuple[np.ndarray, np.ndarray]:
    """Location q (..., 2) in µm from the frame center and half extents of the frame (2,) in µm. size = output size
    (w, h) in px, frame = crop (frame_w, frame_h), scene = size of the scene image (w, h); with a different orientation
    of scene and output (rotated viewfinder) the crop fractions swap axes."""
    fr = np.array(frame, np.float64)
    if (scene[0] >= scene[1]) != (size[0] >= size[1]):
        fr = fr[::-1]
    size = np.array(size, np.float64)
    q = (np.asarray(px, np.float64) - 0.5 * size) * um_per_px
    return q, 0.5 * size * fr * um_per_px


def factor(q: np.ndarray, half: np.ndarray, mottle: float, surge: float, scale_um: float) -> np.ndarray:
    """Density factor k (...) at q (..., 2) µm from the frame center: mottle (value noise plus octave 2.3, turned by
    37°) and surge marks from both long edges (tongues opposite the perforations)."""
    k = np.ones(q.shape[:-1])
    if mottle > 0.0:
        m = q / scale_um
        m2 = 2.3 * np.stack([0.8 * m[..., 0] - 0.6 * m[..., 1], 0.6 * m[..., 0] + 0.8 * m[..., 1]], axis=-1)
        n = (noise(m, 5) + 0.5 * noise(m2, 7)) / 1.5
        k = k + MOTTLE * mottle * (2.0 * n - 1.0)
    if surge > 0.0:
        wide = half[0] >= half[1]
        e = np.maximum(half[1] - np.abs(q[..., 1]) if wide else half[0] - np.abs(q[..., 0]), 0.0)
        c = 0.5 + 0.5 * np.cos(2.0 * np.pi * (q[..., 0] if wide else q[..., 1]) / PITCH_UM)
        k = k + SURGE * surge * np.exp(-e / (600.0 + 1400.0 * c * c))
    return k


def negative_density(dens: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """dens (h, w, 3) density after negative.develop; ctx: px (h, w, 2) pixel centers in the output image.
    u: mottle, surge (0 … 1), scale_mm (0.5 … 20 mm), um_per_px (like f.geo.z), frame_w, frame_h (crop), width, height
    (scene image). Off (mottle and surge 0): dens unchanged."""
    mottle = float(np.clip(u["mottle"], 0.0, 1.0))
    surge = float(np.clip(u["surge"], 0.0, 1.0))
    if not (mottle > 0.0 or surge > 0.0):  # off: like mod_uneven_dev[0].x = 0
        return dens
    h, w = dens.shape[:2]
    frame = (float(np.clip(u.get("frame_w", 1.0), 1e-3, 1.0)), float(np.clip(u.get("frame_h", 1.0), 1e-3, 1.0)))
    scene = (float(u.get("width", w)), float(u.get("height", h)))
    q, half = frame_position(ctx["px"], (w, h), float(u["um_per_px"]), frame, scene)
    k = factor(q, half, mottle, surge, 1000.0 * float(np.clip(u["scale_mm"], 0.5, 20.0)))
    out = np.asarray(dens, np.float64) * k[..., None]
    return out.astype(np.result_type(dens, np.float32), copy=False)
