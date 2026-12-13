"""Preset packs for the app (docs/12 §5): data from which the engine bakes the preview tables itself.

Split by dependency so that the device can bake every combination of film, output and scene light:

- basis/: once for all. Reflectance coefficients (Jakob & Hanika) for every point of the model grid of A,
  at fixed brightness (SHAPE_S, with reachability clamp), plus the factor s/s_eff, the reachability map, standard
  spectral values, CIE daylight basis functions and the BT.2020 matrix. This makes A a matrix product on the device:
  H = (R(c) · W) · s/s_eff with the weights W = light × layer sensitivity. No fit on the device.
- films/<id>/: everything that depends only on the film: layer sensitivities, gradation (1024 sample points),
  push and reciprocity table, dyes, grain parameters, halation, adjacency effects.
- outputs/<id>/: what depends only on the output: scanner channels, print film, viewing light, paper.
- pairs.json: the few calibration values per film × output (gray card of the scanner, light determination of the print,
  white point, exposure automation of the paper).

All numbers as float32 little endian (.bin) with shape in the JSON. The result is checked against preview.bake.
"""

from __future__ import annotations

import contextlib
import json
import os
import re
import shutil
import time
from pathlib import Path
from types import SimpleNamespace

import numpy as np

from .context import Context, VirtualCamera
from .pipeline import build, prepare
from .plugins import get_plugin_class
from .presets import PresetLibrary, film_settings
from .preview import RECIP_LOG_E, plugin_map
from . import cie_approx
from .gen import modules as gen_modules
from .spectral import WL, cmfs, colour
from .spectral import illuminant as get_illuminant
from .upsampling import SHAPE_S, get_table, model_setup

FORMAT_VERSION = 1
N_A = 33  # model grid of A (as in preview.bake)
N_D = 1024
# Base strength of the grain in the app: 2.5 times the data sheet (docs/20 §3). Chosen as triple on 2026-11-04,
# when the photo still reduced the grain via mip levels; since 2026-11-12 this reduction is gone, so the grain in the
# photo was about twice as strong. On 2026-11-24 compared together with the shared share of the color layers in the photo
# (1.5 / 2 / 3), decision of the user: 2. On 2026-12-02 raised to 2.5 (grain looked too weak in photos), after a lab
# comparison at 2 / 2.5 / 3 on two DNGs and a check on the Pixel. The "Korn" (grain) control acts relative to it
# (1 = this strength); the lab model itself stays with the measured film.
GRAIN_APP_GAIN = 2.5
# Share of the grains that all color layers have in common (docs/11 §3.5, 2026-11-24): with independent layers the
# grain looked colorful in bright midtones, like digital noise. At 0.7 the color grain halves (lab, Warm 400,
# D = 1, 8.8 µm per pixel: σ color 0.034 → 0.019), the luminance grain rises (0.025 → 0.038), the spread per layer
# stays the same. Only color films without adopted black-and-white grain.
GRAIN_LAYER_SHARE = 0.7
VIEW_W, VIEW_H = 1440, 1080  # viewfinder geometry

# Compatible outputs per film type (negative: scan, cinema print, color and B&W paper; slide: light table; B&W: scan, paper)
COLOR_PAPERS = ["nlg.print.print-glossy", "nlg.print.print-silk"]  # color print process, color negative only
PAPERS = ["nlg.paper.baryta-glossy", "nlg.paper.baryta-matte", "nlg.paper.baryta-warm", "nlg.paper.rc-glossy-condenser"]
OUTPUTS_BY_TYPE = {
    "color-negative": ["nlg.scan.neutral", "nlg.print.cinema", *COLOR_PAPERS, *PAPERS],
    "reversal": ["nlg.view.lighttable"],
    "bw": ["nlg.scan.neutral", *PAPERS],
}


