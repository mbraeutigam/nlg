"""Command line: nlglab chart | compare | dynamics | render | curves | presets | table | preview-export | bench."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np
import yaml

from . import LAB_ROOT, __version__
from .context import Context, VirtualCamera
from .output import linear_srgb_to_lab, save, to_uint8
from .pipeline import Pipeline, build, prepare, run
from .plugins import get_plugin_class
from .plugins.base import iter_params
from .presets import PresetLibrary
from .sources import chart
from .spectral import illuminant

OUT_DIR = LAB_ROOT / "out"


def _kv(items: list[str] | None, parse_value: bool) -> dict:
    out = {}
    for item in items or []:
        key, sep, value = item.partition("=")
        if not sep:
            raise SystemExit(f"'{item}': form KEY=VALUE expected.")
        out[key.strip()] = yaml.safe_load(value) if parse_value else value.strip()
    return out


def _module_values(items: list[str] | None) -> dict:
    """--module-set PLUGIN.PATH=JSON: block values of all kinds (R46), e.g. graduated.angleDeg=30,
    toning.toner='"sepia"' or dodge-burn.strokes='[{"points": [[0, 0], [2, 0]], "ev": -0.5}]'."""
    out = {}
    for item in items or []:
        key, sep, value = item.partition("=")
        if not sep:
            raise SystemExit(f"'{item}': form KEY=VALUE expected.")
        try:
            out[key.strip()] = json.loads(value)
        except json.JSONDecodeError as e:
            raise SystemExit(f"'{item}': value is not JSON ({e}).") from None
    return out


def _extras(args) -> dict[str, list[str]]:
    """Creative blocks from --lens, --filter, --capture, --lab (docs/13)."""
    out = {}
    for role in ("lens", "filter", "capture", "lab", "darkroom"):
        refs = getattr(args, role, None)
        if refs:
            out[role] = list(refs)
    return out


def _second_scenes(args, shape, ill) -> list[np.ndarray]:
    """Further exposures: --second files (DNG) or, for the color chart, the chart rotated by 180°."""
    if not getattr(args, "capture", None):
        return []
    files = getattr(args, "second", None) or []
    if files:
        from .sources import dng

        return [dng.load(Path(f), max_size=max(shape[:2]), meter="center").xyz for f in files]
    if getattr(args, "input", None):
        raise SystemExit("Multiple exposure: specify further captures with --second.")
    scene, _ = chart.scene(ill)
    return [scene[::-1, ::-1].copy()]


def _sources(args, shape) -> dict:
    """Side inputs for long exposure (--frames) and sandwich (--sandwich)."""
    from .sources import dng

    out = {}
    if getattr(args, "frames", None):
        files = sorted(Path(args.frames).glob("*.dng"))
        if not files:
            raise SystemExit(f"--frames: no DNG files in {args.frames}.")
        out["frames"] = [dng.load(f, max_size=max(shape[:2]), meter="center").xyz for f in files]  # after the main image
    if getattr(args, "sandwich", None):
        out["sandwich"] = [dng.load(Path(args.sandwich), max_size=max(shape[:2]), meter="center").xyz]
    return out


def _pipeline(args) -> tuple[PresetLibrary, Pipeline]:
    lib = PresetLibrary(LAB_ROOT)
    pipe = build(lib, args.film, args.output, _kv(args.set, True), _kv(args.group_from, False), _extras(args))
    return lib, pipe


def _recipe(pipe: Pipeline, args, ctx: Context, source: dict) -> dict:
    return {
        "recipeVersion": 1,
        "generator": f"nlglab {__version__}",
        "source": source,
        "virtualCamera": {"exposureCompEv": ctx.camera.exposure_comp_ev, "exposureIndex": ctx.film.exposure_index if ctx.film else None},
        "illuminant": {"label": ctx.illuminant_label},
        "presets": pipe.refs(),
        "groupsFrom": _kv(args.group_from, False),
        "overrides": _kv(args.set, True),
        "status": pipe.status_label,
        "dataStatus": {role: p.data_status for role, p in pipe.presets.items()},
        "seed": ctx.seed,
        "notes": ctx.notes,
    }


def _geometry(ctx: Context, args) -> None:
    if getattr(args, "um_per_px", None):
        ctx.um_per_px = args.um_per_px
        ctx.extras["geometry_from_image"] = False


def _label_tile(img_u8: np.ndarray, label: str):
    from PIL import Image, ImageDraw, ImageFont

    band = 30
    tile = Image.new("RGB", (img_u8.shape[1], img_u8.shape[0] + band), (24, 24, 24))
    tile.paste(Image.fromarray(img_u8), (0, band))
    draw = ImageDraw.Draw(tile)
    try:
        font = ImageFont.load_default(size=18)
    except TypeError:
        font = ImageFont.load_default()
    draw.text((10, 5), label, fill=(235, 235, 235), font=font)
    return tile


def cmd_chart(args) -> int:
    from PIL import Image

    ill = illuminant(args.illuminant)
    scene, boxes = chart.scene(ill)
    evs = [float(v) for v in args.ev.split(",")]
    tiles, rows = [], []
    pipe = None
    ctx = None
    if args.quality == "preview":
        return _chart_preview(args, ill, scene, boxes, evs)
    for ev in evs:
        if args.lab_compensation:
            args.set = [s for s in (args.set or []) if not s.startswith("output/scan.brightnessEv=")]
            args.set.append(f"output/scan.brightnessEv={-ev:g}")
        _lib, pipe = _pipeline(args)
        ctx = Context(illuminant=ill, illuminant_label=args.illuminant,
                      camera=VirtualCamera(exposure_comp_ev=ev, exposure_index=args.ei, shutter_s=args.shutter))
        _geometry(ctx, args)
        ctx.sources["exposures"] = _second_scenes(args, scene.shape, ill)
        prepare(pipe, ctx)
        out = run(pipe, scene, ctx)
        lab = linear_srgb_to_lab(chart.patch_means(out, boxes))
        rows.append((ev, lab))
        tiles.append(_label_tile(to_uint8(out), f"{pipe.presets['film'].name}  {ev:+g} EV  {args.illuminant}"))

    cols = min(4, len(tiles))
    tw, th = tiles[0].size
    sheet = Image.new("RGB", (cols * tw, -(-len(tiles) // cols) * th), (24, 24, 24))
    for i, t in enumerate(tiles):
        sheet.paste(t, ((i % cols) * tw, (i // cols) * th))
    film_id = pipe.presets["film"].id.split(".")[-1]
    suffix = "_labor" if args.lab_compensation else ""
    path = Path(args.o) if args.o else OUT_DIR / f"chart_{film_id}_{args.illuminant}{suffix}.png"
    path.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(path)

    print(f"Color chart: {pipe.presets['film'].name} → {pipe.presets['output'].name}, light {args.illuminant}, status {pipe.status}")
    print("   EV   L*(white) L*(N5) L*(black)  Gray patches max C*  Mean chroma C* of the color patches")
    for ev, lab in rows:
        gray_c = np.hypot(lab[18:, 1], lab[18:, 2]).max()
        chroma = np.hypot(lab[:18, 1], lab[:18, 2]).mean()
        print(f"{ev:+5.1f}  {lab[18,0]:8.1f} {lab[21,0]:6.1f} {lab[23,0]:10.1f}  {gray_c:17.2f}  {chroma:12.1f}")
    for n in ctx.notes:
        print("Note:", n)
    print("Saved:", path)
    return 0


def _bake(args, width: int, height: int, illuminant_label: str):
    from .preview import bake

    lib = PresetLibrary(LAB_ROOT)
    return bake(lib, args.film, args.output, overrides=_kv(args.set, True), groups_from=_kv(args.group_from, False) or None,
                extras=_extras(args) or None,
                illuminant=illuminant_label, width_px=width, height_px=height, exposure_index=args.ei,
                shutter_s=args.shutter)


def _chart_preview(args, ill, scene, boxes, evs) -> int:
    """Color chart via the preview chain: bake once, the exposure is just a uniform value."""
    import time

    from PIL import Image

    from .preview import PreviewRenderer

    tables = _bake(args, scene.shape[1], scene.shape[0], args.illuminant)
    renderer = PreviewRenderer(tables)
    tiles, rows = [], []
    t0 = time.perf_counter()
    for ev in evs:
        out = renderer.render(scene, exposures=_second_scenes(args, scene.shape, ill) or None,
                              settings={"core.ev": ev, "core.brightness_ev": -ev if args.lab_compensation else None})
        rows.append((ev, linear_srgb_to_lab(chart.patch_means(out, boxes))))
        tiles.append(_label_tile(to_uint8(out), f"{args.film}  {ev:+g} EV  {args.illuminant}  preview"))
    t_render = time.perf_counter() - t0
    cols = min(4, len(tiles))
    tw, th = tiles[0].size
    sheet = Image.new("RGB", (cols * tw, -(-len(tiles) // cols) * th), (24, 24, 24))
    for i, tl in enumerate(tiles):
        sheet.paste(tl, ((i % cols) * tw, (i // cols) * th))
    film_id = tables.manifest["presets"]["film"].split("@")[0].split(".")[-1]
    suffix = "_labor" if args.lab_compensation else ""
    path = Path(args.o) if args.o else OUT_DIR / f"chart_{film_id}_{args.illuminant}{suffix}_vorschau.png"
    path.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(path)
    print(f"Preview chain: baked in {tables.manifest['bakeSeconds']:.1f} s ({tables.nbytes / 1024:.0f} KB), "
          f"{len(evs)} exposures in {t_render:.2f} s")
    print("   EV   L*(white) L*(N5) L*(black)")
    for ev, lab in rows:
        print(f"{ev:+5.1f}  {lab[18, 0]:8.1f} {lab[21, 0]:6.1f} {lab[23, 0]:10.1f}")
    for n in tables.manifest["notes"]:
        print("Note:", n)
    print("Saved:", path)
    return 0


def cmd_preview_export(args) -> int:
    """Tables and uniform values for the app's viewfinder (docs/08 §3, docs/12 M2)."""
    tables = _bake(args, args.width, args.height, args.illuminant)
    m = tables.manifest
    film_id = m["presets"]["film"].split("@")[0].split(".")[-1]
    out_id = m["presets"]["output"].split("@")[0].split(".")[-1]
    name = f"{film_id}_{out_id}_{args.illuminant}_{args.width}x{args.height}"
    directory = Path(args.o) if args.o else OUT_DIR / "preview" / name
    files = tables.save(directory)
    if args.parity:
        files += _write_parity(tables, directory, args.illuminant)
    print(f"{m['presets']['film']} → {m['presets']['output']}, light {args.illuminant}, "
          f"viewfinder {args.width} × {args.height} ({m['geometry']['umPerPx']:.1f} µm/px)")
    for key, arr in sorted(tables.arrays.items()):
        print(f"  {key:12s} {list(arr.shape)}  {arr.nbytes / 1024:.0f} KB")
    print(f"Tables total {tables.nbytes / 1024:.0f} KB, baked in {m['bakeSeconds']:.1f} s")
    for n in m["notes"]:
        print("Note:", n)
    print("Saved:", directory, f"({len(files)} files)")
    return 0


