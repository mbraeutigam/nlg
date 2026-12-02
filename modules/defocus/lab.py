"""nlg.op.defocus: bokeh from a depth map in the slot OPTICS (docs/03 §2–4, docs/35 K6). Lab plugin of the module
defocus (lab only; schema from module.yaml). Until Plan 5a, task 7 the code lived in nlglab/plugins/optics_bokeh.py;
moved here unchanged.

Construction rules from the patent review (docs/39 §14, read on 2026-11-09). They are binding here:
- Depth layers: each layer is convolved as a whole. The layers are composited from back to front.
  There is no per-pixel-pair test of whether a pixel lies within the bokeh shape of a neighbor (US 11,682,108).
- The circle of confusion follows directly from aperture, focal length and focus distance (thin lens). There is no
  reference aperture on which values are tuned and then converted (US 11,120,528).
- The shape (circle, blade polygon, radial profile) comes fixed from the lens preset. The user does not
  draw a shape. There is no step that finds and emphasizes light sources (US 8,824,821).
  Bright bokeh discs arise solely from the linear light values.
- No ray tracing of an image, no kernel gradients, no model of the phone's capture lens, no profile of a
  particular camera-lens combination (US 10,713,836; US 11,501,413/11,869,172; US 12,008,708; US 11,893,668).

Lenses of wave 3 (docs/42): all compute with one pupil for the whole image. Allowed are only a different pupil shape that
is the same everywhere (mask, squeeze, blade curvature), a different radial profile (apodization, onion rings), a separate
kernel per color channel (color-split aperture) and a shift of the focal plane per image location (split diopter). No shape
depends on the image location; stars and rings arise only from the pupil, not from an
amplification of bright pixels.

Lenses of wave 4 (docs/43): the same four kinds. New are sawtooth blades, width of the bright rim, bright core,
one-sidedly brighter discs (decentered element), spherochromatism (radial profile per color channel), strip diopter (band instead of image half) and further fixed masks (mirror with spokes and the fantasy masks).
Also applicable: no motif stencils (heart, snowflake), no shape drawn by the user, no shape per image region.

Depth: ctx.extras["depth"], relative inverse depth 0 … 1 (1 = near, format DepthMap, docs/37). Without depth the
block has no effect. Assumption: depth 1 corresponds to nearM, depth 0 to infinity (inverse depth linear).
"""

from __future__ import annotations

import math

import numpy as np
from scipy import ndimage
from scipy.signal import fftconvolve

from nlglab.masks import smoothstep
from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

SUPERSAMPLE = 4  # subsampling per kernel pixel (smooth edges of the shape)
MAX_KERNEL_PX = 8  # larger circles of confusion on a downscaled image (like the engine, engine/src/develop/bokeh.cpp)
# order like BokehMask of the engine
MASKS = ("disc", "annulus", "sieve", "twin", "slit", "crescent", "chroma", "mesh",
         "spider", "trichroma", "chromarings", "spiral", "checker", "rings", "spokes", "phyllo", "stripes", "carpet")
CORE_SIGMA = 0.25  # width of the bright core (coreAmount) in pupil radii
GOLDEN_ANGLE = 2.39996322972865332  # angle between two points of the sunflower arrangement (rad)


def signed_coc_px(depth: np.ndarray, d_focus, f_mm: float, n: float, near_m: float, um_per_px: float,
                  shift_um=0.0) -> np.ndarray:
    """Signed radius of the circle of confusion in pixels (+ in front of, − behind the focal plane).

    Thin lens (docs/03 §2): diameter c = A · f · z_f / (z_f − f) · |d − d_f|, A = f / N, d = 1 / z.
    shift_um: image-side focus shift in µm (longitudinal chromatic aberration); it shifts c by shift · A / v.
    d_focus: focus depth, a number or one value per pixel (split diopter).
    """
    near_mm = near_m * 1000.0
    d = np.asarray(depth, dtype=float) / near_mm  # 1/mm
    d_f = np.maximum(np.asarray(d_focus, dtype=float) / near_mm, 1e-9)
    z_f = 1.0 / d_f
    a = f_mm / n
    v = f_mm * z_f / np.maximum(z_f - f_mm, 1e-6)  # image distance
    k = a * f_mm * z_f / np.maximum(z_f - f_mm, 1e-6)  # mm · mm
    diameter_mm = k * (d - d_f) + shift_um / 1000.0 * a / v
    return 0.5 * diameter_mm * 1000.0 / um_per_px