def _f32(path: Path, arr) -> dict:
    a = np.ascontiguousarray(np.asarray(arr, dtype="<f4"))
    if not np.isfinite(a).all():
        raise ValueError(f"{path}: array contains NaN or Inf")
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(a.tobytes())
    return {"file": path.name, "shape": list(a.shape), "dtype": "float32"}


def read_array(directory: Path, desc: dict) -> np.ndarray:
    return np.frombuffer((directory / desc["file"]).read_bytes(), dtype="<f4").reshape(desc["shape"]).astype(np.float64)


@contextlib.contextmanager
def _fast_grain():
    """Grain calibration is not needed for the pair values: prepare grain only with its maximum density."""
    Grain = get_plugin_class("nlg.op.grain")  # plugin of the module grain (modules/grain/lab.py)
    original = Grain.prepare

    def light(self, ctx):
        probe = ctx.film_probe(np.array([[10.0**-5] * 3, [10.0**2.5] * 3]))
        self.dmax = np.maximum(probe.max(axis=0), 1e-3)

    Grain.prepare = light
    try:
        yield
    finally:
        Grain.prepare = original


def _prepared(lib, film: str, output: str, light: str = "D55", extras: dict | None = None):
    pipe = build(lib, film, output, None, None, extras)
    ctx = Context(illuminant=get_illuminant(light), illuminant_label=light, camera=VirtualCamera())
    ctx.set_geometry(VIEW_W, VIEW_H)
    ctx.extras["image_shape"] = (VIEW_H, VIEW_W)
    prepare(pipe, ctx)
    return plugin_map(pipe), ctx


def export_basis(out: Path) -> None:
    table = get_table()
    s_min = float(table.s_min)
    u = np.linspace(0.0, 1.0, N_A)
    s_grid = s_min + (1.0 - s_min) * u * u * (3 - 2 * u)
    c_grid = np.linspace(0.0, 1.0, N_A)
    S, C1, C2 = np.meshgrid(s_grid, c_grid, c_grid, indexing="ij")
    coeffs = np.zeros((3, N_A, N_A, N_A, 3))
    scale = np.zeros((3, N_A, N_A, N_A))
    for m in range(3):
        rgb = np.zeros(S.shape + (3,))
        rgb[..., m] = S
        rgb[..., (m + 2) % 3] = S * C1
        rgb[..., (m + 1) % 3] = S * C2
        flat = rgb.reshape(-1, 3)
        s = flat.max(axis=1)
        s_eff = np.minimum(SHAPE_S, table.reachable_s(flat))  # fixed spectral shape like FilmExposure.exposure_unit
        c, _err = table.fit_rgb(flat * (s_eff / s)[:, None])
        coeffs[m] = c.reshape(N_A, N_A, N_A, 3)
        scale[m] = (s / s_eff).reshape(N_A, N_A, N_A)
    _a, d65_white, m_rgb2xyz = model_setup()
    d_basis = cie_approx.daylight_basis(WL)  # approximation, no CIE table (docs/36 C6)
    info = {
        "formatVersion": FORMAT_VERSION,
        "wavelengths": [float(WL[0]), float(WL[-1]), float(WL[1] - WL[0])],
        "sMin": s_min,
        "nA": N_A,
        "modelRgbToXyz": m_rgb2xyz.tolist(),
        "d65White": d65_white.tolist(),
        "reflectance": "R(λ) = ½ + u / (2·√(1 + u²)), u = c0·l² + c1·l + c2, l = (λ − 380) / 400",
        "files": {
            "a_coeffs": _f32(out / "a_coeffs.bin", coeffs),
            "a_scale": _f32(out / "a_scale.bin", scale),
            "a_reach": _f32(out / "a_reach.bin", np.stack([table._reachable_map(m) for m in range(3)])),
            "cmfs": _f32(out / "cmfs.bin", cmfs()),
            "d_series": _f32(out / "d_series.bin", d_basis),
        },
    }
    (out / "basis.json").write_text(json.dumps(info, indent=2, ensure_ascii=False, allow_nan=False), encoding="utf-8", newline="\n")


