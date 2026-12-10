"""Lab reference of the cell grain (hook negative.density) via cells.py in the module folder, same computation as
modules/grain/stage.glsl. The call used to live in preview.py (PreviewRenderer._grain). The parity with the engine
is statistical (noise_stats: standard deviation, channel and autocorrelation of the grain in the output).

Also the lab plugin nlg.op.grain (class Grain, schema from module.yaml): organic film grain as random geometry
(docs/11). Model per color layer and sub-layer (sensitive/coarse and insensitive/fine):
- Clumps (Neyman-Scott): parent points as a Poisson process, on average n grains per clump,
  distributed in a Gaussian shape around the parent point (radius clumpUm).
- A grain is developed with the probability p = D_part(x) / D_part,max; thus the
  expected value of the density is exactly the density from the development (gradation stays valid).
- Each developed grain contributes the "density mass" m (density · µm²), distributed as a Gaussian cloud
  (cloudUm). Densities add up (Lambert-Beer).

Calibration: the mass m is chosen so that the RMS granularity at D = 1.0 with a 48 µm
measuring aperture corresponds to the data-sheet value (σ² = Σ D_s · m_s · (1 + n·p_s) / A).

Implementation for the reference: since the grains (≈ 1 µm) are mostly smaller than a pixel, counting is done exactly per
pixel (Cox process): parent count ~ Poisson, clump intensity by Gaussian convolution,
grain count ~ Poisson(n · p · clump intensity). This is statistically identical to the
single-grain geometry; the engine renders the same geometry cell-based (docs/11, §3.1).
"""

from __future__ import annotations

import zlib

import numpy as np
from scipy import ndimage

from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

from . import cells

__all__ = ["APERTURE_UM2", "Grain", "MONO_FACTOR", "PLUGIN", "STAT_LAGS", "bake_exact", "bake_from_pack",
           "export_film", "negative_density", "noise_stats", "parity_info", "stats_mismatch"]

APERTURE_UM2 = np.pi * 24.0**2  # 48 µm measuring aperture


