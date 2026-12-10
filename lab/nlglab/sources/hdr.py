"""HDR capture (docs/16) – reference for the engine (`develop/merge`, extension for exposures).

All methods work in Bayer space on linearized frames (0 … 1 = white level) and return an image on the scale
of the reference frame (values > 1 = light above the white level of the reference frame, docs/16 §1).

**M1 · series, underexposed to protect highlights:** `merge.merge` on equally exposed frames, then ×2^k
(`series_underexposed`).

**M2 · exposure bracket (`bracket_merge`):**

1. **Normalize:** frame i with s_i = e_ref / e_i (e = time × gain) to the reference exposure.
2. **Valid:** per Bayer quad; a quad with a value ≥ SAT (share of the white level) does not count (nor do its
   other colors, otherwise color fringes appear at the boundary).
3. **Weight:** inverse noise per the noise model, Var_i = s_i² · (S_i · m_i + O_i) with m_i the quad mean
   of the frame (less noisy than the pixel value, otherwise dark outliers would be preferred). This is the estimator
   with the least noise for linear sensors (Granados et al. 2010).
4. **Align:** like `merge.align`, but on normalized gray-value quads, both clamped to the smaller saturation of the pair
   (blown-out areas would otherwise falsify the search). Tiles in which less than OVERLAP_MIN of the
   reference is valid (it has no structure there) take the global shift.
   A tile keeps its own shift only if it lowers the mean squared difference of the quads relative to the
   global one by more than SIGNIFICANT × the expected variance (in noisy tiles the minimum is chance).
5. **Ghosts:** per tile (like `merge`) on the pixels valid in both frames, mean squared difference msd against the
   expected σ_d² = mean(Var_ref + Var_i); factor g = c σ_d² / (c σ_d² + max(msd − σ_d², 0)). If less than
   a quarter of the tile is valid in both (reference blown out), there is nothing to compare: g = 1.
6. **Assemble:** per pixel Σ g_i w_i s_i x_i / Σ g_i w_i, tiles blended with raised cosine. Where no
   frame is valid, the shortest one normalized, marked as blown out (`clipped`).

**M3 · series plus short highlight frames (`series_plus_short`):** the reference frame is the merged series (noise S/N_eff,
O/N_eff); the short frames count only where the series is close to the white level: their weight is multiplied by
α = smooth(0 … 1) between BLEND_LO and SAT of the quad maximum of the series, at the position of the series
where the (shifted) frame contributes. In midtones and shadows
the result remains the series (no ghost images from the short frames).

For testing: `sensor_frame` (shot and read noise per S, O, white level, 12 bit) and metrics.
"""

from __future__ import annotations

from dataclasses import dataclass

import numpy as np

from ..masks import smoothstep
from . import merge

SAT = 0.95  # share of the white level from which a quad counts as blown out
BLEND_LO = 0.80  # M3: from here on the short frames count
OVERLAP_MIN = 0.25  # ghost comparison only with at least this share of jointly valid pixels
SIGNIFICANT = 0.5  # local shift only if it lowers the squared difference by this much × expected variance


@dataclass
class HdrResult:
    cfa: np.ndarray  # (H, W) on the scale of the reference frame, values > 1 possible
    clipped: np.ndarray  # (H, W) bool: valid in no frame
    n_eff: float  # mean noise reduction relative to the reference frame (ratio of the variances) on valid pixels
    ghost: np.ndarray  # (N, ty, tx) factor g per frame and tile
    shifts: np.ndarray  # (N, ty, tx, 2)


