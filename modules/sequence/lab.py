"""Lab reference of the frame sequence (hooks scene.light, exposure.light and print.color, fold of the burst), same
computation as modules/sequence/stage.glsl, prepass/sequence_fold.frag and pack_sequence (modules/sequence/engine.cpp).

The frames of the burst are the input render(exposures=…). The renderer calls fold_burst before the film chain and goes on with
the folded scene; the frames are then used up.
"""

from __future__ import annotations

import numpy as np

from nlglab import modkit
from nlglab.effects.plate import auto_exposure
from nlglab.scene_sample import XYZ_TO_SRGB, keep_light, scene_at

__all__ = ["fold_burst", "scene_light", "exposure_light", "print_color", "plate", "parity_info", "band", "cells", "axes"]

KINDS = 4  # 0 focal-plane shutter, 1 slit camera, 2 chronophotography, 3 multi-lens camera, 4 photo booth
GAP = 0.012  # unexposed gap between two cells, share of the short side of the crop
CELL_ASPECT = 1.25  # photo booth: a cell is at most 5:4; the output has the format of the strip (STRIP_ASPECT)
STRIP_ASPECT = 4 / CELL_ASPECT + 3 * GAP  # long : short side of the strip, PhotoFrame.STRIP in the app
PAPER_MIN, PAPER_MAX = 0.012, 0.87  # direct-positive paper: reflectance of the black and of the white
PAPER_K = 0.2434783  # keeps a reflectance of 0.18
PAPER_BASE = np.array([1.0, 0.975, 0.93])
W_ORTHO = np.array([0.02, 0.48, 0.50])  # PLATE_W_ORTHO in film_common.glsl
WHITE = np.array([0.9505, 1.0, 1.089])
LUMA = np.array([0.2126, 0.7152, 0.0722])
TAPS = [np.array([i % 4, i // 4]) - 1.5 for i in range(16)]
KEY = "sequence"


def _state(u: dict) -> tuple[int, float, bool] | None:
    """(kind, slit, reverse), None = off (interval_s 0 or the multiple exposure selected), like pack_sequence."""
    me = ((u.get("manifest") or {}).get("modules") or {}).get("multi_exposure")
    if not float(u["interval_s"]) > 0.0 or (me and me.get("selected")):
        return None
    kind = int(np.floor(float(np.clip(u["kind"], 0.0, KINDS)) + 0.5))
    return kind, float(np.float32(np.clip(u["slit"], 0.0, 1.0))), float(u["reverse"]) > 0.5


def axes(u: dict) -> tuple[np.ndarray, np.ndarray]:
    """Upright axes (ux, uy) of the image crop: x = ux · (p.x, p.y, 1) from left to right, y = uy · (p.x, p.y, 1) from top to
    bottom, both 0 … 1 in the crop, for the EXIF orientation of the photo (1, 3, 6, 8; others as 1)."""
    fw = float(np.clip(u.get("frame_w", 1.0), 1e-3, 1.0))
    fh = float(np.clip(u.get("frame_h", 1.0), 1e-3, 1.0))
    o = int(round(float(u.get("orientation", 1) or 1)))
    if o == 3:
        return np.array([-1 / fw, 0, 0.5 + 0.5 / fw]), np.array([0, -1 / fh, 0.5 + 0.5 / fh])
    if o == 6:
        return np.array([0, -1 / fh, 0.5 + 0.5 / fh]), np.array([1 / fw, 0, 0.5 - 0.5 / fw])
    if o == 8:
        return np.array([0, 1 / fh, 0.5 - 0.5 / fh]), np.array([-1 / fw, 0, 0.5 + 0.5 / fw])
    return np.array([1 / fw, 0, 0.5 - 0.5 / fw]), np.array([0, 1 / fh, 0.5 - 0.5 / fh])


def _dir(a: np.ndarray) -> np.ndarray:
    return a[:2] / float(a[:2] @ a[:2])


def _along(a: np.ndarray, p: np.ndarray) -> np.ndarray:
    return p[..., 0] * a[0] + p[..., 1] * a[1] + a[2]


def band(p: np.ndarray, size: np.ndarray, kind: int, slit: float, reverse: bool, k: int, n: int, ux: np.ndarray,
         uy: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """Weight (...) and sample position (..., 2) of frame k of n at p (kinds 0 and 1), like sequence_band."""
    ax = ux if kind == 1 else uy
    d = _dir(ax)
    a = _along(ax, p)
    s = (1.0 - a if reverse else a) * n - 0.5
    if kind == 1:
        c = 1.0
        q = p + d * (0.5 + (k - s if reverse else s - k) * slit / n - a)[..., None]
    else:
        c = max(slit, n / float(np.abs(d) @ size))
        q = p
    return np.clip((0.5 * (1.0 + c) - np.abs(np.clip(s, 0.0, n - 1.0) - k)) / c, 0.0, 1.0), q


def cells(p: np.ndarray, size: np.ndarray, kind: int, ux: np.ndarray,
          uy: np.ndarray) -> tuple[np.ndarray, np.ndarray, np.ndarray, np.ndarray]:
    """Number of the cell (...), sample position (..., 2), step of the samples (2,) and coverage (...) at p (kinds 3 and 4),
    like sequence_cell."""
    dx, dy = _dir(ux), _dir(uy)
    crop = np.array([np.abs(dx) @ size, np.abs(dy) @ size])
    grid = np.array([2.0, 2.0]) if kind == 3 else np.array([4.0, 1.0]) if crop[0] > crop[1] else np.array([1.0, 4.0])
    gap, ramp = GAP * min(crop), 0.5
    cell, src = crop / grid, crop
    if kind == 4:
        cell = (crop + gap) / grid  # gaps only between the cells, none at the edge of the strip
        cell = np.minimum(cell, CELL_ASPECT * cell[::-1])
        src = np.array([np.abs(dx) @ size / np.linalg.norm(dx), np.abs(dy) @ size / np.linalg.norm(dy)])
        src = src * max(crop) / max(src)  # whole scene at the zoom of the crop
        ramp = 1.0  # the crop can lie half a pixel off the center: no dark line at the edge of the strip
    x = (np.stack([_along(ux, p), _along(uy, p)], -1) - 0.5) * crop / cell + 0.5 * grid
    i = np.clip(np.floor(x), 0.0, grid - 1.0)
    d = (x - i - 0.5) * cell
    inner = cell - gap
    e = np.clip(0.5 * inner - np.abs(d) + ramp, 0.0, 1.0)
    m = float(max(inner / src))
    da = d / (m * crop)
    q = 0.5 + dx * da[..., :1] + dy * da[..., 1:]
    return i[..., 1] * grid[0] + i[..., 0], q, 0.25 / (m * size), e[..., 0] * e[..., 1]


def _box(scene: np.ndarray, q: np.ndarray, tap: np.ndarray) -> np.ndarray:
    """Mean of 4 × 4 samples around q with the step tap (uv)."""
    return sum(scene_at(scene, q + tap * t) for t in TAPS) / 16.0


def fold_burst(scene: np.ndarray, frames: list[np.ndarray], u: dict) -> np.ndarray | None:
    """Scene (h, w, 3) folded from the main frame and the further frames of the burst; None = no fold (off, no further
    frames or viewfinder). u: the controls, frame_w, frame_h, orientation, manifest, viewfinder."""
    st = _state(u)
    if st is None or not frames or u.get("viewfinder", False):
        return None
    modkit.frame_prepass(u, KEY, lambda: True)  # scene_light: the cells are already in the scene
    kind, slit, reverse = st
    h, w = scene.shape[:2]
    size = np.array([w, h], np.float64)
    p = np.asarray(modkit.pixel_grid(h, w)[0], np.float64)
    ux, uy = axes(u)
    seq = [np.asarray(f, np.float64) for f in (scene, *frames)]
    n = len(seq)
    if kind <= 1:
        out = np.zeros((h, w, 3))
        for k, f in enumerate(seq):
            wt, q = band(p, size, kind, slit, reverse, k, n, ux, uy)
            out += wt[..., None] * (f if kind == 0 else scene_at(f, q))
    elif kind == 2:
        b = seq[0]
        out = b.copy()
        yb = _box(b, p, 2.0 / size)[..., 1]
        for f in seq[1:]:
            ev = np.log2((np.maximum(_box(f, p, 2.0 / size)[..., 1], 0.0) + 0.005) / (np.maximum(yb, 0.0) + 0.005))
            out += np.maximum(f - b, 0.0) * modkit.smoothstep((ev - 0.15) / 0.35)[..., None]
    else:
        cell, q, tap, cov = cells(p, size, kind, ux, uy)
        out = np.zeros((h, w, 3))
        for k, f in enumerate(seq[:4]):
            out += np.where(cell % n == k, cov, 0.0)[..., None] * _box(f, q, tap)
    return out.astype(np.result_type(scene, np.float32), copy=False)


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light; kinds 3 and 4 without a folded burst: the single frame in every cell (also in the
    viewfinder). u: the controls, scene (unshifted scene), frame_w, frame_h, orientation."""
    st = _state(u)
    if st is None or st[0] < 3 or modkit.frame_prepass(u, KEY, lambda: False):
        return xyz
    scene = u["scene"]
    p = np.asarray(ctx["p"], np.float64)
    _, q, tap, cov = cells(p, np.array(scene.shape[1::-1], np.float64), st[0], *axes(u))
    out = cov[..., None] * keep_light(xyz, _box(scene, q, tap), scene_at(scene, p))
    return out.astype(np.result_type(xyz, np.float32), copy=False)


def plate(u: dict) -> tuple[float, np.ndarray]:
    """The paper of kind 4 has one emulsion instead of three film layers: (share 0 or 1, its weights on red, green, blue).
    Frame entry plate for the module lateral_ca, like its pack_lateral_ca."""
    st = _state(u)
    return float(st is not None and st[0] == 4), W_ORTHO


def exposure_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (..., 3) light; kind 4: neutral light of the blue and green part (orthochromatic paper), with the
    longer exposure in low light (auto_exposure, dim_ev)."""
    st = _state(u)
    if st is None or st[0] != 4:
        return xyz
    s = np.maximum(np.asarray(xyz, np.float64) @ (W_ORTHO @ XYZ_TO_SRGB), 0.0)
    s = s * auto_exposure(u.get("auto_exposure", 0.0), (u.get("dim_ev") or {}).get(KEY, 0.0))
    return (s[..., None] * WHITE).astype(np.result_type(xyz, np.float32), copy=False)


def print_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); kind 4: direct-positive paper, reflectance min + (max − min) · v / (1 + v) with
    v = PAPER_K · (Y / 0.18)², on the warm base."""
    st = _state(u)
    if st is None or st[0] != 4:
        return c
    y = np.maximum(np.asarray(c, np.float64) @ LUMA, 0.0) / 0.18
    v = PAPER_K * y * y
    out = (PAPER_MIN + (PAPER_MAX - PAPER_MIN) * v / (1.0 + v))[..., None] * PAPER_BASE
    return out.astype(np.result_type(c, np.float32), copy=False)


def parity_info(case: str, manifest: dict) -> dict:
    """Burst cases get further frames (cli._parity_burst, the chart moved sideways); the single cases and the case with
    lateral CA have none."""
    return {} if case.endswith(("_single", "_photo_booth")) else {"burst_frames": 3}
