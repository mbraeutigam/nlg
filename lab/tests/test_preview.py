"""Preview chain (docs/08, §3–4): baked tables against the exact reference model."""

from __future__ import annotations

import json
import time

import numpy as np
import pytest

from nlglab import LAB_ROOT
from nlglab.pipeline import prepare, run
from nlglab.presets import PresetLibrary
from nlglab.preview import PreviewRenderer, PreviewTables, bake, exact_pipeline, trilinear
from nlglab.sources import chart
from nlglab.spectral import cmfs, illuminant

from helpers import delta_e

LIB = PresetLibrary(LAB_ROOT)
# Scan (negative), projection (slide, with reciprocity), print copy (cinema film under artificial light), neutral output (Standard)
FILMS = {"warm400": "D55", "teal100": "D55", "cinemanight400": "3200K", "standard": "3200K"}
# Minimum factor exact / preview, each from the best value of 3 runs (R60). Measured on the MacBook Air M5: warm400
# 4.76 to 4.93, the same at the start of Plan 4. The test is only meant to catch a gross slowdown of the preview.
MIN_SPEEDUP = 4.0


@pytest.fixture(scope="module", params=list(FILMS))
def baked(request):
    film = request.param
    light = FILMS[film]
    scene, _ = chart.scene(illuminant(light))
    tables = bake(LIB, film, illuminant=light, width_px=scene.shape[1], height_px=scene.shape[0])
    return film, scene, tables


def exact(tables, scene, ev=0.0, extra=None):
    pipe, ctx = exact_pipeline(LIB, tables, ev=ev, extra=dict(extra or {}, **{"film/grain.strength": 0.0}))
    prepare(pipe, ctx)
    return run(pipe, scene, ctx)


@pytest.mark.parametrize("ev", [0.0, 1.5, -2.0])
def test_matches_exact_model(baked, ev):
    """Goal from docs/07: ΔE2000 ≤ 0.5 on average; exposure only as a uniform value, without rebaking."""
    _film, scene, tables = baked
    out = PreviewRenderer(tables).render(scene, settings={"core.ev": ev, "grain.strength": 0.0})
    d = delta_e(exact(tables, scene, ev), out)
    assert d.mean() <= 0.5 and np.percentile(d, 95) <= 1.0, (d.mean(), np.percentile(d, 95))


def test_push_and_contrast_are_uniforms(baked):
    _film, scene, tables = baked
    out = PreviewRenderer(tables).render(scene, settings={"core.push": 1.0, "core.contrast": 1.2, "grain.strength": 0.0})
    ref = exact(tables, scene, extra={"film/develop.pushPull": 1, "film/develop.contrast": 1.2})
    d = delta_e(ref, out)
    assert d.mean() <= 0.5 and np.percentile(d, 95) <= 1.0, (d.mean(), np.percentile(d, 95))


def test_export_roundtrip(baked, tmp_path):
    _film, scene, tables = baked
    files = tables.save(tmp_path)
    assert (tmp_path / "manifest.json") in files
    loaded = PreviewTables.load(tmp_path)
    assert loaded.manifest["tables"]["a_lut"]["shape"] == [3, 33, 33, 33, 4]
    assert loaded.nbytes < 2_000_000  # docs/08 §3: ≈ 1.2 MB per preset combination plus grain bank
    a = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0})
    b = PreviewRenderer(loaded).render(scene, settings={"grain.strength": 0.0})
    assert np.array_equal(a, b)