def _quad_max(cfa: np.ndarray) -> np.ndarray:
    h, w = cfa.shape
    return cfa.reshape(h // 2, 2, w // 2, 2).max(axis=(1, 3))


def _up(q: np.ndarray) -> np.ndarray:
    return np.repeat(np.repeat(q, 2, axis=0), 2, axis=1)


def bracket_merge(frames: list[np.ndarray], exposures: list[float], ref: int, noise,
                  blend_ref: bool = False) -> HdrResult:
    """frames: linearized CFA images (0 … 1) of equal size and phase; exposures: e_i (any unit);
    noise: (S, O) for all or a list per frame; blend_ref: M3 rule (other frames only near the white level of the
    reference)."""
    n = len(frames)
    noises = list(noise) if isinstance(noise, list) else [noise] * n
    base = frames[ref]
    h, w = base.shape
    scales = [exposures[ref] / e for e in exposures]
    norm = [f * s for f, s in zip(frames, scales)]
    qmax = [_quad_max(f) for f in frames]
    valid = [_up(q < SAT) for q in qmax]
    var = []
    for f, s, (ns, no) in zip(frames, scales, noises):
        m = _up(merge.quads(f))
        var.append(s * s * (ns * np.maximum(m, 0.0) + no))
    wts = [v / np.maximum(va, 1e-30) for v, va in zip(valid, var)]
    # M3: remaining frames only near the white level of the reference; applies at the position of the reference
    # where the shifted frame contributes (otherwise all frames are missing at edges with camera shake: blown-out
    # fringe)
    alpha = _up(smoothstep((qmax[ref] - BLEND_LO) / (SAT - BLEND_LO))) if blend_ref else None

    size, step = 2 * merge.TILE, merge.TILE
    ty, tx = (h - size) // step + 1, (w - size) // step + 1
    shifts = np.zeros((n, ty, tx, 2), dtype=int)
    ref_q = merge.quads(norm[ref])
    # Share of valid reference pixels per tile: without structure (blown out) the global shift applies
    ref_valid_tile = np.array([[valid[ref][j * step : j * step + size, i * step : i * step + size].mean()
                                for i in range(tx)] for j in range(ty)])
    for k in range(n):
        if k == ref:
            continue
        c = SAT * min(1.0, scales[k] / scales[ref])  # smaller saturation of the pair, normalized
        rq, aq = np.minimum(ref_q, c), np.minimum(merge.quads(norm[k]), c)
        shifts[k] = 2 * merge.align(rq, aq, ty, tx)
        pr, pa = [rq], [aq]
        for _ in range(merge.LEVELS - 1):
            pr.append(merge._down(pr[-1]))
            pa.append(merge._down(pa[-1]))
        gy, gx = merge.global_shift(pr, pa)
        shifts[k][ref_valid_tile < OVERLAP_MIN] = (2 * gy, 2 * gx)
        # A tile's own shift only if it fits clearly better than the global one: in noisy
        # tiles (e.g. shadows of a short frame) the minimum is otherwise chance
        var_q = (var[ref] + var[k])[::2, ::2] / 4.0  # variance of the difference of two quad means
        for j in range(ty):
            for i in range(tx):
                sy, sx = shifts[k, j, i] // 2
                if (sy, sx) == (gy, gx):
                    continue
                y0, x0 = j * merge.TILE // 2, i * merge.TILE // 2
                r = rq[y0 : y0 + merge.TILE, x0 : x0 + merge.TILE]
                loc = float(np.mean((merge._patch(aq, y0 + sy, x0 + sx, merge.TILE) - r) ** 2))
                glo = float(np.mean((merge._patch(aq, y0 + gy, x0 + gx, merge.TILE) - r) ** 2))
                expect = float(np.mean(var_q[y0 : y0 + merge.TILE, x0 : x0 + merge.TILE]))
                if glo - loc < SIGNIFICANT * expect:
                    shifts[k, j, i] = (2 * gy, 2 * gx)
    shortest = int(np.argmin(exposures))
    acc = np.zeros((h, w))
    wsum = np.zeros((h, w))
    clip_acc = np.zeros((h, w))
    ghost = np.ones((n, ty, tx))
    gains = []
    for j in range(ty):
        for i in range(tx):
            y, x = j * step, i * step
            # The last tile row and column reach to the image border (merge.tile_extent); ghost factor and gain
            # come from the 2·TILE tile itself
            hh, ww = merge.tile_extent(j, ty, h, y), merge.tile_extent(i, tx, w, x)
            r = norm[ref][y : y + hh, x : x + ww]
            vr = merge._patch(valid[ref].astype(float), y, x, hh, ww) > 0.5
            var_r = merge._patch(var[ref], y, x, hh, ww)
            w_r = merge._patch(wts[ref], y, x, hh, ww)
            num = w_r * r
            den = w_r.copy()
            fallback = None
            core = (slice(0, size), slice(0, size))
            for k in range(n):
                if k == ref:
                    continue
                dy, dx = shifts[k, j, i]
                a = merge._patch(norm[k], y + dy, x + dx, hh, ww, cfa=True)
                va = merge._patch(valid[k].astype(float), y + dy, x + dx, hh, ww) > 0.5
                var_a = merge._patch(var[k], y + dy, x + dx, hh, ww)
                w_a = merge._patch(wts[k], y + dy, x + dx, hh, ww)
                if alpha is not None:
                    w_a = w_a * merge._patch(alpha, y, x, hh, ww)
                both = (vr & va)[core]
                g = 1.0
                if both.mean() >= OVERLAP_MIN:
                    msd = float(np.mean((a - r)[core][both] ** 2))
                    var_d = float(np.mean((var_r + var_a)[core][both]))
                    g = merge.robust_weight(var_d, msd)
                ghost[k, j, i] = g
                num = num + g * w_a * a
                den = den + g * w_a
                if k == shortest:
                    fallback = a
            if fallback is None:
                fallback = r
            none = den <= 0.0
            tile = np.where(none, fallback, num / np.where(none, 1.0, den))
            window = np.outer(merge.tile_window(hh), merge.tile_window(ww))
            acc[y : y + hh, x : x + ww] += window * tile
            wsum[y : y + hh, x : x + ww] += window
            clip_acc[y : y + hh, x : x + ww] += window * none
            vc = vr[core]
            if vc.any():
                gains.append(float(np.mean(den[core][vc] / np.maximum(w_r[core][vc], 1e-30))))
    covered = wsum > 1e-12
    out = np.where(covered, acc / np.maximum(wsum, 1e-12), norm[ref])
    clipped = np.where(covered, clip_acc / np.maximum(wsum, 1e-12) > 0.5, ~valid[ref])
    return HdrResult(cfa=out, clipped=clipped, n_eff=float(np.mean(gains)) if gains else 1.0, ghost=ghost,
                     shifts=shifts)


def series_underexposed(frames: list[np.ndarray], ref: int, noise, k_ev: float) -> merge.MergeResult:
    """M1: series of equal exposure, k_ev darker than the reference exposure; result on its scale."""
    res = merge.merge(frames, ref, noise)
    res.cfa = res.cfa * 2.0 ** k_ev
    return res


def series_plus_short(series: list[np.ndarray], short: list[np.ndarray], short_exposures: list[float], ref: int,
                      noise) -> tuple[HdrResult, merge.MergeResult]:
    """M3: series (reference exposure 1) from the ring buffer, plus short frames with exposure e < 1 (relative)."""
    s, o = noise
    lres = merge.merge(series, ref, (s, o))
    frames = [lres.cfa] + list(short)
    exposures = [1.0] + list(short_exposures)
    noises = [(s / lres.n_eff, o / lres.n_eff)] + [(s, o)] * len(short)
    return bracket_merge(frames, exposures, 0, noises, blend_ref=True), lres


# --- Sensor and metrics for testing ------------------------------------------------------------------------------


def sensor_frame(radiance: np.ndarray, exposure: float, noise, rng, bits: int = 12) -> np.ndarray:
    """A raw frame from the radiance (unit: white level at exposure 1): shot and read noise, clipping at the
    white level, quantization to `bits`."""
    s, o = noise
    x = radiance * exposure
    noisy = x + rng.normal(0.0, 1.0, x.shape) * np.sqrt(s * np.maximum(x, 0.0) + o)
    levels = float(2 ** bits - 1)
    return np.clip(np.round(noisy * levels), 0, levels) / levels


def noise_by_stop(estimate: np.ndarray, truth: np.ndarray, mask: np.ndarray | None = None,
                  stops=range(-8, 4)) -> dict[int, float]:
    """Relative error (RMS / value) per stop of the true value (log2, 0 = white level)."""
    m = np.ones_like(truth, bool) if mask is None else mask
    out = {}
    lt = np.log2(np.maximum(truth, 1e-12))
    for st in stops:
        sel = m & (lt >= st - 0.5) & (lt < st + 0.5)
        if sel.sum() > 50:
            out[st] = float(np.sqrt(np.mean(((estimate - truth) / truth)[sel] ** 2)))
    return out


# --- Merge DNGs (lab flow like engine nlg_merge_bracket_dngs) --------------------------------------------------

HEADROOM = 0.98  # brightest valid value in the 16-bit result; above it only blown-out pixels (1.0)


@dataclass
class BracketDngResult:
    result: HdrResult
    scale: float  # factor onto the reference scale before writing (≤ 1)
    baseline_ev: float  # BaselineExposure = log2(1 / scale)


def bracket_merge_dngs(paths: list, exposures: list[float], ref: int, out_path, blend_ref: bool = False) -> BracketDngResult:
    """Reads the frames (same camera, exposures e_i), merges them (M2; with blend_ref M3, then frame ref is the
    merged series) and writes a 16-bit DNG. Values above the white level of the reference are reduced with `scale` so
    that the brightest valid value lies at HEADROOM; the factor is stored as BaselineExposure in the DNG.
    Blown-out pixels (valid in no frame) become 1.0 so that the highlight reconstruction recognizes them. The
    noise model: reference × scale / N_eff (shot) or × scale² / N_eff (read); noise per frame from its
    NoiseProfile."""
    from pathlib import Path

    from . import denoise
    from . import dng_opcodes as opc
    from . import raw

    imgs = [raw.read_dng(Path(p)) for p in paths]
    r0 = imgs[ref]
    for im in imgs:
        if im.cfa.shape != r0.cfa.shape or not np.array_equal(im.pattern, r0.pattern):
            raise ValueError("Frames differ in size or Bayer phase.")
    for im in imgs:  # float32 like on the device
        im.cfa = im.cfa.astype(np.float32).astype(np.float64)
    noises = [merge.noise_for_merge(im) for im in imgs]
    res = bracket_merge([im.cfa for im in imgs], list(exposures), ref, noises, blend_ref=blend_ref)
    valid_max = float(res.cfa[~res.clipped].max()) if (~res.clipped).any() else 1.0
    scale = min(1.0, HEADROOM / valid_max) if valid_max > 0 else 1.0
    out = np.where(res.clipped, 1.0, res.cfa * scale)
    cfa16 = raw.encode_merged(out)
    model = denoise.noise_model(r0.tags, r0.pattern)
    s, o = noises[ref]
    pairs = model if model is not None else [(s, o)] * 3
    noise = [(a * scale / res.n_eff, b * scale * scale / res.n_eff) for a, b in pairs]
    lists = {k: opc.build_list([(op.id, op.params) for op in r0.opcodes.lists[k]]) for k in (2, 3)
             if r0.opcodes.lists.get(k)}
    y0, x0, ch, cw = r0.crop
    baseline = float(np.log2(1.0 / scale))
    raw.write_merged_dng(Path(out_path), cfa16, r0, opcodes=lists, noise_profile=noise,
                         default_crop=(x0, y0, cw, ch), copy_tags=merge.COPY_TAGS,
                         extra=[(50730, 10, [(int(round(baseline * 1e6)), 1000000)])])
    return BracketDngResult(result=res, scale=scale, baseline_ev=baseline)
