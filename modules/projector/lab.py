"""Lab reference of the slide projection (hook aging.color), same computation as modules/projector/stage.glsl and
pack_projector (modules/projector/engine.cpp). The integer hash gives the same screen texture as on the GPU."""

from __future__ import annotations

import numpy as np

__all__ = ["aging_color", "frame_position", "hotspot", "lamp_gain", "lamp_log_gain", "noise", "screen", "LAMP_LOG_GAIN"]

SCREEN_UM = 20.0  # grid of the screen texture on the film
TEXTURE = 0.06
LAMP_CCT = 3200.0
# ln of the white of a Planck radiator at 3200 K relative to D65 in linear sRGB, luminance 1 (lamp_log_gain(3200),
# rounded like kProjectorLampLogGain in engine.cpp)
LAMP_LOG_GAIN = np.array([0.51024, -0.13894, -1.12460])
Y709 = np.array([0.2126, 0.7152, 0.0722])
MASK = 0xFFFFFFFF


def lamp_log_gain(cct: float = LAMP_CCT) -> np.ndarray:
    """ln gain (3,) per channel: white of a Planck radiator at cct relative to D65 in linear sRGB, luminance 1. Planck's
    law with the standard spectral values of the lab (nlglab.spectral), no measured lamp data."""
    from nlglab.modkit import to_rgb
    from nlglab.spectral import illuminant, illuminant_from_cct, white_xyz

    lamp = to_rgb(white_xyz(illuminant_from_cct(float(cct))))
    d65 = to_rgb(white_xyz(illuminant("D65")))
    g = lamp / d65
    return np.log(g / (g @ Y709))


def lamp_gain(share: float) -> np.ndarray:
    """Gain (3,) of the lamp color with the share (amount · warmth) left after adaptation, luminance 1."""
    g = np.exp(float(share) * LAMP_LOG_GAIN)
    return g / (g @ Y709)


def _hash(x: np.ndarray) -> np.ndarray:
    """lowbias32 on uint32 (wraps like uint in GLSL)."""
    x = np.asarray(x, np.uint32).copy()
    x ^= x >> np.uint32(16)
    x *= np.uint32(0x7FEB352D)
    x ^= x >> np.uint32(15)
    x *= np.uint32(0x846CA68B)
    x ^= x >> np.uint32(16)
    return x


def _rand(cx: np.ndarray, cy: np.ndarray, s: int) -> np.ndarray:
    """Random number in (0, 1) per grid point, like projector_rand (uint(int) keeps the bit pattern)."""
    hs = _hash(np.array([s], np.uint32))[0]
    ux = (np.asarray(cx, np.int64) & MASK).astype(np.uint32)
    uy = (np.asarray(cy, np.int64) & MASK).astype(np.uint32)
    h = _hash((ux * np.uint32(73856093)) ^ (uy * np.uint32(19349663)) ^ hs)
    return ((h >> np.uint32(8)).astype(np.float64) + 0.5) / 16777216.0


def noise(q: np.ndarray, s: int) -> np.ndarray:
    """Value noise 0 … 1 at q (..., 2) in grid units, like projector_noise."""
    q = np.asarray(q, np.float64)
    fl = np.floor(q)
    i = fl.astype(np.int64)
    t = q - fl
    t = t * t * (3.0 - 2.0 * t)
    x, y = i[..., 0], i[..., 1]
    a, b = _rand(x, y, s), _rand(x + 1, y, s)
    c, d = _rand(x, y + 1, s), _rand(x + 1, y + 1, s)
    tx, ty = t[..., 0], t[..., 1]
    return (a + (b - a) * tx) + ((c + (d - c) * tx) - (a + (b - a) * tx)) * ty


def frame_position(px: np.ndarray, size: tuple[float, float], um_per_px: float, frame: tuple[float, float],
                   scene: tuple[float, float]) -> tuple[np.ndarray, np.ndarray]:
    """Location q (..., 2) in µm from the frame center and half extents of the frame (2,) in µm. size = output size
    (w, h) in px, frame = crop (frame_w, frame_h), scene = size of the scene image (w, h); with a different orientation
    of scene and output (rotated viewfinder) the crop fractions swap axes."""
    fr = np.array(frame, np.float64)
    if (scene[0] >= scene[1]) != (size[0] >= size[1]):
        fr = fr[::-1]
    size = np.array(size, np.float64)
    q = (np.asarray(px, np.float64) - 0.5 * size) * um_per_px
    return q, 0.5 * size * fr * um_per_px


def hotspot(q: np.ndarray, half: np.ndarray, h: float) -> np.ndarray:
    """Illumination factor (...) 1 / (1 + h · ρ²)², ρ = distance from the frame center relative to the frame corner."""
    e = 1.0 + h * (q[..., 0] ** 2 + q[..., 1] ** 2) / float(half @ half)
    return 1.0 / (e * e)


def screen(q: np.ndarray, amount: float, um_per_px: float) -> np.ndarray:
    """Factor (...) of the screen texture: value noise on 20 µm plus an octave at 1/2.3, turned by 37°, amplitude
    0.06 · amount · min(1, 20 µm / µm per pixel)."""
    m = q / SCREEN_UM
    m2 = 2.3 * np.stack([0.8 * m[..., 0] - 0.6 * m[..., 1], 0.6 * m[..., 0] + 0.8 * m[..., 1]], axis=-1)
    n = (noise(m, 3) + 0.5 * noise(m2, 4)) / 1.5
    att = min(1.0, SCREEN_UM / max(um_per_px, 1e-3))
    return 1.0 + TEXTURE * amount * att * (2.0 * n - 1.0)


def aging_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear sRGB); ctx: px (N, 2) pixel centers in the output image. u: amount, hotspot, warmth
    (0 … 1), um_per_px, frame_w, frame_h (crop), width, height. Off (amount 0): c unchanged."""
    amount = float(np.clip(u["amount"], 0.0, 1.0))
    if not amount > 0.0:  # off: like mod_projector[0].x = 0
        return c
    h = float(np.clip(u["hotspot"], 0.0, 1.0)) * amount
    warmth = float(np.clip(u["warmth"], 0.0, 1.0))
    w, ht = float(u["width"]), float(u["height"])
    frame = (float(np.clip(u.get("frame_w", 1.0), 1e-3, 1.0)), float(np.clip(u.get("frame_h", 1.0), 1e-3, 1.0)))
    um = float(u["um_per_px"])
    q, half = frame_position(ctx["px"], (w, ht), um, frame, (w, ht))
    k = hotspot(q, half, h) * screen(q, amount, um)
    o = np.asarray(c, np.float64) * lamp_gain(amount * warmth) * k[..., None]
    return o.astype(np.result_type(c, np.float32), copy=False)
