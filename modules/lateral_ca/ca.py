"""Lateral chromatic aberration as a wavelength-dependent magnification (docs/33 §3.1).

Physics:
- Each wavelength λ is imaged with its own magnification. Displacement of an image point relative to the reference
  wavelength d (587.6 nm): s · D(λ) · ((1 − m) · h · g(h) + m · R), with h image height (corner = 1),
  g(h) = (1 − q) + q · h² (q = 0: pure first-order lateral color after Seidel, proportional to the image height;
  q = 1: third order), m share of a decentered element (fixed horizontal offset across the whole image), R corner
  radius. s is the strength (‰ of the corner radius).
- D(λ) is the dispersion shape in the variable x = 1/λ² (Cauchy 1836):
  single lens D ∝ −(x − x_d) (blue imaged smaller, red larger), achromat D ∝ (x − x_F)(x − x_C) − (x_d − x_F)(x_d − x_C)
  (secondary spectrum: C and F coincide, green deviates), apochromat D ∝ (x − x_F)(x − x_d)(x − x_C)
  (tertiary spectrum). Template: Conrady, Applied Optics and Optical Design (1929), Kingslake, Lens Design
  Fundamentals (1978); own implementation, no glass or lens data.
- Normalization: single lens D(650 nm) − D(450 nm) = 2 (so s corresponds to the earlier red +s / blue −s), achromat
  and apochromat span 2 between 400 and 700 nm. The strength thus sets the visible span, the type the color sequence
  of the fringes.
- Film: each layer sees the scene image smeared over the wavelengths, weighted with light source × sensitivity of the
  layer (× filter). This gives one kernel over D per layer; the exposure of the layer comes from its own image. For
  neutral subjects (and any subject with the same color on both sides of an edge) this is exact.

The engine's photo (module modules/lateral_ca, camera_input = false) and the PreviewRenderer compute the same as
layer_scenes(); spectral_reference() computes per wavelength as a touchstone. The engine's viewfinder
(camera_input = true) uses the same distribution, but samples precomputed on the CPU in steps (2, 4, 8, 16); the lab
does not mirror that, the engine test lens_lateral_ca_viewfinder_matches_photo checks it against the photo. Soft
onset: the share of the lateral color (0 … 1) follows the range of all displacements in pixels, below 0.25 px 0, from
0.5 px 1, smoothstep in between.
"""

from __future__ import annotations

import numpy as np
from scipy import ndimage

from nlglab.modkit import smoothstep

WL = np.arange(380.0, 781.0, 5.0)  # nm, as in layer_response
LAM_F, LAM_D, LAM_C = 486.13, 587.56, 656.27
NB = 32  # intervals of the distribution per layer
MAX_TAPS = 48
# Share of the lateral color at the image point from the range of all displacements (all layers including the d line)
# in pixels: below MIN_SPAN_PX 0 (computes as without), from FULL_SPAN_PX 1, smoothstep in between (like
# LATERAL_CA_MIN_PX/LATERAL_CA_FULL_PX in the shader)
MIN_SPAN_PX = 0.25
FULL_SPAN_PX = 0.5
WEIGHT_FLOOR = 1e-3  # wavelengths with less than this share of the maximum do not count toward the range of the kernel
# Cap for displaced light (like LATERAL_CA_CAP_REF/LATERAL_CA_CAP_KNEE in the shader): a sample whose Y lies above
# ref = max(Y of the image point, CAP_REF) is lowered to ref + e·K/(e + K) at the same color (e = Y − ref).
# Downward likewise: if a sample lies more than CAP_REF below Y of the image point (only possible for image points
# brighter than white), the shortfall d beyond that is limited to d·K/(d + K); the gap is filled with the color of
# the image point.
CAP_REF = 1.0
CAP_KNEE = 1.0


def _x(lam):
    return (1000.0 / np.asarray(lam, float)) ** 2


def dispersion(kind: int, wl: np.ndarray = WL) -> np.ndarray:
    """D(λ) relative to d (D(d) = 0), normalized (see module)."""
    xf, xd, xc = _x(LAM_F), _x(LAM_D), _x(LAM_C)

    def raw(lam):
        x = _x(lam)
        if kind == 0:
            return -(x - xd)
        if kind == 1:
            return (x - xf) * (x - xc) - (xd - xf) * (xd - xc)
        return (x - xf) * (x - xd) * (x - xc)

    if kind == 0:
        scale = 2.0 / (raw(650.0) - raw(450.0))
    else:
        grid = np.arange(400.0, 700.1, 1.0)
        r = raw(grid)
        scale = 2.0 / (r.max() - r.min())
    return raw(wl) * scale


