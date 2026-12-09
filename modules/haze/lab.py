"""Lab reference of the atmospheric haze (hook scene.light), same computation as modules/haze/stage.glsl and pack_haze
(modules/haze/engine.cpp)."""

from __future__ import annotations

import numpy as np

from nlglab import scene_depth
from nlglab.scene_sample import SRGB_TO_XYZ, XYZ_TO_SRGB

__all__ = ["scene_light", "airlight", "D65_WHITE", "extinction", "up_axis", "distance", "depth_distance", "SOFT",
           "UP_FALLOFF", "DEPTH_MIN", "XYZ_TO_SRGB", "SRGB_TO_XYZ"]

SOFT = 0.1  # half width of the haze band at the horizon (uv of the crop): limits the distance to (1 − y_h) / SOFT
UP_FALLOFF = 0.5  # above the horizon the distance falls off at half the rate of the ground (sky towards the zenith)
DEPTH_MIN = 0.1  # with a depth map: below this relative depth (sky, far away) the distance stays at 1 / DEPTH_MIN
LAMBDA = np.array([610.0, 550.0, 465.0])  # wavelengths of the channels (nm)
# White of the scene light (XYZ, Y = 1) without a pack and in the viewfinder (camera image already white-balanced), like
# PreviewTables::scene_white_xyz of the engine for tables from a folder
D65_WHITE = np.array([0.95047, 1.0, 1.08883])


def airlight(ev: float, white: np.ndarray = D65_WHITE) -> np.ndarray:
    """Airlight in linear sRGB: the white of the scene light (XYZ with Y = 1; the air scatters the light that lights
    the scene) with Y = 0.18 · 2^ev (middle grey of the scene times 2^ev). The blue of distant haze comes from the
    wavelength dependence of β, not from the airlight."""
    y = 0.18 * 2.0 ** float(np.clip(ev, -3.0, 5.0))
    w = np.asarray(white, np.float64)
    return XYZ_TO_SRGB @ (y * w / w[1])


def extinction(density: float, blue: float) -> np.ndarray:
    """β per channel = density · (550 / λ)^blue."""
    return density * (550.0 / LAMBDA) ** float(np.clip(blue, 0.0, 4.0))


def up_axis(orientation: int, frame_w: float, frame_h: float) -> tuple[float, float, float]:
    """(cx, cy, c) with y_up = cx · p.x + cy · p.y + c: height in the upright image crop (0 top … 1 bottom) from the
    position p in the film-pass image (sensor orientation). orientation: EXIF code of the photo (1, 3, 6, 8; others
    as 1). The film pass runs on the unrotated image; the photo is turned upright only at the output."""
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


def distance(y: np.ndarray, yh: float) -> np.ndarray:
    """Distance from the height y in the upright crop: a flat ground below the horizon y_h with d = 1 at the bottom
    edge, d = (1 − y_h) / sqrt((a · (y − y_h))² + SOFT²) with a = 1 below and UP_FALLOFF above the horizon. The band at
    the horizon has the largest distance (1 − y_h) / SOFT, without an edge; above it the distance falls off again
    (shorter path through the air towards the zenith, tall near objects)."""
    a = np.where(y > yh, 1.0, UP_FALLOFF)
    return max(1.0 - yh, 0.05) / np.sqrt((a * (y - yh)) ** 2 + SOFT * SOFT)


def depth_distance(z: np.ndarray) -> np.ndarray:
    """Distance from the relative inverse depth z of the depth map (1 = nearest object, 0 = far): d = 1 / max(z,
    DEPTH_MIN). The nearest object is at 1 like the bottom edge without a depth map; the sky (z = 0) gets the largest
    distance 1 / DEPTH_MIN, as large as the horizon band at y_h = 0."""
    return 1.0 / np.maximum(z, DEPTH_MIN)


def scene_light(xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """xyz (h, w, 3) light after the lens; ctx: p (h, w, 2) position in uv. u: density (0 … 0.5, 0 = off), horizon
    (height in the upright crop, 0 top … 1 bottom), blue (exponent k, 0 … 4), airlight (EV over middle grey), frame_w,
    frame_h, orientation (EXIF code of the photo, default 1), scene_white (XYZ of the scene light, default D65; the
    viewfinder always uses D65) and depth (depth map of the scene, nlglab.scene_depth; with it the distance comes from the
    depth instead of from the horizon)."""
    density = float(np.clip(u["density"], 0.0, 0.5))
    if not density > 0.0:  # off: like mod_haze[0].x = 0
        return xyz
    yh = float(np.clip(u["horizon"], 0.0, 1.0))
    cx, cy, c = up_axis(u.get("orientation", 1), u.get("frame_w", 1.0), u.get("frame_h", 1.0))
    p = np.asarray(ctx["p"], np.float64)
    y = cx * p[..., 0] + cy * p[..., 1] + c
    z = scene_depth.sample(scene_depth.as_depth(u.get("depth")), p)
    d = np.where(z >= 0.0, depth_distance(z), distance(y, yh))
    t = np.exp(-extinction(density, u["blue"]) * d[..., None])
    rgb = np.asarray(xyz, np.float64) @ XYZ_TO_SRGB.T
    white = D65_WHITE if u.get("viewfinder", False) else u.get("scene_white", D65_WHITE)
    out = rgb * t + airlight(u["airlight"], white) * (1.0 - t)
    return (out @ SRGB_TO_XYZ.T).astype(np.result_type(xyz, np.float32), copy=False)
