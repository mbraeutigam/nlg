"""Public interface of the lab for modules (modules/<id>/lab.py and helper files in the module folder).

Modules import from nlglab only what is listed in modules_schema.ALLOWED_LAB_IMPORTS; the calculation helpers come from here.
`__all__` is the interface. Images are numpy arrays (h, w) or (h, w, 3), lengths in pixels (px) unless stated
otherwise. The functions were moved here verbatim from the renderer and the plugins (origin per
function in the comment); the results are bit-identical. New are pixel_grid and require.

The line (Plan 5b, task 5): modkit contains only effect-neutral infrastructure, and no function takes a
values dict of a module (lab/tests/test_modkit.py::test_modkit_takes_no_module_values). This includes
blurring and scale, tables like the GPU's texture filtering, color spaces, randomness, grids, require, the
renderer contracts frame_prepass and PREPASS_KEY, and basic physical building blocks without module values (disk_kernel,
gauss_kernel, convolve_primaries, DIFFRACTION_LAMBDA_UM). The domain logic of an effect lives in the module folder; if
several modules share an effect, it lives in a family package nlglab.effects.* (Sabattier, silver retention). Until Plan
5b, task 5, this file also held the kernels of stars and pinhole (now modules/starburst and modules/pinhole, for
scene_optics via the registry SCENE_OPS), Sabattier and silver retention (nlglab.effects.sabattier,
nlglab.effects.silver) and tinted_density (modules/graduated).

This module imports only numpy, scipy, nlglab.masks and nlglab.output, not even late in a function body. It must
load neither nlglab.plugins nor nlglab.preview, neither on import nor on call: both load the registry of the modules, and
the modules load modkit (otherwise an import cycle).
"""

from __future__ import annotations

import numpy as np
from scipy import ndimage, signal

from .masks import hash12, smoothstep, vnoise
from .output import SRGB_TO_XYZ

__all__ = [
    "bilinear", "blur", "blur_downscaled", "convolve_primaries", "DIFFRACTION_LAMBDA_UM", "disk_kernel", "downsample",
    "footprint_resize", "frame_prepass", "from_rgb", "gauss_kernel", "half", "hash12", "lerp1d", "Lut3D", "multi_scale",
    "pixel_grid", "PREPASS_KEY", "require", "scene_blur", "smoothstep", "to_rgb", "upsample", "vnoise", "XYZ_TO_RGB",
]


# --- Blurring, downscaling, upscaling -------------------------------------------------------------------------------

def blur(img: np.ndarray, sigma_px: float) -> np.ndarray:
    """Gaussian blur of an image (h, w) with σ = sigma_px pixels, edge `nearest`, always at full resolution.

    Below σ 0.15 px, img comes back unchanged. Counterpart of the engine prepasses (halation_blur), hence without a
    shortcut for large σ; see blur_downscaled.
    """
    # formerly nlglab.preview._blur
    return img if sigma_px < 0.15 else ndimage.gaussian_filter(img, sigma_px, mode="nearest")