@pytest.mark.parametrize("key", ["halation", "adjacency", "grain"])
def test_load_rejects_old_manifest(baked, tmp_path, key):
    """Plan 5b (review task 1): The lab rejects film data at the top level of the manifest (before Plan 5b) like the
    engine (tables.cpp): "<key>: stale manifest, rebake"."""
    _film, _scene, tables = baked
    tables.save(tmp_path)
    manifest = json.loads((tmp_path / "manifest.json").read_text(encoding="utf-8"))
    manifest[key] = {}
    (tmp_path / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
    with pytest.raises(ValueError, match=f"Manifest: {key}: stale manifest, rebake"):
        PreviewTables.load(tmp_path)


def best_time(fn, repeats: int = 3, clock=time.perf_counter) -> float:
    """Shortest of `repeats` measured run times of fn() in seconds (robust against outliers under load)."""
    best = float("inf")
    for _ in range(repeats):
        t0 = clock()
        fn()
        best = min(best, clock() - t0)
    return best


def test_best_time_ignores_one_slow_run():
    """An outlier under load (9 s instead of 0.1 s) does not determine the time."""
    ticks = iter([0.0, 0.1, 1.0, 10.0, 20.0, 20.1])
    calls = []
    t = best_time(lambda: calls.append(1), repeats=3, clock=lambda: next(ticks))
    assert len(calls) == 3
    assert t == pytest.approx(0.1)


def test_faster_than_exact(baked):
    """The CPU replica is not a shader, but must be clearly faster than the spectral path."""
    _film, scene, tables = baked
    if tables.manifest["output"]["kind"] == "neutral":
        pytest.skip("neutral output: the exact path does not compute spectrally after the exposure")
    pipe, ctx = exact_pipeline(LIB, tables, extra={"film/grain.strength": 0.0})
    prepare(pipe, ctx)
    renderer = PreviewRenderer(tables)
    renderer.render(scene, settings={"grain.strength": 0.0})
    # Under parallel load a single measurement flickers: per path the minimum of three runs
    t_exact = best_time(lambda: run(pipe, scene, ctx), repeats=3)
    t_prev = best_time(lambda: renderer.render(scene, settings={"grain.strength": 0.0}), repeats=3)
    assert t_exact / t_prev >= MIN_SPEEDUP, (t_exact, t_prev)


def flat_gray(light: str, h: int, w: int) -> np.ndarray:
    ill = illuminant(light)
    wts = ill[:, None] * cmfs()
    white = np.ones(len(ill)) @ wts
    return np.broadcast_to(0.18 * white / white[1], (h, w, 3)).copy()


@pytest.mark.parametrize("film", ["warm400", "bwneutral400"])
def test_grain_matches_exact_statistics(film):
    scene = flat_gray("D55", 192, 256)
    tables = bake(LIB, film, width_px=256, height_px=192)
    out = PreviewRenderer(tables).render(scene)
    pipe, ctx = exact_pipeline(LIB, tables)
    prepare(pipe, ctx)
    ref = run(pipe, scene, ctx)
    ratio = out.reshape(-1, 3).std(axis=0) / ref.reshape(-1, 3).std(axis=0)
    if tables.manifest["modules"]["grain"]["values"]["monochrome"]:  # black-and-white with 1/√3 of the strength like the engine (modules/grain/lab.py)
        from nlglab.gen import modules as gen_modules

        ratio = ratio / float(gen_modules.LAB["grain"].MONO_FACTOR)
    assert np.all((ratio > 0.8) & (ratio < 1.25)), ratio


def test_grain_animates_per_frame():
    scene = flat_gray("D55", 96, 128)
    r = PreviewRenderer(bake(LIB, "warm400", width_px=128, height_px=96))
    a, b = r.render(scene), r.render(scene)
    assert not np.array_equal(a, b)


def test_halation_from_previous_frame():
    """Halation from frame N−1 (docs/08 §4): The halation follows a light source with a one-frame offset."""
    h, w = 540, 720  # viewfinder-like: halation radius ≈ 4.6 px
    dark = flat_gray("3200K", h, w) * 0.05
    lit = dark.copy()
    lit[260:280, 350:370] *= 4000.0  # bright lamp
    tables = bake(LIB, "cinemanight400-halo", illuminant="3200K", width_px=w, height_px=h)
    ring = (slice(260, 280), slice(372, 380))  # directly next to the lamp
    r = PreviewRenderer(tables)
    r.render(lit, settings={"grain.strength": 0.0}, prepass_source="previous", viewfinder=True)
    # lamp off, halation still from the previous frame
    after = r.render(dark, settings={"grain.strength": 0.0}, prepass_source="previous", viewfinder=True)
    base = PreviewRenderer(tables).render(dark, settings={"grain.strength": 0.0})
    assert after[ring][..., 0].mean() > 1.05 * base[ring][..., 0].mean()
    now = PreviewRenderer(tables).render(dark, settings={"grain.strength": 0.0}, prepass_source="current")
    assert np.allclose(now, base)


def test_trilinear_matches_reference_interpolation():
    from scipy.interpolate import RegularGridInterpolator

    rng = np.random.default_rng(3)
    lut = rng.random((9, 9, 9, 4)).astype(np.float32)
    pts = rng.random((500, 3))
    ax = np.linspace(0, 1, 9)
    ref = RegularGridInterpolator((ax, ax, ax), lut)(pts)
    got = trilinear(lut, pts[:, 0], pts[:, 1], pts[:, 2])
    assert np.allclose(got, ref, atol=1e-5)


def test_parity_vectors_for_engine(baked, tmp_path):
    """preview-export --parity: input and expected output as float32 for the engine tests (docs/12 §6)."""
    import json

    from nlglab.cli import _write_parity

    film, scene, tables = baked
    light = FILMS[film]
    _write_parity(tables, tmp_path, light)
    info = json.loads((tmp_path / "parity" / "parity.json").read_text(encoding="utf-8"))
    shape = tuple(info["shape"])
    inp = np.fromfile(tmp_path / "parity" / "input.bin", dtype="<f4").reshape(shape)
    assert np.allclose(inp, scene, rtol=1e-6)
    exp = np.fromfile(tmp_path / "parity" / info["cases"]["standard"]["file"], dtype="<f4").reshape(shape)
    ref = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0, "adjacency.strength": 0.0,
                                                       "halation.strength": 0.0})
    assert np.allclose(exp, ref, atol=1e-6)
    # Grain statistically against standard (noise_stats in modules/grain/lab.py), with visible effect; in all
    # output kinds, since Plan 5a, task 8 also for the neutral one (R40)
    from nlglab.gen import modules as gen_modules

    g = info["cases"]["grain"]
    assert g["compare"] == "stats" and g["stat"] == "noise" and g["base"] == "standard" and g["lags"]
    grain = np.fromfile(tmp_path / "parity" / g["file"], dtype="<f4").reshape(shape)
    st = gen_modules.LAB["grain"].noise_stats(grain, exp, shape[0], shape[1])
    assert min(st["sd"]) > 1e-4, st


