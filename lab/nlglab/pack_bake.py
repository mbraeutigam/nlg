"""Bake preview tables from a preset pack – reference for baking on the device (docs/12 §5).

Uses exclusively the pack files (pack.py) and simple computation steps: illuminant from the color temperature,
matrix products over 81 spectral values, interpolation. No fit, no plugins. The engine (C++) implements exactly
this flow; the test compares both with preview.bake.
"""

from __future__ import annotations

import json
from pathlib import Path

import numpy as np

from .pack import read_array
# Density axis and illuminants have been in pack_basis since Plan 5b, task 5 (without renderer, for the modules)
from .pack_basis import N_D, d_series, illuminant_from_cct, wavelengths  # noqa: F401 (re-export)
from .preview import FORMAT_VERSION, PreviewTables, half

N_B = 33
CAT16 = np.array([[0.401288, 0.650173, -0.051461], [-0.250268, 1.204414, 0.045854], [-0.002079, 0.048952, 0.953127]])
SRGB_FROM_XYZ = np.array([[3.2404542, -1.5371385, -0.4985314], [-0.9692660, 1.8760108, 0.0415560],
                          [0.0556434, -0.2040259, 1.0572252]])


class Pack:
    def __init__(self, root: Path):
        self.root = Path(root)
        self.basis = json.loads((self.root / "basis" / "basis.json").read_text(encoding="utf-8"))
        self.pairs = json.loads((self.root / "pairs.json").read_text(encoding="utf-8"))
        path = self.root / "creative.json"
        self.creative = json.loads(path.read_text(encoding="utf-8")) if path.exists() else {"filters": [], "aging": []}

    def filter_values(self, fid: str) -> dict:
        return next(f["values"] for f in self.creative["filters"] if f["id"] == fid)

    def aging_values(self, aid: str) -> dict:
        return next(a["values"] for a in self.creative["aging"] if a["id"] == aid)

    def module(self, mid: str) -> dict:
        found = [e for e in self.creative.get("modules", []) if e["id"] == mid]
        if not found:
            raise ValueError(f"Creative block {mid} not in pack")
        return found[0]

    def cross_values(self) -> dict:
        return next(p["values"] for p in self.creative["process"] if p["id"] == "cross")

    def basis_array(self, name):
        return read_array(self.root / "basis", self.basis["files"][name])

    def film(self, fid):
        d = self.root / "films" / fid
        info = json.loads((d / "film.json").read_text(encoding="utf-8"))
        return info, (lambda name: read_array(d, info["files"][name]))

    def output(self, oid):
        d = self.root / "outputs" / oid
        info = json.loads((d / "output.json").read_text(encoding="utf-8"))
        return info, (lambda name: read_array(d, info["files"][name]))


# --- Creative blocks like the lab modules filter and film_aging (modules/<id>/lab.py) -----------------------

EDGES = {"gelb": 495.0, "orange": 545.0, "rot": 595.0, "dunkelrot": 630.0}
T_REF_K = 5500.0


def filter_transmission(v: dict, wl: np.ndarray) -> np.ndarray:
    kind, edge = v["kind"], v.get("edgeNm")
    if kind in EDGES:
        e = edge if edge is not None else EDGES[kind]
        t = 0.002 + (0.9 - 0.002) / (1.0 + np.exp(-(wl - e) / v["widthNm"]))
    elif kind == "gruen":
        t = 0.02 + 0.68 * np.exp(-0.5 * ((wl - (edge or 530.0)) / 42.0) ** 2) + 0.12 / (1 + np.exp(-(wl - 690.0) / 12.0))
    elif kind == "blau":
        t = 0.02 + 0.6 * np.exp(-0.5 * ((wl - (edge or 450.0)) / 38.0) ** 2)
    elif kind == "neutral":
        t = np.full(len(wl), 2.0 ** -v["stops"])
    elif kind == "konversion":
        lam = wl * 1e-9
        t2 = 1.0 / (1.0 / T_REF_K + v["mired"] * 1e-6)
        ratio = np.expm1(1.4388e-2 / (lam * T_REF_K)) / np.expm1(1.4388e-2 / (lam * t2))
        t = 0.95 * ratio / ratio.max()
    elif kind == "kurve":  # own curve: the values are in creative.json, on the grid of the pack
        t = np.asarray(v.get("transmission", []), dtype=float)
        if t.shape != wl.shape:
            raise ValueError(f"Filter kurve: transmission needs {len(wl)} values.")
    else:
        raise ValueError(f"Filter {kind} not in pack.")
    return np.clip(t, 0.0, 1.0)


