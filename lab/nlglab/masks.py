"""Masks in mm on the virtual film (13, §2 V5): resolution-independent, rasterized per image size.

Coordinates: origin at the image center, x to the right, y upward (as when looking through the viewfinder).
"""

from __future__ import annotations

import numpy as np


def grid_mm(h: int, w: int, um_per_px: float) -> tuple[np.ndarray, np.ndarray]:
    """Pixel centers in mm, origin at the image center, y upward."""
    s = um_per_px / 1000.0
    x = (np.arange(w) + 0.5 - w / 2.0) * s
    y = (h / 2.0 - np.arange(h) - 0.5) * s
    return np.meshgrid(x, y)


def smoothstep(t: np.ndarray) -> np.ndarray:
    t = np.clip(t, 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def hash12(c: np.ndarray, dtype=np.float32) -> np.ndarray:
    """Per-cell randomness like hash12 in engine/shaders/film_common.glsl: fract(sin(c · (127.1, 311.7)) · 43758.5453).
    c (..., 2). Computes in dtype (default float32 like the shader); the GPU rounds sin differently, only the
    distributions are the same, not the individual values."""
    c = np.asarray(c, dtype)
    v = np.sin(c[..., 0] * dtype(127.1) + c[..., 1] * dtype(311.7)) * dtype(43758.5453)
    return v - np.floor(v)


def vnoise(q: np.ndarray, dtype=np.float32) -> np.ndarray:
    """Value noise like vnoise in film_common.glsl: hash12 at the four corners of the cell, blended smoothly
    (smoothstep). q (..., 2)."""
    q = np.asarray(q, dtype)
    i = np.floor(q)
    t = q - i
    t = t * t * (dtype(3.0) - dtype(2.0) * t)
    a, b = hash12(i, dtype), hash12(i + np.array([1, 0], dtype), dtype)
    c, d = hash12(i + np.array([0, 1], dtype), dtype), hash12(i + np.array([1, 1], dtype), dtype)
    tx, ty = t[..., 0], t[..., 1]
    return (a + (b - a) * tx) + ((c + (d - c) * tx) - (a + (b - a) * tx)) * ty


def gradient(h: int, w: int, um_per_px: float, *, angle_deg: float, offset_mm: float, width_mm: float,
             soft: bool, reverse: bool = False) -> np.ndarray:
    """Graduated filter: 1 on the dense side, 0 on the clear side. angle 0 = dense side at the top, rotation
    counterclockwise; offset shifts the transition along the normal (positive = toward the dense side).
    reverse: densest point at the transition, getting lighter again toward the dense side (sunset gradient)."""
    x, y = grid_mm(h, w, um_per_px)
    a = np.radians(angle_deg)
    u = -x * np.sin(a) + y * np.cos(a) - offset_mm  # distance to the transition, positive toward the dense side
    width = max(width_mm, 1e-3)
    t = u / width + 0.5
    m = smoothstep(t) if soft else np.clip(t, 0.0, 1.0)
    if reverse:
        m = m * np.exp(-np.maximum(u, 0.0) / (6.0 * width))
    return m


class Rng:
    """Small random generator (SplitMix64) so that the engine produces the same shapes (film/creative.cpp)."""

    MASK = (1 << 64) - 1

    def __init__(self, seed: int):
        self.state = int(seed) & self.MASK

    def next(self) -> int:
        self.state = (self.state + 0x9E3779B97F4A7C15) & self.MASK
        z = self.state
        z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & self.MASK
        z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & self.MASK
        return z ^ (z >> 31)

    def uniform(self, lo: float = 0.0, hi: float = 1.0) -> float:
        return lo + (hi - lo) * ((self.next() >> 11) * 2.0**-53)

    def integers(self, lo: int, hi: int) -> int:
        """Integer in [lo, hi)."""
        return lo + min(int(self.uniform() * (hi - lo)), hi - lo - 1)


def _bumps(rng: Rng, coord: np.ndarray, length: float, n: int, sigma: tuple[float, float]) -> np.ndarray:
    out = np.zeros_like(coord)
    for _ in range(n):
        c = rng.uniform(-0.5, 0.5) * length
        s = rng.uniform(*sigma)
        out += rng.uniform(0.4, 1.0) * np.exp(-0.5 * ((coord - c) / s) ** 2)
    return out / max(out.max(), 1e-9)


def light_leak(h: int, w: int, um_per_px: float, *, kind: str, edge: str, size_mm: float, seed: int) -> np.ndarray:
    """Shape of a light leak, values 0 … 1 (maximum = 1).
    back: soft tongues from a long edge (leaky back wall); leader: film start, wide gradient from
    a short side up to saturation; front: soft blotches in the image (bellows, mount)."""
    rng = Rng(int(seed))
    x, y = grid_mm(h, w, um_per_px)
    fw, fh = w * um_per_px / 1000.0, h * um_per_px / 1000.0
    if kind == "front":
        m = np.zeros_like(x)
        for _ in range(rng.integers(1, 3)):
            cx, cy = rng.uniform(-0.4, 0.4) * fw, rng.uniform(-0.4, 0.4) * fh
            r = size_mm * rng.uniform(0.7, 1.4)
            m += rng.uniform(0.5, 1.0) * np.exp(-0.5 * ((x - cx) ** 2 + (y - cy) ** 2) / r**2)
        return np.clip(m / max(m.max(), 1e-9), 0.0, 1.0)
    # distance d to the edge (mm, into the image) and position s along the edge
    if edge == "top":
        d, s, length = fh / 2 - y, x, fw
    elif edge == "bottom":
        d, s, length = y + fh / 2, x, fw
    elif edge == "left":
        d, s, length = x + fw / 2, y, fh
    else:
        d, s, length = fw / 2 - x, y, fh
    if kind == "leader":
        wobble = 1.0 + 0.25 * (_bumps(rng, s, length, 3, (0.15 * length, 0.4 * length)) - 0.5)
        return np.clip(np.exp(-d / (size_mm * 3.0 * wobble)), 0.0, 1.0)
    amp = _bumps(rng, s, length, int(rng.integers(1, 4)), (0.06 * length, 0.2 * length))
    depth = size_mm * (0.5 + amp)
    streak = 1.0 + 0.15 * np.sin(2 * np.pi * s / rng.uniform(1.5, 4.0) + rng.uniform(0, 6.28))  # felt-lip streak
    return np.clip(amp * np.exp(-d / depth) * streak, 0.0, 1.0)


def edge_falloff(h: int, w: int, um_per_px: float, *, width_mm: float, edges: str = "all") -> np.ndarray:
    """1 at the image edge, 0 inside; soft gradient over width_mm (burning in the edges)."""
    x, y = grid_mm(h, w, um_per_px)
    fw, fh = w * um_per_px / 1000.0, h * um_per_px / 1000.0
    dist = {"top": fh / 2 - y, "bottom": y + fh / 2, "left": x + fw / 2, "right": fw / 2 - x}
    pick = {"all": ("top", "bottom", "left", "right"), "top-bottom": ("top", "bottom"),
            "left-right": ("left", "right")}.get(edges, (edges,))
    d = np.min(np.stack([dist[k] for k in pick]), axis=0)
    return 1.0 - smoothstep(d / max(width_mm, 1e-3))


def stroke(h: int, w: int, um_per_px: float, *, points, radius_mm: float, edge_mm: float) -> np.ndarray:
    """Brush stroke along a polyline: 1 within the radius, soft falloff over edge_mm (penumbra
    of the dodging tool over the paper)."""
    x, y = grid_mm(h, w, um_per_px)
    pts = np.asarray(points, dtype=float).reshape(-1, 2)
    d = np.full(x.shape, np.inf)
    if len(pts) == 1:
        pts = np.vstack([pts, pts])
    for (x0, y0), (x1, y1) in zip(pts[:-1], pts[1:]):
        dx, dy = x1 - x0, y1 - y0
        L2 = dx * dx + dy * dy
        t = np.clip(((x - x0) * dx + (y - y0) * dy) / L2, 0.0, 1.0) if L2 > 0 else 0.0
        d = np.minimum(d, np.hypot(x - (x0 + t * dx), y - (y0 + t * dy)))
    return 1.0 - smoothstep((d - radius_mm) / max(edge_mm, 1e-3) + 0.5)
