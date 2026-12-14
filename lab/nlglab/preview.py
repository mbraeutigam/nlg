"""Preview chain: baked tables and a fused pass like in the viewfinder (docs/08, §3–4).

The exact reference model computes spectrally per pixel (≈ 12–14 µs/px in Python). The preview bakes small tables from
it once per preset combination and scene light and then computes only table lookups and
a few computation steps per pixel, exactly like the app's shader:

    scene XYZ → model RGB (3×3) → A: model grid LUT 3 × 33³ (ln H) + reachability map 3 × 64²
    → × exposure → reciprocity (1D per layer) → hooks of the modules (exposure, negative)
    → D: gradation 3 × 1024 (1D) with push/contrast as uniform values → hooks of the modules (density)
    → B: 3D LUT 33³ over dye amounts → output uniforms (scan: filtration, brightness, output curve;
      projection: brightness, stray light) → hooks of the modules (output) → linear sRGB

Effects live in the modules (modules/<id>/lab.py): the renderer calls their hooks via nlglab.gen.modules.apply_hook,
bake their functions bake_exact (EXACT_BAKES). preview.py knows no module by name (test_preview_has_no_module_code).

The renderer reads only the tables and uniform values (`PreviewTables`), not the plugins. What it needs, the app
needs too; `export` writes exactly that as .bin files (fp16) and manifest.json.
Spatial subtleties below half a pixel (adjacency effects, scanner optics) are dropped as in the viewfinder, irradiation
exists only in the lab; dynamics mapping and sharpening of the scan exist only in development (note in the manifest).
"""

from __future__ import annotations

import json
import time
from collections.abc import Mapping
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import numpy as np

from . import __version__, modkit
from .hue import LN10, keep_hue_lin, keep_hue_log, look_spread, scan_gamma
from .context import Context, VirtualCamera
from .effects.plate import dim_ev
from .gen import modules as gen_modules
from .modkit import Lut3D, bilinear, half, lerp1d
from .module_bake import BakeContext, BakeOut, baked_plugins, exclusive_keep
from .modules_schema import RETIRED_MANIFEST_KEYS
from .pipeline import Pipeline, build, prepare
from .presets import PresetLibrary
from .sources.raw import luma_grid
from .spectral import illuminant as get_illuminant
from .upsampling import SHAPE_S

FORMAT_VERSION = 1
FILM_ORDER = ("film-exposure", "reciprocity", "multi-exposure", "light-leak", "halation", "irradiation", "aging",
              "cross-process", "develop", "second-exposure", "adjacency", "dyes", "silver-retention", "grain", "sandwich", "dodge-burn")
POINT_LOG = 0.025  # Kopierlichtpunkt in log H
SCENE_PLUGINS = ("stack", "filter", "graduated", "pinhole", "diffusion", "glow", "starburst", "veil")  # before the exposure (13, §3)
OUTPUT_KINDS = {("scan",): "scan", ("projection",): "projection", ("print", "projection"): "print",
                ("print", "silver-retention-print", "projection"): "print", ("paper-color", "reflection"): "print",
                ("paper-bw", "reflection"): "paper", ("paper-bw", "toning", "reflection"): "paper",
                ("paper-bw", "second-exposure-paper", "reflection"): "paper",
                ("paper-bw", "second-exposure-paper", "toning", "reflection"): "paper",
                ("neutral-view",): "neutral"}
RECIP_LOG_E = (-7.0, 5.0)  # range of the reciprocity table, log10 lx
# Frame entries of the lab that are not controls (PreviewRenderer.uniforms(**frame)): exposure time, paper times and
# EV offset of the print, source of the prepasses, viewfinder instead of photo, image crop
LAB_FRAME_INPUTS = ("frame_w", "frame_h", "shutter_s", "paper_times", "print_ev_offset", "prepass_source", "viewfinder",
                    "orientation", "scene_white", "depth", "um_per_px", "dim_ev")
# Controls of the core without lab computation: only the neutral value (tolerance) is allowed, otherwise ValueError (R58).
# Empty since docs/49 TST-16: core.shadows is computed in _film_out like film_pass.cpp.
LAB_UNSUPPORTED: dict[str, tuple[float, float]] = {}
# Strength of the preset (docs/27, film_with_strength in film_common.glsl): D65 gray 0.18 as gray reference, XYZ → linear
# sRGB (columns of the mat3 in the shader as rows), luminance weights
STRENGTH_GREY = np.array([0.9505, 1.0, 1.089], np.float32) * np.float32(0.18)
XYZ_TO_SRGB = np.array([[3.2406, -1.5372, -0.4986], [-0.9689, 1.8758, 0.0415], [0.0557, -0.2040, 1.0570]], np.float32)
LUMA = np.array([0.2126, 0.7152, 0.0722], np.float32)


def strength_is_neutral(s: float) -> bool:
    """Full strength like in the shader: abs(f.strength.x − 1.0) < 0.001 in float32; f.strength.x is already limited
    to 0 … 2 (FilmPass::update)."""
    x = np.float32(np.clip(np.float32(s), np.float32(0.0), np.float32(2.0)))
    return bool(abs(x - np.float32(1.0)) < np.float32(0.001))


def linear_to_srgb(c: np.ndarray) -> np.ndarray:
    """sRGB encoding like linear_to_srgb in film_common.glsl (limited to 0 … 1), float32."""
    c = np.clip(c, 0.0, 1.0).astype(np.float32)
    return np.where(c < np.float32(0.0031308), c * np.float32(12.92),
                    np.float32(1.055) * c ** np.float32(1.0 / 2.4) - np.float32(0.055)).astype(np.float32)


def srgb_to_linear(c: np.ndarray) -> np.ndarray:
    """Inverse like srgb_to_linear in film_common.glsl, float32."""
    c = np.asarray(c, np.float32)
    return np.where(c < np.float32(0.04045), c / np.float32(12.92),
                    ((c + np.float32(0.055)) / np.float32(1.055)) ** np.float32(2.4)).astype(np.float32)


def _unknown_name(name: str) -> str:
    """Error message for an unknown name in uniforms; old names (RETIRED_NAMES) with the new name."""
    if name in gen_modules.RETIRED_NAMES:
        return f"Old name {name}: now called {', '.join(gen_modules.RETIRED_NAMES[name])}"
    return (f"Unknown name {name}: controls as <module>.<control> or core.<control> under settings, frame entries "
            f"only {', '.join(LAB_FRAME_INPUTS)}")


# ---------------------------------------------------------------------------------------------------------------
# Interpolation like on the GPU: half, lerp1d, bilinear and Lut3D live in nlglab.modkit (public for the modules)


def trilinear(lut: np.ndarray, z: np.ndarray, y: np.ndarray, x: np.ndarray, block: np.ndarray | None = None) -> np.ndarray:
    """One-off lookup without an intermediate cache (tests)."""
    return Lut3D(lut)(z, y, x, block)


def smoothstep_inverse(x: np.ndarray) -> np.ndarray:
    """u with u²(3 − 2u) = x, for x in 0 … 1 (axis s of the model grid)."""
    x = np.clip(x, 0.0, 1.0)
    return 0.5 - np.sin(np.arcsin(1.0 - 2.0 * x) / 3.0)


# ---------------------------------------------------------------------------------------------------------------
# Tables


