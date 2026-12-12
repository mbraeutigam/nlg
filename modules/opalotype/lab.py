"""Lab reference of the opalotype (hooks scene.light and print.color), same computation as modules/opalotype/stage.glsl
and pack_opalotype (modules/opalotype/engine.cpp). scene.light averages the scene luminance on two rings around the
point and hands the ratio to print.color through modkit.frame_prepass (docs/46 §7.7)."""

from __future__ import annotations

import numpy as np

from nlglab import modkit
from nlglab.scene_sample import aspect, scene_at

__all__ = ["scene_light", "print_color", "GLASS", "TONE"]

GLASS = np.array([0.90, 0.88, 0.80])  # creamy opal glass (own choice, README)
TONE = np.array([0.96, 1.0, 1.08])  # warm-black image tone: r^TONE
LUMA = np.array([0.2126, 0.7152, 0.0722])
KEY = "opalotype"


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) unchanged. Stores ρ = Ȳ / Y(p) (N,) for print_color: Ȳ = mean of the scene luminance at p and on
    two rings of 6 points (radius R / 2, and R turned by 30°), R = spread_mm on the film. u: amount, spread_mm, width,
    height, scene (unshifted scene for sampling)."""
    if not float(np.clip(u["amount"], 0.0, 1.0)) > 0.0:
        return xyz
    um = float(np.float32(1000.0) * np.float32(np.clip(u["spread_mm"], 0.1, 1.5)))
    r = um / (36000.0 * aspect(u))
    pos = np.asarray(ctx["p"], np.float64)
    scene = u["scene"]

    def make():
        y0 = np.maximum(scene_at(scene, pos)[..., 1], 0.0)
        total = y0.copy()
        for k in range(6):
            a = 1.04719755 * k
            b = a + 0.52359878
            total += np.maximum(scene_at(scene, pos + 0.5 * r * np.array([np.cos(a), np.sin(a)]))[..., 1], 0.0)
            total += np.maximum(scene_at(scene, pos + r * np.array([np.cos(b), np.sin(b)]))[..., 1], 0.0)
        return np.clip(total / 13.0 / np.maximum(y0, 1e-6), 0.0, 64.0).reshape(-1)

    modkit.frame_prepass(u, KEY, make)
    return xyz


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (unused). u: amount (0 = off), soft (0 … 1); the ratio of scene_light
    (none: 1, no sideways spread visible).

    t = sqrt(Y), t̄ = sqrt(Y · ρ) (both 0.1 … 1), r = t · ((1 − soft) · t + soft · t̄), print = GLASS · r^TONE, mixed
    with amount.
    """
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_opalotype[0].x = 0
        return c
    s = float(np.float32(np.clip(u["soft"], 0.0, 1.0)))
    x = np.asarray(c, np.float64)
    ratio = modkit.frame_prepass(u, KEY, lambda: np.ones(len(x)))
    y = np.maximum(x @ LUMA, 0.0)
    t = np.sqrt(np.clip(y, 0.01, 1.0))
    tb = np.sqrt(np.clip(y * ratio, 0.01, 1.0))
    r = t * ((1.0 - s) * t + s * tb)
    pr = GLASS * np.power(r[:, None], TONE)
    out = x + (pr - x) * amount
    return out.astype(np.result_type(c, np.float32), copy=False)