def _warmth_settings(manifest: dict) -> dict:
    """Warmth: 35 CC less yellow (+100 mired) relative to the filtration of the output."""
    cc = [float(x) for x in manifest["output"].get("filtrationCC", [0.0, 0.0, 0.0])]
    return {"core.filtration_cc_0": cc[0], "core.filtration_cc_1": cc[1], "core.filtration_cc_2": cc[2] - 35.0}


# Parity cases (docs/12 §6, docs/46 "Parity") of the core. The cases of the modules are in their module.yaml
# (parity.cases, generated as gen_modules.PARITY_CASES), with the same structure: settings (controls under their name,
# here also a function of the manifest), input (default chart) and when (default: always).
CORE_PARITY_CASES = {
    "standard": {"settings": {}},
    "ev_plus1": {"settings": {"core.ev": 1.0}},
    "push1_contrast1.2": {"settings": {"core.push": 1.0, "core.contrast": 1.2}},
    # Strength of the preset (film_with_strength): half, neutral reference alone and boosted
    "strength_half": {"settings": {"core.strength": 0.5}},
    "strength_zero": {"settings": {"core.strength": 0.0}},
    "strength_boost": {"settings": {"core.strength": 1.6}},
    "warmth": {"settings": _warmth_settings, "when": {"output_kind": ["scan", "projection", "neutral"]}},
    # Shadows (docs/49 TST-16): black density of the scanner, paper D-max, stray light of projection and slide
    "shadows": {"settings": {"core.shadows": 2.0}},
    # Film "Standard" (docs/45): gray ramp must stay gray (check_parity checks R = G = B)
    "gray_ramp": {"settings": {}, "input": "gray_ramp", "when": {"output_kind": ["neutral"]}},
}
# Inputs other than the color chart (input.bin): kind (parity.cases input) -> file. bright is called input_fringe.bin as
# before Plan 5a, task 6 (fingerprint of the lab outputs)
PARITY_INPUT_FILES = {"bright": "input_fringe.bin", "lamp": "input_lamp.bin", "gray_ramp": "input_gray_ramp.bin"}