def export_film(lib, film: str, out: Path) -> dict:
    """Film data. Modules with export_film (gen_modules.FILM_EXPORTS, e.g. the parameters of the cell grain) write into
    the section of their module (key = module ID)."""
    pipe = build(lib, film)
    ctx = Context(illuminant=get_illuminant("D55"), illuminant_label="D55", camera=VirtualCamera())
    ctx.set_geometry(VIEW_W, VIEW_H)
    ctx.extras["image_shape"] = (VIEW_H, VIEW_W)
    prepare(pipe, ctx)
    ps = plugin_map(pipe)
    fe, dev = ps["film-exposure"], ps["develop"]
    # Dyes of the negative: a print as the default output replaces ctx.dyes when preparing
    dyes = ps["print"].negative if "print" in ps else (ps["paper-bw"].negative if "paper-bw" in ps else ctx.dyes)
    doc = lib.find(film)
    outputs = doc.get("outputs")  # own outputs instead of those of the film type (film "Standard", docs/45)
    info = {
        "id": pipe.presets["film"].id, "ref": pipe.presets["film"].ref, "name": pipe.presets["film"].name,
        "type": doc.get("type", ""), "dataStatus": pipe.presets["film"].data_status,
        "defaultOutput": pipe.presets["output"].id,
        "outputs": list(outputs) if outputs else OUTPUTS_BY_TYPE.get(doc.get("type", ""), [pipe.presets["output"].id]),
        "crossOutputs": [] if outputs else cross_outputs(doc.get("type", "")),
        "balance": fe.values["balance"], "lightCorrection": fe.values["lightCorrection"], "iso": fe.values["isoSpeed"], "log10HMidBox": ctx.film.log10_h_mid_box,
        "develop": {"push": dev.values["pushPull"], "contrast": dev.values["contrast"], "fog": dev.fog,
                    "dmax": dev.dmax, "range": [list(r) for r in dev.range], "pushTable": dev.push_table.tolist(),
                    "reversal": bool(dev.reversal)},
        "files": {
            "layer_response": _f32(out / "layer_response.bin", fe.layer_response),  # (81, 3): sensitivity / norm
            "d_curves": _f32(out / "d_curves.bin", np.stack([dev.curves[i](np.linspace(*dev.range[i], N_D)) for i in range(3)])),
        },
    }
    if dyes is not None:  # film without dyes (Standard): the output recomputes via the curves
        info["files"].update(dyes=_f32(out / "dyes.bin", dyes.dyes), base=_f32(out / "base.bin", dyes.base))
    if fe.values["sensitivityModel"] == "cie1931":  # layers per x̄, ȳ, z̄: XYZ white of the reference light (docs/45)
        info["neutral"] = {"xyzWhite": [float(x) for x in fe.xyz_white]}
    if "reciprocity" in ps:
        rc = ps["reciprocity"]
        log_e = np.linspace(*RECIP_LOG_E, 512)
        info["files"]["recip"] = _f32(out / "recip.bin", np.stack([rc.failure(log_e, i) for i in range(3)]))
        info["reciprocity"] = {"amount": rc.values["amount"], "exposureTimeS": rc.values["exposureTimeS"],
                               "referenceTimeS": rc.values["referenceTimeS"], "logERange": list(RECIP_LOG_E)}
    if "halation" in ps:
        hv = ps["halation"].values
        info["halation"] = {"amount": hv["amount"], "radiusUm": hv["radiusUm"], "antiHalation": hv["antiHalation"],
                            "strength": [hv["strength"][k] for k in ("red", "green", "blue")]}
    if "adjacency" in ps:
        av = ps["adjacency"].values
        info["adjacency"] = {"amount": [av["amount"][k] * av["scale"] for k in ("red", "green", "blue")],
                             "radiusUm": [av["radiusUm"][k] for k in ("red", "green", "blue")]}
    if "grain" in ps:  # cell grain without grain image (docs/11 §3.1, docs/39 P4): only parameters, the engine computes the grains
        gr = ps["grain"]
        layers = [1] if gr.values["monochrome"] else [0, 1, 2]
        info["grain"] = {"strength": gr.values["strength"] * GRAIN_APP_GAIN, "animate": gr.values["animatePreview"],
                         "densityMax": [float(gr.dmax[k]) for k in layers],
                         "allDensityMax": [float(x) for x in gr.dmax], "umPerPx": ctx.um_per_px}
    module_plugin = {mod: short for short, mod in gen_modules.PLUGIN_MODULE.items()}
    for mod_id, export in gen_modules.FILM_EXPORTS:  # section of the module in film.json
        if module_plugin[mod_id] in ps:
            info.setdefault(mod_id, {}).update(export(ps[module_plugin[mod_id]], ctx))
    if "grain" in info and not info["grain"]["monochrome"] and not info["grain"].get("sharedPattern"):
        info["grain"]["layerShare"] = GRAIN_LAYER_SHARE
    # Factory settings of the live controls (block settings of the film YAML, qualified names <module>.<control>),
    # changeable in the app: steps switched off at the factory (control 0, docs/33 §4.2), lateral CA (docs/33 §3.1), bloom
    # (docs/45)
    defaults = film_settings(doc)
    if defaults:
        info["defaults"] = defaults
    (out / "film.json").write_text(json.dumps(info, indent=2, ensure_ascii=False, allow_nan=False), encoding="utf-8", newline="\n")
    return info