def aperture_mask(x: np.ndarray, y: np.ndarray, blades: int, roundness: float, rotation: float,
                  curvature: float = 0.0, skew: float = 0.0) -> np.ndarray:
    """Pupil in the unit circle: circle or polygon with n blades. Roundness 0 is angular, 1 is a circle.

    curvature < 0: the edges are curved inward (concavely ground blades), the corners stay. The result is a star with
    n points; at the middle of an edge the share −curvature of the inscribed-circle radius is missing.
    skew > 0: sawtooth (blades that overlap in steps). The radius of each edge falls linearly over its sector by the
    share skew and jumps back at the next blade; the result is a circular saw blade."""
    r = np.hypot(x, y)
    if blades < 3 or (roundness >= 1.0 and curvature >= 0.0 and skew <= 0.0):
        return r <= 1.0
    phi = np.arctan2(y, x) - rotation
    sector = 2.0 * math.pi / blades
    t = np.mod(phi + sector / 2, sector) - sector / 2
    poly_r = math.cos(sector / 2) / np.cos(t)  # distance to the edge of the inscribed polygon
    limit = roundness + (1.0 - roundness) * poly_r
    if curvature < 0.0:
        limit = limit + curvature * math.cos(sector / 2) * np.cos(math.pi * t / sector) ** 2
    if skew > 0.0:
        limit = limit * (1.0 - skew * (0.5 - t / sector))
    return r <= limit


def sieve_geometry(holes: int, share: float) -> tuple[float, float, float]:
    """Sieve aperture: radius of the holes, radius of their ring and radius of the central opening.

    The holes fill 60 % of the ring circumference and touch the pupil edge. share is the light share of the ring
    (area of the holes divided by the whole open area); the central opening follows from it."""
    holes = max(3, int(holes))
    share = min(max(share, 0.05), 0.95)
    rh = 0.6 * math.pi / (holes + 0.6 * math.pi)
    ring = 1.0 - rh
    rc = min(math.sqrt(holes * rh * rh * (1.0 - share) / share), ring - 1.5 * rh)
    return rh, ring, rc


