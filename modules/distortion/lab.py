"""Lab reference of the radial distortion (hook scene.light), same computation as modules/distortion/stage.glsl and
pack_distortion (modules/distortion/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab.scene_sample import aspect, keep_light, scene_at

__all__ = ["scene_light", "fill_scale", "source_position", "wide_source", "field_angle", "shift_vector", "shift_source"]

K_MAX = 0.25  # k = K_MAX · amount
NEWTON_STEPS = 4
KINDS = 3  # 0 lens, 1 fisheye (full frame), 2 circular fisheye, 3 swing-lens cylinder
TH_MAX_DEG = 80.0  # half-diagonal field angle of the scene at |amount| = 1 (kind > 0)
CYL_STEPS = 6
SHIFT_MAX = 0.8  # convergence per long side of the scene at |shift| = 1 (tilt of 30° with a lens of 26 mm on 36 mm)
DOWN = {3: (0.0, -1.0), 6: (1.0, 0.0), 8: (-1.0, 0.0)}  # down of the photo in the scene image per EXIF code; 1: (0, 1)


def field_angle(amount: float) -> float:
    """Half-diagonal field angle th (rad) of the scene for kind > 0, like pack_distortion (float32)."""
    return float(np.float32(abs(amount)) * np.float32(TH_MAX_DEG) * np.float32(3.14159265) / np.float32(180.0))


def fill_scale(k: float, asp: np.ndarray) -> float:
    """Scale m (radius in the distorted image per output radius) that keeps the frame filled: barrel 1 + k (output
    corner = scene corner), pincushion 1 + k · e², e = short half side / half diagonal."""
    if k < 0.0:
        return 1.0 + k
    return 1.0 + k * float(min(asp)) ** 2 / float(np.dot(asp, asp))


def source_position(p: np.ndarray, k: float, asp: np.ndarray) -> np.ndarray:
    """Position (..., 2) in uv of the scene point that the lens images at the output position p (..., 2)."""
    p = np.asarray(p, np.float64)
    m = fill_scale(k, asp)
    t = m * np.linalg.norm((p - 0.5) * asp, axis=-1) / np.linalg.norm(0.5 * asp)
    c = k * t * t
    u = 1.0 - c
    for _ in range(NEWTON_STEPS):
        u = u - (u + c * u**3 - 1.0) / (1.0 + 3.0 * c * u * u)
    return 0.5 + (p - 0.5) * (m * u)[..., None]


def wide_source(p: np.ndarray, kind: int, th: float, asp: np.ndarray, n_long: int = 0) -> tuple[np.ndarray, np.ndarray]:
    """Scene position q (..., 2) in uv for the output position p (..., 2) and the coverage (...) 0 … 1 (below 1 only at
    and outside the circle of kind 2: ramp of one scene pixel, n_long = long side of the scene in pixels; 0 = hard
    edge), like distortion_wide in stage.glsl. The scene is a rectilinear image
    whose half diagonal R covers the angle th, focal length fs = R / tan th (in the axes of asp)."""
    p = np.asarray(p, np.float64)
    d = (p - 0.5) * asp
    big_r = float(np.linalg.norm(0.5 * asp))
    t = np.tan(th)
    fs = big_r / t
    if kind == 3:
        wide = asp[0] >= asp[1]
        half_long = 0.5 * float(max(asp))
        big_t = half_long / fs
        ph = np.arctan(big_t)
        for _ in range(CYL_STEPS):  # Phi / cos Phi = T (the corner samples the scene edge)
            cp = np.cos(ph)
            ph -= (ph / cp - big_t) * cp * cp / (cp + ph * np.sin(ph))
        fc = half_long / ph
        a = (d[..., 0] if wide else d[..., 1]) / fc
        xs = fs * np.tan(a)
        ys = fs * ((d[..., 1] if wide else d[..., 0]) / fc) / np.cos(a)
        q = 0.5 + (np.stack([xs, ys], -1) if wide else np.stack([ys, xs], -1)) / asp
        return q, np.ones(p.shape[:-1])
    re = big_r if kind == 1 else 0.5 * float(min(asp))
    te = th if kind == 1 else np.arctan(re / big_r * t)
    ra = np.linalg.norm(d, axis=-1)
    rho = ra / re
    if kind != 2:
        cov = np.ones(rho.shape)
    elif n_long > 0:
        cov = np.clip((re - ra) * n_long + 0.5, 0.0, 1.0)
    else:
        cov = (rho <= 1.0).astype(float)
    se = np.sin(0.5 * te)
    x = np.minimum(rho, 1.0) * se  # sin(theta / 2); tan theta / ra = 2 se sqrt(1 - x²) / (re (1 - 2x²))
    s = 2.0 * se * fs * np.sqrt(1.0 - x * x) / (re * (1.0 - 2.0 * x * x))
    q = 0.5 + d * s[..., None] / asp
    return q, cov


def shift_vector(shift_v: float, shift_h: float, orientation: int = 1) -> np.ndarray:
    """Convergence s (2,) in the axes of the scene image (y down), like pack_distortion (float32). shift_v > 0: verticals
    that converge upwards in the photo become parallel; shift_h > 0: horizontals that converge to the right."""
    dx, dy = DOWN.get(int(round(orientation)), (0.0, 1.0))
    sv, sh = np.float32(np.clip(shift_v, -1.0, 1.0)), np.float32(np.clip(shift_h, -1.0, 1.0))
    s = np.float32([sh * np.float32(dy) - sv * np.float32(dx), -sh * np.float32(dx) - sv * np.float32(dy)])
    return (np.float32(SHIFT_MAX) * s).astype(np.float64)


def shift_source(p: np.ndarray, s: np.ndarray, asp: np.ndarray) -> np.ndarray:
    """Scene position (..., 2) in uv for the position p (..., 2) of the upright view: q = d / (1 + s · d), d scaled by
    1 / (1 + S), S = |s.x| X + |s.y| Y (half sides X, Y), so that the corner samples a scene corner, no point outside."""
    d = (np.asarray(p, np.float64) - 0.5) * asp / (1.0 + float(np.dot(np.abs(s), 0.5 * asp)))
    return 0.5 + d / (1.0 + d @ s)[..., None] / asp


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light after the lens; ctx: p (h, w, 2) position in uv. u: amount (−1 … 1, 0 = off, negative
    barrel, positive pincushion; for kind > 0 the magnitude sets the field angle), kind (0 … 3, rounded), shift_v,
    shift_h (−1 … 1, also without amount), orientation (EXIF code of the photo, default 1), width, height (aspect ratio
    like lens_aspect()), scene (unshifted scene)."""
    amount = float(np.clip(u["amount"], -1.0, 1.0))
    s = shift_vector(u.get("shift_v", 0.0), u.get("shift_h", 0.0), u.get("orientation", 1))
    shifted = bool(np.any(s != 0.0))
    if amount == 0.0 and not shifted:  # off: like mod_distortion[0].x = 0
        return xyz
    kind = int(np.floor(float(np.clip(u.get("kind", 0.0), 0.0, KINDS)) + 0.5)) if amount != 0.0 else 0
    if kind > 0:
        asp = aspect(u)
        p = np.asarray(ctx["p"], np.float64)
        scene = u["scene"]
        q, cov = wide_source(p, kind, field_angle(amount), asp, max(scene.shape[:2]))
        if shifted:
            q = shift_source(q, s, asp)
        out = cov[..., None] * keep_light(xyz, scene_at(scene, q), scene_at(scene, p))
        return out.astype(np.result_type(xyz, np.float32), copy=False)
    k = K_MAX * amount
    asp = aspect(u)
    p = np.asarray(ctx["p"], np.float64)
    scene = u["scene"]
    q = source_position(p, k, asp)
    if shifted:
        q = shift_source(q, s, asp)
    out = keep_light(xyz, scene_at(scene, q), scene_at(scene, p))
    return out.astype(np.result_type(xyz, np.float32), copy=False)