def apply_filters(weights: np.ndarray, filters: list[dict], wl: np.ndarray) -> np.ndarray:
    for v in filters:
        plain = weights.sum(axis=0).mean()
        weights = weights * filter_transmission(v, wl)[:, None]
        if v["compensate"]:
            weights = weights * (plain / max(weights.sum(axis=0).mean(), 1e-12))
    return weights


def aging_mods(v: dict, constants: dict, iso: float, dev: dict):
    """Shift, contrast factor, fog per layer (develop.aging_values per film_aging.Aging)."""
    t = constants["storageC"][v["storage"]] + 273.15
    arrhenius = np.exp(-v["activationKJ"] / constants["gasR"] * (1.0 / t - 1.0 / 293.15))
    rate = np.array([v["fogRate"][k] for k in ("red", "green", "blue")]) * arrhenius         + v["radiationRate"] * v["radiation"] * iso / 400.0
    df = rate * v["years"]
    if dev["reversal"]:
        span = np.maximum(np.array(dev["dmax"]) - np.array(dev["fog"]), 0.1)
        return 0.5 * v["speedLossPerD"] * df, np.clip(1.0 - df / span - v["contrastLossPerD"] * df, 0.2, 1.0), np.zeros(3)
    return -v["speedLossPerD"] * df, np.clip(1.0 - v["contrastLossPerD"] * df, 0.2, 1.0), df


# --- Baking -----------------------------------------------------------------------------------------------------


def push_values(table: np.ndarray, push: float):
    row = np.array([np.interp(push, table[:, 0], table[:, j]) for j in range(1, 10)])
    return row[0:3], row[3:6], row[6:9]


def reflectance(coeffs: np.ndarray, wl: np.ndarray) -> np.ndarray:
    l = (wl - 380.0) / 400.0
    u = coeffs[..., 0:1] * l**2 + coeffs[..., 1:2] * l + coeffs[..., 2:3]
    return 0.5 + u / (2.0 * np.sqrt(1.0 + u * u))


def _grid(amax) -> np.ndarray:
    axes = [np.linspace(0.0, amax[i], N_B) for i in range(3)]
    B, G, R = np.meshgrid(axes[2], axes[1], axes[0], indexing="ij")
    return np.stack([R, G, B], axis=-1).reshape(-1, 3)