def pupil_mask(u: np.ndarray, w: np.ndarray, v: dict, channel: int = 1) -> np.ndarray:
    """Fixed pupil mask from the preset (docs/42 §6.2), the same everywhere in the image. u, w: location in the pupil (−1 … 1).

    disc     no mask
    annulus  ring: central obstruction with radius maskA (mirror lens)
    sieve    sieve aperture: central opening and ring of maskA holes, light share of the ring maskB
    twin     two holes with radius maskA at a distance of ±maskB from the axis
    slit     slit of half width maskA
    crescent crescent: circle without the circle of radius maskB offset by maskA
    chroma   color-split: channel 0 (red) sees one half, the other channels the other
    mesh     grid: maskA cells across the diameter, bar width maskB (share of the cell)
    Wave 4 (docs/43):
    spider      mirror with spokes: central obstruction maskA, maskB radial spokes of width maskC
    trichroma   three holes (radius maskA, distance maskB from the axis, offset by 120°), one per color channel
    chromarings color zones: blue inside (up to maskA), green in between, red outside (from maskB); maskC = overlap
    spiral      spiral arms: maskA turns from the center to the edge, open share maskB, maskC arms (pinwheel: few
                turns, many arms)
    checker     checkerboard: maskA squares across the diameter
    rings       concentric rings: maskA rings, open share maskB, phase maskC
    spokes      maskB crossed slits of half width maskA (2 = cross)
    phyllo      maskA points with radius maskB in a sunflower arrangement (golden angle)
    stripes     maskA stripes across the diameter, open share maskB, waves of height maskC
    carpet      Sierpinski carpet of depth maskA in the square of half edge length maskB; the holes are open
    The angle maskAngleDeg rotates the mask."""
    mask, a, b, c = v["mask"], v["maskA"], v["maskB"], v["maskC"]
    if mask == "disc":
        return np.ones(np.shape(u), dtype=bool)
    ang = math.radians(v["maskAngleDeg"])
    p = u * math.cos(ang) + w * math.sin(ang)
    q = -u * math.sin(ang) + w * math.cos(ang)
    r = np.hypot(u, w)
    if mask == "annulus":
        return r >= a
    if mask == "sieve":
        n = max(3, int(a))
        rh, ring, rc = sieve_geometry(n, b)
        sector = 2.0 * math.pi / n
        t = np.mod(np.arctan2(q, p) + sector / 2, sector) - sector / 2
        hole = r * r + ring * ring - 2.0 * r * ring * np.cos(t) <= rh * rh
        return (r <= rc) | hole
    if mask == "twin":
        return ((p - b) ** 2 + q * q <= a * a) | ((p + b) ** 2 + q * q <= a * a)
    if mask == "slit":
        return np.abs(q) <= a
    if mask == "crescent":
        return (p - a) ** 2 + q * q > b * b
    if mask == "chroma":
        return p < 0.0 if channel == 0 else p >= 0.0
    if mask == "mesh":
        n = max(1.0, a)
        cp, cq = (p + 1.0) * n / 2.0, (q + 1.0) * n / 2.0
        open_half = (1.0 - b) / 2.0
        return (np.abs(cp - np.floor(cp) - 0.5) <= open_half) & (np.abs(cq - np.floor(cq) - 0.5) <= open_half)
    phi = np.arctan2(q, p)
    if mask == "spider":
        n = int(b)
        if n < 1:
            return r >= a
        sector = 2.0 * math.pi / n
        t = np.mod(phi + sector / 2, sector) - sector / 2
        vane = (np.cos(t) > 0.0) & (r * np.abs(np.sin(t)) <= c / 2.0)
        return (r >= a) & ~vane
    if mask == "trichroma":
        th = 2.0 * math.pi * channel / 3.0 - math.pi / 2.0
        return (p - b * math.cos(th)) ** 2 + (q - b * math.sin(th)) ** 2 <= a * a
    if mask == "chromarings":
        if channel == 0:
            return r >= b - c
        if channel == 1:
            return (r >= a - c) & (r <= b + c)
        return r <= a + c
    if mask == "spiral":
        x = a * r - max(1, int(c)) * phi / (2.0 * math.pi)
        return x - np.floor(x) < b
    if mask == "checker":
        n = max(1.0, a)
        cell = np.floor((p + 1.0) * n / 2.0) + np.floor((q + 1.0) * n / 2.0)
        return np.mod(cell, 2.0) == 0.0
    if mask == "rings":
        x = a * r + c
        return x - np.floor(x) < b
    if mask == "spokes":
        sector = math.pi / max(1, int(b))
        t = np.mod(phi + sector / 2, sector) - sector / 2
        return r * np.abs(np.sin(t)) <= a
    if mask == "phyllo":
        n = min(max(int(a), 3), 64)
        inside = np.zeros(np.shape(u), dtype=bool)
        for k in range(n):
            rk, th = math.sqrt((k + 0.5) / n) * (1.0 - b), k * GOLDEN_ANGLE
            inside |= (p - rk * math.cos(th)) ** 2 + (q - rk * math.sin(th)) ** 2 <= b * b
        return inside
    if mask == "stripes":
        x = (q + c * np.sin(2.0 * math.pi * p)) * a / 2.0 + b / 2.0
        return x - np.floor(x) < b
    if mask == "carpet":
        half = max(b, 1e-3)
        x, y = (p / half + 1.0) / 2.0, (q / half + 1.0) / 2.0
        inside = np.zeros(np.shape(u), dtype=bool)
        live = (x >= 0.0) & (x < 1.0) & (y >= 0.0) & (y < 1.0)
        for _ in range(min(max(int(a), 1), 4)):
            ix, iy = np.floor(x * 3.0), np.floor(y * 3.0)
            hole = live & (ix == 1.0) & (iy == 1.0)
            inside |= hole
            live &= ~hole
            x, y = x * 3.0 - ix, y * 3.0 - iy
        return inside
    raise ValueError(f"unknown mask {mask!r}")


