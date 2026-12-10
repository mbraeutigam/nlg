"""Burst merge in Bayer space (04 §3, stage A) – reference for `engine/src/develop/merge.*`.

After the HDR+ principle (Hasinoff et al. 2016), in image space instead of frequency space:

1. **Input:** N raw frames of equal exposure, linearized (ActiveArea, defective pixels replaced), as float32
   like on the device (in structureless tiles the alignment is not unique; this way the lab makes the same choice).
   Frame `ref` is the reference (for the ring buffer, the frame at the moment of the shutter release).
2. **Gray-value quads:** mean of each 2×2 Bayer quad (half resolution); pyramid via 2×2 means, `LEVELS` levels.
3. **Alignment** in two steps. Measure: sum of absolute differences (global and level 1, robust against moving
   objects), at level 0 of the squared ones; on a tie the smaller shift, then dy, dx ascending.
   - **Global** (camera shake): central half of the image, coarsest level search ±SEARCH_COARSE (±SEARCH_COARSE_LARGE
     above LARGE_SIDE raw pixels on the long side), each finer level
     shift ×2 and search ±SEARCH_FINE; each difference capped at 3 × the median of the differences at the shift so far,
     so that moving areas do not determine the estimate.
   - **Per tile** (motion in the image): tiles of TILE × TILE quads, grid TILE/2. At level 1 search ±SEARCH_LOCAL
     around the global shift (crop TILE/2 around the tile center), at level 0 ×2 and ±SEARCH_FINE.
   Result: integer shift in quads = even shift in the raw image (Bayer phase is preserved). A moving
   object thus corrupts only its own tiles.
4. **Robust merge per tile:** mean squared difference msd between reference tile and shifted tile (raw image),
   expected σ_d² = 2 · (S · m + O) at tile mean m. Weight w = c σ_d² / (c σ_d² + max(msd − σ_d², 0)),
   c = ROBUST. Equal tiles → w ≈ 1, motion → w → 0 (no ghost images).
5. **Assemble:** per tile (reference + Σ w_k · frame_k) / (1 + Σ w_k), overlapping tiles weighted with a
   raised-cosine window. The last tile row and column reach to the image border (window weight 1 beyond 2·TILE).
   Pixels clipped in the reference (≥ CLIP) keep the reference.
6. **Noise afterwards:** N_eff = mean over the tiles of (1 + Σw)² / (1 + Σw²); the NoiseProfile of the result
   is S/N_eff, O/N_eff.

Shifted pixels outside the image are clamped at the edge.
"""

from __future__ import annotations

from dataclasses import dataclass

import numpy as np

TILE = 16  # Quads (= 32 Rohpixel)
LEVELS = 4
SEARCH_COARSE = 4  # global, coarsest level (×8 quads)
# Large sensors (long side above LARGE_SIDE raw pixels, e.g. 50 MP): ±8 on the coarsest level (docs/49 RAW-16)
SEARCH_COARSE_LARGE, LARGE_SIDE = 8, 6000
SEARCH_FINE = 1
SEARCH_LOCAL = 2  # per tile at level 1 (×2 quads): local ±5 quads = ±10 raw pixels around the global shift
ROBUST = 8.0
CLIP = 0.995  # like raw.CLIP: a reference value at or above it stays unmerged (clipped)


@dataclass
class MergeResult:
    cfa: np.ndarray  # (H, W) linear
    n_eff: float
    shifts: np.ndarray  # (N, ty, tx, 2) shift per tile in raw pixels (dy, dx)
    weights: np.ndarray  # (N, ty, tx)


def robust_weight(var_d: float, msd: float) -> float:
    """Weight of a frame against the reference; var_d = msd = 0 (equal tiles, noise 0) gives 1 instead of 0/0 (engine)."""
    d = ROBUST * var_d + max(msd - var_d, 0.0)
    return ROBUST * var_d / d if d > 0 else 1.0


