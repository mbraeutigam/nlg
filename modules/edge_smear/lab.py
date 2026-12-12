"""Lab reference of the vaseline edge (hook scene.light), same computation as modules/edge_smear/stage.glsl and
pack_edge_smear (modules/edge_smear/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab.scene_sample import SRGB_TO_XYZ, XYZ_TO_SRGB, aspect, keep_light, scene_at

__all__ = ["scene_light", "weight", "loss", "dither", "SOFT"]

SOFT = 0.35  # the grease builds up from the clear centre over this share of the half diagonal


def dither(px: np.ndarray) -> np.ndarray:
    """R2 dither 0 … 1 from the integer pixel position, bit-identical to r2_dither of the core (uint mod 2^32)."""
    ip = np.floor(np.asarray(px, np.float64)).astype(np.uint64)
    j = ((ip[..., 0] * np.uint64(3242174889) + ip[..., 1] * np.uint64(2447445413)) & np.uint64(0xFFFFFFFF)) >> np.uint64(8)
    return j.astype(np.float64) / 16777216.0


def _smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def weight(r: np.ndarray, clear: float) -> np.ndarray:
    """Grease weight at the distance r from the centre (1 = corner of the crop): smoothstep(clear, clear + SOFT, r)."""
    return _smoothstep(clear, clear + SOFT, r)


def loss(color: float, hue: float) -> np.ndarray:
    """Loss per channel of linear sRGB of the tinted edge glass: 0.8 · colour · (1 − hue colour), hue in degrees."""
    h = float(np.float32(hue)) / 360.0
    x = h + np.array([1.0, 2.0 / 3.0, 1.0 / 3.0])
    rgb = np.clip(np.abs((x - np.floor(x)) * 6.0 - 3.0) - 1.0, 0.0, 1.0)
    return 0.8 * color * (1.0 - rgb)


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light; ctx: p (h, w, 2) position in uv, px (h, w, 2) pixel centre (dither). u: amount (0 = off),
    clear, length_mm, angle (degrees), color, hue, frame_w, frame_h, width, height, scene (unshifted scene),
    viewfinder (8 instead of 16 taps)."""
    amount = float(np.float32(np.clip(u["amount"], 0.0, 1.0)))
    if not amount > 0.0:  # off: like mod_edge_smear[0].x = 0
        return xyz
    clear = float(np.float32(np.clip(u["clear"], 0.0, 0.75)))
    um = float(np.float32(1000.0) * np.float32(np.clip(u["length_mm"], 0.1, 3.0)))
    a = float(np.float32(np.clip(u["angle"], 0.0, 90.0)) * np.float32(np.pi / 180.0))
    frame = np.array([np.clip(u.get("frame_w", 1.0), 1e-3, 1.0), np.clip(u.get("frame_h", 1.0), 1e-3, 1.0)])
    lo = loss(float(np.clip(u["color"], 0.0, 1.0)), float(np.clip(u["hue"], 0.0, 360.0)))
    n = 8 if u.get("viewfinder") else 16
    asp = aspect(u)
    p = np.asarray(ctx["p"], np.float64)
    d = (p - 0.5) * asp
    c = 0.5 * asp * frame
    dd = np.sum(d * d, axis=-1)
    w = weight(np.sqrt(dd / np.dot(c, c)), clear)
    er = np.where(dd[..., None] > 1e-12, d / np.sqrt(np.maximum(dd, 1e-30))[..., None], np.array([1.0, 0.0]))
    e = np.cos(a) * er + np.sin(a) * np.stack([-er[..., 1], er[..., 0]], axis=-1)
    step = (um * w)[..., None] * e / (36000.0 * asp)
    j = dither(ctx["px"])
    scene = u["scene"]
    acc = np.zeros(p.shape[:-1] + (3,))
    for i in range(n):
        acc += scene_at(scene, p + ((-1.0 + 2.0 * (i + j) / n))[..., None] * step)
    s0 = scene_at(scene, p)
    g = s0 + (acc / n - s0) * (amount * w)[..., None]
    out = keep_light(xyz, g, s0)
    out = out - ((out @ XYZ_TO_SRGB.T) * (w[..., None] * lo)) @ SRGB_TO_XYZ.T
    res = np.where((w > 0.0)[..., None], out, np.asarray(xyz, np.float64))
    return res.astype(np.result_type(xyz, np.float32), copy=False)