def test_grain_neutral_mean_per_patch(baked):
    """Grain with the film "Standard" (R40, R67): color chart with grain (strength 1, otherwise like the parity case standard); the
    mean offset of the grain d = output − output(base) is at most 0.2 standard deviations per patch and channel.
    Standard deviation = standard deviation of d per channel over the image, like the mean in check_parity_stats.

    Since Plan 5b, task 5 the lab computes the film chain like the engine without fp16 rounding (previously the test compared
    with an approximation of the engine). The limit is absolute (R74), because even the engine itself is at about 0.13
    standard deviations (R67): because of the nonlinear output the grain has a small real mean offset per patch,
    so a limit of 0.1 would not even be met by the engine. The lab is the same (measured 0.132 on 2026-12-01).
    The earlier rounding of the whole density shifted the mean by up to 1.3 standard deviations; 0.2 catches that reliably. The
    comparison with the engine is provided by the device test."""
    from nlglab.cli import parity_cases

    film, scene, tables = baked
    if tables.manifest["output"]["kind"] != "neutral":
        pytest.skip("neutral output only (film \"Standard\")")
    base = parity_cases(tables.manifest)["standard"]["uniforms"]
    _, boxes = chart.scene(illuminant(FILMS[film]))

    def grain_delta():
        r = PreviewRenderer(tables)
        with_grain = r.render(scene, settings=dict(base, **{"grain.strength": 1.0}))
        return with_grain - PreviewRenderer(tables).render(scene, settings=dict(base))

    def patch_means(d):
        return np.array([d[y0 : y0 + s, x0 : x0 + s].reshape(-1, 3).mean(axis=0) for y0, x0, s in boxes])

    lab = grain_delta()
    sd = lab.reshape(-1, 3).std(axis=0)
    assert sd.min() > 1e-4  # visible effect
    off = np.abs(patch_means(lab)) / sd
    assert off.max() <= 0.2, (off.max(), np.unravel_index(off.argmax(), off.shape))


def test_slide_warmth_filters_viewing_light(baked):
    """Slide: warmth as a color filter in the light of the light table or projector, 10^(0.01·CC) per channel, without rebaking."""
    film, scene, tables = baked
    if tables.manifest["output"]["kind"] != "projection":
        pytest.skip("slide only")
    r = PreviewRenderer(tables)
    base = r.render(scene, settings={"grain.strength": 0.0})
    warm = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0, "core.filtration_cc_0": 0.0,
                                                        "core.filtration_cc_1": 0.0, "core.filtration_cc_2": -35.0})
    f = tables.manifest["output"]["flare"]
    lin_b, lin_w = base * (1 + f) - f, warm * (1 + f) - f
    ok = lin_b > 1e-3  # almost black: quotient too imprecise
    ratio = lin_w[ok.all(axis=-1)] / lin_b[ok.all(axis=-1)]
    assert len(ratio) > 100
    assert np.allclose(ratio[:, :2], 1.0, rtol=1e-3)
    assert np.allclose(ratio[:, 2], 10 ** -0.35, rtol=1e-3)