def kernels(weights: np.ndarray, kind: int) -> tuple[np.ndarray, np.ndarray, np.ndarray, np.ndarray]:
    """Distribution per layer over t = (D − lo)/(hi − lo): (cdf (3, NB + 1) from 0 to 1, mom (3, NB + 1), lo (3,),
    hi (3,)). cdf[j] is the share of the layer with t ≤ j/NB, mom[j] the sum of share · t above it (first moment);
    linear in between. A sample over [t₀, t₁] lies at the centroid (mom(t₁) − mom(t₀)) / (cdf(t₁) − cdf(t₀)).
    weights: (81, 3) light source × sensitivity per layer."""
    d = dispersion(int(kind))
    w = np.maximum(np.asarray(weights, float), 0.0)
    cdf = np.zeros((3, NB + 1))
    mom = np.zeros((3, NB + 1))
    lo, hi = np.zeros(3), np.ones(3) * 1e-6
    for l in range(3):
        wl_ = w[:, l]
        sel = wl_ > WEIGHT_FLOOR * max(wl_.max(), 1e-30)
        if not sel.any():
            cdf[l] = np.linspace(0.0, 1.0, NB + 1)
            mom[l] = 0.5 * cdf[l] ** 2
            continue
        a, b = d[sel].min(), d[sel].max()
        if b - a < 1e-6:
            b = a + 1e-6
        lo[l], hi[l] = a, b
        t = (d[sel] - a) / (b - a)
        idx = np.clip(np.floor(t * NB).astype(int), 0, NB - 1)
        mass, first = np.zeros(NB), np.zeros(NB)
        np.add.at(mass, idx, wl_[sel])
        np.add.at(first, idx, wl_[sel] * t)
        total = mass.sum()
        cdf[l, 1:] = np.cumsum(mass) / total
        mom[l, 1:] = np.cumsum(first) / total
    return cdf, mom, lo, hi


def plate_mix(weights: np.ndarray, amount: float, plate_w: np.ndarray) -> np.ndarray:
    """Wet plate (modules/collodion): one emulsion, so one image. Each layer (81, 3) moves by amount (0 … 1) from its own
    distribution to that of the plate, the shares of the three layers by plate_w. Like ca_plate in engine.cpp."""
    w = np.maximum(np.asarray(weights, float), 0.0)
    w = w / np.maximum(w.sum(axis=0), 1e-30)
    return w + ((w @ np.asarray(plate_w, float))[:, None] - w) * float(amount)


def displacement(h: int, w: int, strength: float, center: float, profile: float) -> np.ndarray:
    """Displacement in uv per pixel at D = 1: (h, w, 2) as (Δu, Δv). As in the shader."""
    ts = np.array([w, h], float)
    asp = ts / ts.max()
    y, x = np.mgrid[0:h, 0:w]
    p = np.stack([(x + 0.5) / w, (y + 0.5) / h], axis=-1)
    d = (p - 0.5) * asp
    r_corner = np.linalg.norm(0.5 * asp)
    hh = np.linalg.norm(d, axis=-1) / r_corner
    g = (1.0 - profile) + profile * hh * hh
    s = strength * 1e-3
    v = s * (1.0 - center) * (p - 0.5) * g[..., None]
    v = v + s * center * np.array([r_corner / asp[0], 0.0])
    return v


def sample(img: np.ndarray, uv: np.ndarray) -> np.ndarray:
    """Bilinear at uv (h, w, 2), edge extended (like textureLod with CLAMP_TO_EDGE)."""
    h, w = img.shape[:2]
    cx = uv[..., 0] * w - 0.5
    cy = uv[..., 1] * h - 0.5
    out = np.empty(uv.shape[:2] + img.shape[2:], dtype=np.float64)
    if img.ndim == 2:
        return ndimage.map_coordinates(img, [cy, cx], order=1, mode="nearest")
    for c in range(img.shape[2]):
        out[..., c] = ndimage.map_coordinates(img[..., c], [cy, cx], order=1, mode="nearest")
    return out


