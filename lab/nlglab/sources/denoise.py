"""Denoising of the raw stage (04 §3, rule 5b in raw.py) – reference for `engine/src/develop/denoise.*`.

On the demosaicked camera RGB after highlight reconstruction, before the opcode gains (the noise model applies
to the unamplified signal):

1. **Noise model** per color: variance = S · x + O (x linear 0 … 1). From NoiseProfile (51041): one pair for all
   colors, three pairs (R, G, B) or four pairs per Bayer position (green = mean of the two green positions).
   Without NoiseProfile: S = 0, O from the median of the finest detail level of the channel (MAD / 0.6745 / σ₁)².
2. **Variance stabilization** (generalized Anscombe transform): z = 2/S · √(S x + 3/8 S² + O), for S = 0
   z = x / √O. After that the noise has a standard deviation of about 1.
3. **Opponent colors** (orthonormal): Y = (z₀ + z₁ + z₂)/√3, C₁ = (z₀ − z₂)/√2, C₂ = (z₀ − 2 z₁ + z₂)/√6.
4. **À-trous wavelets** with the B3 spline kernel [1, 4, 6, 4, 1]/16: four levels (hole spacing 1, 2, 4, 8), for color
   at night seven (up to 64, blotches up to about 128 px, rule 5c). Edge mirrored without duplication.
   Detail d_l = c_{l−1} − c_l.
5. **Soft threshold** d' = sign(d) · max(|d| − t_l, 0), t_l = k · σ_l · s with σ_l the standard deviation of white noise per
   level (SIGMA), k = 1 for Y and 2 for color, s = min(1, MAD(d₁)/(0.6745 · σ₁)): if the image is less noisy than
   the model (demosaicing, pre-denoised camera images), the threshold becomes smaller, never larger.
5a. **Color, edge-guided**: color noise after demosaicing is coarse-grained (correlated over 2 … 8 px); the
   thresholds for white noise are too small for that on the coarse levels. For C₁ and C₂ therefore, from level 1 on,
   t'_l = max(t_l, k · min(median|d_l| / 0.6745, NOISE_CAP)) applies, the median taken from the detail level itself over every second
   row and column. NOISE_CAP = 1: after stabilization the noise has a standard deviation of 1 according to the model, a
   detail level cannot carry more noise than that, the rest is image content (otherwise color differences of low-noise images would
   be lost). So that the color is not dragged across edges (dark branches in front of bright sky would otherwise turn cyan),
   an edge measure from the already denoised brightness Ŷ weights: e_l = largest difference |Ŷ(p + a) − Ŷ(p − a)|
   horizontally and vertically over the distances a = 1, 2, …, 2^l (edge mirrored). The threshold is
   t_l + (t'_l − t_l) / (1 + (e_l / EDGE)²): in flat areas practically t'_l, at edges t_l. Ŷ is already finished
   when the color is processed, so an intermediate buffer is not needed.
5c. **Night** (reintroduced on 2026-11-15): at a very low signal-to-noise ratio (face of the front camera,
   SNR about 1.5) the color with k = 2 remains as confetti; the noise model is right, the color is just denoised too weakly,
   and the film curve amplifies the remainder. A weight w per image (`night_weight`) arises from the median of the
   signal and the noise model, i.e. only from the NoiseProfile (docs/39 P21 R5). It blends the strength of the color from
   k = 2 to k = 8 (STRENGTH_NIGHT); the brightness stays at k = 1, so it is not denoised more strongly at night. The
   upper limit of the noise measure of the color rises from 1 to 6 (NOISE_CAP_NIGHT), likewise blended with w. The color
   runs over seven levels (hole spacing up to 64); levels 4 to 6 treat the threshold like levels 1 … 3 according to
   rule 5a, times w. At w = 0 their threshold is 0, so the detail is fully preserved: day images stay unchanged.
   The edge measure still comes only from the finished Ŷ (P21 R1). There is no guided filter and no weights per
   pixel pair (R2, R3).
5d. **White balance first** (2026-11-16): the opponent colors arise on x / n (n = AsShotNeutral) with a
   common noise model for all colors (mean of S/n and O/n²). Then neutral is C₁ = C₂ = 0 at every brightness.
   Before, even a bright neutral area had large color values in the camera RGB, and the night level (5c) carried them
   up to 128 px into dark neighboring areas: green shoulders in front of a bright wall (front camera). The night weight still comes
   from the unbalanced image and the model for green.
5e. **Medians on a sample** (2026-11-18): noise measure (MAD), median of the signal for the night weight and
   the median of the detail level per color level run over every q-th row and column instead of the whole image.
   q = max(1, isqrt(H·W // 262144)), i.e. so large that at least 262,144 values remain; below about 1 MP q = 1.
   The color levels take max(2, q), so at least the previous step size. The median deviates from that over all
   values only by fractions of a percent (12 MP noise image: 0.003 %). The engine takes the same sample.
6. Back: coarse part + Σ d', inverse opponent colors, inverse stabilization x = ((S z / 2)² − 1/8 S² − O) / S (z < 0 → 0;
   asymptotically unbiased inverse after Anscombe 1948)
   or x = z · √O; negative values → 0.
"""