@dataclass
class PreviewTables:
    """Everything the viewfinder needs: manifest (uniform values, axes, formats) and tables in fp16."""

    manifest: dict
    arrays: dict[str, np.ndarray] = field(default_factory=dict)

    @property
    def nbytes(self) -> int:
        return int(sum(a.nbytes for a in self.arrays.values()))

    def save(self, directory: Path) -> list[Path]:
        directory = Path(directory)
        directory.mkdir(parents=True, exist_ok=True)
        files = []
        tables = {}
        layouts = {**gen_modules.table_layouts(), **TABLE_LAYOUTS}
        for name, arr in self.arrays.items():
            arr = np.ascontiguousarray(arr, dtype="<f2")
            path = directory / f"{name}.bin"
            path.write_bytes(arr.tobytes())
            tables[name] = {"file": path.name, "dtype": "float16", "shape": list(arr.shape), "bytes": arr.nbytes,
                            "layout": layouts.get(name, "")}
            files.append(path)
        manifest = dict(self.manifest, tables=tables)
        mpath = directory / "manifest.json"
        mpath.write_text(json.dumps(manifest, indent=2, ensure_ascii=False), encoding="utf-8")
        return [mpath, *files]

    @classmethod
    def load(cls, directory: Path) -> "PreviewTables":
        directory = Path(directory)
        manifest = json.loads((directory / "manifest.json").read_text(encoding="utf-8"))
        if manifest.get("formatVersion") != FORMAT_VERSION:
            raise ValueError(f"Preview tables: format version {manifest.get('formatVersion')} instead of {FORMAT_VERSION}.")
        for key in RETIRED_MANIFEST_KEYS:  # like load_from_directory (engine/src/film/tables.cpp)
            if key in manifest:
                raise ValueError(f"Manifest: {key}: stale manifest, rebake")
        arrays = {}
        for name, info in manifest["tables"].items():
            raw = np.frombuffer((directory / info["file"]).read_bytes(), dtype="<f2")
            arrays[name] = raw.reshape(info["shape"]).astype(np.float16)
        return cls(manifest, arrays)


TABLE_LAYOUTS = {
    "a_lut": "[m][s][c1][c2][ln H r,g,b,0]; m = brightest channel (0 r, 1 g, 2 b); as 3D texture per m: x = c2, y = c1, z = u(s)",
    "a_reach": "[m][c1][c2] reachable brightness s; 2D texture per m: x = c2, y = c1",
    "d_curves": "[layer][i] dye amount over log10 H in develop.range[layer]",
    "recip": "[layer][i] correction in stops over log10 E in reciprocity.logERange",
    "b_lut": "[b][g][r][value, 0]; 3D texture: x = r, y = g, z = b over dye amount 0 … output.amountMax",
    "print_curves": "[layer][i] dye amount of the print over log H in output.printLogERange",
    "c_lut": "[b][g][r][linear RGB, 0] over dye amount of the print 0 … output.printAmountMax",
}  # tables of the modules: TABLE_LAYOUTS in their lab.py (gen_modules.table_layouts)


# ---------------------------------------------------------------------------------------------------------------
# Baking


def _plugins(pipe: Pipeline) -> tuple[dict, str]:
    shorts = [p.short for p in pipe.plugins if p.short not in SCENE_PLUGINS]
    film = [s for s in shorts if s in FILM_ORDER]
    out = tuple(s for s in shorts if s not in FILM_ORDER)
    order = [s for s in FILM_ORDER if s in film]
    if film != order or shorts[: len(film)] != film:
        raise ValueError(f"Preview: unexpected order of the film plugins {shorts}.")
    for need in ("film-exposure", "develop") if out == ("neutral-view",) else ("film-exposure", "develop", "dyes"):
        if need not in film:
            raise ValueError(f"Preview: film plugin {need} is missing.")
    if out not in OUTPUT_KINDS:
        raise ValueError(f"Preview: output {out} is not supported.")
    return plugin_map(pipe), OUTPUT_KINDS[out]


def plugin_map(pipe) -> dict:
    """Plugins by short name; the color print (color print process) is also under "print", it is a print with
    reflected light."""
    ps = {p.short: p for p in pipe.plugins}
    if "paper-color" in ps:
        ps["print"] = ps["paper-color"]
    return ps


