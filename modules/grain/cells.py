"""Film grain of the app without a grain image (docs/11 §3.1, docs/39 P4): mirror image of engine/shaders/film_common.glsl.

The density of a pixel arises from the developed grains of its cell. There is no prefabricated
grain image that is laid over the photo. Per color layer k and sub-layer s (coarse, fine):

- Parent points of the clumps: intensity λ = D_s,max / (m_s · n) per µm². For clumps of one pixel or more (σ ≥ L) the
  intensity comes from a coarse grid (edge length C = √(4π) · σ) with a Poisson number per grid cell, softly blended between the
  four nearest cells; the variance is preserved in the process. Smaller clumps: independent per pixel, with the
  variance that the blurring of the parent points leaves over (clump_var).
- Developed grains per pixel: Poisson(n · p · parents) with p = D_s / D_s,max from the density of the pixel.
- Density = grains · m_s / pixel area; for dye clouds larger than ¼ pixel a Gaussian mean over the neighboring cells
  (up to 5 × 5), whose grains are counted with the same probability p.

Randomness: counter-based hash from cell, layer, sub-layer and image number (lowbias32), in uint32 like on the GPU.
The computation runs in float32 like in the shader. The expected value of the density is the density from the development.
"""

from __future__ import annotations

import math

import numpy as np

SMALL_CLOUD_PX = 0.75  # smaller clouds: one cell with the variance of the 3×3 averaging instead of 3×3 cells (speed)
KNUTH_MAX = 10.0  # below: Poisson after Knuth, above: normal approximation
KNUTH_STEPS = 40
CLUMP_CELL = math.sqrt(4.0 * math.pi)  # edge length of the clump grid in σ_clump
U32 = np.uint32


def _u(x):
    return np.asarray(x).astype(np.int64).astype(np.uint64).astype(U32) if np.asarray(x).dtype != U32 else np.asarray(x)


def hash32(x: np.ndarray) -> np.ndarray:
    """lowbias32 (Wellons) auf uint32."""
    with np.errstate(over="ignore"):
        x = _u(x).copy()
        x ^= x >> U32(16)
        x *= U32(0x7FEB352D)
        x ^= x >> U32(15)
        x *= U32(0x846CA68B)
        x ^= x >> U32(16)
    return x


def cell_key(ix, iy, stream: int) -> np.ndarray:
    """Start value of a cell; stream combines layer, sub-layer, purpose and image number."""
    with np.errstate(over="ignore"):
        a = _u(np.asarray(ix, dtype=np.int64) & 0xFFFFFFFF) * U32(1597334677)
        b = _u(np.asarray(iy, dtype=np.int64) & 0xFFFFFFFF) * U32(3812015801)
        return hash32(a ^ b ^ hash32(np.asarray(stream & 0xFFFFFFFF, dtype=np.int64)))