class Grain(Plugin):
    id = "nlg.op.grain"
    version = "0.1.0"
    title = "Film grain"
    domain_in = "film.density"
    domain_out = "film.density"
    spatial = True
    stochastic = True
    schema = plugin_schema("grain")

    def prepare(self, ctx) -> None:
        v = self.values
        # maximum density per layer from the development (neutral, very high or very low exposure)
        probe = ctx.film_probe(np.array([[10.0**-5] * 3, [10.0**2.5] * 3]))
        self.dmax = np.maximum(probe.max(axis=0), 1e-3)
        n = v["clumpSize"]
        r = v["coarseMassRatio"]
        self.mass = []
        for k, layer in enumerate(("red", "green", "blue")):
            g = v["rmsGranularity"] / 1000.0 * v["layerFactors"][layer]
            d_c, d_f = self.split(np.array([1.0]), k)
            dc_max, df_max = self.split(np.array([self.dmax[k]]), k)
            p_c, p_f = d_c / max(dc_max[0], 1e-6), d_f / max(df_max[0], 1e-6)
            denom = float(d_c[0] * r * (1 + n * p_c[0]) + d_f[0] * (1 + n * p_f[0]))
            m_fine = g * g * APERTURE_UM2 / max(denom, 1e-9)
            self.mass.append((m_fine * r, m_fine))
        self.rng_seed = int(ctx.seed)
        self._calibrate()

    def _calibrate(self, um: float = 3.0, size: int = 512, rounds: int = 2) -> None:
        """Calibration by simulation: measure the RMS at a 48 µm measuring aperture at D = 1.0 and scale the
        grain mass (RMS ∝ √m) so that the data-sheet value is hit exactly."""
        from types import SimpleNamespace

        sim = SimpleNamespace(um_per_px=um)
        r = 24.0 / um
        yy, xx = np.mgrid[-int(r) - 1 : int(r) + 2, -int(r) - 1 : int(r) + 2]
        kern = (xx**2 + yy**2 <= r * r).astype(float)
        kern /= kern.sum()
        seed = self.rng_seed
        size_factor = self.values["sizeFactor"]
        self.rng_seed = 12345  # fixed calibration, independent of the photo
        self.values = {**self.values, "sizeFactor": 1.0}  # calibration at nominal size; the control acts afterwards
        try:
            for k, layer in enumerate(("red", "green", "blue")):
                target = self.values["rmsGranularity"] / 1000.0 * self.values["layerFactors"][layer]
                for _ in range(rounds):
                    real = self.realize(np.full((size, size), 1.0), k, sim)
                    avg = ndimage.convolve(real, kern, mode="wrap")
                    measured = float(avg.std())
                    f = (target / max(measured, 1e-9)) ** 2
                    self.mass[k] = (self.mass[k][0] * f, self.mass[k][1] * f)
        finally:
            self.rng_seed = seed
            self.values = {**self.values, "sizeFactor": size_factor}

    def split(self, d: np.ndarray, k: int) -> tuple[np.ndarray, np.ndarray]:
        """Split of the density into coarse and fine sub-layer."""
        v = self.values
        lo, hi, d0 = v["coarseShareLow"], v["coarseShareHigh"], v["coarseDensityScale"]
        share = hi + (lo - hi) * np.exp(-np.maximum(d, 0.0) / d0)
        if v["process"] == "reversal":  # slide: highlights (low density) from the fine remaining grains
            share = hi + (lo - hi) * (1.0 - np.exp(-np.maximum(d, 0.0) / d0))
        coarse = d * share
        return coarse, d - coarse

    def realize(self, d_mean: np.ndarray, k: int, ctx, periodic: bool = False) -> np.ndarray:
        """periodic = True: tileable (clumps and clouds wrap around the edge), for the grain bank."""
        v = self.values
        px = ctx.um_per_px
        area = px * px
        n = v["clumpSize"]
        out = np.zeros_like(d_mean)
        parts = self.split(d_mean, k)
        maxes = self.split(np.array([self.dmax[k]]), k)
        for s, (d_s, dmax_s, m_s) in enumerate(zip(parts, maxes, self.mass[k])):
            m_s = m_s * v["sizeFactor"] ** 2
            dmax_s = max(float(dmax_s[0]), 1e-6)
            lam_parent = dmax_s / (m_s * n)  # parent points per µm²
            pattern = 0 if v["sharedPattern"] else k  # same grains: the same random sequence in every layer
            seed = zlib.crc32(f"{self.rng_seed}:{pattern}:{s}".encode())
            rng = np.random.default_rng(seed)
            parents = rng.poisson(lam_parent * area, size=d_mean.shape).astype(float)
            sigma_c = v["clumpUm"] * v["sizeFactor"] / px
            if sigma_c > 0.25:
                parents = ndimage.gaussian_filter(parents, sigma_c, mode="wrap")
            p = np.clip(d_s / dmax_s, 0.0, 1.0)
            count = rng.poisson(n * p * parents)
            dens = count * m_s / area
            sigma_w = v["cloudUm"] * v["sizeFactor"] / px
            if sigma_w > 0.25:
                dens = ndimage.gaussian_filter(dens, sigma_w, mode="wrap" if periodic else "nearest")
            out += dens
        return out

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        strength = self.values["strength"]
        ctx.extras["density_mean"] = data[..., 1].copy()  # grain-free density, e.g. for edge-preserving sharpening
        if strength == 0:
            return data
        out = data.copy()
        if self.values["sharedPattern"] and not self.values["monochrome"]:
            # Same grains in all layers: the Poisson draw needs a different number of random numbers depending on the
            # density. Even small density differences between the layers would therefore make the patterns
            # diverge. So the fluctuation of the green layer applies to all layers.
            delta = strength * (self.realize(data[..., 1], 1, ctx) - data[..., 1])
            return data + delta[..., None]
        layers = [1] if self.values["monochrome"] else [0, 1, 2]
        for k in layers:
            real = self.realize(data[..., k], k, ctx)
            noisy = data[..., k] + strength * (real - data[..., k])
            if self.values["monochrome"]:
                out[..., :] = noisy[..., None]
            else:
                out[..., k] = noisy
        return out


PLUGIN = Grain

# Black and white with 1/√3 of the strength, like pack_grain (modules/grain/engine.cpp, 0.57735f): with color three
# independent layers average in brightness to ≈ 1/√3
MONO_FACTOR = np.float32(0.57735)
# Offsets (dx, dy) in pixels for the autocorrelation of the grain in the output (parity, noise_stats): 1 px horizontal
# and vertical and (2, 2) measure clumps and dye clouds over several pixels. The engine reads them from parity.json
# ("lags").
STAT_LAGS = ((1, 0), (0, 1), (2, 2))
# Case grain_fine (photo scale, docs/49 TST-09): grains and clouds span several pixels, so also 4 and 8 px
STAT_LAGS_FINE = STAT_LAGS + ((4, 0), (0, 4), (8, 0), (0, 8))