def bake(
    lib: PresetLibrary,
    film: str,
    output: str | None = None,
    *,
    overrides: dict[str, Any] | None = None,
    groups_from: dict[str, str] | None = None,
    extras: dict[str, list[str]] | None = None,
    illuminant: str = "D55",
    width_px: int = 1440,
    height_px: int = 1080,
    exposure_index: float | None = None,
    shutter_s: float = 1 / 125,
    seed: int = 0,
    n_a: int = 33,
    n_b: int = 33,
    n_d: int = 1024,
) -> PreviewTables:
    """Bake tables for a preset combination under a scene light. Exposure (EV), push, contrast,
    grain and halation strength, scan brightness and filtration stay uniform values.

    The core bakes A (with mask), reciprocity, D, B and the output; the modules bake their part via
    bake_exact(plugin, ctx, m, out) from gen_modules.EXACT_BAKES, called in chain order, once per plugin of the
    chain, after D and before B. plugin: prepared lab plugin; m: manifest; out: BakeOut of the module (None without
    bake; a module with bake that lost the exclusion group is not called). ctx: module_bake.BakeContext
    with context (Context after prepare), plugins (plugins by short name), chain (plugins of the chain), width_px,
    height_px, um_per_px (quarter(), frame_h_mm), h_white, log10_h_mid_box, a_masked (tables A with mask from
    fe.masked, float32), n_d, output_kind, amax (axis of B per layer, changeable in place) and notes (notes in the
    manifest). Lab-only modules (lab_only) write their entries here (sceneOptics, values for render)."""
    t0 = time.perf_counter()
    pipe = build(lib, film, output, overrides, groups_from, extras)
    ps, out_kind = _plugins(pipe)
    ill = get_illuminant(illuminant)
    ctx = Context(illuminant=ill, illuminant_label=illuminant,
                  camera=VirtualCamera(exposure_comp_ev=0.0, exposure_index=exposure_index, shutter_s=shutter_s), seed=seed)
    ctx.set_geometry(width_px, height_px)
    ctx.extras["image_shape"] = (height_px, width_px)
    prepare(pipe, ctx)
    arrays: dict[str, np.ndarray] = {}
    notes: list[str] = []
    m: dict[str, Any] = {
        "formatVersion": FORMAT_VERSION,
        "generator": f"nlglab {__version__}",
        "presets": pipe.refs(),
        "extras": {r: list(v) if not isinstance(v, str) else [v] for r, v in (extras or {}).items()},
        "status": pipe.status_label,
        "overrides": overrides or {},
        "groupsFrom": groups_from or {},
        "illuminant": illuminant,
        "geometry": {"widthPx": width_px, "heightPx": height_px, "umPerPx": ctx.um_per_px, "format": ctx.film_format},
        "chain": [p.short for p in pipe.plugins],
        "output": {"kind": out_kind},
        "modules": {},  # bake result of the modules (module_bake.BakeOut), like PreviewTables::modules in the engine
    }
    # For each plugin of the chain whose module has bake, one BakeOut (so that it is selected in the manifest); the exact
    # path writes the module's baked values over it
    plugin_module = gen_modules.PLUGIN_MODULE
    bake_outs = {plugin_module[p.short]: BakeOut(plugin_module[p.short], m, arrays)
                 for p in pipe.plugins if p.short in baked_plugins()}
    # Exclusion groups (exclusive) like module_bake.resolve_selection: the module with the later bake site stays,
    # at the same site the later one in the chain
    order = list(bake_outs)
    for mod, keep in zip(order, exclusive_keep(order)):
        if not keep:
            del bake_outs[mod], m["modules"][mod]

    # A: scene → layer exposure in the model grid (ln H at h_white = 1)
    fe = ps["film-exposure"]
    table = fe.table
    s_min = float(table.s_min)
    u = np.linspace(0.0, 1.0, n_a)
    s_grid = s_min + (1.0 - s_min) * u * u * (3 - 2 * u)
    c_grid = np.linspace(0.0, 1.0, n_a)
    S, C1, C2 = np.meshgrid(s_grid, c_grid, c_grid, indexing="ij")
    sets = [fe.weights] + [wts for _fn, wts in fe.masked]
    luts = [np.zeros((3, n_a, n_a, n_a, 4), np.float32) for _ in sets]
    for mm in range(3):
        rgb = np.zeros(S.shape + (3,))
        rgb[..., mm] = S
        rgb[..., (mm + 2) % 3] = S * C1
        rgb[..., (mm + 1) % 3] = S * C2
        hs, _ = fe.exposure_unit(rgb.reshape(-1, 3), sets)
        for lut, h in zip(luts, hs):
            lut[mm, ..., :3] = np.log(np.maximum(h, 1e-30)).reshape(n_a, n_a, n_a, 3)
    arrays["a_lut"] = half(luts[0])  # the tables with mask (luts[1:]) are baked by the mask's module (ctx.a_masked)
    arrays["a_reach"] = half(np.stack([table._reachable_map(mm) for mm in range(3)]))
    m["exposure"] = {
        "sceneToModelRgb": fe.scene_to_rgb.tolist(),
        # light source × sensitivity (× filter) per layer, 380 … 780 nm in 5 nm; for lateral CA
        "layerWeights": np.asarray(fe.weights, float).tolist(),
        "sMin": s_min,
        "sAxis": "s = sMin + (1 − sMin) · u²(3 − 2u), u = 0 … 1",
        "chroma": "c1 = rgb[(m+2)%3] / s, c2 = rgb[(m+1)%3] / s, s = rgb[m] = max(rgb)",
        "hWhite": float(fe.h_white),
        "filterFactor": float(fe.filter_factor),
        "log10HMid": ctx.film.log10_h_mid,
        "iso": ctx.film.iso,
        "exposureIndex": ctx.film.exposure_index,
    }

    # Reciprocity: failure per layer, uniform values time and sensitometer time
    if "reciprocity" in ps:
        rc = ps["reciprocity"]
        log_e = np.linspace(*RECIP_LOG_E, 512)
        arrays["recip"] = half(np.stack([rc.failure(log_e, i) for i in range(3)]))
        t = rc.values["exposureTimeS"] or ctx.camera.shutter_s  # after preparing (pinhole, long exposure)
        m["reciprocity"] = {"amount": rc.values["amount"], "exposureTimeS": t,
                            "referenceTimeS": rc.values["referenceTimeS"], "logERange": list(RECIP_LOG_E)}

    # D: gradation per layer over log10 H; push and contrast as uniform values
    dev = ps["develop"]
    curves = []
    for i, (lo, hi) in enumerate(dev.range):
        curves.append(dev.curve_value(i, np.linspace(lo, hi, n_d)))
    arrays["d_curves"] = half(np.stack(curves))
    a_shift, a_gain, a_fog = dev.mod_values(ctx)
    m["develop"] = {"push": dev.values["pushPull"], "contrast": dev.values["contrast"], "dmax": list(dev.dmax),
                    "mods": {"shift": a_shift.tolist(), "gain": a_gain.tolist(), "fog": a_fog.tolist(),
                             "note": "Aging and process activity, act like push"},
                    "fog": [float(f) for f in dev.fog], "range": [list(r) for r in dev.range],
                    "pushTable": dev.push_table.tolist(),
                    "pushTableColumns": "Stops, shift R/G/B (log H), contrast R/G/B, fog R/G/B"}

    # Largest dye amount per layer for the axes of B: current setting up to push +1 and contrast +10 %
    push0, con0 = dev.values["pushPull"], dev.values["contrast"]
    amax = np.zeros(3)
    for push in (push0, min(push0 + 1.0, float(dev.push_table[-1, 0]))):
        shift, gain, dfog = dev.push_values(push)
        gain, dfog = gain * a_gain, dfog + a_fog
        for i in range(3):
            top = float(np.nanmax(curves[i]))
            amax[i] = max(amax[i], dev.fog[i] + dfog[i] + (top - dev.fog[i]) * gain[i] * con0 * 1.1)

    # Modules of the chain bake their part (EXACT_BAKES), in chain order
    exact = dict(gen_modules.EXACT_BAKES)
    bctx = BakeContext(context=ctx, plugins=ps, chain=list(pipe.plugins), width_px=width_px, height_px=height_px,
                       um_per_px=ctx.um_per_px, h_white=fe.h_white, log10_h_mid_box=ctx.film.log10_h_mid_box,
                       a_masked=luts[1:], n_d=n_d, output_kind=out_kind, amax=amax, notes=notes)
    for p in pipe.plugins:
        if p.short in exact:
            mod = plugin_module[p.short]
            if mod in gen_modules.BAKE_SITE and mod not in bake_outs:
                continue  # exclusion group lost: not selected
            exact[p.short](p, bctx, m, bake_outs.get(mod))

    # B: dye amounts → output (scan: reconstructed log exposure e; projection: linear RGB without
    # brightness and stray light; print: including printing lights, so rebake with different printing lights)
    axes = [np.linspace(0.0, amax[i], n_b) for i in range(3)]
    B, G, R = np.meshgrid(axes[2], axes[1], axes[0], indexing="ij")
    amounts = np.stack([R, G, B], axis=-1).reshape(-1, 3)
    b_vals = _output_eval(ps, out_kind, amounts, ctx)
    b_lut = np.zeros((n_b, n_b, n_b, 4), np.float32)
    b_lut[..., : b_vals.shape[1]] = b_vals.reshape(n_b, n_b, n_b, b_vals.shape[1])
    arrays["b_lut"] = half(b_lut)
    m["output"]["amountMax"] = amax.tolist()
    if out_kind == "print":  # second part: print log H → print curves (1D) → projection (3D); printing lights uniform
        prt = ps["print"]
        pcurves = np.stack([prt._develop(np.repeat(np.linspace(*prt.range[i], n_d)[:, None], 3, axis=1))[:, i]
                            for i in range(3)])
        arrays["print_curves"] = half(pcurves)
        pmax = pcurves.max(axis=1) * 1.02
        pax = [np.linspace(0.0, pmax[i], n_b) for i in range(3)]
        Bp, Gp, Rp = np.meshgrid(pax[2], pax[1], pax[0], indexing="ij")
        c_lut = np.zeros((n_b, n_b, n_b, 4), np.float32)
        c_lut[..., :3] = _view(ps, np.stack([Rp, Gp, Bp], axis=-1).reshape(-1, 3), ctx).reshape(n_b, n_b, n_b, 3)
        arrays["c_lut"] = half(c_lut)
        m["output"]["printLogERange"] = [list(r) for r in prt.range]
        m["output"]["printAmountMax"] = pmax.tolist()
    if out_kind == "paper":  # B&W paper (13, §6.1): times as uniform values, density → color as a 1D table
        pa, rf = ps["paper-bw"], ps["reflection"]
        t00, t5 = pa.times()
        d_axis = np.linspace(0.0, pa.values["dmax"] * 1.05, n_d)
        if "paper_view" not in arrays:  # otherwise already baked by a module (shared table, e.g. toning)
            dens = np.zeros((n_d, 3))
            dens[:, 0] = d_axis
            arrays["paper_view"] = half((rf.reflectance_xyz(dens, ctx) @ rf.to_rgb.T).T)
        m["output"].update({
            "times": [t00, t5], "autoScale": pa.k, "exposureEv": pa.values["exposureEv"], "split": pa.values["split"],
            "gammaHard": pa.gamma["hard"], "gammaSoft": pa.gamma["soft"], "dmax": pa.values["dmax"],
            "brightnessEv": rf.values["brightnessEv"], "densityMax": float(d_axis[-1]),
            "curve": "H_hard = 10^b0·t00 + 10^b2·t5, H_soft = 10^b1·t00 + 10^b3·t5 (times · autoScale · 2^EV); "
                     "D = Dmax·(1 − e^(−(D_h + D_s)/Dmax)), D_e = Dmax/(1 + H_e^(−γ_e)); color = paper_view(D)",
        })
    elif out_kind == "neutral":  # film "Standard" (docs/45): relative exposure per layer as a 1D table
        nv = ps["neutral-view"]
        arrays["neutral_curves"] = half(nv.rel_table(amax))
        m["output"].update({"brightnessEv": nv.values["brightnessEv"], "midGrey": nv.values["midGrey"],
                            "hueKeep": nv.values["hueKeep"], "toneContrast": nv.values["toneContrast"],
                            "toRgb": nv.matrix.tolist(),
                            "curve": "rel = neutral_curves(D / amountMax) per layer; lin = toRgb · rel · light · "
                                     "2^brightness; c = (lin / 0.18)^toneContrast; out = a·c / (1 + a·c), a = midGrey / (1 − midGrey)"})
    elif out_kind == "scan":
        sc = ps["scan"]
        v = sc.values
        if v["dynamics"]["strength"] > 0 and v["dynamics"]["algorithm"] != "none":
            notes.append("Dynamics mapping of the scan only in development, not in the viewfinder.")
        if v["sharpen"]["algorithm"] != "none" and v["sharpen"]["amount"] > 0:
            notes.append("Scan sharpening only in development, not in the viewfinder.")
        f = v["filtration"]
        m["output"].update({
            "gamma": sc.gamma.tolist(), "filtrationCC": [f["c"], f["m"], f["y"]], "brightnessEv": v["brightnessEv"],
            "grayBalance": v["grayBalance"], "blackDensity": v["blackDensity"], "k": float(sc.k), "e0": float(sc.e0),
            "curve": "out = 10^(−blackDensity / (1 + 10^(k·(e − e0)))), e = LUT + 0.01·CC/γ + brightness·log10 2",
            "opticsUm": v["opticsUm"], "hueKeep": v["hueKeep"], "hueSpread": look_spread(sc.e_matrix),
        })
    else:
        pr = ps.get("projection") or ps["reflection"]  # print: surface reflection is already in c_lut
        m["output"].update({"brightnessEv": pr.values["brightnessEv"], "flare": pr.values.get("flare", 0.0),
                            "curve": "out = (LUT · 2^brightness + stray light) / (1 + stray light)"})
        if out_kind == "print":
            pv = ps["print"].values
            m["output"]["printerPoints"] = [pv["printerPoints"][k] for k in ("red", "green", "blue")]
            m["output"]["curve"] = ("log H_print = b_lut + points · 0.025 + EV · log10 2; "
                                    "out = (c_lut(log H_print) · 2^brightness + stray light) / (1 + stray light)")

    m["rebakeOn"] = ["Film or output preset", "Scene light", "Spectra and curves", "Printing lights"]
    m["notes"] = notes + list(ctx.notes)
    m["bakeSeconds"] = round(time.perf_counter() - t0, 2)
    return PreviewTables(m, arrays)