# --- Renderer without effect code (Plan 5a, task 3) -----------------------------------------------------------------

PREVIEW_PY = LAB_ROOT / "nlglab" / "preview.py"
# Plugin files of the core plugins (film model, Spec §5.1; inventory at the start of Plan 5a): preview.py may import
# only from these. Today the renderer loads the core plugins only through the pipeline, not directly.
CORE_PLUGIN_FILES = ("film_exposure", "reciprocity", "develop", "dyes", "scan", "print_film", "paper", "projection",
                     "neutral_view")
# Constants with the short names of the chain (film order, plugins before the exposure, output kinds): their texts
# may equal module IDs
CHAIN_CONSTANTS = ("FILM_ORDER", "SCENE_PLUGINS", "OUTPUT_KINDS")


def _exempt_constants(tree) -> set[int]:
    """ids of the text nodes in the assignments to CHAIN_CONSTANTS (module level)."""
    import ast

    out = set()
    for node in tree.body:
        if isinstance(node, ast.Assign) and any(isinstance(t, ast.Name) and t.id in CHAIN_CONSTANTS
                                                for t in node.targets):
            out |= {id(c) for c in ast.walk(node.value) if isinstance(c, ast.Constant)}
    return out


def test_preview_has_no_module_code():
    """preview.py knows no module: no module ID, no plugin short name of a module, no texture and no table
    of a module as text, no "<module>.<…>", no imports from module folders or effect plugins (rules over all
    modules from modules/, no fixed list)."""
    import ast

    from nlglab.gen import modules as gen_modules
    from nlglab.modules_schema import CORE_TABLES, HOOKS, SHARED_BAKE_OUTPUTS, load_modules

    mods = [m for m in load_modules(gen_modules.MODULES_DIR) if m.id != "core"]
    ids = {m.id for m in mods}
    core_tables = set(CORE_TABLES) | {t for t, owner in SHARED_BAKE_OUTPUTS.items() if owner == "core"}
    forbidden = set(ids)
    forbidden |= {m.plugin for m in mods if m.plugin}  # short names of the lab plugins of the modules (multi-exposure …)
    forbidden |= {f"{m.id}_{t.name}" for m in mods for t in m.textures}  # texture names as in the engine
    forbidden |= {w for m in mods if m.bake for w in m.bake.writes} - core_tables
    tree = ast.parse(PREVIEW_PY.read_text(encoding="utf-8"))
    exempt = _exempt_constants(tree)
    bad = []
    for node in ast.walk(tree):
        if isinstance(node, ast.Constant) and isinstance(node.value, str) and id(node) not in exempt:
            s = node.value
            if s in forbidden:
                bad.append(f"Line {node.lineno}: {s!r}")
            elif s not in HOOKS and any(s.startswith(f"{i}.") for i in ids):
                bad.append(f"Line {node.lineno}: {s!r} (prefix of a module)")
    assert not bad, "Module code in preview.py:\n" + "\n".join(bad)

    allowed = {f"nlglab.plugins.{f}" for f in CORE_PLUGIN_FILES}  # since task 7 without a transition list (R47)
    imports = []
    for node in ast.walk(tree):
        if isinstance(node, ast.ImportFrom):
            base = ("nlglab." + (node.module or "")).rstrip(".") if node.level == 1 else node.module or ""
            imports += [base] if base != "nlglab.plugins" else [f"nlglab.plugins.{a.name}" for a in node.names]
        elif isinstance(node, ast.Import):
            imports += [a.name for a in node.names]
    bad = [i for i in imports if i.split(".")[0] == "nlg_modules"
           or (i.startswith("nlglab.plugins.") and i not in allowed)]
    assert not bad, f"preview.py imports module folders or effect plugins: {bad}"