def bake_from_pack(pack: Pack, film: str, output: str, cct: float, *, exposure_index: float | None = None,
                   shutter_s: float = 1 / 125, filters: list[str] = (), aging: str | None = None,
                   cross: bool = False, groups: dict[str, str] | None = None,
                   values: dict | None = None, modules: list[str] = (), module_values: dict | None = None,
                   f_number: float | None = None) -> PreviewTables:
    """modules: creative blocks from creative.json (short names, docs/13 §7); module_values: change values
    ("graduated.angleDeg" → value, the prefix is the plugin short name)."""
    from . import module_bake as mb
    from .pack_adjust import adjust_film

    b = pack.basis
    wl = wavelengths(b)
    finfo, farr = adjust_film(*pack.film(film), groups, values, pack.film)
    oinfo, oarr = pack.output(output)
    if cross and output not in [o.split(".")[-1] for o in finfo["crossOutputs"]]:
        raise ValueError(f"{film} cannot be crossed with {output}.")
    pair = pack.pairs[f"{film}|{output}" + ("|cross" if cross else "")]
    m: dict = {"formatVersion": FORMAT_VERSION, "generator": "pack_bake", "presets": {"film": finfo["ref"], "output": oinfo["ref"]},
               "status": "original", "overrides": dict(values or {}), "groupsFrom": dict(groups or {}), "illuminant": f"{cct:g}K",
               "geometry": {"widthPx": 1440, "heightPx": 1080, "umPerPx": finfo.get("grain", {}).get("umPerPx", 25.0),
                            "format": "135"}, "output": {"kind": oinfo["kind"]}, "modules": {}}
    arrays: dict = {}

    # A: weights of the film under the scene light, reflectances of the model grid
    ill = illuminant_from_cct(cct, pack)
    resp = farr("layer_response")
    from .plugins.film_exposure import light_correction
    corr = light_correction(ill, resp, float(finfo.get("lightCorrection", 0.0)))  # as in pack.cpp
    weights = apply_filters(ill[:, None] * resp * corr, [pack.filter_values(f) for f in filters], wl)
    coeffs = pack.basis_array("a_coeffs")
    scale = pack.basis_array("a_scale")
    refl = reflectance(coeffs, wl)
    h = (refl @ weights) * scale[..., None]
    a_lut = np.zeros(coeffs.shape[:-1] + (4,))
    a_lut[..., :3] = np.log(np.maximum(h, 1e-30))
    arrays["a_lut"] = half(a_lut)
    arrays["a_reach"] = half(pack.basis_array("a_reach"))
    cmfs = pack.basis_array("cmfs")
    src_white = ill @ cmfs
    dst_white = np.asarray(b["d65White"])
    cat = np.linalg.inv(CAT16) @ np.diag((CAT16 @ dst_white) / (CAT16 @ src_white)) @ CAT16
    scene_to_rgb = np.linalg.inv(np.asarray(b["modelRgbToXyz"])) @ cat
    iso = finfo["iso"]
    ei = exposure_index or iso
    h_mid = 10.0 ** finfo["log10HMidBox"] * (iso / ei)
    m["exposure"] = {"sceneToModelRgb": scene_to_rgb.tolist(), "sMin": b["sMin"], "hWhite": h_mid / 0.18,
                     "filterFactor": 1.0, "log10HMid": float(np.log10(h_mid)), "iso": iso, "exposureIndex": ei,
                     # light source × sensitivity (× filter) per layer, 380 … 780 nm; for lateral CA
                     "layerWeights": np.asarray(weights, float).tolist()}

    # Every block is a variant of a module with bake: resolve_selection selects the modules and checks blocks
    # and values, bake_modules bakes them at the three bake sites
    selection = mb.resolve_selection(pack, modules, module_values)
    geo = m["geometry"]
    cb = mb.BakeContext(pack=pack, wl=wl, cmfs=cmfs, refl=refl, weights=weights, scale=scale, f_number=f_number,
                        width_px=geo["widthPx"], height_px=geo["heightPx"], um_per_px=geo["umPerPx"],
                        layer_response=farr("layer_response"), log10_h_mid_box=finfo["log10HMidBox"],
                        h_white=h_mid / 0.18, anti_halation=finfo.get("halation", {}).get("antiHalation", "grey-base"),
                        kind=oinfo["kind"], oinfo=oinfo, oarr=oarr, pair=pair,
                        film=finfo,  # film.json after the adjustments, like BakeContext::film in C++
                        so_far=m)  # baked so far (paper times output.times …), read only; like so_far in C++
    mb.bake_modules("exposure", cb, selection, m, arrays)

    if "reciprocity" in finfo:
        rc = finfo["reciprocity"]
        arrays["recip"] = half(farr("recip"))
        m["reciprocity"] = {"amount": rc["amount"], "exposureTimeS": rc["exposureTimeS"] or shutter_s,
                            "referenceTimeS": rc["referenceTimeS"], "logERange": rc["logERange"]}

    dv = dict(finfo["develop"])
    curves = farr("d_curves")
    cross_v = pack.cross_values() if cross else None
    if cross:  # cross processing (13 §5.2): a'(H) = a_max + a_min − a(H), process direction reversed
        curves = np.stack([dv["dmax"][i] + dv["fog"][i] - curves[i] for i in range(3)])
        dv["reversal"] = not dv["reversal"]
    arrays["d_curves"] = half(curves)
    table = np.asarray(dv["pushTable"])
    if aging:
        a_shift, a_gain, a_fog = aging_mods(pack.aging_values(aging), pack.creative["constants"], finfo["iso"], dv)
    else:
        a_shift, a_gain, a_fog = np.zeros(3), np.ones(3), np.zeros(3)
    if cross:
        a_gain = a_gain * cross_v["activity"]
        a_fog = a_fog + np.array([cross_v["fog"][k] for k in ("red", "green", "blue")])
    m["develop"] = {"push": dv["push"], "contrast": dv["contrast"], "dmax": dv["dmax"],
                    "mods": {"shift": a_shift.tolist(), "gain": a_gain.tolist(), "fog": a_fog.tolist()}, "fog": dv["fog"],
                    "range": dv["range"], "pushTable": dv["pushTable"]}
    # Site film: also halation, adjacency effects and grain (not selectable, from film.json at every bake)
    mb.bake_modules("film", cb, selection, m, arrays)
    push0, con0 = dv["push"], dv["contrast"]
    amax = np.zeros(3)
    for push in (push0, min(push0 + 1.0, float(table[-1, 0]))):
        _shift, gain, dfog = push_values(table, push)
        gain, dfog = gain * a_gain, dfog + a_fog
        for i in range(3):
            top = float(np.nanmax(curves[i]))
            amax[i] = max(amax[i], dv["fog"][i] + dfog[i] + (top - dv["fog"][i]) * gain[i] * con0 * 1.1)
    if "grain" in finfo:  # axis of B: room for the grain up to D-max of all layers
        amax = np.maximum(amax, np.array(finfo["grain"]["allDensityMax"]) * 1.02)

    # B: dye amounts → output
    amounts = _grid(amax)
    kind = oinfo["kind"]
    t_neg = None if kind == "neutral" else 10.0 ** -(amounts @ farr("dyes") + farr("base"))
    b_lut = np.zeros((N_B, N_B, N_B, 4))
    if kind == "neutral":  # film "Standard" (docs/45): density → log H via the curves → XYZ → CAT16 → sRGB
        from . import neutral

        if "neutral" not in finfo or cross:
            raise ValueError(f"{film}: neutral output only for films with standard spectral values, not crossed.")
        matrix = neutral.to_srgb(src_white, dst_white, np.asarray(finfo["neutral"]["xyzWhite"]))
        arrays["neutral_curves"] = half(neutral.rel_table(farr("d_curves"), dv["range"], finfo["log10HMidBox"], amax))
        nv = oinfo["neutral"]
        m["output"].update({"brightnessEv": nv["brightnessEv"], "midGrey": nv["midGrey"], "toRgb": matrix.tolist(),
                            "hueKeep": nv.get("hueKeep", 1.0), "toneContrast": nv.get("toneContrast", 1.0)})
    elif kind == "scan":
        s = oinfo["scan"]
        dens = -np.log10(np.maximum(t_neg @ oarr("response").T, 1e-12))
        e = (dens - np.asarray(pair["dGray"])) / np.asarray(pair["gamma"])
        if "eMatrix" in pair:  # saturation of the lab character (scanLook)
            e = e @ np.asarray(pair["eMatrix"]).T
        # Do not amplify the light cast of the scene light with the scanLook (as scan.invert, docs/10)
        from .hue import look_spread
        from .plugins.scan import look_cast_delta

        cast = np.log10(np.maximum((ill[:, None] * resp * corr).sum(axis=0), 1e-12))
        e = e + look_cast_delta(cast, np.asarray(pair.get("eMatrix", np.eye(3))), float(pair.get("lookContrast", 1.0)))
        b_lut[..., :3] = e.reshape(N_B, N_B, N_B, 3)
        m["output"].update({"gamma": pair["gamma"], "filtrationCC": s["filtrationCC"], "brightnessEv": s["brightnessEv"],
                            "grayBalance": s["grayBalance"], "blackDensity": s["blackDensity"], "k": s["k"], "e0": s["e0"],
                            "hueKeep": s.get("hueKeep", 1.0),
                            "hueSpread": look_spread(pair.get("eMatrix", np.eye(3)))})
    elif kind == "projection":
        lin = (t_neg @ oarr("view_weights")) @ np.asarray(pair["toRgb"]).T
        b_lut[..., :3] = lin.reshape(N_B, N_B, N_B, 3)
        m["output"].update({"brightnessEv": oinfo["projection"]["brightnessEv"], "flare": oinfo["projection"]["flare"]})
    elif kind == "print":
        log_e = np.log10(np.maximum(t_neg @ oarr("print_w"), 1e-12)) + np.asarray(pair["printOffset"])
        b_lut[..., :3] = log_e.reshape(N_B, N_B, N_B, 3)
        pc = oarr("print_curves")
        arrays["print_curves"] = half(pc)
        pmax = pc.max(axis=1) * 1.02
        pa = _grid(pmax)
        t_print = 10.0 ** -(pa @ oarr("print_dyes") + oarr("print_base"))
        if "reflection" in oinfo:  # color print: surface reflection (13 §6.1, like nlg.op.reflection)
            rs = oinfo["reflection"]["rSurface"]
            t_print = t_print * (1.0 - rs) + rs
        c_lut = np.zeros((N_B, N_B, N_B, 4))
        c_lut[..., :3] = ((t_print @ oarr("view_weights")) @ np.asarray(pair["toRgb"]).T).reshape(N_B, N_B, N_B, 3)
        arrays["c_lut"] = half(c_lut)
        m["output"].update({"brightnessEv": oinfo["projection"]["brightnessEv"], "flare": oinfo["projection"]["flare"],
                            "printerPoints": oinfo["print"]["printerPoints"], "printLogERange": oinfo["print"]["range"],
                            "printAmountMax": pmax.tolist()})
    else:  # paper
        p = oinfo["paper"]
        t = t_neg ** p["q"] if p["q"] != 1.0 else t_neg
        b_lut[...] = np.log10(np.maximum(t @ oarr("kernels"), 1e-12)).reshape(N_B, N_B, N_B, 4)
        d_axis = np.linspace(0.0, p["dmax"] * 1.05, N_D)
        refl = 10.0 ** -(d_axis[:, None] * oarr("paper_dyes")[0] + oarr("paper_base"))
        refl = refl * (1.0 - p["rSurface"]) + p["rSurface"]
        view = ((refl @ oarr("view_weights")) @ np.asarray(p["toRgb"]).T).T
        arrays["paper_view"] = half(view)
        if p["split"]:
            times = [2.0 ** p["softEv"], 2.0 ** p["hardEv"]]
        else:
            w5 = (p["grade"] + 1.0) / 6.0
            times = [1.0 - w5, w5]
        m["output"].update({"times": times, "autoScale": pair["autoScale"], "exposureEv": p["exposureEv"],
                            "split": p["split"], "gammaHard": p["gammaHard"], "gammaSoft": p["gammaSoft"],
                            "dmax": p["dmax"], "brightnessEv": p["brightnessEv"], "densityMax": float(d_axis[-1])})
    arrays["b_lut"] = half(b_lut)
    mb.bake_modules("output", cb, selection, m, arrays)
    m["output"]["amountMax"] = amax.tolist()
    m["notes"] = []
    return PreviewTables(m, arrays)