def _output_eval(ps: dict, kind: str, amounts: np.ndarray, ctx: Context) -> np.ndarray:
    if kind == "scan":
        sc = ps["scan"]
        return sc.invert(sc.scan_density(amounts, ctx))
    if kind == "paper":  # four exposures (filter 00/5 × emulsion hard/soft) at time 1, as log10
        pa = ps["paper-bw"]
        out = np.empty((len(amounts), 4))
        for start in range(0, len(amounts), 65536):
            out[start : start + 65536] = np.log10(np.maximum(pa.exposures(amounts[start : start + 65536]), 1e-12))
        return out
    if kind == "neutral":  # B stays empty: the inverse is in the 1D table neutral_curves
        return np.zeros((len(amounts), 3))
    if kind == "print":  # exposure of the print film without printing light points (those are uniform values)
        prt = ps["print"]
        out = np.empty_like(amounts)
        for start in range(0, len(amounts), 65536):
            out[start : start + 65536] = prt._log_exposure(amounts[start : start + 65536]) + prt.offset
        return out
    return _view(ps, amounts, ctx)


def _view(ps: dict, amounts: np.ndarray, ctx: Context) -> np.ndarray:
    """View (projection or print in reflected light) without brightness and stray light."""
    flat = amounts.reshape(-1, 3)
    out = np.empty_like(flat)
    if "reflection" in ps:  # color print: reflectance with surface reflection
        rf = ps["reflection"]
        for start in range(0, len(flat), 65536):
            out[start : start + 65536] = rf.reflectance_xyz(flat[start : start + 65536], ctx) @ rf.to_rgb.T
        return out
    pr = ps["projection"]
    for start in range(0, len(flat), 65536):
        xyz = ctx.dyes.transmittance(flat[start : start + 65536]) @ pr.weights
        out[start : start + 65536] = xyz @ pr.to_rgb.T
    return out


# ---------------------------------------------------------------------------------------------------------------
# Rendering


@dataclass
class FrameState:
    """State between frames: images of the modules' prepasses (e.g. halation of the previous frame, downscaled)."""

    modules: dict = field(default_factory=dict)
    frame: int = 0