@pytest.mark.parametrize("strength", [1.0, 0.5])
@pytest.mark.parametrize("kind", ["scan", "paper"])
def test_render_visits_hooks_in_stage_order(kind, strength, monkeypatch):
    """Every hook is called at its place, in the order of HOOKS; for scan only print.paper is missing.
    Scan: warm400, paper: bwneutral400 on baryta; tables like the fixture baked. With strength 0.5 the neutral
    reference calls hooks a second time; the order of the first calls stays."""
    from nlglab.gen import modules as gen_modules

    film, output = ("warm400", None) if kind == "scan" else ("bwneutral400", "baryta-glossy")
    scene, _ = chart.scene(illuminant("D55"))
    tables = bake(LIB, film, output, illuminant="D55", width_px=scene.shape[1], height_px=scene.shape[0])
    assert tables.manifest["output"]["kind"] == kind
    seen = []
    any_id = next(iter(gen_modules.PARAMS))

    def spy(hook):
        def fn(value, ctx, u):  # identity, remembers the first call
            if hook not in seen:
                seen.append(hook)
            return value
        return fn

    hooks = {h: [(mods[0][0] if mods else any_id, spy(h))] for h, mods in gen_modules.HOOKS.items()}
    monkeypatch.setattr(gen_modules, "HOOKS", hooks)
    PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0, "core.strength": strength})
    assert seen == [h for h in hooks if not (kind == "scan" and h == "print.paper")]


def test_render_builds_pixel_grid_once(monkeypatch):
    """The pixel grid is created once per render, also with lateral chromatic aberration and multiple exposure (scope cut 8)."""
    from nlglab import modkit

    scene, _ = chart.scene(illuminant("D55"))
    tables = bake(LIB, "warm400", extras={"capture": ["doppel"]}, illuminant="D55", width_px=scene.shape[1],
                  height_px=scene.shape[0])
    assert tables.manifest["modules"]["multi_exposure"]["selected"]
    calls = []
    real = modkit.pixel_grid
    monkeypatch.setattr(modkit, "pixel_grid", lambda h, w: calls.append((h, w)) or real(h, w))
    out = PreviewRenderer(tables).render(scene, exposures=[scene[::-1]],
                                         settings={"grain.strength": 0.0, "lateral_ca.strength": 20.0,
                                                   "lateral_ca.type": 1.0})
    assert calls == [scene.shape[:2]]
    assert np.isfinite(out).all()


# Controls by name only (Plan 5a, task 4): settings= takes <module>.<control> and core.<control>, frame the frame entries


@pytest.fixture(scope="module")
def small_tables():
    scene, _ = chart.scene(illuminant("D55"))
    return scene, bake(LIB, "teal100", illuminant="D55", width_px=scene.shape[1], height_px=scene.shape[0])


def test_old_name_is_rejected_with_hint(small_tables):
    _scene, tables = small_tables
    r = PreviewRenderer(tables)
    with pytest.raises(ValueError, match="Old name grain: now called grain.strength"):
        r.uniforms({"grain": 0.0})
    with pytest.raises(ValueError, match="Old name vignette_ev: now called vignette.ev"):
        r.uniforms({"vignette_ev": -1.0})
    with pytest.raises(ValueError, match=r"Old name filtration: now called core\.filtration_cc_0"):
        r.uniforms({"filtration": [0.0, 0.0, -35.0]})
    with pytest.raises(ValueError, match="Old name ev: now called core.ev"):
        r.uniforms({"ev": 1.0})
    # also as a keyword (formerly the way for old names): no value is taken over
    with pytest.raises(ValueError, match="Old name grain"):
        r.uniforms(**{"grain": 0.0})


def test_unknown_setting_rejected(small_tables):
    scene, tables = small_tables
    r = PreviewRenderer(tables)
    with pytest.raises(ValueError, match="grain.amount"):
        r.uniforms({"grain.amount": 1.0})
    with pytest.raises(ValueError, match="no_such_thing"):
        r.render(scene, no_such_thing=1.0)


def test_frame_input_not_a_setting(small_tables):
    from nlglab.preview import LAB_FRAME_INPUTS

    _scene, tables = small_tables
    r = PreviewRenderer(tables)
    for key in LAB_FRAME_INPUTS:
        with pytest.raises(ValueError, match=key):
            r.uniforms({key: 1.0})
    with pytest.raises(ValueError, match="vignette.ev"):
        r.uniforms(**{"vignette.ev": -1.0})
    u = r.uniforms(frame_w=0.8, shutter_s=0.5)
    assert u["frame_w"] == 0.8 and u["shutter_s"] == 0.5