def parity_info(case: str, manifest: dict) -> dict:
    """Further data of the parity cases grain and grain_fine (cli._write_parity): offsets of the autocorrelation
    (lags, STAT_LAGS or STAT_LAGS_FINE)."""
    return {"lags": [list(v) for v in (STAT_LAGS_FINE if case == "grain_fine" else STAT_LAGS)]}


def negative_density(dens, ctx: dict, u: dict):
    """dens (h, w, 3) density after color crossover and adjacency effects; ctx: log_h, px (unused; the grains hang on the
    pixel grid of the whole image, origin 0).

    u: strength (factor on the grain strength of the film, like s.grain in the engine), manifest (modules.grain: selected,
    values with the characteristics of the cell grain including strength and animate, bake.out), um_per_px, frame (image number of the
    renderer; only with animate, otherwise 0).
    Black and white computes with MONO_FACTOR of the strength like pack_grain. Without grain or with strength 0 dens comes
    back unchanged (like mod_grain[0].x = 0 in the shader).
    """
    entry = ((u.get("manifest") or {}).get("modules") or {}).get("grain")
    if not entry or not entry.get("selected"):
        return dens
    g = _cell_params(entry["values"])
    strength = float(np.float32(g["strength"]) * np.float32(u["strength"])
                     * (MONO_FACTOR if g["monochrome"] else np.float32(1.0)))
    if not strength > 0.0:
        return dens
    frame = int(u.get("frame", 0)) if g["animate"] else 0
    return cells.render(dens, g, strength, u["um_per_px"], frame).astype(dens.dtype)


def _cell_params(v: dict) -> dict:
    """Characteristics for cells.render from the baked values (bake.out): three layers (black and white computes only with
    layer 0), switches as bool."""
    return {"strength": v["strength"], "animate": bool(v["animate"]), "monochrome": bool(v["monochrome"]),
            "layers": [{"dmax": v["layer_dmax"][2 * i:2 * i + 2], "mass": v["layer_mass"][2 * i:2 * i + 2]}
                       for i in range(3)],
            "n": v["n"], "clumpUm": v["clump_um"], "cloudUm": v["cloud_um"], "sizeFactor": v["size_factor"],
            "split": v["split"], "reversal": bool(v["reversal"]), "sharedPattern": bool(v["shared"]),
            "layerShare": v["layer_share"]}


def _num(v, fallback: float = 0.0) -> float:
    """Number or default, like json::Value::num(fallback) in the engine (if the value is missing or not a number)."""
    return float(v) if isinstance(v, (int, float)) and not isinstance(v, bool) else fallback


def _nums(v, n: int) -> list[float]:
    """Exactly n numbers from a list, missing ones with 0, like fill() in modules/grain/engine.cpp."""
    vals = [_num(x) for x in v] if isinstance(v, list) else []
    return (vals + [0.0] * n)[:n]


def _set_values(out, g: dict) -> None:
    """Baked values from a section like grain in film.json, defaults like read_grain in modules/grain/engine.cpp:
    missing numbers 0 (num()), n and sizeFactor 1, missing list entries 0. Always three layers with two
    sub-layers each (coarse, fine); if the film has fewer, the last one repeats (like pack_grain until Plan 5b)."""
    layers = g["layers"]
    pick = [layers[min(i, len(layers) - 1)] for i in range(3)]
    out.set("strength", _num(g.get("strength")))
    out.set("animate", 1.0 if g.get("animate", True) else 0.0)
    out.set("monochrome", 1.0 if g.get("monochrome", False) else 0.0)
    out.set("layer_dmax", [x for lay in pick for x in _nums(lay.get("dmax"), 2)])
    out.set("layer_mass", [x for lay in pick for x in _nums(lay.get("mass"), 2)])
    out.set("n", _num(g.get("n"), 1.0))
    out.set("clump_um", _num(g.get("clumpUm")))
    out.set("cloud_um", _num(g.get("cloudUm")))
    out.set("size_factor", _num(g.get("sizeFactor"), 1.0))
    out.set("split", _nums(g.get("split"), 3))
    out.set("reversal", 1.0 if g.get("reversal", False) else 0.0)
    out.set("shared", 1.0 if g.get("sharedPattern", False) else 0.0)
    out.set("layer_share", min(max(_num(g.get("layerShare")), 0.0), 1.0))