def export_output(lib, output: str, film_for_setup: str, out: Path, cross: bool = False) -> dict:
    """Output data (independent of the film; a matching film is loaded for preparation, with `cross` developed
    crossed because the film offers the output only that way)."""
    with _fast_grain():
        ps, ctx = _prepared(lib, film_for_setup, output, extras={"lab": [CROSS_REF]} if cross else None)
    res = lib.resolve(output)
    info = {"id": res.id, "ref": res.ref, "name": res.name, "files": {}}
    if "neutral-view" in ps:  # film "Standard" (docs/45): computation only from the film data
        nv = ps["neutral-view"].values
        info.update(kind="neutral", neutral={"brightnessEv": nv["brightnessEv"], "midGrey": nv["midGrey"],
                                                    "hueKeep": nv["hueKeep"], "toneContrast": nv["toneContrast"]})
    elif "scan" in ps:
        sc = ps["scan"]
        v = sc.values
        f = v["filtration"]
        info.update(kind="scan", scan={"blackDensity": v["blackDensity"], "contrast": v["contrast"], "k": float(sc.k),
                                       "e0": float(sc.e0), "brightnessEv": v["brightnessEv"],
                                       "filtrationCC": [f["c"], f["m"], f["y"]], "grayBalance": v["grayBalance"],
                                       "hueKeep": v["hueKeep"]})
        info["files"]["response"] = _f32(out / "response.bin", sc.response)
    elif "paper-bw" in ps:
        pa, rf = ps["paper-bw"], ps["reflection"]
        info.update(kind="paper", paper={"grade": pa.values["grade"], "split": pa.values["split"],
                                         "softEv": pa.values["softEv"], "hardEv": pa.values["hardEv"],
                                         "exposureEv": pa.values["exposureEv"], "q": pa.q, "dmax": pa.values["dmax"],
                                         "gammaHard": pa.gamma["hard"], "gammaSoft": pa.gamma["soft"],
                                         "rSurface": rf.r_surface, "brightnessEv": rf.values["brightnessEv"],
                                         "toRgb": rf.to_rgb.tolist()})
        info["files"].update(kernels=_f32(out / "kernels.bin", pa.kernels),
                             paper_dyes=_f32(out / "paper_dyes.bin", ctx.dyes.dyes),
                             paper_base=_f32(out / "paper_base.bin", ctx.dyes.base),
                             view_weights=_f32(out / "view_weights.bin", rf.weights))
    else:
        pr = ps.get("projection") or ps["reflection"]
        info.update(kind="print" if "print" in ps else "projection",
                    projection={"brightnessEv": pr.values["brightnessEv"], "flare": pr.values.get("flare", 0.0)})
        info["files"]["view_weights"] = _f32(out / "view_weights.bin", pr.weights)
        if "reflection" in ps:  # color print: reflectance r · (1 − surface) + surface, before view_weights
            info["reflection"] = {"rSurface": ps["reflection"].r_surface}
        if "print" in ps:
            prt = ps["print"]
            info["print"] = {"range": [list(r) for r in prt.range],
                             "printerPoints": [prt.values["printerPoints"][k] for k in ("red", "green", "blue")]}
            log_e = [np.linspace(*prt.range[i], N_D) for i in range(3)]
            curves = np.stack([prt._develop(np.repeat(log_e[i][:, None], 3, axis=1))[:, i] for i in range(3)])
            info["files"].update(print_w=_f32(out / "print_w.bin", prt.w),
                                 print_curves=_f32(out / "print_curves.bin", curves),
                                 print_dyes=_f32(out / "print_dyes.bin", prt.print_dyes.dyes),
                                 print_base=_f32(out / "print_base.bin", prt.print_dyes.base))
    out.mkdir(parents=True, exist_ok=True)  # neutral output: no tables, only output.json
    (out / "output.json").write_text(json.dumps(info, indent=2, ensure_ascii=False, allow_nan=False), encoding="utf-8", newline="\n")
    return info