def test_core_vectors_by_index(small_tables):
    """The vectors of the core (filtration) are composed of core.filtration_cc_0 … _2: slide, light filter
    10^(0.01·CC) only in the channel of the index."""
    scene, tables = small_tables
    assert tables.manifest["output"]["kind"] == "projection"
    base = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0})
    cc = float(tables.manifest["output"].get("filtrationCC", [0.0, 0.0, 0.0])[0])
    red = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0, "core.filtration_cc_0": cc + 20.0})
    f = tables.manifest["output"]["flare"]
    lin_b, lin_r = base * (1 + f) - f, red * (1 + f) - f
    ok = (lin_b > 1e-3).all(axis=-1)
    ratio = lin_r[ok] / lin_b[ok]
    assert len(ratio) > 100
    assert np.allclose(ratio[:, 0], 10 ** 0.2, rtol=1e-3)
    assert np.allclose(ratio[:, 1:], 1.0, rtol=1e-3)


def test_core_defaults_from_manifest(small_tables):
    """Defaults of the core from the manifest (push, contrast, filtration, printing lights, brightness), not from
    modules/core/module.yaml; all controls from CORE_SETTINGS and DEFAULTS are in the uniforms."""
    from nlglab.gen import modules as gen_modules

    _scene, tables = small_tables
    m = tables.manifest
    m2 = dict(m, develop=dict(m["develop"], push=0.5, contrast=1.1),
              output=dict(m["output"], filtrationCC=[1.0, 2.0, 3.0], printerPoints=[4.0, 5.0, 6.0], brightnessEv=0.25))
    u = PreviewRenderer(PreviewTables(manifest=m2, arrays=tables.arrays)).uniforms()
    assert u["core.push"] == 0.5 and u["core.contrast"] == 1.1 and u["core.brightness_ev"] == 0.25
    assert [u[f"core.filtration_cc_{i}"] for i in range(3)] == [1.0, 2.0, 3.0]
    assert [u[f"core.printer_points_{i}"] for i in range(3)] == [4.0, 5.0, 6.0]
    assert u["core.ev"] == 0.0 and u["core.shadows"] == 0.0 and u["core.strength"] == 1.0
    assert set(gen_modules.CORE_SETTINGS) | set(gen_modules.DEFAULTS) <= set(u)
    assert not {"ev", "push", "contrast", "filtration", "printer_points", "brightness_ev"} & set(u)


def test_shadows_lift_the_black_point(small_tables):
    """core.shadows (docs/49 TST-16, like film_pass.cpp): on the light table the stray light 0.004 per step lifts the
    black point, (x + f) / (1 + f): the darkest patch gets brighter, the brightest hardly moves. Parity case "shadows" compares with the engine."""
    scene, tables = small_tables
    r = PreviewRenderer(tables)
    base = r.render(scene, settings={"core.shadows": 0.0}).reshape(-1, 3)
    lift = r.render(scene, settings={"core.shadows": 2.0}).reshape(-1, 3)
    dark = int(np.argmin(base.sum(axis=1)))
    bright = int(np.argmax(base.sum(axis=1)))
    assert (lift[dark] > base[dark] + 1e-4).all()
    assert np.allclose(lift[bright], base[bright], rtol=0.02)
    with pytest.raises(ValueError):
        r.uniforms({"shadows": 1.0})  # only under its qualified name core.shadows