def next_u(state: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """Next state and a uniform number in (0, 1] as float32 (1 only through rounding)."""
    with np.errstate(over="ignore"):
        state = hash32(state + U32(0x9E3779B9))
    u = ((state >> U32(8)).astype(np.float32) + np.float32(0.5)) * np.float32(1.0 / 16777216.0)
    return state, u


def poisson(mean: np.ndarray, state: np.ndarray) -> np.ndarray:
    """Poisson number per element; the same random sequence as in the shader (monotonic in the mean)."""
    mean = np.maximum(np.asarray(mean, dtype=np.float32), np.float32(0.0))
    small = mean < np.float32(KNUTH_MAX)
    # Normal approximation (Box-Muller, first number)
    s1, u1 = next_u(state)
    s2, u2 = next_u(s1)
    z = np.sqrt(np.float32(-2.0) * np.log(u1)) * np.cos(np.float32(2.0 * math.pi) * u2)
    big = np.maximum(np.floor(mean + np.sqrt(mean) * z + np.float32(0.5)), np.float32(0.0))
    # Knuth: product of uniform numbers until below e^(−μ)
    limit = np.exp(-mean)
    prod = np.ones_like(mean)
    count = np.zeros_like(mean)
    s = state
    for _ in range(KNUTH_STEPS):
        s, u = next_u(s)
        prod = prod * u
        alive = prod > limit
        if not np.any(alive & small):
            break
        count = count + alive.astype(np.float32)
    return np.where(small, count, big).astype(np.float32)


def coarse_share(d: np.ndarray, low: float, high: float, scale: float, reversal: bool) -> np.ndarray:
    """Share of the coarse sub-layer in the density (like Grain.split)."""
    e = np.exp(-np.maximum(d, np.float32(0.0)) / np.float32(scale))
    return np.float32(high) + np.float32(low - high) * ((np.float32(1.0) - e) if reversal else e)


def stream_id(layer: int, sub: int, purpose: int, frame: int) -> int:
    return (frame * 64 + layer * 8 + sub * 2 + purpose + 1) & 0xFFFFFFFF


def clump_var(sig_px: float) -> float:
    """Share of the variance that remains per pixel after blurring the parent points (σ in pixels): Σw² of a
    normalized discrete Gaussian kernel (7 × 7). Up to ¼ pixel no blurring."""
    if sig_px <= 0.25:
        return 1.0
    w = [math.exp(-0.5 * i * i / (sig_px * sig_px)) for i in range(-3, 4)]
    one = sum(x * x for x in w) / sum(w) ** 2
    return one * one


def _white_parents(cx, cy, lam: float, um: float, v: float, stream: int) -> np.ndarray:
    """Parents independent per pixel: Poisson, with smoothed clumps (v < 1) normal with reduced variance."""
    mean = np.float32(lam) * np.float32(um * um)
    key = cell_key(cx, cy, stream)
    if v >= 1.0:
        return poisson(np.full(np.shape(cx), mean, np.float32), key)
    s1, u1 = next_u(key)
    _s2, u2 = next_u(s1)
    z = np.sqrt(np.float32(-2.0) * np.log(u1)) * np.cos(np.float32(2.0 * math.pi) * u2)
    return np.maximum(mean + np.sqrt(np.float32(v) * mean) * z, np.float32(0.0))


def _parents(cx: np.ndarray, cy: np.ndarray, lam: float, um: float, clump_um: float, stream: int) -> np.ndarray:
    """Parent points per pixel (expectation λ · L²) at the pixel location (cx, cy) in pixels."""
    area = np.float32(um * um)
    if clump_um < um:  # clumps smaller than a pixel: independent per pixel
        return _white_parents(cx, cy, lam, um, clump_var(clump_um / um), stream)
    # Clump grid (edge C = √(4π) · σ ≥ 3.5 pixels): intensity per coarse cell, softly blended, variance preserved
    c_um = np.float32(CLUMP_CELL * clump_um)
    g = (cx.astype(np.float32) + np.float32(0.5)) * np.float32(um) / c_um - np.float32(0.5)
    h = (cy.astype(np.float32) + np.float32(0.5)) * np.float32(um) / c_um - np.float32(0.5)
    gx0, gy0 = np.floor(g), np.floor(h)
    tx, ty = g - gx0, h - gy0
    tx = tx * tx * (np.float32(3.0) - np.float32(2.0) * tx)
    ty = ty * ty * (np.float32(3.0) - np.float32(2.0) * ty)
    mean = np.float32(lam) * c_um * c_um
    acc = np.zeros(cx.shape, np.float32)
    w2 = np.zeros(cx.shape, np.float32)
    for j in range(4):
        dx, dy = j & 1, j >> 1
        w = (tx if dx else np.float32(1.0) - tx) * (ty if dy else np.float32(1.0) - ty)
        v = poisson(np.full(cx.shape, mean, np.float32),
                    cell_key(gx0.astype(np.int64) + dx, gy0.astype(np.int64) + dy, stream))
        acc = acc + w * (v - mean)
        w2 = w2 + w * w
    inten = np.float32(lam) + acc / np.sqrt(np.maximum(w2, np.float32(1e-6))) / (c_um * c_um)
    return np.maximum(inten, np.float32(0.0)) * area


SHARED_LAYER = 3  # random stream of the grains that all color layers have in common (layerShare)


def render_layer(d: np.ndarray, x0: int, y0: int, layer: int, p: dict, um: float, frame: int,
                 mix: float = 0.0) -> np.ndarray:
    """Density of a color layer with grain. d: grain-free density (h, w); (x0, y0) origin in the output image.

    p: {"dmax": [coarse, fine], "mass": [coarse, fine] (µm² · D), "n", "clumpUm", "cloudUm",
        "split": [low, high, scale], "reversal"}
    mix: share of the grains from the common stream SHARED_LAYER (0 … 1, docs/11 §3.5). Both parts are counted
    grains with the same mass; their densities λ · (1 − mix) and λ · mix together give the same mean density and
    variance as without the split. The same random numbers in all layers make the common grain
    luminance grain instead of colorful speckle.
    """
    d = np.asarray(d, dtype=np.float32)
    h, w = d.shape
    yy, xx = np.mgrid[0:h, 0:w]
    cx, cy = (xx + x0).astype(np.int64), (yy + y0).astype(np.int64)
    low, high, scale = p["split"]
    share = coarse_share(d, low, high, max(scale, 1e-6), p["reversal"])
    parts = (d * share, d * (np.float32(1.0) - share))
    um = max(float(um), 1e-3)
    area = np.float32(um * um)
    sig = np.float32(p["cloudUm"] / um)
    radius = 0 if sig <= np.float32(0.25) else min(2, int(math.ceil(2.0 * float(sig))))
    small = 0.25 < float(sig) < SMALL_CLOUD_PX
    shrink = np.float32(1.0)
    if small:  # variance of a normalized 3×3 Gaussian averaging: Σw² = (Σw₁²)², here as a factor on the deviation
        w1 = math.exp(-0.5 / float(sig * sig))
        shrink = np.float32((1.0 + 2.0 * w1 * w1) / (1.0 + 2.0 * w1) ** 2)
    clumped = p["clumpUm"] >= um
    v_white = clump_var(p["clumpUm"] / um)
    mix = min(max(float(mix), 0.0), 1.0)
    out = np.zeros_like(d)
    for s in range(2):
        dmax = np.float32(max(p["dmax"][s], 1e-6))
        m = np.float32(max(p["mass"][s], 1e-9))
        n = np.float32(max(p["n"], 1e-3))
        lam_all = float(dmax / (m * n))
        prob = np.clip(parts[s] / dmax, np.float32(0.0), np.float32(1.0))
        out = out + np.maximum(parts[s] - dmax, np.float32(0.0))  # density above D-max is kept without grain
        for lay, frac in ((layer, 1.0 - mix), (SHARED_LAYER, mix)):
            if frac <= 0.0:
                continue
            lam = lam_all * frac
            par = _parents(cx, cy, lam, um, p["clumpUm"], stream_id(lay, s, 0, frame))
            rate = n * prob * par
            if radius == 0:
                cnt = poisson(rate, cell_key(cx, cy, stream_id(lay, s, 1, frame)))
                out = out + cnt * m / area
                continue
            if small:  # cloud smaller than ¾ pixel: one cell, deviation as after the 3×3 averaging
                cnt = poisson(rate, cell_key(cx, cy, stream_id(lay, s, 1, frame)))
                centre = rate if clumped else n * prob * np.float32(lam) * area  # without clumps the parents average out as well
                out = out + np.maximum(centre + (cnt - centre) * shrink, np.float32(0.0)) * m / area
                continue
            acc = np.zeros_like(d)
            wsum = np.float32(0.0)
            for oy in range(-radius, radius + 1):
                for ox in range(-radius, radius + 1):
                    wgt = np.float32(math.exp(-0.5 * (ox * ox + oy * oy) / float(sig * sig)))
                    r = rate
                    if not clumped:  # parents independent per neighboring cell; with clumps the center carries (smooth field)
                        r = n * prob * _white_parents(cx + ox, cy + oy, lam, um, v_white, stream_id(lay, s, 0, frame))
                    cnt = poisson(r, cell_key(cx + ox, cy + oy, stream_id(lay, s, 1, frame)))
                    acc = acc + wgt * cnt
                    wsum = wsum + wgt
            out = out + acc / wsum * m / area
    return out


# --- Characteristics for the app and whole image -------------------------------------------------------------------------

CAL_UM = 3.0  # calibration like Grain._calibrate: 3 µm per pixel, D = 1.0, 48 µm measuring aperture
CAL_SIZE = 256


def rms48(img: np.ndarray, um: float) -> float:
    """RMS granularity with a 48 µm measuring aperture (circular, wrap-around at the edge)."""
    from scipy import ndimage

    r = 24.0 / um
    yy, xx = np.mgrid[-int(r) - 1 : int(r) + 2, -int(r) - 1 : int(r) + 2]
    kern = (xx**2 + yy**2 <= r * r).astype(float)
    kern /= kern.sum()
    return float(ndimage.convolve(np.asarray(img, dtype=float), kern, mode="wrap").std())


def app_params(gr, rounds: int = 2) -> dict:
    """Characteristics of the cell grain from a prepared Grain plugin. The grain masses are recalibrated for this
    method (RMS granularity at D = 1.0 as in the data sheet), at grain size 1 and strength 1."""
    v = gr.values
    mono = bool(v["monochrome"])
    layers = [1] if mono else [0, 1, 2]
    out = []
    for slot, k in enumerate(layers):
        dm = gr.split(np.array([gr.dmax[k]]), k)
        p = {"dmax": [float(dm[0][0]), float(dm[1][0])], "mass": [float(m) for m in gr.mass[k]],
             "n": float(v["clumpSize"]), "clumpUm": float(v["clumpUm"]), "cloudUm": float(v["cloudUm"]),
             "split": [float(v["coarseShareLow"]), float(v["coarseShareHigh"]), float(v["coarseDensityScale"])],
             "reversal": v["process"] == "reversal"}
        target = v["rmsGranularity"] / 1000.0 * v["layerFactors"][("red", "green", "blue")[k]]
        for _ in range(rounds):
            img = render_layer(np.full((CAL_SIZE, CAL_SIZE), 1.0), 0, 0, slot, p, CAL_UM, 0)
            f = (target / max(rms48(img, CAL_UM), 1e-9)) ** 2
            p["mass"] = [m * f for m in p["mass"]]
        out.append({"dmax": p["dmax"], "mass": p["mass"]})
    return {"model": "cells-v1", "monochrome": mono, "layers": out, "n": float(v["clumpSize"]),
            "clumpUm": float(v["clumpUm"]), "cloudUm": float(v["cloudUm"]),
            "split": [float(v["coarseShareLow"]), float(v["coarseShareHigh"]), float(v["coarseDensityScale"])],
            "reversal": v["process"] == "reversal", "sizeFactor": float(v["sizeFactor"]),
            **({"sharedPattern": True} if v["sharedPattern"] and not mono else {})}


def layer_params(g: dict, slot: int, strength: float) -> dict:
    """Values of a layer like in the shader: mass × (strength · grain size)², clumps and clouds × grain size."""
    sf = float(g.get("sizeFactor", 1.0))
    q = (strength * sf) ** 2
    lay = g["layers"][slot]
    return {"dmax": lay["dmax"], "mass": [m * q for m in lay["mass"]], "n": g["n"], "clumpUm": g["clumpUm"] * sf,
            "cloudUm": g["cloudUm"] * sf, "split": g["split"], "reversal": g["reversal"]}


def render(dens: np.ndarray, g: dict, strength: float, um: float, frame: int = 0, x0: int = 0, y0: int = 0) -> np.ndarray:
    """Density (h, w, 3) with grain like in the shader. Monochrome: one silver image from the green density. The 1/√3
    compensation for black and white is included in the strength by the engine (film_pass.cpp); the lab does not do this."""
    if strength <= 0:
        return dens
    out = np.array(dens, dtype=np.float32, copy=True)
    if g["monochrome"]:
        d = render_layer(out[..., 1], x0, y0, 0, layer_params(g, 0, strength), um, frame)
        out[..., :] = d[..., None]
        return out
    shared = bool(g.get("sharedPattern", False))  # adopted black-and-white grain: same grains in every layer
    mix = 0.0 if shared else float(g.get("layerShare", 0.0))  # shared share of the color layers (docs/11 §3.5)
    for i in range(3):
        out[..., i] = render_layer(out[..., i], x0, y0, 0 if shared else i, layer_params(g, i, strength), um, frame,
                                   mix)
    return out