# Film families and order of the preset bar (docs/21), as data in index.json so that the app does not have to guess from
# names. Family = name without the speed at the end, a letter directly after the number belongs to the family
# ("Foto 200D" → "Foto D", "Cinema Day 200" → "Cinema Day"); without a number the full name. Variant = preset with `base:` (e.g. cinemanight400-halo), it
# belongs to the family of its base film and has no speed of its own.
DEFAULT_FILM = "standard"  # default film of the app (docs/45)
FAMILY_ORDER = (  # color wheel from warm to cold, then black and white from light to dark
    "Standard", "Warm", "Orange", "Saturated", "Cinema Day", "Bright", "Pale", "Green", "Teal", "Blue",
    "Neon", "Cinema Night", "B&W Cool", "B&W Neutral", "B&W Warm",
)
FIRST_MONOCHROME = "B&W Cool"  # from this family on black and white
_SPEED = re.compile(r"^(.*\S)\s+(\d+)([A-Z]?)$")


def film_family_fields(lib, film_ids: list[str]) -> dict[str, dict]:
    """Per film (short name): family, speed, variantOf, order, monochrome."""
    docs = {fid.split(".")[-1]: lib.find(fid) for fid in film_ids}

    def own(doc: dict) -> tuple[str, int | None]:
        m = _SPEED.match(doc["name"])
        if not m:
            return doc["name"], None
        return (m.group(1) + (f" {m.group(3)}" if m.group(3) else "")), int(m.group(2))

    out: dict[str, dict] = {}
    for short, doc in docs.items():
        base = doc.get("base")
        variant_of = base.split("@")[0].split(".")[-1] if base else None
        family, speed = own(docs[variant_of]) if variant_of in docs else own(doc)
        if variant_of:
            speed = None
        out[short] = {"family": family, "speed": speed, "variantOf": variant_of}
    first_bw = FAMILY_ORDER.index(FIRST_MONOCHROME)

    def rank(short: str) -> float:
        fam = out[short]["family"]
        if fam in FAMILY_ORDER:
            return FAMILY_ORDER.index(fam)
        return len(FAMILY_ORDER) if docs[short].get("type") == "bw" else first_bw - 0.5  # unknown

    pack_order = list(docs)
    ordered = sorted(pack_order, key=lambda s: (rank(s), out[s]["variantOf"] is not None, out[s]["speed"] or 0,
                                                pack_order.index(s)))
    for i, short in enumerate(ordered):
        out[short]["order"] = i
        out[short]["monochrome"] = rank(short) >= first_bw
    return out