def test_extra_exposure_hooks_see_own_shutter(monkeypatch):
    """Additional exposures of the multiple exposure: exposure.model sees in settings the time of the additional exposure
    (copy of settings), not that of the main image; after render, settings holds no back reference (expose) anymore."""
    from nlglab.gen import modules as gen_modules

    scene, _ = chart.scene(illuminant("D55"))
    tables = bake(LIB, "warm400", extras={"capture": ["doppel"]}, illuminant="D55", width_px=scene.shape[1],
                  height_px=scene.shape[0])
    tables.manifest["modules"]["multi_exposure"]["values"]["shutter_s"] = 0.5
    seen, kept = [], []
    real = gen_modules.apply_hook

    def spy(name, value, ctx, settings):
        if name == "exposure.model":
            seen.append(settings["shutter_s"])
        if name == "aging.color":
            kept.append(settings)
        return real(name, value, ctx, settings)

    monkeypatch.setattr(gen_modules, "apply_hook", spy)
    r = PreviewRenderer(tables)
    main = r.uniforms()["shutter_s"]
    r.render(scene, exposures=[scene[::-1]], settings={"grain.strength": 0.0})
    assert seen == [main, 0.5]
    assert "expose" not in kept[0] and "dens_src" not in kept[0]

    # Effect check: the film has reciprocity, so the own time changes the exposure
    assert tables.manifest["reciprocity"]["amount"] > 0
    funcs = []
    real_sum = gen_modules.HOOKS["exposure.sum"]

    def grab(value, ctx, u):
        funcs.append(u["expose"])
        return value

    monkeypatch.setattr(gen_modules, "apply_hook", real)
    monkeypatch.setitem(gen_modules.HOOKS, "exposure.sum", [(real_sum[0][0], grab)])
    PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0})
    expose = funcs[0]
    own, main_t = expose(scene, 0.5), expose(scene)
    assert np.abs(own - main_t).max() > 1e-3


# Strength of the preset (Plan 5a, task 5): neutral reference and blend like neutral_color and film_with_strength in
# film_common.glsl


def test_strength_one_is_identity_bitwise(small_tables):
    """Full strength (also within the tolerance of the engine, |s − 1| < 0.001) returns the film bit-identically."""
    scene, tables = small_tables
    base = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0})
    for s in (1.0, 1.0009, 0.9991):
        out = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0, "core.strength": s})
        assert np.array_equal(out, base), s
    out = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0, "core.strength": 0.998})
    assert not np.array_equal(out, base)


def test_strength_neutral_threshold_like_engine():
    """Threshold as in the shader: abs(s − 1) < 0.001 in float32, after clamp(s, 0, 2)."""
    from nlglab.preview import strength_is_neutral

    assert strength_is_neutral(1.0) and strength_is_neutral(1.0009) and strength_is_neutral(0.9991)
    assert not strength_is_neutral(1.0011) and not strength_is_neutral(0.9989)
    assert not strength_is_neutral(0.0) and not strength_is_neutral(2.5)
    f32 = lambda x: float(np.float32(x))  # noqa: E731
    for s in (0.999, 1.001, f32(0.999), f32(1.001)):
        assert strength_is_neutral(s) == bool(abs(np.float32(s) - np.float32(1.0)) < np.float32(0.001)), s


def test_strength_zero_mid_grey_matches_film_grey(baked):
    """Mid gray (D65, Y 0.18) has, at strength 0, the brightness of the film at mid gray (neutral_color: f(1) = g)."""
    film, scene, tables = baked
    grey = np.broadcast_to(np.array([0.9505, 1.0, 1.089]) * 0.18, (16, 16, 3)).copy()
    y = np.array([0.2126, 0.7152, 0.0722])
    off = {"grain.strength": 0.0, "halation.strength": 0.0, "adjacency.strength": 0.0}  # like the parity cases
    full = PreviewRenderer(tables).render(grey, settings=off)
    zero = PreviewRenderer(tables).render(grey, settings=dict(off, **{"core.strength": 0.0}))
    g_film = float(np.clip((full @ y).mean(), 0.005, 0.9))
    assert abs(float((zero @ y).mean()) - g_film) < 1e-3, film
    assert np.ptp(zero, axis=-1).max() < 2e-3  # reference neutral


def test_strength_monotonic(small_tables):
    """The distance to the film (sRGB-encoded) grows with 1 − s, like strength_full_zero_monotonic in the engine; above 1
    the distance to the reference keeps growing."""
    scene, tables = small_tables
    enc = lambda x: np.where(x < 0.0031308, 12.92 * x, 1.055 * np.clip(x, 0, 1) ** (1 / 2.4) - 0.055)  # noqa: E731
    out = {s: enc(np.clip(PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0,
                                                                         "core.strength": s}), 0, 1))
           for s in (0.0, 0.25, 0.5, 0.75, 1.0, 1.5)}
    to_film = [np.abs(out[s] - out[1.0]).mean() for s in (1.0, 0.75, 0.5, 0.25, 0.0)]
    assert to_film[0] == 0.0
    assert all(b > a for a, b in zip(to_film, to_film[1:])), to_film
    assert abs(to_film[2] / to_film[4] - 0.5) < 0.05
    assert np.abs(out[1.5] - out[0.0]).mean() > np.abs(out[1.0] - out[0.0]).mean()