def _parity_applies(case: dict, manifest: dict) -> bool:
    """Condition when of a case: manifest (key in the manifest or selected module in the modules block, e.g. halation
    since Plan 5b) and output_kind (output kind)."""
    when = case.get("when") or {}
    if "manifest" in when:
        key = when["manifest"]
        entry = (manifest.get("modules") or {}).get(key)
        if key not in manifest and not (entry and entry.get("selected")):
            return False
    return "output_kind" not in when or manifest["output"]["kind"] in when["output_kind"]


def parity_cases(manifest: dict) -> dict[str, dict]:
    """Parity cases of a set: core cases (CORE_PARITY_CASES), then the cases of the modules (gen_modules.PARITY_CASES),
    as far as when matches. Per case module, uniforms (own values plus PARITY_OFF of all other modules, setdefault),
    frame, input, for compare: stats the statistics fields and the details from parity_info(case, manifest) of lab.py."""
    from .gen import modules as gen_modules

    cases = {n: dict(c, module="core") for n, c in CORE_PARITY_CASES.items()}
    cases.update(gen_modules.PARITY_CASES)
    out = {}
    for name, c in cases.items():
        if not _parity_applies(c, manifest):
            continue
        settings = c["settings"](manifest) if callable(c["settings"]) else c["settings"]
        uniforms = dict(settings)
        for q, v in gen_modules.PARITY_OFF.items():
            if q.partition(".")[0] != c["module"]:
                uniforms.setdefault(q, v)
        e = {"module": c["module"], "uniforms": uniforms, "frame": dict(c.get("frame") or {}),
             "input": c.get("input", "chart")}
        if c.get("compare", "exact") == "stats":
            e.update(compare="stats", **c["stats"])
        if c["module"] != "core":
            info = getattr(gen_modules.lab_module(c["module"]), "parity_info", None)
            if info is not None:
                e.update(info(name, manifest))
        out[name] = e
    return out


def _parity_second_exposure(manifest: dict) -> bool:
    """Further exposure (second.bin) for all cases if a selected module (SELECTABLE, selection in the manifest) requires
    it (parity.second_exposure in its module.yaml, e.g. the multiple exposure; gen_modules.
    PARITY_SECOND_EXPOSURE). render(exposures=…) is a core interface and therefore stays here."""
    from .gen import modules as gen_modules

    return any(gen_modules.SELECTABLE.get(mid) and (v or {}).get("selected")
               and mid in gen_modules.PARITY_SECOND_EXPOSURE
               for mid, v in (manifest.get("modules") or {}).items())


PARITY_BURST_SHIFT_PX = 6  # burst cases: further frame k shows the scene moved k · 6 px to the right