class PreviewRenderer:
    """Fused pass on the CPU (numpy), computation path like in the shader. Intermediate values in fp16.

    The renderer contains only the core per spec §5.1 (A LUT with reciprocity, D curves, output kinds) and calls the
    modules via their hooks (gen_modules.apply_hook) at the places from HOOK_SIGNATURES, like the shader. The pixel grid
    (modkit.pixel_grid: p, px) is created once per render and goes to all hooks. state (FrameState.modules) and frame
    carry the modules' prepasses across frames. Further exposures are computed by the modules via the core function expose
    (settings["expose"]) from settings["extra_scenes"]. Lab-only modules (lab_only) it calls at the call sites without
    an engine counterpart (gen_modules.apply_lab_hook): scene.frames before the exposure and negative.second after
    negative.density, with the inputs frames and sandwich from render.
    """

    def __init__(self, tables: PreviewTables):
        self.t = tables
        self.m = tables.manifest
        self.a = {k: v.astype(np.float32) for k, v in tables.arrays.items()}
        self.lut_a = Lut3D(self.a["a_lut"])
        self.lut_b = Lut3D(self.a["b_lut"])
        self.lut_c = Lut3D(self.a["c_lut"]) if "c_lut" in self.a else None
        self.state = FrameState()

    def uniforms(self, settings: Mapping[str, Any] | None = None, **frame) -> dict:
        """Uniforms for one pass: controls under their name and frame entries (LAB_FRAME_INPUTS).

        settings: controls of the modules ("<module>.<control>", gen_modules.DEFAULTS) and of the core ("core.<control>",
        gen_modules.CORE_SETTINGS), e.g. {"grain.strength": 0.0, "core.ev": 1.0}. frame: only LAB_FRAME_INPUTS
        (shutter_s, frame_w …). Defaults of the modules from their module.yaml, those of the core from the manifest (push and
        contrast of the film, filtration, printing lights and brightness of the output). A value of None keeps the default.
        Unknown names, old names (RETIRED_NAMES, with a hint to the new name), controls under frame and
        frame entries under settings are a ValueError, as are core values without lab computation (LAB_UNSUPPORTED).
        """
        settings = dict(settings or {})
        known = set(gen_modules.CORE_SETTINGS) | set(gen_modules.DEFAULTS)
        for k in settings:
            if k in LAB_FRAME_INPUTS:
                raise ValueError(f"{k} is a frame entry, not a control: pass it as a keyword ({k}=…), "
                                 "not under settings")
            if k not in known:
                raise ValueError(_unknown_name(k))
        for k in frame:
            if k in known:
                raise ValueError(f"{k} is a control, not a frame entry: pass it under settings={{{k!r}: …}}")
            if k not in LAB_FRAME_INPUTS:
                raise ValueError(_unknown_name(k))
        m = self.m
        out = m["output"]
        u = dict(gen_modules.CORE_SETTINGS)
        # Defaults of the core from the manifest; the vectors filtration and printing lights as single values _0 … _2
        u.update({"core.push": m["develop"]["push"], "core.contrast": m["develop"]["contrast"],
                  "core.brightness_ev": out.get("brightnessEv", 0.0)})
        for name, vec in (("filtration_cc", out.get("filtrationCC", [0.0, 0.0, 0.0])),
                          ("printer_points", out.get("printerPoints", [0.0, 0.0, 0.0]))):
            u.update({f"core.{name}_{i}": vec[i] for i in range(3)})
        u.update(gen_modules.DEFAULTS)
        # Frame entries: exposure time, paper times and offset of the print, prepasses of the modules (halation …) from
        # frame N ("current") or N−1 ("previous", viewfinder approximation), viewfinder: viewfinder instead of photo (like
        # ModuleFrame::camera_input), image crop (share of width, height; like ModuleFrame), orientation (EXIF code of the
        # photo; the film pass runs on the unrotated image, like the input haze.orientation in the engine), scene_white
        # (XYZ of the scene light, Y = 1; the engine takes it from the pack, PreviewTables::scene_white_xyz, D65 for tables
        # from a folder), depth (depth map of the scene over the film-pass image, 1 = near; None = without, a number = the
        # synthetic map of the parity cases, nlglab.scene_depth), dim_ev (light that a plate is missing, in EV; None =
        # measured from the scene)
        u.update({"frame_w": 1.0, "frame_h": 1.0, "shutter_s": m.get("reciprocity", {}).get("exposureTimeS", 1 / 125),
                  "paper_times": out.get("times", [0.5, 0.5]), "print_ev_offset": 0.0, "prepass_source": "current",
                  "viewfinder": False, "orientation": 1,
                  "scene_white": (0.95047, 1.0, 1.08883), "depth": None, "um_per_px": None, "dim_ev": None})
        u.update({k: v for k, v in settings.items() if v is not None})
        u.update({k: v for k, v in frame.items() if v is not None})
        for k, (neutral, tol) in LAB_UNSUPPORTED.items():
            if abs(float(u[k]) - neutral) > tol:
                raise ValueError(f"{k}: not implemented in the lab (only {neutral:g} possible, got {u[k]!r})")
        return u

    def render(self, scene_xyz: np.ndarray, exposures: list[np.ndarray] | None = None,
               frames: list[np.ndarray] | None = None, sandwich: np.ndarray | None = None, *,
               settings: Mapping[str, Any] | None = None, **frame) -> np.ndarray:
        """exposures: further scenes for the modules (settings["extra_scenes"], e.g. partial exposures of a
        multiple exposure); frames: further images of the long-exposure sequence (call site scene.frames); sandwich: scene
        of the second negative (call site negative.second). All in the size of scene_xyz. settings and frame as with
        uniforms."""
        u = self.uniforms(settings, **frame)
        m = self.m
        h, w, _ = scene_xyz.shape
        um = 1000.0 * 36.0 / max(h, w) if m["geometry"]["format"] == "135" else m["geometry"]["umPerPx"]
        um = m["geometry"]["umPerPx"] if abs(um / m["geometry"]["umPerPx"] - 1) < 0.02 else um
        if u["um_per_px"]:  # frame entry: pixel size on the film of a larger photo (like s.um_per_px in the engine)
            um = float(u["um_per_px"])
        # Pixel grid once per image (p = position in the scene image in uv, px = pixel center; pxf = px flat (N, 2))
        p, px = modkit.pixel_grid(h, w)
        pxf = px.reshape(-1, 2)
        hs = self._settings(u, um, h, w)
        hs["dim_ev"] = self._dim_ev(scene_xyz, u)
        # Inputs of the call sites only in the lab (gen_modules.LAB_ONLY_HOOKS, modules with lab_hook)
        lab_inputs = dict(frames=frames, sandwich=sandwich)

        def expose(xyz: np.ndarray, shutter_s: float | None = None) -> np.ndarray:
            """Core function for the modules: further exposure without light sources and lens, like
            multi_exposure_src in the engine; with its own time, reciprocity and exposure.model see a copy with this
            time."""
            if shutter_s is None:
                return self._expose_a(xyz, u, pxf, hs)
            return self._expose_a(xyz, dict(u, shutter_s=shutter_s), pxf, dict(hs, shutter_s=shutter_s))

        hs["expose"] = expose
        hs["develop"] = lambda log_h: self._develop(log_h, u)  # core function for the modules (call site negative.second)
        hs["extra_scenes"] = list(exposures or [])
        try:
            # A module may fold a burst by position into one scene (fold_burst in its lab.py, None = off), like
            # OffscreenRenderer::add_exposure
            for mod_id, mod in gen_modules.LAB.items():
                if hasattr(mod, "fold_burst"):
                    folded = mod.fold_burst(scene_xyz, hs["extra_scenes"], gen_modules.module_settings(mod_id, hs))
                    if folded is not None:
                        scene_xyz, hs["extra_scenes"] = folded, []
            # Call site scene.frames (lab only): scene before the exposure, e.g. mean of an image sequence
            scene_xyz = gen_modules.apply_lab_hook("scene.frames", scene_xyz, lab_inputs, hs)
            log_h, L, lens = self._expose(scene_xyz, u, p, px, pxf, hs)
            lin = 10.0 ** log_h
            del log_h
            # Strength: hold the scene light after the scene.* hooks (L) until the end, like film.frag; at full strength
            # not (p and L then need only the hooks before the exposure; memory)
            neutral = strength_is_neutral(u["core.strength"])
            strength_ctx = None if neutral else {"p": p, "px": px, "pxf": pxf, "u": u, "settings": hs, "lens": lens}
            del p, lens
            if neutral:
                L = None
            # Hook exposure.sum, like exposure_layers in the shader
            log_h = gen_modules.apply_hook("exposure.sum", np.log10(np.maximum(lin, 1e-12)).reshape(h, w, 3),
                                           {"px": px}, hs)
            del lin
            # log_h continues unrounded: the engine computes the film chain in float32 (rounded to fp16 until Plan 5b,
            # task 5)
            film = self._film_and_output(log_h, u, h, w, px, pxf, hs, lab_inputs)
            return film if neutral else self.film_with_strength(film, L, strength_ctx)
        finally:
            # expose encloses hs (reference cycle); do not hold the scenes beyond render
            hs.pop("expose", None)
            hs.pop("develop", None)
            hs.pop("extra_scenes", None)
            # Prepasses per image (modkit.frame_prepass) apply only to this render, even on abort
            self.state.modules.pop(modkit.PREPASS_KEY, None)

    def _settings(self, u: dict, um: float, h: int, w: int) -> dict:
        """settings for apply_hook: uniforms and image details (FRAME_KEYS), state of the modules, baked tables.
        exposure_offset like f.expo.y in the shader, frame = frame number (grain), base_glow = share by which the film lacks an
        anti-halation layer: the largest base_glow(u) among the modules that define one in their lab.py; plate = (share, weights)
        of a single emulsion instead of three film layers: plate(u) of the modules that define one, the largest share; at the same
        share the first in the order of the hook exposure.light, because its light reaches the others already neutral."""
        offset = float(np.log10(self.m["exposure"]["hWhite"]) + u["core.ev"] * np.log10(2.0))
        m = dict(u, manifest=self.m)
        return dict(u, width=w, height=h, um_per_px=um, manifest=self.m, state=self.state.modules, arrays=self.a,
                    exposure_offset=offset, frame=self.state.frame,
                    base_glow=max(mod.base_glow(gen_modules.module_settings(mod_id, u))
                                  for mod_id, mod in gen_modules.LAB.items() if hasattr(mod, "base_glow")),
                    plate=max((gen_modules.LAB[mod_id].plate(gen_modules.module_settings(mod_id, m))
                               for mod_id, _ in gen_modules.HOOKS["exposure.light"]
                               if hasattr(gen_modules.LAB[mod_id], "plate")), key=lambda p: p[0], default=(0.0, None)))

    def _dim_ev(self, scene_xyz: np.ndarray, u: dict) -> dict[str, float]:
        """Light that the plate is missing, in EV, per module with the control auto_exposure (like develop::set_plate_light).
        Measured on the whole scene before all modules (a burst: its first frame). Only the first single emulsion in the
        order of the hook exposure.light: the others get its light."""
        m = dict(u, manifest=self.m)
        for mod_id, _ in gen_modules.HOOKS["exposure.light"]:
            if f"{mod_id}.auto_exposure" not in gen_modules.DEFAULTS:
                continue
            s = gen_modules.module_settings(mod_id, m)
            share, weights = gen_modules.LAB[mod_id].plate(s)
            if not share > 0.0:
                continue
            if not float(s["auto_exposure"]) > 0.0:
                return {}
            if u["dim_ev"] is not None:
                return {mod_id: float(u["dim_ev"])}
            grid = np.stack([luma_grid(np.asarray(scene_xyz)[..., c]) for c in range(3)], axis=-1)
            return {mod_id: dim_ev(grid @ XYZ_TO_SRGB.T, weights)}
        return {}

    def _expose(self, scene_xyz: np.ndarray, u: dict, p: np.ndarray, px: np.ndarray, pxf: np.ndarray,
                settings: dict) -> tuple[np.ndarray, dict, dict]:
        """Main exposure: light sources and lens modules (only here, like in the shader), A and reciprocity → log10 H
        (N, 3). Plus the light after the scene.* hooks (L: xyz, ca_w, layer, like LensLight in the shader) and the settings
        of the lens hooks (lens) for the neutral reference of the strength."""
        lens = dict(settings, scene=scene_xyz)  # unshifted scene for sampling (hook scene.light)
        # Hook scene.source on the whole scene image, like lens_light in the shader.
        scene_xyz = gen_modules.apply_hook("scene.source", scene_xyz, {"p": p, "px": px}, lens)
        # Hook scene.light on the light after the light sources, like lens_light in the shader; then scene.layers:
        # layer light like LensLight in the shader. Hook exposure.light on the light after the lens, like
        # exposure_layers in the shader.
        scene_xyz = gen_modules.apply_hook("scene.light", scene_xyz, {"p": p, "px": px}, lens)
        L = gen_modules.apply_hook("scene.layers", {"xyz": scene_xyz, "ca_w": 0.0, "layer": [scene_xyz] * 3},
                                   {"p": p, "px": px, "layers": 3}, lens)
        light = lambda x: gen_modules.apply_hook("exposure.light", x, {"p": p, "px": px}, lens)  # noqa: E731
        if L["ca_w"] > 0:
            # Layer light per layer: each layer exposes its own image (photo: exact per layer)
            hs = [self._expose_a(light(np.maximum(lay, 0.0)), u, pxf, settings) for lay in L["layer"]]
            return np.stack([hs[i][:, i] for i in range(3)], axis=1), L, lens
        return self._expose_a(light(L["xyz"]), u, pxf, settings), L, lens

    def _expose_a(self, scene_xyz: np.ndarray, u: dict, pxf: np.ndarray, settings: dict) -> np.ndarray:
        """Core of the exposure: A, hook exposure.model and reciprocity with the time u["shutter_s"] → log10 H (N, 3).
        pxf: pixel centers flat (N, 2)."""
        m, a = self.m, self.a

        # A: model RGB, brightest channel, model grid
        ex = m["exposure"]
        rgb = np.maximum(scene_xyz.reshape(-1, 3).astype(np.float32) @ np.asarray(ex["sceneToModelRgb"], np.float32).T, 0.0)
        mi = np.argmax(rgb, axis=1)
        n = len(rgb)
        s = rgb[np.arange(n), mi]
        ok = s > 1e-9
        s_safe = np.where(ok, s, 1.0)
        c1 = np.clip(rgb[np.arange(n), (mi + 2) % 3] / s_safe, 0, 1)
        c2 = np.clip(rgb[np.arange(n), (mi + 1) % 3] / s_safe, 0, 1)
        reach = bilinear(a["a_reach"], c1, c2, mi)
        s_min = ex["sMin"]
        s_eff = np.minimum(np.float32(SHAPE_S), reach)  # fixed spectral shape like FilmExposure.exposure_unit
        uu = smoothstep_inverse((s_eff - s_min) / (1.0 - s_min))
        ln_h = self.lut_a(uu, c1, c2, mi)[:, :3]
        # Hook exposure.model: ln H from the A LUT, like expose_t in the shader (applies as there to every partial exposure).
        # lut = coordinate in the A LUT like in the shader (tc(c2), tc(c1), position in the grid per brightest channel); the
        # pixels without light (s ≤ 1e-9) are overwritten with −12 afterwards like in the shader.
        lut = np.stack([(c2 * 32.0 + 0.5) / 33.0, (c1 * 32.0 + 0.5) / 33.0, (mi * 33.0 + uu * 32.0 + 0.5) / 99.0],
                       axis=1)
        ln_h = gen_modules.apply_hook("exposure.model", ln_h, {"lut": lut, "px": pxf}, settings)
        offset = np.float32(np.log10(ex["hWhite"]) + u["core.ev"] * np.log10(2.0))
        log_h = ln_h * np.float32(1 / np.log(10.0)) + (np.log10(s_safe / s_eff) + offset)[:, None]
        log_h = np.where(ok[:, None], log_h, np.float32(-12.0))

        # Reciprocity (per pixel, difference to the sensitometer time)
        if "reciprocity" in m and m["reciprocity"]["amount"] > 0:
            rc = m["reciprocity"]
            lo, hi = rc["logERange"]
            lt, lr = np.log10(u["shutter_s"]), np.log10(rc["referenceTimeS"])
            for i in range(3):
                f_t = lerp1d(a["recip"][i], (log_h[:, i] - lt - lo) / (hi - lo))
                f_r = lerp1d(a["recip"][i], (log_h[:, i] - lr - lo) / (hi - lo))
                log_h[:, i] -= rc["amount"] * (f_t - f_r) * np.log10(2.0)
        return log_h

    def _develop(self, log_h: np.ndarray, u: dict) -> np.ndarray:
        """D: gradation with push, contrast and creative uniforms."""
        m, a = self.m, self.a
        dv = m["develop"]
        pt = np.asarray(dv["pushTable"])
        row = np.array([np.interp(u["core.push"], pt[:, 0], pt[:, j]) for j in range(1, 10)])
        shift, gain, dfog = row[0:3], row[3:6], row[6:9]
        ag = dv.get("mods")
        if ag:  # aging and process activity as uniform values like push (13, §5.2–5.3)
            shift, gain, dfog = shift + np.array(ag["shift"]), gain * np.array(ag["gain"]), dfog + np.array(ag["fog"])
        dens = np.empty_like(log_h)
        for i in range(3):
            lo, hi = dv["range"][i]
            d = lerp1d(a["d_curves"][i], (log_h[..., i] + shift[i] - lo) / (hi - lo))
            fog = dv["fog"][i]
            dens[..., i] = fog + dfog[i] + (d - fog) * gain[i] * u["core.contrast"]
        return dens

    def _film_and_output(self, log_h: np.ndarray, u: dict, h: int, w: int, px: np.ndarray, pxf: np.ndarray,
                         settings: dict, lab_inputs: dict) -> np.ndarray:
        # Hook exposure.logh, like hook_exposure_logh in the shader; px = pixel center
        log_h = gen_modules.apply_hook("exposure.logh", log_h, {"px": px}, settings)

        # D: gradation with push and contrast uniforms
        dens = self._develop(log_h, u)

        # Hook negative.develop: density after development, like chain_negative_develop in the shader. The result is an
        # intermediate value of the core: it is available during negative.density as dens_src (FRAME_KEYS), like adjacency_src.frag
        # of the engine (chain up to negative.develop, without the hook after it), and is removed again afterwards.
        dens = gen_modules.apply_hook("negative.develop", dens, {"log_h": log_h, "px": px}, settings)
        settings["dens_src"] = dens

        # Hook negative.density, like chain_negative in the shader
        try:
            dens = gen_modules.apply_hook("negative.density", dens, {"log_h": log_h, "px": px}, settings)
        finally:
            settings.pop("dens_src", None)
        # Call site negative.second (lab only): further density after negative.density, e.g. the second negative
        dens = gen_modules.apply_lab_hook("negative.second", dens, lab_inputs, settings)
        # Density unrounded to B and output like in film.frag (float32); until Plan 5b, task 5 the lab rounded here
        # to fp16
        out = self._film_out(dens, u, h, w, pxf, settings)
        # Hook aging.color, like chain_film in the shader
        out = gen_modules.apply_hook("aging.color", out, {"px": pxf}, settings)
        self.state.frame += 1
        return out.reshape(h, w, 3).astype(np.float64)

    def _film_out(self, dens: np.ndarray, u: dict, h: int, w: int, pxf: np.ndarray, settings: dict,
                  image_stats: bool = True, grey_reference: bool = False) -> np.ndarray:
        """B and output: density (h, w, 3) → output linear (N, 3) with the hooks print.ev, print.paper and
        print.color, like film_out in the shader. image_stats=False: without the lab automation from the image statistics
        (integrate-to-gray), which the shader does not have (gray reference of the strength). grey_reference=True: the
        print hooks get ctx["grey_reference"] and leave out position-dependent parts (dodge map, autochrome mosaic, Mackie
        lines), like grey_reference in film_common.glsl (MOD-05)."""
        m, a = self.m, self.a
        # B and output; filtration as a vector from core.filtration_cc_0 … _2
        om = m["output"]
        filtration = np.asarray([u[f"core.filtration_cc_{i}"] for i in range(3)], np.float32)
        # Shadows (09 §4.4, like film_pass.cpp): black density of the scanner, paper D-max, stray light of the projection
        sh = float(u.get("core.shadows", 0.0))
        black = om.get("blackDensity", 0.0) * (1.0 - 0.15 * sh)
        flare = max(0.0, om.get("flare", 0.0) + 0.004 * sh)
        amax = np.asarray(om["amountMax"], np.float32)
        q = (dens.reshape(-1, 3) / amax).astype(np.float32)
        val4 = self.lut_b(q[:, 2], q[:, 1], q[:, 0])
        val = val4[:, :3]
        # Hook print.ev: EV onto the print, like film_out in the shader (start 0); pxf = pixel centers for the
        # per-pixel values
        ev = gen_modules.apply_hook("print.ev", np.zeros((h * w, 1), np.float32), {"px": pxf, "grey_reference": grey_reference}, settings)
        if om["kind"] == "scan":
            gamma = np.asarray(om["gamma"], np.float32)
            e = val + 0.01 * filtration / gamma + u["core.brightness_ev"] * np.log10(2.0)
            if image_stats and om["grayBalance"] == "integrate-to-gray":
                e = _gray_balance(e.reshape(h, w, 3)).reshape(-1, 3)
            e = e - ev * np.float32(np.log10(2.0))
            d = black / (1.0 + np.exp((LN10 * om["k"]) * (e - om["e0"])))  # exp faster than 10 ** x
            out = np.exp(-LN10 * d)
            out = keep_hue_log(out, e, lambda x: np.exp(-LN10 * black / (1.0 + np.exp(LN10 * om["k"] * (x - om["e0"])))),
                               scan_gamma(black, om["k"], om["e0"]), om.get("hueKeep", 1.0),
                               om.get("hueSpread", 1.0))
        elif om["kind"] == "paper":
            ex = 10.0 ** val4
            k = om["autoScale"] * 2.0 ** (om["exposureEv"] + u["print_ev_offset"])
            t00, t5 = (np.float32(x * k) for x in u["paper_times"])
            f = 2.0 ** ev[:, 0]
            t00, t5 = t00 * f, t5 * f
            dm = om["dmax"] * (1.0 - 0.1 * sh)
            h_hard = ex[:, 0] * t00 + ex[:, 2] * t5
            h_soft = ex[:, 1] * t00 + ex[:, 3] * t5
            d_h = dm / (1.0 + np.maximum(h_hard, 1e-12) ** -om["gammaHard"])
            d_s = dm / (1.0 + np.maximum(h_soft, 1e-12) ** -om["gammaSoft"])
            d = dm * (1.0 - np.exp(-(d_h + d_s) / dm))
            # Hook print.paper: paper density, like film_out
            d = gen_modules.apply_hook("print.paper", d, {"px": pxf, "grey_reference": grey_reference}, settings)
            pv = a["paper_view"]
            out = np.stack([lerp1d(pv[i], d / om["densityMax"]) for i in range(3)], axis=1) * 2.0 ** u["core.brightness_ev"]
        elif om["kind"] == "print":
            log_e = val + np.asarray([u[f"core.printer_points_{i}"] for i in range(3)], np.float32) * POINT_LOG
            log_e = log_e + ev * np.float32(np.log10(2.0))
            rng = np.asarray(om["printLogERange"], np.float32)
            pam = np.stack([lerp1d(a["print_curves"][i], (log_e[:, i] - rng[i, 0]) / (rng[i, 1] - rng[i, 0]))
                            for i in range(3)], axis=1) / np.asarray(om["printAmountMax"], np.float32)
            lin = self.lut_c(pam[:, 2], pam[:, 1], pam[:, 0])[:, :3]
            f = flare
            out = (lin * 2.0 ** u["core.brightness_ev"] + f) / (1.0 + f)
        elif om["kind"] == "neutral":  # film "Standard": warmth and brightness before the neutral tone curve
            light = (10.0 ** (0.01 * filtration)).astype(np.float32)
            nc = a["neutral_curves"]
            rel = np.stack([lerp1d(nc[i], q[:, i]) for i in range(3)], axis=1)
            lin = rel @ np.asarray(om["toRgb"], np.float32).T
            f = flare  # control shadows as with projection
            lin = lin * light * 2.0 ** u["core.brightness_ev"]
            g = om["midGrey"]
            gc = om.get("toneContrast", 1.0)
            tone = keep_hue_lin(neutral_tone(lin, g, gc), lin, lambda x: neutral_tone(x, g, gc), gc * (1.0 - g),
                                om.get("hueKeep", 1.0))
            out = (tone + f) / (1.0 + f)
        else:  # slide: color filter in the light of the light table or projector, 10^(0.01·CC) per channel (warmth)
            f = flare
            light = (10.0 ** (0.01 * filtration)).astype(np.float32)
            out = (val * light * 2.0 ** u["core.brightness_ev"] + f) / (1.0 + f)
        # Hook print.color: output (linear), like film_out
        return gen_modules.apply_hook("print.color", out, {"px": pxf, "grey_reference": grey_reference}, settings)

    def neutral_color(self, L: dict, ctx: dict) -> np.ndarray:
        """Neutral reference of the strength (N, 3), like neutral_color in film_common.glsl: the same scene without film color,
        gradation, grain and halation; mid gray gets the film's value at this exposure.

        L: light after the scene.* hooks (xyz, ca_w, layer); ctx: p, px, pxf, u, settings (of the hooks) and lens
        (settings of the lens hooks) from render. Gray reference: D65 gray 0.18 through expose (A, exposure.model,
        reciprocity), develop with negative.develop and film_out with the print.* hooks; without exposure.sum,
        exposure.logh, negative.density and aging.color, like in the shader."""
        p, px, pxf, u, hs = ctx["p"], ctx["px"], ctx["pxf"], ctx["u"], ctx["settings"]
        h, w = px.shape[:2]
        grey_xyz = np.broadcast_to(STRENGTH_GREY, (h * w, 3))
        log_h = self._expose_a(grey_xyz, u, pxf, hs).reshape(h, w, 3)
        dens = gen_modules.apply_hook("negative.develop", self._develop(log_h, u), {"log_h": log_h, "px": px}, hs)
        grey = self._film_out(dens, u, h, w, pxf, hs, image_stats=False, grey_reference=True)
        g = np.clip(np.asarray(grey, np.float32) @ LUMA, np.float32(0.005), np.float32(0.9))
        light = lambda x: gen_modules.apply_hook("exposure.light", x, {"p": p, "px": px}, ctx["lens"])  # noqa: E731
        to_srgb = lambda x: np.asarray(x, np.float32).reshape(-1, 3) @ XYZ_TO_SRGB.T  # noqa: E731
        lin = to_srgb(light(L["xyz"]))
        if L["ca_w"] > 0:  # lateral CA: red, green, blue from the light of the red, green, blue layer
            lin = np.stack([to_srgb(light(L["layer"][i]))[:, i] for i in range(3)], axis=1)
        c = np.maximum(lin, np.float32(0.0)) / np.float32(0.18)  # mid gray = 1
        a = (g / (np.float32(1.0) - g))[:, None]  # f(x) = a·x / (1 + a·x): f(1) = g, tail toward 1
        return (a * c / (np.float32(1.0) + a * c)).astype(np.float32)

    def film_with_strength(self, film: np.ndarray, L: dict, ctx: dict) -> np.ndarray:
        """Film (h, w, 3) with the strength core.strength, like film_with_strength in film_common.glsl: at full
        strength (strength_is_neutral) bit-identical to the film, otherwise mixed in sRGB-encoded form between the
        neutral reference and the film, mix(enc(n), enc(film), clamp(s, 0, 2)), and back to linear. Above 1 further
        away from the reference."""
        s = ctx["u"]["core.strength"]
        if strength_is_neutral(s):
            return film
        n = self.neutral_color(L, ctx)
        t = np.float32(np.clip(np.float32(s), np.float32(0.0), np.float32(2.0)))
        f = np.asarray(film, np.float32).reshape(-1, 3)
        en, ef = linear_to_srgb(np.maximum(n, 0.0)), linear_to_srgb(np.maximum(f, 0.0))
        m = en + (ef - en) * t  # mix like in the shader
        return srgb_to_linear(np.maximum(m, np.float32(0.0))).reshape(film.shape).astype(np.float64)