def test_strength_uses_exposure_light_hook(small_tables, monkeypatch):
    """The neutral reference calls exposure.light on the light after the scene.* hooks (L.xyz), like neutral_color."""
    from nlglab.gen import modules as gen_modules

    scene, tables = small_tables
    seen = []
    real = gen_modules.HOOKS["exposure.light"]

    def spy(value, ctx, u):
        seen.append(np.array(value, copy=True))
        return value * 0.5  # half light: visible in the reference

    monkeypatch.setitem(gen_modules.HOOKS, "exposure.light", [(real[0][0], spy)])
    r = PreviewRenderer(tables)
    r.render(scene, settings={"grain.strength": 0.0})
    assert len(seen) == 1
    seen.clear()
    half_light = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0, "core.strength": 0.0})
    assert len(seen) == 2
    assert np.array_equal(seen[0], seen[1])
    monkeypatch.setitem(gen_modules.HOOKS, "exposure.light", real)
    full_light = PreviewRenderer(tables).render(scene, settings={"grain.strength": 0.0, "core.strength": 0.0})
    assert np.abs(half_light - full_light).max() > 1e-3


# Without fp16 rounding (Plan 5b, task 5, scope cut 8): The engine computes the film chain in float32 (film.frag), so the
# lab passes log_h and the density on unrounded. Output kinds: neutral (Standard), scan (warm400), cinema
# (print copy, cinemanight400) and baryta (black-and-white paper)
UNROUNDED_CASES = {"neutral": ("standard", None, "3200K"), "scan": ("warm400", None, "D55"),
                   "cinema": ("cinemanight400", None, "3200K"), "baryt": ("bwneutral400", "baryta-glossy", "D55")}


@pytest.fixture(scope="module", params=list(UNROUNDED_CASES))
def small_output_tables(request):
    film, output, light = UNROUNDED_CASES[request.param]
    scene, _ = chart.scene(illuminant(light), patch=12, gap=4)
    tables = bake(LIB, film, output, illuminant=light, width_px=scene.shape[1], height_px=scene.shape[0])
    return request.param, scene, tables


def _same_bits(a, b) -> bool:
    a, b = np.asarray(a), np.asarray(b)
    return a.dtype == b.dtype and a.shape == b.shape and a.tobytes() == b.tobytes()


def test_film_out_gets_unrounded_density(small_output_tables, monkeypatch):
    """The result of the call site negative.second (apply_lab_hook) reaches _film_out bit-identically, with grain."""
    from nlglab.gen import modules as gen_modules

    _kind, scene, tables = small_output_tables
    seen = {}
    real_hook, real_out = gen_modules.apply_lab_hook, PreviewRenderer._film_out

    def lab_hook(name, value, ctx, settings):
        out = real_hook(name, value, ctx, settings)
        if name == "negative.second":
            seen["second"] = out
        return out

    def film_out(self, dens, *args, **kwargs):
        seen.setdefault("film_out", dens)  # first call: main image
        return real_out(self, dens, *args, **kwargs)

    monkeypatch.setattr(gen_modules, "apply_lab_hook", lab_hook)
    monkeypatch.setattr(PreviewRenderer, "_film_out", film_out)
    PreviewRenderer(tables).render(scene, settings={"grain.strength": 1.0})
    assert _same_bits(seen["film_out"], seen["second"])


def test_log_h_unrounded(small_output_tables, monkeypatch):
    """The result of apply_hook("exposure.sum", …) reaches _film_and_output bit-identically."""
    from nlglab.gen import modules as gen_modules

    _kind, scene, tables = small_output_tables
    seen = {}
    real_hook, real_film = gen_modules.apply_hook, PreviewRenderer._film_and_output

    def hook(name, value, ctx, settings):
        out = real_hook(name, value, ctx, settings)
        if name == "exposure.sum":
            seen["sum"] = out
        return out

    def film_and_output(self, log_h, *args, **kwargs):
        seen["film"] = log_h
        return real_film(self, log_h, *args, **kwargs)

    monkeypatch.setattr(gen_modules, "apply_hook", hook)
    monkeypatch.setattr(PreviewRenderer, "_film_and_output", film_and_output)
    PreviewRenderer(tables).render(scene, settings={"grain.strength": 1.0})
    assert _same_bits(seen["film"], seen["sum"])