def kernel(radius_px: float, v: dict, front: bool = False, channel: int = 1) -> np.ndarray:
    """Normalized bokeh kernel for a circle of confusion (radius in pixels), the same everywhere in the image.

    front: the layer lies in front of the focal plane. There the pupil mask appears point-mirrored (for a crescent
    the half moon points in front in the other direction than behind). channel: color channel, only for the color-split aperture."""
    if radius_px < 0.5:
        return np.ones((1, 1))
    half = int(math.ceil(radius_px)) + 1
    n = (2 * half + 1) * SUPERSAMPLE
    g = (np.arange(n) + 0.5) / SUPERSAMPLE - (half + 0.5)
    yy, xx = np.meshgrid(g, g, indexing="ij")
    u, w = xx / radius_px * v["squeeze"], yy / radius_px  # squeeze: vertically oval discs (anamorphic)
    inside = aperture_mask(u, w, int(v["blades"]), v["bladeRoundness"], math.radians(v["bladeRotationDeg"]),
                           v["bladeCurvature"], v["bladeSkew"])
    sign = -1.0 if front else 1.0
    if v["mask"] != "disc":
        inside = inside & pupil_mask(sign * u, sign * w, v, channel)
    rr = np.clip(np.hypot(u, w), 0, 1)
    # bright rim (soap bubble); ringPower sets its width (6 = previous profile 4 · ρ⁶), same amount of light
    profile = (1.0 - v["ring"]) + v["ring"] * (v["ringPower"] + 2.0) / 2.0 * rr ** v["ringPower"]
    if v["coreAmount"] > 0:  # bright core with halo (soft-focus lens)
        profile = profile * (1.0 + v["coreAmount"] * np.exp(-0.5 * rr * rr / CORE_SIGMA**2))
    if v["skew"] > 0:  # one-sidedly brighter disc (decentered element); mirrored in front of the focal plane like the mask
        ang = math.radians(v["skewAngleDeg"])
        profile = profile * np.maximum(1.0 + v["skew"] * sign * (u * math.cos(ang) + w * math.sin(ang)), 0.0)
    if v["apodization"] > 0:  # transmission falls off bell-shaped toward the pupil edge: discs without a rim
        profile = profile * np.exp(-0.5 * rr * rr / v["apodization"] ** 2)
    if v["onionAmount"] > 0:  # fine concentric rings (pressed aspherics)
        profile = profile * (1.0 + v["onionAmount"] * np.cos(2.0 * math.pi * v["onionRings"] * rr * rr))
    disk = np.where(inside, profile, 0.0)
    disk = disk.reshape(2 * half + 1, SUPERSAMPLE, 2 * half + 1, SUPERSAMPLE).mean(axis=(1, 3))
    total = disk.sum()
    if total <= 0:  # thin pupil (slit, mesh, spokes) missed by every sample: no blur (engine bokeh_kernel)
        return np.ones((1, 1))
    disk /= total
    if v["soft"] <= 0:
        return disk
    sigma = 0.5 * radius_px
    k1 = np.arange(-half, half + 1)
    gy, gx = np.meshgrid(k1, k1, indexing="ij")
    gauss = np.exp(-0.5 * (gx**2 + gy**2) / sigma**2)
    gauss /= gauss.sum()
    return (1.0 - v["soft"]) * disk + v["soft"] * gauss


def layer_mask(pos: np.ndarray, layer: int) -> np.ndarray:
    """Hard assignment to the depth layers: a pixel belongs entirely to the layer closest to its position
    (share 1), to all others not at all (0). No soft transition between neighboring layers (docs/39 §17.6)."""
    return (np.floor(pos + 0.5) == layer).astype(float)


