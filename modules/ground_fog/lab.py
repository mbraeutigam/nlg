"""Lab reference of the ground fog (hook scene.light), same computation as modules/ground_fog/stage.glsl and
pack_ground_fog (modules/ground_fog/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab import scene_depth

__all__ = ["scene_light", "airlight", "D65_WHITE", "up_axis", "camera_height", "distance", "optical_depth", "SOFT",
           "DEPTH_MIN", "CAMERA_MIN", "SMALL_X"]

SOFT = 0.1  # half width of the band at the horizon (uv of the crop): limits the ground distance to h_c / SOFT
DEPTH_MIN = 0.1  # with a depth map: below this relative depth (sky, far away) the distance stays at 1 / DEPTH_MIN
CAMERA_MIN = 0.05  # lower limit of the camera height h_c = 1 − y_h (horizon at the bottom edge)
SMALL_X = 1e-3  # below |x| the mean density factor (1 − e^−x) / x uses its series 1 − x / 2 + x² / 6
# White of the scene light (XYZ, Y = 1) without a pack and in the viewfinder (camera image already white-balanced), like
# PreviewTables::scene_white_xyz of the engine for tables from a folder
D65_WHITE = np.array([0.95047, 1.0, 1.08883])


def airlight(ev: float, white: np.ndarray = D65_WHITE) -> np.ndarray:
    """Airlight of the fog in XYZ: the white of the scene light (XYZ with Y = 1) with Y = 0.18 · 2^ev. Fog droplets are
    much larger than the wavelength (Mie scattering), so the fog is white, not blue."""
    y = 0.18 * 2.0 ** float(np.clip(ev, -3.0, 5.0))
    w = np.asarray(white, np.float64)
    return y * w / w[1]


def up_axis(orientation: int, frame_w: float, frame_h: float) -> tuple[float, float, float]:
    """(cx, cy, c) with y_up = cx · p.x + cy · p.y + c: height in the upright image crop (0 top … 1 bottom) from the
    position p in the film-pass image (sensor orientation), like modules/haze. orientation: EXIF code of the photo
    (1, 3, 6, 8; others as 1)."""
    fw = float(np.clip(frame_w, 1e-3, 1.0))
    fh = float(np.clip(frame_h, 1e-3, 1.0))
    o = int(round(orientation))
    if o == 3:  # rotated by 180°: top of the photo at the bottom of the image
        return 0.0, -1.0 / fh, 0.5 + 0.5 / fh
    if o == 6:  # rotated by 90° clockwise for display: top of the photo at the left of the image
        return 1.0 / fw, 0.0, 0.5 - 0.5 / fw
    if o == 8:  # rotated by 90° counterclockwise: top of the photo at the right of the image
        return -1.0 / fw, 0.0, 0.5 + 0.5 / fw
    return 0.0, 1.0 / fh, 0.5 - 0.5 / fh


def camera_height(yh: float) -> float:
    """Height h_c of the camera above the flat ground: the ground at the bottom edge (depression 1 − y_h below the
    horizon) lies at the distance 1, so h_c = 1 − y_h (at least CAMERA_MIN)."""
    return max(1.0 - yh, CAMERA_MIN)


def distance(y: np.ndarray, yh: float) -> np.ndarray:
    """Distance without a depth map: the flat ground below the horizon at h_c / sqrt(dy² + SOFT²), dy = y − y_h (1 at
    the bottom edge, h_c / SOFT at the horizon without an edge); above the horizon a backdrop at the horizon
    distance."""
    dy = np.maximum(y - yh, 0.0)
    return camera_height(yh) / np.sqrt(dy * dy + SOFT * SOFT)


def optical_depth(y: np.ndarray, d: np.ndarray, yh: float, thickness: float, beta: float) -> np.ndarray:
    """Optical depth of the view ray through an exponential height fog ρ(h) = β · exp(−h / H), H = thickness · h_c.
    The ray starts at the camera height h_c and rises with the slope a = y_h − y (upright crop, positive above the
    horizon): h(s) = h_c + a · s. τ = ∫₀^d ρ(h(s)) ds = β · d · exp(−h_c / H) · (1 − e^−x) / x with x = a · d / H. A
    ray below the horizon ends on the ground at the latest (d ≤ h_c / −a)."""
    hc = camera_height(yh)
    hh = thickness * hc
    a = yh - y
    d = np.where(a < 0.0, np.minimum(d, hc / np.maximum(-a, 1e-12)), d)
    x = a * d / hh
    xs = np.where(np.abs(x) < SMALL_X, 1.0, x)
    mean = np.where(np.abs(x) < SMALL_X, 1.0 - x / 2.0 + x * x / 6.0, (1.0 - np.exp(-xs)) / xs)
    return beta * d * np.exp(-1.0 / thickness) * mean


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light after the lens; ctx: p (h, w, 2) position in uv. u: density (β at the ground per unit of
    distance, 0 … 1, 0 = off), thickness (scale height of the fog in units of the camera height, 0.1 … 3), horizon
    (height in the upright crop, 0 top … 1 bottom), brightness (EV over middle grey), frame_w, frame_h, orientation
    (EXIF code of the photo, default 1), scene_white (XYZ of the scene light, default D65; the viewfinder always uses
    D65) and depth (depth map of the scene, nlglab.scene_depth; with it the distance comes from the depth,
    d = 1 / max(z, DEPTH_MIN))."""
    beta = float(np.clip(u["density"], 0.0, 1.0))
    if not beta > 0.0:  # off: like mod_ground_fog[0].x = 0
        return xyz
    yh = float(np.clip(u["horizon"], 0.0, 1.0))
    thickness = float(np.clip(u["thickness"], 0.1, 3.0))
    cx, cy, c = up_axis(u.get("orientation", 1), u.get("frame_w", 1.0), u.get("frame_h", 1.0))
    p = np.asarray(ctx["p"], np.float64)
    y = cx * p[..., 0] + cy * p[..., 1] + c
    z = scene_depth.sample(scene_depth.as_depth(u.get("depth")), p)
    d = np.where(z >= 0.0, 1.0 / np.maximum(z, DEPTH_MIN), distance(y, yh))
    t = np.exp(-optical_depth(y, d, yh, thickness, beta))[..., None]
    white = D65_WHITE if u.get("viewfinder", False) else u.get("scene_white", D65_WHITE)
    out = np.asarray(xyz, np.float64) * t + airlight(u["brightness"], white) * (1.0 - t)
    return out.astype(np.result_type(xyz, np.float32), copy=False)