def neutral_tone(lin: np.ndarray, mid_grey: float, contrast: float = 1.0) -> np.ndarray:
    """Tone curve of the neutral output like the branch "neutral" in film_out (film_common.glsl), computed in float32."""
    a = np.float32(mid_grey / (1.0 - mid_grey))
    c = np.maximum(lin, 0.0).astype(np.float32) / np.float32(0.18)
    if contrast != 1.0:
        c = c ** np.float32(contrast)
    return a * c / (1.0 + a * c)


def _gray_balance(e: np.ndarray) -> np.ndarray:
    """Lab automation from the statistics of the downscaled image (like zebra and histogram, docs/08 §4)."""
    small = e[::4, ::4].reshape(-1, 3)
    lo, hi = np.percentile(small, [2, 98], axis=0)
    means = np.array([small[(small[:, i] >= lo[i]) & (small[:, i] <= hi[i]), i].mean() for i in range(3)])
    return e - (means - means.mean())


# ---------------------------------------------------------------------------------------------------------------
# Comparison with the exact path


def exact_pipeline(lib: PresetLibrary, tables: PreviewTables, *, ev: float = 0.0, extra: dict | None = None):
    """Exact path with the same presets and settings as the tables (for tests and bench)."""
    m = tables.manifest
    ov = dict(m["overrides"], **(extra or {}))
    film_ref, out_ref = m["presets"]["film"], m["presets"]["output"]
    pipe = build(lib, film_ref.split("@")[0], out_ref.split("@")[0], ov, m["groupsFrom"] or None, m.get("extras") or None)
    ex = m["exposure"]
    ctx = Context(illuminant=get_illuminant(m["illuminant"]), illuminant_label=m["illuminant"],
                  camera=VirtualCamera(exposure_comp_ev=ev, exposure_index=ex["exposureIndex"],
                                       shutter_s=m.get("reciprocity", {}).get("exposureTimeS", 1 / 125)))
    return pipe, ctx