def block_down(img: np.ndarray, f: int) -> np.ndarray:
    """Downscale by the integer factor f by block mean (edge blocks cut off); preserves the energy."""
    h, w = img.shape
    hs, ws = -(-h // f), -(-w // f)
    pad = np.pad(img, ((0, hs * f - h), (0, ws * f - w)))
    cnt = np.pad(np.ones_like(img), ((0, hs * f - h), (0, ws * f - w)))
    s = pad.reshape(hs, f, ws, f).sum(axis=(1, 3))
    n = cnt.reshape(hs, f, ws, f).sum(axis=(1, 3))
    return s / n


def bilinear_up(small: np.ndarray, h: int, w: int, f: int) -> np.ndarray:
    """Back to h × w: bilinear, pixel centers aligned with each other (center of a block = center of the pixel)."""
    hs, ws = small.shape
    y = np.clip((np.arange(h) + 0.5) / f - 0.5, 0, hs - 1)
    x = np.clip((np.arange(w) + 0.5) / f - 0.5, 0, ws - 1)
    y0, x0 = np.floor(y).astype(int), np.floor(x).astype(int)
    y1, x1 = np.minimum(y0 + 1, hs - 1), np.minimum(x0 + 1, ws - 1)
    ty, tx = (y - y0)[:, None], (x - x0)[None, :]
    a = small[y0][:, x0] * (1 - tx) + small[y0][:, x1] * tx
    b = small[y1][:, x0] * (1 - tx) + small[y1][:, x1] * tx
    return a * (1 - ty) + b * ty


def _resize(img: np.ndarray, shape: tuple[int, int]) -> np.ndarray:
    zy, zx = shape[0] / img.shape[0], shape[1] / img.shape[1]
    out = ndimage.zoom(img, (zy, zx) + (1,) * (img.ndim - 2), order=1)
    return out[: shape[0], : shape[1]]


class Defocus(Plugin):
    """Defocus with depth layers, blade shape, radial profile and longitudinal chromatic aberration."""

    id = "nlg.op.defocus"
    version = "0.1.0"
    title = "Defocus (bokeh)"
    domain_in = "scene.linear"
    domain_out = "scene.linear"
    spatial = True
    schema = plugin_schema("defocus")

    def focus_depth(self, depth: np.ndarray) -> float:
        h, w = depth.shape
        y = min(h - 1, max(0, int(self.values["focusY"] * h)))
        x = min(w - 1, max(0, int(self.values["focusX"] * w)))
        r = max(1, min(h, w) // 100)
        return float(np.median(depth[max(0, y - r) : y + r + 1, max(0, x - r) : x + r + 1]))

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        depth = ctx.extras.get("depth")
        if depth is None:
            ctx.notes.append("Defocus: no depth map, block without effect")
            return data
        if depth.shape != data.shape[:2]:
            depth = _resize(np.asarray(depth, dtype=float), data.shape[:2])
        v = self.values
        n = ctx.camera.f_number or v["fNumber"]
        d_base = self.focus_depth(depth)
        shifts = (v["lcaUm"], 0.0, -v["lcaUm"])  # red, green, blue
        h, w = depth.shape
        yy, xx = np.mgrid[0:h, 0:w]
        qx, qy = (xx + 0.5) / w * 2 - 1, (yy + 0.5) / h * 2 - 1
        d_f = d_base + self.split_shift(qx, qy)  # split diopter: focus depth per pixel (otherwise d_base everywhere)
        if data.shape[-1] == 3:
            # The longitudinal chromatic aberration shifts the circle of confusion per channel only by a fixed amount: layers,
            # coverage and extension are the same for all channels and are computed once; only the convolution runs per channel.
            coc = signed_coc_px(depth, d_f, v["focalLengthMm"], n, v["nearM"], ctx.um_per_px)
            deltas = [float(signed_coc_px(np.array(d_base), d_base, v["focalLengthMm"], n, v["nearM"], ctx.um_per_px, s))
                      for s in shifts]
            return self.render_joint(data, coc, deltas)
        out = np.empty_like(data)
        for ch in range(data.shape[-1]):
            coc = signed_coc_px(depth, d_f, v["focalLengthMm"], n, v["nearM"], ctx.um_per_px, shifts[min(ch, 2)])
            out[..., ch] = self.render_channel(data[..., ch], coc, min(ch, 2))
        return out

    def split_shift(self, qx: np.ndarray, qy: np.ndarray):
        """Split diopter: addition to the focus depth per image location (qx, qy in −1 … 1), in units of the
        relative depth. In the near half the focus lies closer by splitDiopter, in between a soft transition.
        Only the focal plane changes; the pupil stays the same everywhere."""
        v = self.values
        if v["splitDiopter"] == 0.0:
            return 0.0
        ang = math.radians(v["splitAngleDeg"])
        s = qx * math.cos(ang) + qy * math.sin(ang) - v["splitPos"]
        if v["splitBand"] > 0.0:  # strip diopter: the band around the dividing line is near
            s = v["splitBand"] - np.abs(s)
        s = s / v["splitWidth"]
        return smoothstep(0.5 + 0.5 * s) * v["splitDiopter"] * v["nearM"]

    def render_channel(self, img: np.ndarray, coc: np.ndarray, channel: int = 1) -> np.ndarray:
        """Splits the image along the circle of confusion into hard-assigned layers (layer_mask).
        The layers are composited from back (−) to front (+)."""
        v = self.values
        lo, hi = float(coc.min()), float(coc.max())
        if hi - lo < 1e-6 and abs(hi) < 0.5:
            return img
        count = max(2, int(v["layers"]))
        centres = np.linspace(lo, hi, count) if hi > lo else np.array([lo])
        pos = np.interp(coc, centres, np.arange(len(centres)))
        acc = np.zeros_like(img)
        acc_a = np.zeros_like(img)
        for i, c in enumerate(centres):
            alpha = layer_mask(pos, i)
            if alpha.max() <= 0:
                continue
            nearer = np.clip(pos - i, 0.0, None) > 0.5  # pixels further in front than this layer
            blur_c, blur_a = self.layer(img * alpha, alpha, nearer, c, channel)
            acc = blur_c + (1.0 - blur_a) * acc
            acc_a = blur_a + (1.0 - blur_a) * acc_a
        return acc / np.maximum(acc_a, 1e-6)

    def render_joint(self, img: np.ndarray, coc: np.ndarray, deltas: list[float]) -> np.ndarray:
        """Like render_channel for all three channels at once: layers by the circle of confusion of green, offset per channel
        by deltas[ch] (longitudinal chromatic aberration)."""
        v = self.values
        lo, hi = float(coc.min()), float(coc.max())
        count = max(2, int(v["layers"]))
        centres = np.linspace(lo, hi, count) if hi > lo else np.array([lo])
        pos = np.interp(coc, centres, np.arange(len(centres)))
        acc = np.zeros_like(img)
        acc_a = np.zeros_like(img)
        for i, c in enumerate(centres):
            alpha = layer_mask(pos, i)
            if alpha.max() <= 0:
                continue
            nearer = np.clip(pos - i, 0.0, None) > 0.5
            blur_c, blur_a = self.layer_joint(img * alpha[..., None], alpha, nearer, [c + d for d in deltas])
            acc = blur_c + (1.0 - blur_a) * acc
            acc_a = blur_a + (1.0 - blur_a) * acc_a
        return acc / np.maximum(acc_a, 1e-6)

    def layer_joint(self, colour: np.ndarray, alpha: np.ndarray, nearer: np.ndarray, signed: list[float]):
        """One layer for three channels: downscaling by the largest circle of confusion, extension once (distance
        shared), convolution per channel with its own kernel. A channel with a radius below 0.5 stays unchanged."""
        radii = [abs(x) for x in signed]
        rmax = max(radii)
        alpha3 = np.repeat(alpha[..., None], 3, axis=-1)
        if rmax < 0.5:
            return colour, alpha3
        h, w = alpha.shape
        factor = max(1, int(math.ceil(rmax / self.values["maxKernelPx"])))
        cs, a, n = colour, alpha, nearer
        if factor > 1:
            cs = np.stack([block_down(colour[..., ch], factor) for ch in range(3)], axis=-1)
            a = block_down(alpha, factor)
            n = block_down(nearer.astype(float), factor) > 0.5
        cs, a = self.extend_behind_joint(cs, a, n, rmax / factor)
        out_c, out_a = np.empty_like(colour), np.empty_like(alpha3)
        for ch in range(3):
            if radii[ch] < 0.5:
                out_c[..., ch], out_a[..., ch] = colour[..., ch], alpha
                continue
            bc, ba = self.convolve(cs[..., ch], signed[ch], factor, ch), self.convolve(a, signed[ch], factor, ch)
            if factor > 1:
                bc, ba = bilinear_up(bc, h, w, factor), bilinear_up(ba, h, w, factor)
            out_c[..., ch], out_a[..., ch] = bc, ba
        return out_c, out_a

    @staticmethod
    def extend_behind_joint(colour: np.ndarray, alpha: np.ndarray, nearer: np.ndarray, radius: float):
        """extend_behind for three channels with shared coverage."""
        if radius < 0.5 or not nearer.any():
            return colour, alpha
        present = alpha > 0.5
        if not present.any():
            return colour, alpha
        dist = ndimage.distance_transform_edt(~present)
        region = nearer & ~present & (dist <= radius + 1.0)
        if not region.any():
            return colour, alpha
        sigma = max(1.0, radius / 2.0)
        den = np.maximum(ndimage.gaussian_filter(alpha, sigma, mode="nearest"), 1e-6)
        colour = colour.copy()
        for ch in range(colour.shape[-1]):
            fill = ndimage.gaussian_filter(colour[..., ch], sigma, mode="nearest") / den
            colour[..., ch] = np.where(region, fill, colour[..., ch])
        return colour, np.where(region, 1.0, alpha)

    def layer(self, colour: np.ndarray, alpha: np.ndarray, nearer: np.ndarray, signed: float, channel: int = 1):
        """One layer: with a large circle of confusion first downscale (kernel at most maxKernelPx), there extend the
        occluded background and convolve, then back to full size."""
        radius = abs(signed)
        if radius < 0.5:
            return colour, alpha
        full = colour.shape
        factor = max(1, int(math.ceil(radius / self.values["maxKernelPx"])))
        if factor > 1:
            colour, alpha = block_down(colour, factor), block_down(alpha, factor)
            nearer = block_down(nearer.astype(float), factor) > 0.5
        colour, alpha = self.extend_behind(colour, alpha, nearer, radius / factor)
        out_c, out_a = self.convolve(colour, signed, factor, channel), self.convolve(alpha, signed, factor, channel)
        if factor > 1:
            out_c, out_a = bilinear_up(out_c, full[0], full[1], factor), bilinear_up(out_a, full[0], full[1], factor)
        return out_c, out_a

    @staticmethod
    def extend_behind(colour: np.ndarray, alpha: np.ndarray, nearer: np.ndarray, radius: float):
        """Extends the layer under pixels that lie further in front, in an edge strip of the width of their
        circle of confusion (docs/03 §4.1, point 2). Without it the background would turn dark at the edge of a subject."""
        if radius < 0.5 or not nearer.any():
            return colour, alpha
        present = alpha > 0.5
        if not present.any():
            return colour, alpha
        dist = ndimage.distance_transform_edt(~present)
        region = nearer & ~present & (dist <= radius + 1.0)
        if not region.any():
            return colour, alpha
        sigma = max(1.0, radius / 2.0)
        num = ndimage.gaussian_filter(colour, sigma, mode="nearest")
        den = ndimage.gaussian_filter(alpha, sigma, mode="nearest")
        fill = num / np.maximum(den, 1e-6)
        colour = np.where(region, fill, colour)
        alpha = np.where(region, 1.0, alpha)
        return colour, alpha

    def profile_values(self, signed: float, channel: int = 1) -> dict:
        """Radial profile per side of the focal plane. The spherical aberration gives one side a bright rim
        and the other a soft profile (docs/03 §5.1). Spherochromatism: red and blue get an opposite
        addition to the spherical aberration, the rims of the discs become colored."""
        v = dict(self.values)
        sa = min(1.0, max(-1.0, v["sphericalAberration"] + v["sphericalChroma"] * (1.0, 0.0, -1.0)[min(channel, 2)]))
        behind = signed < 0
        edge, smooth = (max(sa, 0.0), max(-sa, 0.0)) if behind else (max(-sa, 0.0), max(sa, 0.0))
        v["ring"] = min(1.0, v["ring"] + edge)
        v["soft"] = min(1.0, v["soft"] + smooth)
        return v

    def convolve(self, img: np.ndarray, signed: float, factor: int = 1, channel: int = 1) -> np.ndarray:
        """Convolves a layer at resolution 1/factor with one kernel for the whole image."""
        radius = abs(signed)
        if radius < 0.5:
            return img
        v = self.profile_values(signed, channel)
        r = radius / factor
        return fftconvolve(img, kernel(r, v, front=signed > 0, channel=channel), mode="same")


PLUGIN = Defocus