from __future__ import annotations

import math

import numpy as np

from ..masks import smoothstep

KERNEL = np.array([1.0, 4.0, 6.0, 4.0, 1.0]) / 16.0
SIGMA = (0.8907963103, 0.2006638510, 0.0855075048, 0.0412174444, 0.0204249666, 0.0101897592, 0.0050920467)  # white noise, standard deviation 1, per level
LEVELS = 4  # brightness
LEVELS_COLOR = 7  # color at night (rule 5c): hole spacing up to 64, blotches up to about 128 px; by day 4 levels
STRENGTH = (1.0, 2.0, 2.0)  # Y, C1, C2
STRENGTH_NIGHT = (1.0, 8.0, 8.0)  # Y, C1, C2 at a low signal-to-noise ratio (rule 5c): only the color stronger
SNR_NIGHT = (2.0, 8.0)  # median SNR at which the night weight becomes 1 or 0
MEDIAN_SAMPLES = 262144  # minimum number of values of the sample for each median; below that q = 1 (all values)
NOISE_CAP = 1.0  # upper limit of the noise measure from the median (standard deviation after stabilization)
NOISE_CAP_NIGHT = 6.0  # the same upper limit of the color at night weight 1 (rule 5c), blended in between
EDGE = 2.0  # edge measure of the brightness at which the color gets only half of the additional threshold
SQ2, SQ3, SQ6 = np.sqrt(2.0), np.sqrt(3.0), np.sqrt(6.0)