def cap(s: np.ndarray, ref: np.ndarray, s0: np.ndarray) -> np.ndarray:
    """Softly lower samples s (n, 3) with Y above ref (n,) to at most ref + CAP_KNEE, color stays. Softly raise samples
    more than CAP_REF below Y of the image point s0 (n, 3) to at most CAP_REF + CAP_KNEE below it, with the color of
    s0."""
    y = np.maximum(s[:, 1], 1e-12)
    e = np.maximum(y - ref, 0.0)
    yn = np.where(y > ref, ref + e * CAP_KNEE / (e + CAP_KNEE), y)
    out = s * (yn / y)[:, None]
    d = np.maximum(s0[:, 1] - s[:, 1] - CAP_REF, 0.0)
    lift = d - d * CAP_KNEE / (d + CAP_KNEE)
    return out + s0 * (lift / np.maximum(s0[:, 1], 1e-12))[:, None]


def taps(span_px: np.ndarray) -> np.ndarray:
    """Number of samples per pixel by the photo rule: at most 1 px spacing, 2 … MAX_TAPS (as in the photo path of the
    shader; the viewfinder uses precomputed steps, see module)."""
    return np.clip(np.ceil(span_px).astype(int) + 1, 2, MAX_TAPS)


def cdf_at(cdf: np.ndarray, t: np.ndarray) -> np.ndarray:
    """Distribution of a layer at t ∈ [0, 1], linear between the support points."""
    pos = np.clip(t, 0.0, 1.0) * NB
    i0 = np.clip(np.floor(pos).astype(int), 0, NB - 1)
    fr = pos - i0
    return cdf[i0] * (1.0 - fr) + cdf[i0 + 1] * fr


def layer_scenes(scene: np.ndarray, weights: np.ndarray, strength: float, kind: int, center: float,
                 profile: float) -> list[np.ndarray]:
    """Scene (h, w, 3) per layer with lateral color, like the shader: n samples along the displacement, weight = share
    of the layer in the interval [i/n, (i + 1)/n], position at the centroid of that share. n per pixel from the span
    in pixels. Soft onset: the share of the lateral color (0 … 1, smoothstep between MIN_SPAN_PX and FULL_SPAN_PX)
    follows the range of all displacements in pixels; at 0 the pixel computes as without."""
    h, w = scene.shape[:2]
    cdf, mom, lo, hi = kernels(weights, kind)
    v = displacement(h, w, strength, center, profile)
    y, x = np.mgrid[0:h, 0:w]
    p = np.stack([(x + 0.5) / w, (y + 0.5) / h], axis=-1)
    vpx = np.linalg.norm(v * np.array([w, h]), axis=-1)
    extent = max(hi.max(), 0.0) - min(lo.min(), 0.0)
    blend = smoothstep((vpx * extent - MIN_SPAN_PX) / (FULL_SPAN_PX - MIN_SPAN_PX))
    plain = blend <= 0.0
    ref_all = np.maximum(scene[..., 1], CAP_REF)
    out = []
    for l in range(3):
        n = taps(vpx * (hi[l] - lo[l]))
        acc = np.zeros_like(scene, dtype=np.float64)
        for nn in np.unique(n[~plain]):
            sel = (n == nn) & ~plain
            ps, vs, ref, s0 = p[sel], v[sel], ref_all[sel], scene[sel]
            a = np.zeros((len(ps), 3))
            for i in range(nn):
                t0, t1 = np.array(i / nn), np.array((i + 1) / nn)
                wt = float(cdf_at(cdf[l], t1) - cdf_at(cdf[l], t0))
                if wt <= 1e-9:
                    continue
                tc = float(cdf_at(mom[l], t1) - cdf_at(mom[l], t0)) / wt  # centroid in the interval
                u = lo[l] + (hi[l] - lo[l]) * tc
                a += wt * cap(sample(scene, (ps - u * vs)[None])[0], ref, s0)
            acc[sel] = a
        acc[plain] = scene[plain]
        acc = scene + blend[..., None] * (acc - scene)
        out.append(acc)
    return out


def spectral_reference(radiance: np.ndarray, weights: np.ndarray, strength: float, kind: int, center: float,
                       profile: float) -> np.ndarray:
    """Touchstone: exposure per layer (h, w, 3), displaced per wavelength. radiance: (h, w, 81) spectral radiance of
    the scene (without light source, which is contained in weights)."""
    h, w = radiance.shape[:2]
    d = dispersion(int(kind))
    v = displacement(h, w, strength, center, profile)
    y, x = np.mgrid[0:h, 0:w]
    p = np.stack([(x + 0.5) / w, (y + 0.5) / h], axis=-1)
    out = np.zeros((h, w, 3))
    for i in range(len(WL)):
        if not np.any(weights[i] > 0):
            continue
        img = sample(radiance[..., i], p - d[i] * v)
        out += img[..., None] * np.asarray(weights[i])[None, None, :]
    return out