def _parity_burst(scene: np.ndarray, n: int) -> list[np.ndarray]:
    """Further frames of a burst case (parity_info of a module: burst_frames = n, e.g. trichrome): the scene moved to the
    right by k · PARITY_BURST_SHIFT_PX px (k = 1 … n), the left edge repeated, like a subject that moves between the
    frames."""
    out = []
    for k in range(1, n + 1):
        s = k * PARITY_BURST_SHIFT_PX
        f = np.empty_like(scene)
        f[:, s:] = scene[:, :-s]
        f[:, :s] = scene[:, :1]
        out.append(f)
    return out


def _parity_input(kind: str, scene: np.ndarray, illuminant_label: str) -> np.ndarray:
    """Input of a case other than the color chart, in the size of the color chart and the light color."""
    from .spectral import cmfs, white_xyz

    ill = illuminant(illuminant_label)
    h, w = scene.shape[:2]
    if kind == "gray_ramp":  # 1 % … 200 % reflectance, flat, in the light color
        levels = 10.0 ** np.linspace(-2.0, 0.3, w)
        return np.broadcast_to(levels[None, :, None] * white_xyz(ill), scene.shape).copy()
    white = np.ones(len(ill)) @ (ill[:, None] * cmfs())
    img = np.broadcast_to(0.03 * white / white[1], scene.shape).copy()  # dark (Y 0.03)
    if kind == "bright":  # bright area (Y 8 in the light color), like the device test lens_fringe
        img[h // 3 : 2 * h // 3, w // 3 : 2 * w // 3] = 8.0 * white / white[1]
    elif kind == "lamp":  # lamp 8 × 8 px (Y 3000)
        img[h // 2 - 4 : h // 2 + 4, w // 2 - 4 : w // 2 + 4] = 3000.0 * white / white[1]
    else:
        raise ValueError(f"unknown input {kind!r}")
    return img


def _write_parity(tables, directory: Path, illuminant_label: str) -> list[Path]:
    """Parity vectors for the engine (check_parity in engine/tests/test_film_pass.cpp): color chart as scene XYZ,
    own inputs and, per case (parity_cases), the output of the preview chain, each as float32 little endian, shape and
    cases in parity.json. The case `grain` applies to all output kinds, including the neutral one (film "Standard").
    uniforms are the complete values of the case (the engine sets only these)."""
    from .gen import modules as gen_modules
    from .preview import PreviewRenderer

    scene, _ = chart.scene(illuminant(illuminant_label))
    out_dir = directory / "parity"
    out_dir.mkdir(parents=True, exist_ok=True)
    files = [out_dir / "input.bin"]
    np.ascontiguousarray(scene, dtype="<f4").tofile(files[0])
    disabled = [f"{q} = {v:g} (except in cases of module {q.partition('.')[0]})"
                for q, v in gen_modules.PARITY_OFF.items()]
    info = {"shape": list(scene.shape), "dtype": "float32", "input": "input.bin",
            "inputDomain": "scene.linear (XYZ, white Y = 1)", "outputDomain": "output.linear (sRGB linear)",
            "disabled": disabled, "cases": {}}
    extra = {}
    if _parity_second_exposure(tables.manifest):  # further exposure = color chart upside down
        second = np.ascontiguousarray(scene[::-1], dtype="<f4")
        second.tofile(out_dir / "second.bin")
        files.append(out_dir / "second.bin")
        info["exposures"] = ["second.bin"]
        extra["exposures"] = [second.astype(float)]
    cases = parity_cases(tables.manifest)
    inputs = {"chart": scene}
    for kind in dict.fromkeys(c["input"] for c in cases.values()):
        if kind != "chart":
            inputs[kind] = _parity_input(kind, scene, illuminant_label)
            np.ascontiguousarray(inputs[kind], dtype="<f4").tofile(out_dir / PARITY_INPUT_FILES[kind])
            files.append(out_dir / PARITY_INPUT_FILES[kind])
    for name, c in cases.items():
        ex = extra
        burst = []
        if c.get("burst_frames"):  # own further frames of the case (burst modes): replace those of the set
            frames = _parity_burst(inputs[c["input"]], int(c["burst_frames"]))
            ex = {"exposures": frames}
            for k, f in enumerate(frames):
                burst.append(out_dir / f"burst_{name}_{k}.bin")
                np.ascontiguousarray(f, dtype="<f4").tofile(burst[-1])
        out = PreviewRenderer(tables).render(inputs[c["input"]], **ex, settings=dict(c["uniforms"]), **c["frame"])
        path = out_dir / f"expected_{name}.bin"
        np.ascontiguousarray(out, dtype="<f4").tofile(path)
        e = {"uniforms": c["uniforms"], "file": path.name}
        if c["frame"]:
            e["frame"] = c["frame"]
        e.update({k: v for k, v in c.items() if k not in ("module", "uniforms", "frame", "input", "burst_frames")})
        if burst:
            e["exposures"] = [b.name for b in burst]
            files += burst
        if c["input"] != "chart":
            e["input"] = PARITY_INPUT_FILES[c["input"]]
        info["cases"][name] = e
        files.append(path)
    (out_dir / "parity.json").write_text(json.dumps(info, indent=2, ensure_ascii=False), encoding="utf-8")
    return files + [out_dir / "parity.json"]


def cmd_pack_export(args) -> int:
    """Preset packs for the app: base, films, outputs, pair calibration (docs/12 §5)."""
    from .pack import export_all

    out = Path(args.o) if args.o else LAB_ROOT.parent / "core" / "presets" / "src" / "main" / "assets" / "packs"
    films = [f"nlg.film.{f.strip()}" for f in args.films.split(",")] if args.films else None
    if films and not args.o:  # index.json would contain only these films: all others would disappear from the app
        print("--films only with -o (test folder); always export the app's pack with all films")
        return 2
    from .pack_sign import app_pack_key_error

    if err := app_pack_key_error(out):
        print(err)
        return 2
    export_all(PresetLibrary(LAB_ROOT), out, films)
    print("Saved:", out)
    return 0


def cmd_pack_bake(args) -> int:
    """Bake preview tables from a pack (reference for the engine tests)."""
    from .pack_bake import Pack, bake_from_pack

    filters = [f for f in (args.filters or "").split(",") if f]
    tables = bake_from_pack(Pack(Path(args.pack)), args.film, args.output, args.cct, filters=filters,
                            aging=args.aging or None, cross=args.cross, groups=_kv(args.group_from, False) or None,
                            values=_kv(args.set, True) or None,
                            modules=[x for x in (args.modules or "").split(",") if x],
                            module_values=_module_values(args.module_set) or None)
    files = tables.save(Path(args.o))
    if args.parity:
        files += _write_parity(tables, Path(args.o), f"{args.cct:g}K")
    print(f"{args.film} → {args.output}, {args.cct:g} K: {len(files)} files in {args.o}")
    return 0


def cmd_pack_schema(args) -> int:
    """Write schema and preset values into an existing pack (without recomputing data)."""
    from .pack_adjust import add_schema

    from .pack_sign import app_pack_key_error

    out = Path(args.pack) if args.pack else LAB_ROOT.parent / "core" / "presets" / "src" / "main" / "assets" / "packs"
    if err := app_pack_key_error(out):
        print(err)
        return 2
    add_schema(PresetLibrary(LAB_ROOT), out)
    return 0


def cmd_pack_keygen(args) -> int:
    """Generate the signing key for preset packs (once; the private part stays local)."""
    from .pack_sign import keygen

    print("Public key (enter in engine/src/film/pack_key.h):", keygen())
    return 0


def cmd_pack_sign(args) -> int:
    """Sign the preset pack (signature.json)."""
    from .pack_sign import sign

    out = Path(args.pack) if args.pack else LAB_ROOT.parent / "core" / "presets" / "src" / "main" / "assets" / "packs"
    print("Signed:", sign(out))
    return 0


def cmd_bench(args) -> int:
    """Preview against the exact path: deviation (ΔE2000, without grain) and compute time."""
    import time

    import colour

    from .preview import PreviewRenderer, exact_pipeline

    lib = PresetLibrary(LAB_ROOT)
    ill = illuminant(args.illuminant)
    scene, _ = chart.scene(ill)
    tables = _bake(args, scene.shape[1], scene.shape[0], args.illuminant)
    renderer = PreviewRenderer(tables)
    renderer.render(scene, settings={"grain.strength": 0.0})
    m = tables.manifest
    print(f"{m['presets']['film']} → {m['presets']['output']}, light {args.illuminant}, {scene.shape[1]} × {scene.shape[0]} px; "
          f"baked in {m['bakeSeconds']:.1f} s, {tables.nbytes / 1024:.0f} KB")
    print("   EV   ΔE mean    p95    max   exact µs/px  preview µs/px  factor")
    n_px = scene.shape[0] * scene.shape[1]
    for ev in [float(v) for v in args.ev.split(",")]:
        pipe, ctx = exact_pipeline(lib, tables, ev=ev, extra={"film/grain.strength": 0.0})
        prepare(pipe, ctx)
        t0 = time.perf_counter()
        ref = run(pipe, scene, ctx)
        t_exact = time.perf_counter() - t0
        t0 = time.perf_counter()
        out = renderer.render(scene, settings={"core.ev": ev, "grain.strength": 0.0})
        t_prev = time.perf_counter() - t0
        lab_r = linear_srgb_to_lab(np.clip(ref, 0, None))
        lab_p = linear_srgb_to_lab(np.clip(out, 0, None))
        d = colour.delta_E(lab_r, lab_p, method="CIE 2000")
        print(f"{ev:+5.1f}  {d.mean():9.3f} {np.percentile(d, 95):6.3f} {d.max():6.3f}   {1e6 * t_exact / n_px:10.2f}  "
              f"{1e6 * t_prev / n_px:14.2f}  {t_exact / t_prev:6.1f}×")
    return 0


def cmd_compare(args) -> int:
    """Several films at the same exposure side by side (color chart)."""
    from PIL import Image

    lib = PresetLibrary(LAB_ROOT)
    ill = illuminant(args.illuminant)
    scene, boxes = chart.scene(ill)
    films = [f.strip() for f in args.films.split(",")]
    tiles = []
    print(f"Comparison at {args.ev:+g} EV, light {args.illuminant}")
    print("Film                 Gray patches max C*  Mean chroma C*  L*(N5)")
    for film in films:
        pipe = build(lib, film, args.output, _kv(args.set, True), None)
        ctx = Context(illuminant=ill, illuminant_label=args.illuminant, camera=VirtualCamera(exposure_comp_ev=args.ev, shutter_s=args.shutter))
        _geometry(ctx, args)
        prepare(pipe, ctx)
        out = run(pipe, scene, ctx)
        lab = linear_srgb_to_lab(chart.patch_means(out, boxes))
        name = pipe.presets["film"].name
        print(f"{name:<20} {np.hypot(lab[18:,1], lab[18:,2]).max():17.2f}  {np.hypot(lab[:18,1], lab[:18,2]).mean():20.1f}  {lab[21,0]:6.1f}")
        tiles.append(_label_tile(to_uint8(out), f"{name} [{pipe.presets['film'].data_status}]"))
    cols = min(args.cols, len(tiles))
    tw, th = tiles[0].size
    sheet = Image.new("RGB", (cols * tw, -(-len(tiles) // cols) * th), (24, 24, 24))
    for i, t in enumerate(tiles):
        sheet.paste(t, ((i % cols) * tw, (i // cols) * th))
    path = Path(args.o) if args.o else OUT_DIR / f"compare_{args.illuminant}_{args.ev:+g}EV.png"
    path.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(path)
    print("Saved:", path)
    return 0


def cmd_dynamics(args) -> int:
    """All dynamics methods on the backlit scene, with halo measurement (docs/10)."""
    from PIL import Image

    from .sources import hdr_scene
    from .tone import ALGORITHMS

    lib = PresetLibrary(LAB_ROOT)
    ill = illuminant("D55")
    scene = hdr_scene.scene(ill)
    tiles = []
    print(f"Dynamics on backlit scene, {args.film}, strength {args.strength}")
    for algo in ALGORITHMS:
        for dh in ((0.0, 1.0) if algo not in ("none", "reinhard") else (1.0,)):
            pipe = build(lib, args.film, "nlg.scan.neutral", {
                "film/grain.strength": 0.0, "output/scan.dynamics.algorithm": algo,
                "output/scan.dynamics.strength": 0.0 if algo == "none" else args.strength,
                "output/scan.dynamics.dehalo": dh}, None)
            ctx = Context(illuminant=ill, illuminant_label="D55")
            prepare(pipe, ctx)
            out = run(pipe, scene, ctx)
            halo = hdr_scene.halo_overshoot(out @ np.array([0.2126, 0.7152, 0.0722]))
            label = f"{algo} {'De-Halo' if dh else 'without De-Halo'}  Halo {halo:.1f} L*"
            print("  " + label)
            tiles.append(_label_tile(to_uint8(out), label))
    cols = 3
    tw, th = tiles[0].size
    sheet = Image.new("RGB", (cols * tw, -(-len(tiles) // cols) * th), (24, 24, 24))
    for i, tl in enumerate(tiles):
        sheet.paste(tl, ((i % cols) * tw, (i // cols) * th))
    path = Path(args.o) if args.o else OUT_DIR / "dynamics_demo.png"
    path.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(path)
    print("Saved:", path)
    return 0


def cmd_render(args) -> int:
    from .sources import dng

    src = dng.load(Path(args.input), max_size=args.max_size, meter=args.meter)
    if args.illuminant == "auto":
        ill, label = src.illuminant, f"automatic ({src.cct:.0f} K)"
    else:
        ill, label = illuminant(args.illuminant), args.illuminant
    if args.quality == "preview":
        from PIL import Image

        from .preview import PreviewRenderer

        if args.illuminant == "auto":
            raise SystemExit("--quality preview needs a fixed light (e.g. --illuminant D55 or 3200K).")
        tables = _bake(args, src.xyz.shape[1], src.xyz.shape[0], args.illuminant)
        out = PreviewRenderer(tables).render(src.xyz, exposures=_second_scenes(args, src.xyz.shape, ill) or None,
                                             settings={"core.ev": args.ev})
        film_id = tables.manifest["presets"]["film"].split("@")[0].split(".")[-1]
        path = Path(args.o) if args.o else OUT_DIR / f"{Path(args.input).stem}_{film_id}_vorschau.png"
        path.parent.mkdir(parents=True, exist_ok=True)
        Image.fromarray(to_uint8(out)).save(path)
        print(f"Preview chain, light {label}; baked in {tables.manifest['bakeSeconds']:.1f} s")
        print("Saved:", path)
        return 0
    _lib, pipe = _pipeline(args)
    ctx = Context(illuminant=ill, illuminant_label=label,
                  camera=VirtualCamera(exposure_comp_ev=args.ev, exposure_index=args.ei, shutter_s=args.shutter))
    ctx.sources["exposures"] = _second_scenes(args, src.xyz.shape, ill)
    ctx.sources.update(_sources(args, src.xyz.shape))
    prepare(pipe, ctx)
    out = run(pipe, src.xyz, ctx)
    if src.clipped_share > 0.001:
        ctx.note(f"{100 * src.clipped_share:.2f} % blown highlights (reconstructed or neutral).")
    film_id = pipe.presets["film"].id.split(".")[-1]
    path = Path(args.o) if args.o else OUT_DIR / f"{Path(args.input).stem}_{film_id}.png"
    files = save(path, out, _recipe(pipe, args, ctx, {"dng": str(args.input), "meter": args.meter}))
    print(f"{pipe.presets['film'].name} → {pipe.presets['output'].name}, light {label}, status {pipe.status_label}")
    for n in ctx.notes:
        print("Note:", n)
    print("Saved:", ", ".join(str(f) for f in files))
    return 0


def cmd_curves(args) -> int:
    _lib, pipe = _pipeline(args)
    ctx = Context(illuminant=illuminant("D55"), illuminant_label="D55",
                  camera=VirtualCamera(exposure_index=args.ei, shutter_s=args.shutter))
    prepare(pipe, ctx)
    scan = pipe.plugins[-1]
    log_h = scan.ramp_log_h
    amounts = ctx.film_probe(np.repeat(10.0 ** log_h[:, None], 3, axis=1))
    dens = scan.ramp_density
    mid = ctx.film.log10_h_mid_box
    slope = np.gradient(dens[:, 1], log_h)
    usable = slope >= 0.5 * scan.gamma[1]
    lo = log_h[usable & (log_h <= mid)].min() if np.any(usable & (log_h <= mid)) else mid
    hi = log_h[usable & (log_h >= mid)].max() if np.any(usable & (log_h >= mid)) else mid
    stops = 1 / np.log10(2.0)
    print(f"{pipe.presets['film'].name}: gray card at log H = {mid:.3f} lx·s (ISO {ctx.film.iso:g})")
    print("Scan gamma at the gray card (R, G, B):", np.round(scan.gamma, 3))
    print("Scan density of the gray card (R, G, B):", np.round(scan.d_gray, 3))
    print(f"Usable range (slope ≥ 50 % of the mid-tone gamma): {(lo - mid) * stops:+.1f} EV to {(hi - mid) * stops:+.1f} EV")
    path = Path(args.o) if args.o else OUT_DIR / f"curves_{pipe.presets['film'].id.split('.')[-1]}.csv"
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8") as fh:
        fh.write("# Neutral exposure series under the film's reference light\n")
        fh.write("log10_H_lxs,ev_rel_gray,dye_red,dye_green,dye_blue,scan_D_red,scan_D_green,scan_D_blue\n")
        for i in range(0, len(log_h), 5):
            fh.write(f"{log_h[i]:.3f},{(log_h[i] - mid) * stops:.3f}," + ",".join(f"{v:.4f}" for v in (*amounts[i], *dens[i])) + "\n")
    print("Saved:", path)
    return 0


def cmd_presets(args) -> int:
    lib = PresetLibrary(LAB_ROOT)
    for pid in lib.ids():
        p = lib.resolve(pid)
        print(f"\n{p.name}  [{p.ref}]  Kind: {p.kind}  Data: {p.data_status}")
        for e in p.chain:
            cls = get_plugin_class(e.plugin)
            print(f"  {cls.title} ({e.short}, group {e.group})")
            for path, prm in iter_params(cls.schema):
                node = e.values
                for part in path.split("."):
                    node = node[part]
                if prm.kind in ("spectrum", "curve") and not args.all:
                    continue
                shown = Path(node.removeprefix("asset:")).name if isinstance(node, str) and node.startswith("asset:") else node
                print(f"    {path:<24} = {shown!s:<14} {prm.unit:<8} [{prm.level}]")
    return 0


def cmd_table(args) -> int:
    from .upsampling import build_table, table_path

    table = build_table(args.res)
    path = table_path(args.res)
    table.save(path)
    print("Saved:", path)
    return 0


def main(argv: list[str] | None = None) -> int:
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except AttributeError:
            pass
    parser = argparse.ArgumentParser(prog="nlglab", description="NLG Lab – reference model of the film simulation")
    sub = parser.add_subparsers(dest="cmd", required=True)

    def common(p):
        p.add_argument("--film", default="warm400", help="Film preset (ID or short name)")
        p.add_argument("--output", default=None, help="Output preset (default: the film's default)")
        p.add_argument("--set", action="append", metavar="ROLE/TARGET.PARAM=VALUE", help="e.g. film/develop.contrast=1.1")
        p.add_argument("--group-from", action="append", metavar="ROLE/GROUP=PRESET", help="e.g. film/grain=bwneutral400")
        p.add_argument("--ei", type=float, default=None, help="Exposure index (default: nominal speed)")
        p.add_argument("--shutter", type=float, default=1 / 125, help="Exposure time in s (reciprocity failure)")
        p.add_argument("-o", default=None, help="Output file")
        p.add_argument("--lens", action="append", metavar="PRESET", help="Lens preset, e.g. aura135 (docs/13)")
        p.add_argument("--filter", action="append", metavar="PRESET", help="Front filter, e.g. rot, verlauf2-weich, flou1-4")
        p.add_argument("--capture", action="append", metavar="PRESET", help="Capture, e.g. doppel (multiple exposure)")
        p.add_argument("--lab", action="append", metavar="PRESET", help="Lab, e.g. zimmer10, rueckwand")
        p.add_argument("--darkroom", action="append", metavar="PRESET", help="Darkroom, e.g. rand-nachbelichten")
        p.add_argument("--second", action="append", metavar="DNG", help="further exposure for --capture doppel")
        p.add_argument("--frames", default=None, metavar="FOLDER", help="image sequence (DNG) for --capture langzeit…")
        p.add_argument("--sandwich", default=None, metavar="DNG", help="second negative for --darkroom sandwich")

    p = sub.add_parser("chart", help="Render the color chart as an exposure series")
    common(p)
    p.add_argument("--illuminant", default="D55")
    p.add_argument("--ev", default="-3,-2,-1,0,1,2,3,4", help="Exposure compensations, comma-separated")
    p.add_argument("--um-per-px", type=float, default=None, help="Pixel size on the film (µm), e.g. 9 for 100 %%-view")
    p.add_argument("--lab-compensation", action="store_true",
                   help="Compensate scan brightness by −EV (like a lab), shows the exposure latitude")
    p.add_argument("--quality", default="exact", choices=("exact", "preview"),
                   help="exact: spectral per pixel; preview: baked tables as in the viewfinder (docs/08)")
    p.set_defaults(func=cmd_chart)

    p = sub.add_parser("compare", help="Render several films side by side")
    p.add_argument("--films", required=True, help="comma-separated film presets")
    p.add_argument("--shutter", type=float, default=1 / 125, help="Exposure time in s (reciprocity failure)")
    p.add_argument("--output", default=None)
    p.add_argument("--set", action="append")
    p.add_argument("--illuminant", default="D55")
    p.add_argument("--ev", type=float, default=0.0)
    p.add_argument("--cols", type=int, default=3)
    p.add_argument("--um-per-px", type=float, default=None, help="Pixel size on the film (µm)")
    p.add_argument("-o", default=None)
    p.set_defaults(func=cmd_compare)

    p = sub.add_parser("dynamics", help="Compare dynamics methods and De-Halo on the backlit scene")
    p.add_argument("--film", default="warm400")
    p.add_argument("--strength", type=float, default=1.0)
    p.add_argument("-o", default=None)
    p.set_defaults(func=cmd_dynamics)

    p = sub.add_parser("render", help="Develop a DNG")
    common(p)
    p.add_argument("input")
    p.add_argument("--ev", type=float, default=0.0)
    p.add_argument("--meter", default="center", choices=("center", "spot", "average"))
    p.add_argument("--illuminant", default="auto")
    p.add_argument("--max-size", type=int, default=2400)
    p.add_argument("--quality", default="exact", choices=("exact", "preview"))
    p.set_defaults(func=cmd_render)

    p = sub.add_parser("preview-export", help="Bake the preview chain tables for the app (docs/08)")
    common(p)
    p.add_argument("--illuminant", default="D55", help="Scene light to bake for")
    p.add_argument("--width", type=int, default=1440, help="Viewfinder width in px (grain bank, halation)")
    p.add_argument("--height", type=int, default=1080)
    p.add_argument("--parity", action="store_true", help="Also output parity vectors for the engine tests")
    p.set_defaults(func=cmd_preview_export)

    p = sub.add_parser("pack-export", help="Preset packs for baking on the device (docs/12 §5)")
    p.add_argument("--films", default=None, help="comma-separated films (default: all; only together with -o)")
    p.add_argument("-o", default=None, help="Target folder (default: app assets)")
    p.set_defaults(func=cmd_pack_export)

    p = sub.add_parser("pack-bake", help="Bake preview tables from a pack (reference for the engine)")
    p.add_argument("--pack", required=True)
    p.add_argument("--film", required=True)
    p.add_argument("--output", required=True, help="Output short name, e.g. neutral, cinema, baryta-glossy")
    p.add_argument("--cct", type=float, default=5503.0)
    p.add_argument("--filters", default="", help="Front filters from creative.json, comma-separated (e.g. rot)")
    p.add_argument("--aging", default="", help="Aging from creative.json (e.g. zimmer10)")
    p.add_argument("--cross", action="store_true", help="Cross processing")
    p.add_argument("--group-from", action="append", metavar="GROUP=FILM",
                   help="Take a group from another film (halation, sharpness, grain, reciprocity)")
    p.add_argument("--set", action="append", metavar="PLUGIN.PATH=VALUE", help="Change a value while baking, e.g. halation.radiusUm=200")
    p.add_argument("--modules", default="", help="Creative blocks from creative.json, comma-separated (e.g. verlauf2-weich)")
    p.add_argument("--module-set", action="append", metavar="PLUGIN.PATH=JSON",
                   help="Block value as JSON, e.g. graduated.angleDeg=30 or toning.toner='\"sepia\"'")
    p.add_argument("--parity", action="store_true", help="Also output parity vectors of the film chain")
    p.add_argument("-o", required=True)
    p.set_defaults(func=cmd_pack_bake)

    p = sub.add_parser("pack-keygen", help="Generate the signing key for preset packs (once)")
    p.set_defaults(func=cmd_pack_keygen)

    p = sub.add_parser("pack-sign", help="Sign the preset pack (Ed25519, docs/01 §9)")
    p.add_argument("--pack", default="", help="Pack folder (default: app assets)")
    p.set_defaults(func=cmd_pack_sign)

    p = sub.add_parser("pack-schema", help="Write parameter schema and preset values into the pack")
    p.add_argument("--pack", default="", help="Pack folder (default: app assets)")
    p.set_defaults(func=cmd_pack_schema)

    p = sub.add_parser("bench", help="Measure the preview chain against the exact path")
    common(p)
    p.add_argument("--illuminant", default="D55")
    p.add_argument("--ev", default="-2,0,2", help="Exposures, comma-separated")
    p.set_defaults(func=cmd_bench)

    p = sub.add_parser("curves", help="Output the film's neutral characteristic curve (as in the data sheet)")
    common(p)
    p.set_defaults(func=cmd_curves)

    p = sub.add_parser("presets", help="Show presets and all changeable values")
    p.add_argument("--all", action="store_true", help="also show spectra and curves")
    p.set_defaults(func=cmd_presets)

    p = sub.add_parser("table", help="Regenerate the spectral table (Jakob & Hanika)")
    p.add_argument("--res", type=int, default=64)
    p.set_defaults(func=cmd_table)

    args = parser.parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    raise SystemExit(main())