def quads(cfa: np.ndarray) -> np.ndarray:
    h, w = cfa.shape
    c = cfa[: h // 2 * 2, : w // 2 * 2]
    return 0.25 * (c[0::2, 0::2] + c[0::2, 1::2] + c[1::2, 0::2] + c[1::2, 1::2])


def _down(img: np.ndarray) -> np.ndarray:
    h, w = img.shape[0] // 2 * 2, img.shape[1] // 2 * 2
    i = img[:h, :w]
    return 0.25 * (i[0::2, 0::2] + i[0::2, 1::2] + i[1::2, 0::2] + i[1::2, 1::2])


def _clamp_same_phase(i: np.ndarray, n: int) -> np.ndarray:
    """Indices clamped to [0, n) without changing the Bayer phase (even stays even)."""
    c = np.clip(i, 0, n - 1)
    return np.where((c - i) % 2 == 1, np.where(c == 0, 1, c - 1), c)


def _patch(img: np.ndarray, y: int, x: int, hh: int, ww: int | None = None, cfa: bool = False) -> np.ndarray:
    """hh × ww from (y, x), indices clamped at the edge; cfa: to the nearest pixel of the same Bayer color."""
    ww = hh if ww is None else ww
    h, w = img.shape
    clamp = _clamp_same_phase if cfa else (lambda i, n: np.clip(i, 0, n - 1))
    ys = clamp(np.arange(y, y + hh), h)
    xs = clamp(np.arange(x, x + ww), w)
    return img[np.ix_(ys, xs)]


def _search(ref_p: np.ndarray, alt: np.ndarray, y: int, x: int, cy: int, cx: int, r: int, l1: bool = False,
            cap: float | None = None):
    """Best shift in the window ±r around (cy, cx) for the crop ref_p (at position y, x); l1: sum of the
    absolute differences, cap: each difference at most this large (robust), otherwise squared differences."""
    hh, ww = ref_p.shape
    best, best_d = None, (cy, cx)
    for dy in range(cy - r, cy + r + 1):
        for dx in range(cx - r, cx + r + 1):
            diff = np.abs(_patch(alt, y + dy, x + dx, hh, ww) - ref_p)
            if cap is not None:
                diff = np.minimum(diff, cap)
            d = float(np.sum(diff)) if l1 else float(np.sum(diff * diff))
            key = (d, abs(dy) + abs(dx), dy, dx)
            if best is None or key < best:
                best, best_d = key, (dy, dx)
    return best_d


def global_shift(pyr_r: list, pyr_a: list) -> tuple[int, int]:
    """Shift of the whole image in quads (central half, coarse to fine)."""
    sy, sx = 0, 0
    for lev in range(LEVELS - 1, -1, -1):
        img = pyr_r[lev]
        h, w = img.shape
        y, x, hh, ww = h // 4, w // 4, max(h // 2, 1), max(w // 2, 1)
        large = 2 * max(pyr_r[0].shape) > LARGE_SIDE  # level 0 = quads, 2 raw pixels each
        r = (SEARCH_COARSE_LARGE if large else SEARCH_COARSE) if lev == LEVELS - 1 else SEARCH_FINE
        ref_p = img[y : y + hh, x : x + ww]
        cap = max(3.0 * float(np.median(np.abs(_patch(pyr_a[lev], y + sy, x + sx, hh, ww) - ref_p))), 1e-9)
        sy, sx = _search(ref_p, pyr_a[lev], y, x, sy, sx, r, l1=True, cap=cap)
        if lev:
            sy, sx = 2 * sy, 2 * sx
    return sy, sx


def align(ref_q: np.ndarray, alt_q: np.ndarray, ty: int, tx: int) -> np.ndarray:
    """Shift (dy, dx) in quads per tile (ty × tx tiles, grid TILE/2)."""
    pyr_r, pyr_a = [ref_q], [alt_q]
    for _ in range(LEVELS - 1):
        pyr_r.append(_down(pyr_r[-1]))
        pyr_a.append(_down(pyr_a[-1]))
    gy, gx = global_shift(pyr_r, pyr_a)
    step = TILE // 2
    out = np.zeros((ty, tx, 2), dtype=int)
    for j in range(ty):
        for i in range(tx):
            # Level 1: crop TILE/2 around the tile center, search around the global shift
            size1 = TILE // 2
            cy1, cx1 = (j * step + TILE // 2) // 2, (i * step + TILE // 2) // 2
            y1, x1 = cy1 - size1 // 2, cx1 - size1 // 2
            sy, sx = _search(_patch(pyr_r[1], y1, x1, size1, size1), pyr_a[1], y1, x1, gy // 2, gx // 2, SEARCH_LOCAL,
                             l1=True)
            # Level 0: the tile itself, ×2 and fine
            y0, x0 = j * step, i * step
            sy, sx = _search(_patch(ref_q, y0, x0, TILE, TILE), alt_q, y0, x0, 2 * sy, 2 * sx, SEARCH_FINE)
            out[j, i] = (sy, sx)
    return out


def tile_extent(j: int, n: int, length: int, start: int) -> int:
    """Extent of tile j of n along one axis: 2·TILE, the last tile reaches to the image border (otherwise the rows
    and columns behind the last full tile keep the single reference frame)."""
    return length - start if j == n - 1 else 2 * TILE


def tile_window(n: int) -> np.ndarray:
    """Window for a tile of extent n (tile_extent): raised cosine over 2·TILE, weight 1 beyond it (part of the last
    tile that no other tile covers)."""
    size = 2 * TILE
    win = 0.5 - 0.5 * np.cos(2 * np.pi * (np.arange(size) + 0.5) / size)
    return np.concatenate([win, np.ones(n - size)])


def merge(frames: list[np.ndarray], ref: int, noise: tuple[float, float]) -> MergeResult:
    """frames: linearized CFA images (H, W) of equal size and phase; noise: (S, O) of the single image."""
    s, o = noise
    base = frames[ref]
    h, w = base.shape
    size = 2 * TILE  # raw pixels
    step = TILE  # raw pixels (TILE/2 quads)
    ty, tx = (h - size) // step + 1, (w - size) // step + 1
    ref_q = quads(base)
    others = [k for k in range(len(frames)) if k != ref]
    shifts = np.zeros((len(frames), ty, tx, 2), dtype=int)
    weights = np.zeros((len(frames), ty, tx))
    for k in others:
        shifts[k] = 2 * align(ref_q, quads(frames[k]), ty, tx)
    acc = np.zeros((h, w))
    wsum = np.zeros((h, w))
    neff = []
    for j in range(ty):
        for i in range(tx):
            y, x = j * step, i * step
            hh, ww = tile_extent(j, ty, h, y), tile_extent(i, tx, w, x)
            r = base[y : y + size, x : x + size]  # the weight comes from the tile itself
            m = float(r.mean())
            var_d = 2.0 * (s * max(m, 0.0) + o)
            num, den, den2 = base[y : y + hh, x : x + ww].copy(), 1.0, 1.0
            for k in others:
                dy, dx = shifts[k, j, i]
                a = _patch(frames[k], y + dy, x + dx, hh, ww, cfa=True)
                msd = float(np.mean((a[:size, :size] - r) ** 2))
                wk = robust_weight(var_d, msd)
                weights[k, j, i] = wk
                num += wk * a
                den += wk
                den2 += wk * wk
            window = np.outer(tile_window(hh), tile_window(ww))
            acc[y : y + hh, x : x + ww] += window * (num / den)
            wsum[y : y + hh, x : x + ww] += window
            neff.append(den * den / den2)
    # Where the reference is clipped the true value is unknown: keep it, so that the highlight reconstruction still
    # sees the pixel as clipped (raw.CLIP; the mean with unclipped frames gave colour fringes around lights)
    out = np.where((wsum > 1e-12) & (base < CLIP), acc / np.maximum(wsum, 1e-12), base)
    return MergeResult(cfa=out, n_eff=float(np.mean(neff)) if neff else 1.0, shifts=shifts, weights=weights)


# --- Merge DNGs (lab flow like engine nlg_merge_dngs) ----------------------------------------------------------


def noise_for_merge(raw_img) -> tuple[float, float]:
    """(S, O) of the single image: mean of the colors from NoiseProfile, otherwise O from same-colored neighbors
    (difference at distance 2: variance 2σ², σ = MAD / 0.6745), S = 0."""
    from . import denoise

    model = denoise.noise_model(raw_img.tags, raw_img.pattern)
    if model is not None:
        return float(np.mean([m[0] for m in model])), float(np.mean([m[1] for m in model]))
    d = raw_img.cfa[:, 2:] - raw_img.cfa[:, :-2]
    sigma = float(np.median(np.abs(d))) / 0.6745 / np.sqrt(2.0)
    return 0.0, max(sigma * sigma, 1e-12)


# Color and metadata tags that the merged DNG takes over from the reference (IFD 0)
COPY_TAGS = (271, 272, 274, 50706, 50708, 50721, 50722, 50723, 50724, 50727, 50728, 50778, 50779, 50964, 50965)


def merge_dngs(paths: list, ref: int, out_path) -> tuple[MergeResult, object]:
    """Reads the frames, merges them and writes a 16-bit DNG (black raw.MERGED_BLACK, white 65535), ActiveArea =
    whole image. Opcode lists 2 and 3 and the color tags come from the reference; the NoiseProfile is divided by
    N_eff. List 1 (defective pixels) is already applied and is dropped."""
    from pathlib import Path

    from . import denoise
    from . import dng_opcodes as opc
    from . import raw

    imgs = [raw.read_dng(Path(p)) for p in paths]
    r0 = imgs[ref]
    for im in imgs:
        if im.cfa.shape != r0.cfa.shape or not np.array_equal(im.pattern, r0.pattern):
            raise ValueError("Burst frames differ in size or Bayer phase.")
    for im in imgs:  # input as float32 like on the device: in structureless tiles the alignment is not
        im.cfa = im.cfa.astype(np.float32).astype(np.float64)  # unique, the choice should be the same there
    s, o = noise_for_merge(r0)
    res = merge([im.cfa for im in imgs], ref, (s, o))
    cfa16 = raw.encode_merged(res.cfa)
    model = denoise.noise_model(r0.tags, r0.pattern)
    pairs = model if model is not None else [(s, o)] * 3
    noise = [(a / res.n_eff, b / res.n_eff) for a, b in pairs]
    lists = {k: opc.build_list([(op.id, op.params) for op in r0.opcodes.lists[k]]) for k in (2, 3)
             if r0.opcodes.lists.get(k)}
    y0, x0, ch, cw = r0.crop
    raw.write_merged_dng(Path(out_path), cfa16, r0, opcodes=lists, noise_profile=noise,
                         default_crop=(x0, y0, cw, ch), copy_tags=COPY_TAGS)
    return res, r0