CROSS_REF = "nlg.lab.cross"


def cross_outputs(film_type: str) -> list[str]:
    """Outputs after cross processing (13 §5.2): slide in the negative process like a negative, negative in the slide
    process on the light table; black and white not."""
    if film_type == "bw" or "bw" in film_type:
        return []
    return OUTPUTS_BY_TYPE["color-negative"] if film_type == "reversal" else OUTPUTS_BY_TYPE["reversal"]


def pair_values(lib, film: str, output: str, cross: bool = False) -> dict:
    """Calibration values per film × output (depend on the standard processing of the film, not on the scene light).
    Crossed, the lab measures the film as it is now."""
    with _fast_grain():
        ps, ctx = _prepared(lib, film, output, extras={"lab": [CROSS_REF]} if cross else None)
    if "neutral-view" in ps:  # no calibration: gray follows from the standard spectral values (docs/45)
        return {}
    if "scan" in ps:
        sc = ps["scan"]
        out = {"dGray": sc.d_gray.tolist(), "gamma": sc.gamma.tolist()}
        if not np.allclose(sc.e_matrix, np.eye(3)):  # saturation of the lab character (scanLook)
            out["eMatrix"] = sc.e_matrix.tolist()
        if sc.look_contrast != 1.0:  # contrast of the scanLook: do not amplify the light cast when baking (docs/10)
            out["lookContrast"] = sc.look_contrast
        return out
    if "paper-bw" in ps:
        pa = ps["paper-bw"]  # gray card of the negative (4 exposures) for the automation at a different grade
        return {"autoScale": float(pa.k), "grayExposures": pa.gray_exposures.tolist()}
    pr = ps.get("projection") or ps["reflection"]
    out = {"toRgb": pr.to_rgb.tolist()}
    if "print" in ps:
        out["printOffset"] = ps["print"].offset.tolist()
    return out


# Creative blocks that baking on the device computes (docs/12 §5): parameters only, formulas in the engine
CREATIVE_PLUGINS = {"filter": "nlg.mod.filter", "lab": "nlg.op.aging", "process": "nlg.op.cross-process"}


def export_creative(lib: PresetLibrary) -> dict:
    """Front filters (color, gray, conversion), aging and cross processing with complete values, plus the
    creative blocks as variants of their modules (`modules`, each entry with `module`, pack_creative.export_modules)."""
    aging = gen_modules.lab_module("film_aging")  # constants of the film aging (module film_aging)

    out: dict = {"filters": [], "aging": [], "process": [],
                 "constants": {"storageC": aging.STORAGE_C, "gasR": aging.GAS_R}}
    lists = {"filter": "filters", "lab": "aging", "process": "process"}
    for key, plugin_id in CREATIVE_PLUGINS.items():
        role = "lab" if key == "process" else key
        for ref in lib.ids():
            if not ref.startswith(f"nlg.{role}."):
                continue
            doc = lib.find(ref)
            chain = doc.get("chain", [])
            if len(chain) != 1 or not chain[0]["plugin"].startswith(plugin_id + "@"):
                continue  # graduated filter, blur, star, silver, cross: not (yet) on the device
            pipe = build(lib, "nlg.film.warm400", None, None, None, {role: [ref]})
            plugin = next(pl for pl in pipe.plugins if pl.id == plugin_id)
            values = {k: v for k, v in plugin.values.items() if k != "curve"}
            if role == "filter" and values.get("kind") == "kurve":
                plugin.prepare(Context(get_illuminant("D55"), "D55"))  # loads the curve file
                values["transmission"] = [round(float(t), 5) for t in plugin.t]  # 380 ... 780 nm, every 5 nm
            entry = {"id": ref.split(".")[-1], "ref": ref, "name": doc.get("name", ref), "values": values,
                     "dataStatus": doc.get("dataStatus", "")}
            out[lists[key]].append(entry)
    from .pack_creative import export_modules

    out["modules"] = export_modules(lib)  # selectable modules: graduated filter, light sources, darkroom … (docs/13 §7)
    return out