def noise_model(tags: dict, pattern: np.ndarray) -> list[tuple[float, float]] | None:
    """(S, O) per color R, G, B from NoiseProfile, otherwise None."""
    v = tags.get(51041)
    if not v:
        return None
    pairs = [(float(v[2 * i]), float(v[2 * i + 1])) for i in range(len(v) // 2)]
    if len(pairs) == 1:
        return pairs * 3
    if len(pairs) == 4:  # per Bayer position, order of the pattern
        by_color = {c: [pairs[i] for i in range(4) if pattern.ravel()[i] == c] for c in range(3)}
        return [tuple(np.mean(by_color[c], axis=0)) for c in range(3)]
    if len(pairs) >= 3:
        return pairs[:3]
    return None


def _smooth(a: np.ndarray, step: int) -> np.ndarray:
    """B3 kernel with hole spacing step, first vertical, then horizontal; edge mirrored (reflect)."""
    pad = 2 * step
    out = np.zeros_like(a)
    p = np.pad(a, ((pad, pad), (0, 0)), mode="reflect")
    for k in range(5):
        out += KERNEL[k] * p[k * step : k * step + a.shape[0], :]
    p = np.pad(out, ((0, 0), (pad, pad)), mode="reflect")
    res = np.zeros_like(a)
    for k in range(5):
        res += KERNEL[k] * p[:, k * step : k * step + a.shape[1]]
    return res


def sample_step(shape) -> int:
    """Step size q of the sample: every q-th row and column, starting at 0. q is so large that at least
    MEDIAN_SAMPLES values remain (q = 1 for images below about 1 MP)."""
    return max(1, math.isqrt(int(shape[0]) * int(shape[1]) // MEDIAN_SAMPLES))


def _mad_sigma1(plane: np.ndarray) -> float:
    d1 = plane - _smooth(plane, 1)
    q = sample_step(plane.shape)
    return float(np.median(np.abs(d1[::q, ::q]))) / 0.6745 / SIGMA[0]


def _edge(y: np.ndarray, lev: int) -> np.ndarray:
    """Edge measure of rule 5a: per pixel the largest difference |y(p + a) − y(p − a)|, horizontally and vertically, for a = 1, 2, … 2^lev (edge mirrored)."""
    e = np.zeros_like(y)
    for j in range(lev + 1):
        a = 2 ** j
        p = np.pad(y, a, mode="reflect")
        h, w = y.shape
        gx = np.abs(p[a : a + h, 2 * a : 2 * a + w] - p[a : a + h, 0:w])
        gy = np.abs(p[2 * a : 2 * a + h, a : a + w] - p[0:h, a : a + w])
        e = np.maximum(e, np.maximum(gx, gy))
    return e


def night_weight(rgb: np.ndarray, model: list[tuple[float, float]]) -> float:
    """Rule 5c: night weight of the image, 0 … 1, from the median of the signal m = (R + G + B)/3 and the noise model for
    green: SNR = m / √(S·m + O). Smoothstep in log SNR between SNR_NIGHT[1] (weight 0) and SNR_NIGHT[0] (weight 1)."""
    q = sample_step(rgb.shape)
    f = rgb[::q, ::q].astype(np.float32)  # like the engine, in float
    m = float(np.median(np.maximum((f[..., 0] + f[..., 1] + f[..., 2]) / np.float32(3.0), np.float32(0.0))))
    s, o = model[1]
    snr = m / np.sqrt(max(s * m + o, 1e-30))
    lo, hi = SNR_NIGHT
    return float(smoothstep((np.log(hi) - np.log(max(snr, 1e-12))) / (np.log(hi) - np.log(lo))))


def _denoise_plane(plane: np.ndarray, k: float, luma: np.ndarray | None = None, night: float = 0.0) -> np.ndarray:
    """Denoise one plane. luma None: brightness (rule 5); otherwise color, from level 1 on with the edge-guided threshold
    of rule 5a, luma = already denoised brightness. night: night weight (rule 5c), only for the color."""
    s = min(1.0, _mad_sigma1(plane))
    q = max(2, sample_step(plane.shape))  # color levels: at least every second row and column as before, for large images the coarser sample
    prev, acc = plane, np.zeros_like(plane)
    for lev in range(LEVELS_COLOR if luma is not None and night > 0 else LEVELS):  # by day (w = 0) as before
        nxt = _smooth(prev, 2 ** lev)
        d = prev - nxt
        t = k * SIGMA[lev] * s
        if luma is not None and lev >= 1:
            cap = NOISE_CAP + (NOISE_CAP_NIGHT - NOISE_CAP) * night
            tm = max(t, k * min(float(np.median(np.abs(d[::q, ::q]))) / 0.6745, cap))
            t = t + (tm - t) / (1.0 + (_edge(luma, lev) / EDGE) ** 2)
            if lev >= LEVELS:  # levels 4 to 6 only at night (rule 5c, color only): threshold times night weight, by day 0
                t = t * night
        acc += np.sign(d) * np.maximum(np.abs(d) - t, 0.0)
        prev = nxt
    return prev + acc


def balanced_model(model: list[tuple[float, float]], neutral) -> list[tuple[float, float]]:
    """Rule 5d: noise model for x / n (variance (S/n) · x' + O/n²), averaged to one pair for all three colors."""
    pairs = [(s / n, o / (n * n)) for (s, o), n in zip(model, neutral)]
    return [(float(np.mean([p[0] for p in pairs])), float(np.mean([p[1] for p in pairs])))] * 3


def denoise(rgb: np.ndarray, model: list[tuple[float, float]] | None, neutral=None) -> np.ndarray:
    """Rule 5b. rgb (H, W, 3) linear, also negative (noise around black); result same shape, clipped at 0.
    neutral: neutral color of the capture (AsShotNeutral) for rule 5d, None = without white balance (old way)."""
    if model is None:
        model = [(0.0, max(_mad_sigma1(rgb[..., c]), 1e-12) ** 2) for c in range(3)]
    w = night_weight(rgb, model)
    if neutral is not None:
        n = np.asarray(neutral, dtype=float)[:3]
        return _denoise_core(rgb / n, balanced_model(model, n), w) * n
    return _denoise_core(rgb, model, w)


def _denoise_core(rgb: np.ndarray, model: list[tuple[float, float]], w: float) -> np.ndarray:
    z = np.empty_like(rgb)
    for c, (s, o) in enumerate(model):
        x = rgb[..., c]
        z[..., c] = 2.0 / s * np.sqrt(np.maximum(s * x + 0.375 * s * s + o, 0.0)) if s > 0 else x / np.sqrt(o)
    k = [a + (b - a) * w for a, b in zip(STRENGTH, STRENGTH_NIGHT)]
    y = (z[..., 0] + z[..., 1] + z[..., 2]) / SQ3
    c1 = (z[..., 0] - z[..., 2]) / SQ2
    c2 = (z[..., 0] - 2.0 * z[..., 1] + z[..., 2]) / SQ6
    y = _denoise_plane(y, k[0])
    c1 = _denoise_plane(c1, k[1], y, w)
    c2 = _denoise_plane(c2, k[2], y, w)
    z[..., 0] = y / SQ3 + c1 / SQ2 + c2 / SQ6
    z[..., 1] = y / SQ3 - 2.0 * c2 / SQ6
    z[..., 2] = y / SQ3 - c1 / SQ2 + c2 / SQ6
    out = np.empty_like(rgb)
    for c, (s, o) in enumerate(model):
        zz = z[..., c]
        if s > 0:
            # Asymptotically unbiased inverse (Anscombe 1948): 1/8 instead of the 3/8 of the forward transform.
            # The algebraic inverse of a smoothed z is too dark by about S/4 (docs/49 RAW-05).
            out[..., c] = ((s * np.maximum(zz, 0.0) / 2.0) ** 2 - 0.125 * s * s - o) / s
        else:
            out[..., c] = zz * np.sqrt(o)
    return np.maximum(out, 0.0)
