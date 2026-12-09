"""Lab reference of the coma (hook scene.light), same computation as modules/coma/stage.glsl and pack_coma
(modules/coma/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab.scene_sample import aspect, scene_at

__all__ = ["scene_light", "dither", "taps"]

GOLDEN = 0.618034  # φ step between taps (fraction of a turn), as in the shader
TWO_PI = 6.2831853


def dither(px: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """Two dithers 0 … 1 from the integer pixel position, bit-identical to coma_dither (uint arithmetic mod 2^32)."""
    ip = np.floor(np.asarray(px, np.float64)).astype(np.uint64)
    x, y = ip[..., 0], ip[..., 1]
    a, b, mask = np.uint64(3242174889), np.uint64(2447445413), np.uint64(0xFFFFFFFF)
    j1 = ((x * a + y * b) & mask) >> np.uint64(8)
    j2 = ((x * b + y * a) & mask) >> np.uint64(8)
    return j1.astype(np.float64) / 16777216.0, j2.astype(np.float64) / 16777216.0


def taps(i: int, n: int, k: float, j1, j2):
    """Tap i of n: α, β of the map d → α d + β J d and the weight 1 / (α² + β²)."""
    s = (i + j1) / n
    phi = TWO_PI * np.mod(i * GOLDEN + j2, 1.0)
    a = 1.0 + k * (s * (2.0 + np.cos(phi)) - 1.0)
    b = k * s * np.sin(phi)
    return a, b, 1.0 / (a * a + b * b)


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light after the lens; ctx: p (h, w, 2) position in uv, px (h, w, 2) pixel center (dither).
    u: amount (0 … 1, 0 = off), length (comet length in the corner at amount 1, in half diagonals), width, height
    (aspect ratio like lens_aspect()), scene (unshifted scene), viewfinder (optional: 12 instead of 32 taps)."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_coma[0].x = 0
        return xyz
    k = amount * float(np.clip(u["length"], 0.01, 0.06)) / 3.0
    n = 12 if u.get("viewfinder") else 32
    asp = aspect(u)
    p = np.asarray(ctx["p"], np.float64)
    d = (p - 0.5) * asp
    jd = np.stack([-d[..., 1], d[..., 0]], axis=-1)
    j1, j2 = dither(ctx["px"])
    scene = u["scene"]
    acc = np.zeros(p.shape[:-1] + (3,))
    sw = np.zeros(p.shape[:-1])
    for i in range(n):
        a, b, w = taps(i, n, k, j1, j2)
        q = 0.5 + (w[..., None] * (a[..., None] * d - b[..., None] * jd)) / asp
        acc += w[..., None] * scene_at(scene, q)
        sw += w
    out = np.asarray(xyz, np.float64) + acc / sw[..., None] - scene_at(scene, p)
    return out.astype(np.result_type(xyz, np.float32), copy=False)