def bake_from_pack(ctx, values: dict, out) -> None:
    """Baking from the pack (site film, not selectable: on every bake): characteristics of the cell grain (docs/11 §3.1) from
    the section grain in film.json, names in bake.out; no table, the grains arise when rendering. Without the
    section (or without layers) the module is not selected. Until Plan 5b pack_bake wrote the key grain into the manifest; the axis
    of B (allDensityMax) is still set by pack_bake.

    ctx: module_bake.BakeContext (film: film.json after the adjustments); values: empty (no block); out:
    module_bake.BakeOut.
    """
    g = ctx.film.get("grain")
    if g is None or not g.get("layers"):
        out.clear()
        return
    _set_values(out, g)


def bake_exact(plugin, ctx, m: dict, out) -> None:
    """Exact path of preview.bake: characteristics of the cell grain (docs/11 §3.1) via out like bake_from_pack, the grains
    arise when rendering. Raises the axis of B (ctx.amax) per layer to at least 1.02 · Dmax.

    It used to live in preview.bake (block "grain").
    """
    gr = plugin
    _set_values(out, {"strength": gr.values["strength"], "animate": gr.values["animatePreview"],
                      **cells.app_params(gr)})
    ctx.amax[:] = np.maximum(ctx.amax, np.array(gr.dmax) * 1.02)


def export_film(plugin, ctx) -> dict:
    """Film export (pack.export_film): characteristics of the cell grain for the section grain in film.json.

    plugin: prepared plugin Grain (dmax, mass); ctx: context of the export (unused). pack.py used to call
    grain_cells.app_params itself.
    """
    return cells.app_params(plugin)


def noise_stats(out: np.ndarray, base: np.ndarray, h: int, w: int, lags=STAT_LAGS) -> dict:
    """Statistics of the grain in the output, d = output − output(base) per pixel and channel, over all pixels, like
    check_parity_stats in engine/tests/test_film_pass.cpp. Result: mean and sd per channel, cc (correlation of the channels
    R–G, G–B, R–B: color versus luminance grain) and ac (autocorrelation of d − mean per offset from lags and channel,
    over all pairs, divided by the variance)."""
    d = np.asarray(out, np.float64).reshape(h, w, 3) - np.asarray(base, np.float64).reshape(h, w, 3)
    mean = d.mean(axis=(0, 1))
    z = d - mean
    sd = np.sqrt((z * z).mean(axis=(0, 1)))
    var = np.maximum(sd * sd, 1e-30)
    cc = [float((z[..., a] * z[..., b]).mean() / np.sqrt(var[a] * var[b])) for a, b in ((0, 1), (1, 2), (0, 2))]
    ac = []
    for dx, dy in lags:
        ys0, ys1 = slice(max(0, -dy), h - max(0, dy)), slice(max(0, dy), h - max(0, -dy))
        xs0, xs1 = slice(max(0, -dx), w - max(0, dx)), slice(max(0, dx), w - max(0, -dx))
        ac.append([float(v) for v in (z[ys0, xs0] * z[ys1, xs1]).mean(axis=(0, 1)) / var])
    return {"mean": mean.tolist(), "sd": sd.tolist(), "cc": cc, "ac": ac}


def stats_mismatch(eng: dict, lab: dict, tol_sd: float, tol_ac: float) -> list[str]:
    """Deviations between two noise_stats (empty = equal), like check_parity_stats: per channel standard deviation relative
    at most tol_sd from the engine and mean at most 0.1 standard deviations apart; correlation of the channels
    and every autocorrelation absolute at most tol_ac."""
    bad = []
    for k in range(3):
        if abs(lab["sd"][k] - eng["sd"][k]) > tol_sd * eng["sd"][k]:
            bad.append(f"Standard deviation {k}")
        if abs(lab["mean"][k] - eng["mean"][k]) > 0.1 * eng["sd"][k]:
            bad.append(f"Mean {k}")
    bad += [f"Channel correlation {i}" for i, (a, b) in enumerate(zip(eng["cc"], lab["cc"])) if abs(a - b) > tol_ac]
    bad += [f"Autocorrelation {i}" for i, (a, b) in enumerate(zip(eng["ac"], lab["ac"]))
            if max(abs(x - y) for x, y in zip(a, b)) > tol_ac]
    return bad