def blur_downscaled(img: np.ndarray, sigma_px: float) -> np.ndarray:
    """Gaussian blur of an image (h, w) with σ = sigma_px pixels, edge `nearest`, for the exact path.

    Up to σ 12 px it computes like blur. Above that it downscales the image by f = ⌊σ / 6⌋ (ndimage.zoom, linear),
    blurs there with σ / f and pulls the result back to (h, w). That is faster, but not equal to blur:
    The two compute differently from σ > 12 and therefore stay separate. Below σ 0.15 px, img comes back
    unchanged.
    """
    # formerly nlglab.plugins.optics_film._blur
    if sigma_px < 0.15:
        return img
    if sigma_px > 12:  # compute large kernels on the downscaled image
        f = int(sigma_px // 6)
        small = ndimage.zoom(img, 1.0 / f, order=1)
        small = ndimage.gaussian_filter(small, sigma_px / f, mode="nearest")
        big = ndimage.zoom(small, (img.shape[0] / small.shape[0], img.shape[1] / small.shape[1]), order=1)
        return big[: img.shape[0], : img.shape[1]]
    return ndimage.gaussian_filter(img, sigma_px, mode="nearest")


def _footprint_matrix(n_src: int, n_dst: int) -> np.ndarray:
    """Weights (n_dst, n_src) of footprint_resize along one axis."""
    r = (n_src - 1) / max(n_dst - 1, 1)
    n = max(1, int(np.floor(r + 0.5)))
    c = np.arange(n_dst)[:, None] * r
    lo, hi = np.maximum(c - 0.5 * r, 0.0), np.minimum(c + 0.5 * r, n_src - 1.0)  # footprint inside the image
    pos = lo + (np.arange(n)[None, :] + 0.5) * ((hi - lo) / n)
    i0 = np.floor(pos).astype(int)
    t = pos - i0
    i1 = np.minimum(i0 + 1, n_src - 1)
    m = np.zeros((n_dst, n_src))
    rows = np.broadcast_to(np.arange(n_dst)[:, None], pos.shape)
    np.add.at(m, (rows, i0), (1.0 - t) / n)
    np.add.at(m, (rows, i1), t / n)
    return m


def footprint_resize(img: np.ndarray, oh: int, ow: int) -> np.ndarray:
    """Image (h, w, c) to oh × ow corner to corner (like ndimage.zoom(order=1)), averaged over the footprint.

    Like scene_optics_scale.frag (docs/49 MOD-01): per axis n = round(ratio) linear samples, evenly spread over the
    footprint of the target pixel, ratio = (n_src − 1) / (n_dst − 1); for ratio < 1.5 one sample, like
    ndimage.zoom(order=1). Downscaling then sees every source pixel, so a small lamp keeps its energy wherever it sits.
    """
    return np.einsum("yh,hwc,xw->yxc", _footprint_matrix(img.shape[0], oh), img,
                     _footprint_matrix(img.shape[1], ow))


def scene_blur(img: np.ndarray, sigma_px: float) -> np.ndarray:
    """blur_downscaled per channel of an image (h, w, c); σ in pixels. For the light sources on the scene light.

    Above σ 12 px the image is downscaled with footprint_resize instead of ndimage.zoom (docs/49 MOD-01), like
    the prepass SceneOptics.
    """
    # formerly nlglab.plugins.optics_scene._scene_blur
    if sigma_px > 12:
        f = int(sigma_px // 6)
        h, w = img.shape[:2]
        small = footprint_resize(img, max(1, round(h / f)), max(1, round(w / f)))
        out = []
        for i in range(img.shape[-1]):
            s = ndimage.gaussian_filter(small[..., i], sigma_px / f, mode="nearest")
            out.append(ndimage.zoom(s, (h / s.shape[0], w / s.shape[1]), order=1)[:h, :w])
        return np.stack(out, axis=-1)
    return np.stack([blur_downscaled(img[..., i], sigma_px) for i in range(img.shape[-1])], axis=-1)


def multi_scale(img: np.ndarray, radii_px: list[float], weights: np.ndarray) -> np.ndarray:
    """Σ weights[i] · scene_blur(img, radii_px[i]) for an image (h, w, c); radii (σ) in pixels, weights (n,)."""
    # formerly nlglab.plugins.optics_scene.multi_scale
    out = np.zeros_like(img)
    for r, w in zip(radii_px, weights):
        out += w * scene_blur(img, r)
    return out


def downsample(img: np.ndarray, f: int) -> np.ndarray:
    """Image (h, w) downscaled by the integer factor f: mean per f × f block → (⌈h / f⌉, ⌈w / f⌉).

    Incomplete blocks at the edge are padded with the edge value (`edge`). f = 1 returns img unchanged.
    """
    # formerly nlglab.preview._downsample
    if f == 1:
        return img
    h, w = img.shape
    ph, pw = -h % f, -w % f
    p = np.pad(img, ((0, ph), (0, pw)), mode="edge")
    return p.reshape(p.shape[0] // f, f, p.shape[1] // f, f).mean(axis=(1, 3))


def upsample(img: np.ndarray, f: int, h: int, w: int) -> np.ndarray:
    """Downscaled image (h / f, w / f) back to (h, w) bilinearly, pixel centers like GPU filtering.

    f = 1 only crops to (h, w).
    """
    # formerly nlglab.preview._upsample
    if f == 1:
        return img[:h, :w]
    # Pixel centers like GPU filtering: target pixel (y + 0.5) / f − 0.5 in the small image
    ys = np.clip((np.arange(h) + 0.5) / f - 0.5, 0, img.shape[0] - 1)
    xs = np.clip((np.arange(w) + 0.5) / f - 0.5, 0, img.shape[1] - 1)
    return ndimage.map_coordinates(img, np.meshgrid(ys, xs, indexing="ij"), order=1, mode="nearest")


# --- Tables like the GPU's texture filtering ------------------------------------------------------------------------

def half(x) -> np.ndarray:
    """x as a float16 array (storage format of the baked tables)."""
    # formerly nlglab.preview.half
    return np.asarray(x, dtype=np.float16)


def lerp1d(table: np.ndarray, t: np.ndarray) -> np.ndarray:
    """Linear lookup of a table (N,) at t in 0 … 1 (clamped, sample points spread over 0 … 1) → float32.

    t of any shape; the result has the shape of t.
    """
    # formerly nlglab.preview.lerp1d
    n = table.shape[-1]
    pos = np.clip(t, 0.0, 1.0) * (n - 1)
    i0 = np.minimum(pos.astype(np.int32), n - 2)
    f = (pos - i0).astype(np.float32)
    tab = table if table.dtype == np.float32 else table.astype(np.float32)
    return tab[i0] * (1 - f) + tab[i0 + 1] * f


def bilinear(table: np.ndarray, y: np.ndarray, x: np.ndarray, block: np.ndarray | None = None) -> np.ndarray:
    """Bilinear lookup of table (B, H, W) or (H, W) at y, x in 0 … 1 (clamped) → float32 in the shape of y.

    block (int, shape of y) selects the sub-table per value, without block the first.
    """
    # formerly nlglab.preview.bilinear
    tab = (table if table.dtype == np.float32 else table.astype(np.float32)).reshape(-1, table.shape[-2], table.shape[-1])
    _, h, w = tab.shape
    b = np.zeros(y.shape, np.int32) if block is None else block
    py, px = np.clip(y, 0, 1) * (h - 1), np.clip(x, 0, 1) * (w - 1)
    y0, x0 = np.minimum(py.astype(np.int32), h - 2), np.minimum(px.astype(np.int32), w - 2)
    fy, fx = (py - y0).astype(np.float32), (px - x0).astype(np.float32)
    v00, v01 = tab[b, y0, x0], tab[b, y0, x0 + 1]
    v10, v11 = tab[b, y0 + 1, x0], tab[b, y0 + 1, x0 + 1]
    return (v00 * (1 - fx) + v01 * fx) * (1 - fy) + (v10 * (1 - fx) + v11 * fx) * fy


class Lut3D:
    """3D table(s) with 4 channels for fast lookups: entries read as complex128 (= 4 × float32).

    lut: (D, H, W, 4) or (B, D, H, W, 4). Call lut3d(z, y, x, block) with z, y, x (N,) in 0 … 1 → (N, 4) float32.
    """

    # formerly nlglab.preview.Lut3D

    def __init__(self, lut: np.ndarray):
        tab = np.ascontiguousarray(lut, dtype=np.float32)
        if tab.ndim == 4:
            tab = tab[None]
        if tab.shape[-1] != 4:
            raise ValueError("Lut3D expects 4 channels.")
        self.shape = tab.shape[:4]
        self.flat = tab.reshape(-1, 4).view(np.complex128).ravel()

    def __call__(self, z: np.ndarray, y: np.ndarray, x: np.ndarray, block: np.ndarray | None = None) -> np.ndarray:
        """Trilinear like the GPU's texture filtering; z, y, x in 0 … 1 (clamped) → (N, 4) float32."""
        nb, d, h, w = self.shape
        idx = []
        for t, n in ((z, d), (y, h), (x, w)):
            p = np.clip(t, 0.0, 1.0).astype(np.float32) * np.float32(n - 1)
            i0 = np.minimum(p.astype(np.int32), n - 2)
            idx.append((i0, (p - i0)[:, None]))
        (z0, fz), (y0, fy), (x0, fx) = idx
        base = (z0 * h + y0) * w + x0
        if block is not None:
            base += block.astype(np.int32) * (d * h * w)
        sz = h * w
        f = self.flat

        def pair(o):
            a0 = f[base + o].view(np.float32).reshape(-1, 4)
            a1 = f[base + o + 1].view(np.float32).reshape(-1, 4)
            return a0 + (a1 - a0) * fx

        c00, c01, c10, c11 = pair(0), pair(w), pair(sz), pair(sz + w)
        c0 = c00 + (c01 - c00) * fy
        c1 = c10 + (c11 - c10) * fy
        return c0 + (c1 - c0) * fz


# --- Color spaces ---------------------------------------------------------------------------------------------------

# XYZ → linear RGB (sRGB primaries) of the optics plugins and blurs, inverse of nlglab.output.SRGB_TO_XYZ
# (formerly nlglab.plugins.optics_special.XYZ_TO_RGB; the modules starburst and scene_optics use it from here)
XYZ_TO_RGB = np.linalg.inv(np.asarray(SRGB_TO_XYZ))


def to_rgb(xyz: np.ndarray) -> np.ndarray:
    """XYZ (..., 3) → linear RGB (..., 3) of the optics plugins (sRGB primaries) for the blurs."""
    # formerly nlglab.preview._to_rgb
    return xyz @ XYZ_TO_RGB.T


def from_rgb(rgb: np.ndarray) -> np.ndarray:
    """Linear RGB (..., 3) → XYZ (..., 3), inverse of to_rgb."""
    # formerly nlglab.preview._from_rgb
    return rgb @ np.linalg.inv(XYZ_TO_RGB).T


# Storage of the per-frame prepasses (frame_prepass) in the renderer's state; render removes them at the end (also on abort)
PREPASS_KEY = "_prepass"


def frame_prepass(u: dict, key: str, make):
    """Per-frame prepass like in the engine: the first call per frame number (u["frame"]) computes make() and stores the
    result under state[PREPASS_KEY][key]; every further call with the same frame number gets this image
    back. This way the neutral reference of the strength (gray reference, after the main pass in the same render) reads the prepass
    of the main image, like neutral_color in the shader reads the prepass textures. The renderer removes state[PREPASS_KEY] at the
    end of every render (also on abort): no image gets the prepass of an earlier one, and nothing stays in memory.
    Without state or frame (call outside the renderer) always make(). key: module id or <module-id>.<name>."""
    state, frame = u.get("state"), u.get("frame")
    if state is None or frame is None:
        return make()
    store = state.setdefault(PREPASS_KEY, {})
    cached = store.get(key)
    if cached is not None and cached[0] == frame:
        return cached[1]
    value = make()
    store[key] = (frame, value)
    return value


# --- Diffraction optics: basic building blocks (13, §3.4 and §3.8) --------------------------------------------------
# Kernels without the values of a module, used by the modules starburst and pinhole (whose kernels have lived in the
# module folder since Plan 5b, task 5). Formerly nlglab.plugins.optics_special, bodies verbatim.

DIFFRACTION_LAMBDA_UM = np.array([0.610, 0.550, 0.465])  # effective wavelengths of the primaries R, G, B


def _kernel_grid(half: int) -> tuple[np.ndarray, np.ndarray]:
    # formerly nlglab.plugins.optics_special._grid
    ax = np.arange(-half, half + 1, dtype=float)
    return np.meshgrid(ax, ax)


def disk_kernel(radius_px: float) -> np.ndarray:
    """Uniform disk with a soft edge (area fraction per pixel approximated), sum 1."""
    r = max(radius_px, 0.5)
    half = int(np.ceil(r)) + 1
    x, y = _kernel_grid(half)
    k = np.clip(r + 0.5 - np.hypot(x, y), 0.0, 1.0)
    return k / k.sum()


def gauss_kernel(sigma_px: float) -> np.ndarray:
    """Gaussian kernel with σ = sigma_px pixels (at least 0.3), sum 1."""
    half = int(np.ceil(4 * max(sigma_px, 0.3))) + 1
    x, y = _kernel_grid(half)
    k = np.exp(-0.5 * (x * x + y * y) / max(sigma_px, 0.3) ** 2)
    return k / k.sum()


def convolve_primaries(img: np.ndarray, kernels: list[np.ndarray]) -> np.ndarray:
    """Convolve scene light (XYZ) per RGB primary with its own kernel (FFT), edges mirrored."""
    # formerly nlglab.plugins.optics_special.convolve
    rgb = img @ XYZ_TO_RGB.T
    return _convolve_channels(rgb, kernels) @ np.linalg.inv(XYZ_TO_RGB).T


def _convolve_channels(img: np.ndarray, kernels: list[np.ndarray]) -> np.ndarray:
    out = np.empty_like(img)
    for i, k in enumerate(kernels):
        pad = k.shape[0] // 2
        padded = np.pad(img[..., i], pad, mode="reflect") if pad < min(img.shape[:2]) else np.pad(img[..., i], pad, mode="edge")
        out[..., i] = signal.fftconvolve(padded, k, mode="same")[pad:-pad or None, pad:-pad or None]
    return out


# --- Image grid and values of the modules ---------------------------------------------------------------------------

def pixel_grid(h: int, w: int) -> tuple[np.ndarray, np.ndarray]:
    """Grid of an image h × w like in the shader → (p, px), both (h, w, 2) float64, order (x, y).

    px: pixel centers (x + 0.5, y + 0.5) in pixels; p: position in the image in uv (px / (w, h), center 0.5).
    """
    yy, xx = np.mgrid[0:h, 0:w]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / np.array([w, h], dtype=float), px


def require(u: dict, *names: str, module: str) -> None:
    """Checks that u contains all names; otherwise KeyError with module and name.

    For image data from FRAME_KEYS (width, height, um_per_px …) that the caller of apply_hook must supply.
    """
    for name in names:
        if name not in u:
            raise KeyError(f"Module {module}: value {name} is missing (frame entry from FRAME_KEYS?)")
