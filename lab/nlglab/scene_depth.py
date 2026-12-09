"""Depth map of the scene for the modules (read name scene.depth): mirror image of scene_depth in
engine/shaders/film_common.glsl and FilmPass::set_scene_depth.

The depth is relative inverse depth like the depth sidecar (core/media DepthMap.kt): 1 = near, 0 = far. It lies over
the whole film-pass image in its orientation (sensor, unrotated) and is sampled at the position p (uv). The engine stores
it as a float16 texture and samples it with the linear sampler of the film shader (clamp to edge). Without a depth map
the value is negative (placeholder −1 in the engine)."""

from __future__ import annotations

from typing import Any

import numpy as np

__all__ = ["NO_DEPTH", "PARITY_DEPTH_SHAPE", "parity_depth", "as_depth", "sample"]

NO_DEPTH = -1.0  # value of the placeholder texture: no depth map
PARITY_DEPTH_SHAPE = (24, 32)  # rows, columns of the synthetic depth map of the parity cases


def parity_depth(bottom: float) -> np.ndarray:
    """Synthetic depth map of the parity cases (frame entry depth): rises from 0 (far) at the top edge to bottom at the
    bottom edge, constant along each row; same as in engine/tests/test_film_pass.cpp."""
    rows, cols = PARITY_DEPTH_SHAPE
    z = (np.arange(rows, dtype=np.float64) + 0.5) / rows * float(bottom)
    return np.repeat(z[:, None], cols, axis=1).astype(np.float32)


def as_depth(value: Any) -> np.ndarray | None:
    """Frame entry depth → depth map (rows, columns), quantized to float16 like the texture in the engine. None = no
    depth map; a number = parity_depth(number)."""
    if value is None:
        return None
    if np.isscalar(value):
        value = parity_depth(float(value))
    d = np.asarray(value, np.float32)
    if d.ndim != 2 or d.size == 0:
        raise ValueError(f"depth map must be 2D, got shape {d.shape}")
    return d.astype(np.float16).astype(np.float32)


def sample(depth: np.ndarray | None, p: np.ndarray) -> np.ndarray:
    """Depth at the positions p (..., 2) in uv: bilinear like the linear sampler (texel centers at (i + 0.5) / n,
    clamp to edge). Without a depth map NO_DEPTH everywhere."""
    p = np.asarray(p, np.float64)
    if depth is None:
        return np.full(p.shape[:-1], NO_DEPTH, np.float64)
    h, w = depth.shape
    x = np.clip(p[..., 0] * w - 0.5, 0.0, w - 1.0)
    y = np.clip(p[..., 1] * h - 0.5, 0.0, h - 1.0)
    x0 = np.floor(x).astype(int)
    y0 = np.floor(y).astype(int)
    x1 = np.minimum(x0 + 1, w - 1)
    y1 = np.minimum(y0 + 1, h - 1)
    fx = x - x0
    fy = y - y0
    d = depth.astype(np.float64)
    top = d[y0, x0] * (1.0 - fx) + d[y0, x1] * fx
    bot = d[y1, x0] * (1.0 - fx) + d[y1, x1] * fx
    return top * (1.0 - fy) + bot * fy
