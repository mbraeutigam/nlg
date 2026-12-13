"""Lab reference of dust and scratches (hook aging.color), same computation as pack_dust (modules/dust/engine.cpp) and
modules/dust/stage.glsl, with hash12 in float32 (nlglab.masks). The GPU rounds the sine hash differently, so individual specks
and scratches may be missing or added; the parity is statistical (covered share, color of the dust).
Until Plan 2b only the engine computed this (aged in the core)."""

from __future__ import annotations

import numpy as np

from nlglab.masks import hash12, smoothstep

__all__ = ["aging_color", "coverage", "dust_color", "parity_info"]

CELL_UM = 600.0  # cell with at most one dust speck
BAND_UM = 2500.0  # band with at most one scratch


def dust_color(manifest: dict | None) -> float:
    """Color of the dust: dark 0.02 on the slide (output projection), otherwise light 0.95 (dust from the negative)."""
    kind = ((manifest or {}).get("output") or {}).get("kind")
    return 0.02 if kind == "projection" else 0.95


def parity_info(case: str, manifest: dict) -> dict:
    """Further data of the parity case dust (cli._write_parity): color of the dust (color, dust_color)."""
    return {"color": dust_color(manifest)}


def coverage(um: np.ndarray, dust: float, size_um: float, scratches: float, dtype=np.float32,
             um_per_px: float = 0.0, sideways: bool = False) -> np.ndarray:
    """Coverage m (N,) 0 … 1 per location um (N, 2) in µm on the film: dust specks (cells 600 µm, probability
    0.08 · dust, radius size · (0.3 … 1), edge from 0.6 · radius) and scratches (bands 2500 µm, probability
    0.35 · scratches, coverage 0.8, waved with 40 µm). Speck radius and line half-width (full cover) are at least
    0.7 · um_per_px, the coverage is scaled down to keep the mean (docs/49 MOD-07, like stage.glsl). sideways: the upright
    photo is turned by 90° against this image, so the scratches run along its rows."""
    um = np.asarray(um, dtype)
    m = np.zeros(len(um), dtype)

    def smooth(e0, e1, x):
        return smoothstep((x - e0) / (e1 - e0)).astype(dtype)

    if dust > 0:
        cell = dtype(CELL_UM)
        ci = np.floor(um / cell)
        for j in (-1, 0, 1):
            for i in (-1, 0, 1):
                cc = ci + np.array([i, j], dtype)
                on = hash12(cc + dtype(17.0), dtype) <= dtype(0.08) * dtype(dust)
                pos = (cc + np.stack([hash12(cc + dtype(3.1), dtype), hash12(cc + dtype(7.7), dtype)], axis=1)) * cell
                r = dtype(size_um) * (dtype(0.3) + dtype(0.7) * hash12(cc + dtype(11.3), dtype))
                w = np.maximum(r, dtype(0.7) * dtype(um_per_px))
                d = np.sqrt(((um - pos) ** 2).sum(axis=1))
                m = np.where(on, np.maximum(m, (r / w) * (r / w) * (dtype(1.0) - smooth(dtype(0.6) * w, w, d))), m)
    if scratches > 0:
        if sideways:
            um = um[:, ::-1]
        band = dtype(BAND_UM)
        bi = np.floor(um[:, 0] / band)
        on = hash12(np.stack([bi, np.full_like(bi, 5.0)], axis=1), dtype) < dtype(0.35) * dtype(scratches)
        x0 = (bi + hash12(np.stack([bi, np.full_like(bi, 9.0)], axis=1), dtype)) * band \
            + dtype(40.0) * np.sin(um[:, 1] / dtype(900.0) + bi)
        k = dtype(max(1.0, 0.7 * um_per_px / 4.0))
        line = dtype(0.8) / k * (dtype(1.0) - smooth(dtype(4.0) * k, dtype(9.0) * k, np.abs(um[:, 0] - x0)))
        m = np.where(on, np.maximum(m, line), m)
    return np.clip(m, 0.0, 1.0).astype(dtype)


def aging_color(c: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """c (N, 3) output (linear); ctx: px (N, 2) pixel centers in the whole output image. u: amount (dust 0 … 1), size_um
    (largest radius in µm), scratches (0 … 1), um_per_px (like f.geo.z), manifest (output: slide → dark), orientation
    (EXIF code of the photo, default 1; from 5 on the photo is turned by 90°).
    Dust and scratches 0: c unchanged (like mod_dust[0].x = 0)."""
    dust = float(np.clip(u["amount"], 0.0, 1.0))
    scratches = float(np.clip(u["scratches"], 0.0, 1.0))
    if not (dust > 0 or scratches > 0):
        return c
    um = np.asarray(ctx["px"], np.float32) * np.float32(u["um_per_px"])
    m = coverage(um, dust, float(u["size_um"]), scratches, um_per_px=float(u["um_per_px"]),
                 sideways=round(u.get("orientation", 1)) >= 5)[:, None]
    return (c + (np.float32(dust_color(u.get("manifest"))) - c) * m).astype(c.dtype)