def export_all(lib: PresetLibrary, out: Path, films: list[str] | None = None, log=print) -> None:
    """Exports into the sibling folder `<out>.tmp`, signs there and only then swaps it for `out`. If the export
    aborts, the old pack stays in place with a valid signature."""
    out = Path(out)
    tmp, old = out.with_name(out.name + ".tmp"), out.with_name(out.name + ".old")
    shutil.rmtree(tmp, ignore_errors=True)
    try:
        _export_into(lib, tmp, out, films, log)
        shutil.rmtree(old, ignore_errors=True)
        if out.exists():
            os.replace(out, old)
        try:
            os.replace(tmp, out)
        except BaseException:
            if old.exists():
                os.replace(old, out)
            raise
        shutil.rmtree(old, ignore_errors=True)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def _export_into(lib: PresetLibrary, out: Path, target: Path, films: list[str] | None, log) -> None:
    t0 = time.perf_counter()
    out.mkdir(parents=True, exist_ok=True)
    export_basis(out / "basis")
    log(f"Basis ({time.perf_counter() - t0:.0f} s)")
    film_ids = films or [i for i in lib.ids() if i.startswith("nlg.film.")]
    film_infos, outputs_needed, pairs = [], {}, {}
    for fid in film_ids:
        short = fid.split(".")[-1]
        info = export_film(lib, fid, out / "films" / short)
        film_infos.append({"id": short, "name": info["name"], "type": info["type"], "outputs": info["outputs"],
                           "defaultOutput": info["defaultOutput"], "crossOutputs": info["crossOutputs"],
                           "dataStatus": info["dataStatus"], "balance": info["balance"]})
        for o in info["outputs"]:
            if outputs_needed.get(o, (None, True))[1]:  # a film with a regular output takes precedence over a crossed one
                outputs_needed[o] = (fid, False)
            pairs[f"{short}|{o.split('.')[-1]}"] = pair_values(lib, fid, o)
        for o in info["crossOutputs"]:
            outputs_needed.setdefault(o, (fid, True))
            pairs[f"{short}|{o.split('.')[-1]}|cross"] = pair_values(lib, fid, o, cross=True)
        log(f"Film {info['name']} ({time.perf_counter() - t0:.0f} s)")
    output_infos = []
    for oid, (setup_film, cross) in outputs_needed.items():
        info = export_output(lib, oid, setup_film, out / "outputs" / oid.split(".")[-1], cross)
        output_infos.append({"id": oid.split(".")[-1], "name": info["name"], "kind": info["kind"]})
    (out / "creative.json").write_text(json.dumps(export_creative(lib), indent=2, ensure_ascii=False, allow_nan=False), encoding="utf-8", newline="\n")
    families = film_family_fields(lib, film_ids)
    for f in film_infos:
        f.update(families[f["id"]])
    index = {"formatVersion": FORMAT_VERSION, "films": film_infos, "outputs": output_infos}
    if any(f["id"] == DEFAULT_FILM for f in film_infos):
        index["defaultFilm"] = DEFAULT_FILM
    (out / "index.json").write_text(json.dumps(index, indent=2, ensure_ascii=False, allow_nan=False), encoding="utf-8", newline="\n")
    (out / "pairs.json").write_text(json.dumps(pairs, indent=2, ensure_ascii=False, allow_nan=False), encoding="utf-8", newline="\n")
    from .pack_adjust import add_schema

    add_schema(lib, out, log, target=target)
    log(f"Done: {len(film_infos)} films, {len(output_infos)} outputs, {len(pairs)} pairs ({time.perf_counter() - t0:.0f} s)")
