"""Lab reference of Newton's rings (hook aging.color), same computation as modules/newton/stage.glsl and pack_newton
(modules/newton/engine.cpp), with the same integer LCG for the contact patches (exact parity)."""

from __future__ import annotations

import numpy as np

__all__ = ["aging_color", "patches", "ring_factor"]

LAMBDA_UM = np.array([0.610, 0.550, 0.465])
COHERENCE = 6.0  # ring order at which the visibility falls to 1/e
MASK = 0xFFFFFFFF


def _round(x: float) -> float:
    return float(np.floor(x + 0.5))  # like std::round / std::lround for x ≥ 0


def patches(seed: float, size_mm: float) -> np.ndarray:
    """Four contact patches (4, 4): x, y as a fraction of the half frame, radius r_p (µm), 1 / (2R) (1/µm), from the LCG
    st = st · 1664525 + 1013904223 (mod 2³²), start 12345 + 7919 · seed, like pack_newton."""
    st = (12345 + 7919 * int(_round(float(np.clip(seed, 0.0, 99.0))))) & MASK
    size_um = 1000.0 * float(np.clip(size_mm, 1.0, 20.0))
    out = np.zeros((4, 4))

    def nxt():
        nonlocal st
        st = (st * 1664525 + 1013904223) & MASK
        return float(st >> 8) / 16777216.0

    for i in range(4):
        x = 0.75 * (2.0 * nxt() - 1.0)
        y = 0.75 * (2.0 * nxt() - 1.0)
        r = size_um * (0.6 + 0.4 * nxt())
        out[i] = (x, y, r, 12.0 * 0.550 / (2.0 * r * r))
    return out


def _smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def ring_factor(q: np.ndarray, half: np.ndarray, amount: float, count: int, pts: np.ndarray) -> np.ndarray:
    """Factor (N, 3) per channel at q (N, 2) in µm from the frame center: 1 + V · cos(4π t / λ) per patch, t = r² / (2R),
    V fading with the ring order and toward the edge of the patch."""
    g = np.ones((len(q), 3))
    for x, y, rp, k in pts[:count]:
        r = np.sqrt(((q - np.array([x, y]) * half) ** 2).sum(axis=1))
        t = r * r * k
        v = amount * np.exp(-2.0 * t / (0.550 * COHERENCE)) * (1.0 - _smoothstep(0.5 * rp, rp, r))
        f = 1.0 + v[:, None] * np.cos(4.0 * np.pi * t[:, None] / LAMBDA_UM)
        g = np.where((r < rp)[:, None], g * f, g)
    return g


def aging_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear); ctx: px (N, 2) pixel centers in the output image. u: amount (V, 0 … 1), count (1 … 4),
    size_mm (1 … 20), seed (0 … 99), um_per_px, frame_w, frame_h (crop), width, height. Off (amount 0): c unchanged."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_newton[0].x = 0
        return c
    count = int(_round(float(np.clip(u["count"], 1.0, 4.0))))
    w, h = float(u["width"]), float(u["height"])
    fr = np.array([np.clip(u.get("frame_w", 1.0), 1e-3, 1.0), np.clip(u.get("frame_h", 1.0), 1e-3, 1.0)])
    # the lab renders unrotated: scene and output have the same orientation (no swap as in the viewfinder)
    size = np.array([w, h])
    um = float(u["um_per_px"])
    q = (np.asarray(ctx["px"], np.float64) - 0.5 * size) * um
    g = ring_factor(q, 0.5 * size * fr * um, amount, count, patches(u["seed"], u["size_mm"]))
    return (np.asarray(c, np.float64) * g).astype(np.result_type(c, np.float32), copy=False)
