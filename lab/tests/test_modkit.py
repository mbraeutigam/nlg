"""Tests of the public lab interface for modules (nlglab.modkit, Plan 5a task 2)."""

import numpy as np
import pytest
from scipy import ndimage

from nlglab import modkit


def _img(h=40, w=56, seed=1):
    return np.random.default_rng(seed).random((h, w))


def test_blur_matches_gaussian_nearest():
    img = _img()
    for sigma in (0.5, 3.0, 20.0):  # also above 12 px at full resolution
        np.testing.assert_array_equal(modkit.blur(img, sigma), ndimage.gaussian_filter(img, sigma, mode="nearest"))
    assert modkit.blur(img, 0.1) is img  # unchanged below σ 0.15


def test_blur_downscaled_differs_only_above_12():
    img = _img(96, 120)
    for sigma in (0.1, 2.0, 12.0):
        np.testing.assert_array_equal(modkit.blur_downscaled(img, sigma), modkit.blur(img, sigma))
    big = modkit.blur_downscaled(img, 18.0)
    assert big.shape == img.shape
    assert not np.array_equal(big, modkit.blur(img, 18.0))
    np.testing.assert_allclose(big.mean(), img.mean(), atol=0.02)


def test_downsample_is_box_mean():
    img = np.arange(5 * 7, dtype=float).reshape(5, 7)
    small = modkit.downsample(img, 2)
    assert small.shape == (3, 4)
    assert small[0, 0] == img[0:2, 0:2].mean()
    # incomplete block at the edge: padded with the edge value
    assert small[2, 3] == np.mean([img[4, 6]] * 4)
    assert modkit.downsample(img, 1) is img


def test_upsample_shape():
    small = _img(10, 13)
    up = modkit.upsample(small, 4, 40, 50)
    assert up.shape == (40, 50)
    assert small.min() <= up.min() and up.max() <= small.max()
    np.testing.assert_array_equal(modkit.upsample(small, 1, 8, 9), small[:8, :9])


def test_pixel_grid_centres():
    p, px = modkit.pixel_grid(3, 4)
    assert p.shape == px.shape == (3, 4, 2) and p.dtype == px.dtype == np.float64
    np.testing.assert_array_equal(px[0, 0], [0.5, 0.5])
    np.testing.assert_array_equal(px[2, 3], [3.5, 2.5])  # (x, y)
    np.testing.assert_array_equal(p, px / np.array([4.0, 3.0]))


def test_require_names_missing_key():
    modkit.require({"width": 1, "height": 2}, "width", "height", module="vignette")
    with pytest.raises(KeyError) as e:
        modkit.require({"width": 1}, "width", "height", module="vignette")
    msg = str(e.value)
    assert "Module vignette" in msg and "value height is missing" in msg and "FRAME_KEYS" in msg


def test_hash12_float32():
    c = np.array([[1.0, 2.0], [10.5, -3.0]])
    v = modkit.hash12(c)
    assert v.dtype == np.float32 and v.shape == (2,)
    assert np.all((v >= 0) & (v < 1))
    from nlglab import masks

    assert modkit.hash12 is masks.hash12 and modkit.vnoise is masks.vnoise and modkit.smoothstep is masks.smoothstep


def test_all_has_docstrings():
    """Every own function of the interface has a docstring (re-exports from nlglab.masks excluded)."""
    own = [n for n in modkit.__all__
           if callable(getattr(modkit, n)) and getattr(modkit, n).__module__ == modkit.__name__]
    assert len(own) > 10
    for name in own:
        assert getattr(modkit, name).__doc__, name


def test_xyz_to_rgb_constant_bit_identical():
    """XYZ_TO_RGB is a constant in modkit (formerly plugins.optics_special), bit-identical; the modules use it."""
    from nlglab.gen import modules as reg
    from nlglab.output import SRGB_TO_XYZ

    assert np.array_equal(modkit.XYZ_TO_RGB, np.linalg.inv(np.asarray(SRGB_TO_XYZ)))
    assert reg.LAB["starburst"].XYZ_TO_RGB is modkit.XYZ_TO_RGB
    xyz = np.random.default_rng(2).random((5, 3))
    assert np.array_equal(modkit.to_rgb(xyz), xyz @ modkit.XYZ_TO_RGB.T)


def test_modkit_loads_neither_plugins_nor_preview():
    """modkit loads neither nlglab.plugins nor nlglab.preview, on import or on call (import cycle)."""
    import subprocess
    import sys
    from pathlib import Path

    code = ("import sys, numpy as np; from nlglab import modkit; x = np.ones((4, 4, 3)); "
            "modkit.from_rgb(modkit.to_rgb(x)); modkit.scene_blur(x, 20.0); modkit.pixel_grid(2, 3); "
            "print(sorted(m for m in sys.modules if m.startswith(('nlglab.plugins', 'nlglab.preview', "
            "'nlglab.gen', 'nlg_modules'))))")
    lab = Path(__file__).resolve().parents[1]
    out = subprocess.run([sys.executable, "-c", code], cwd=lab, capture_output=True, text=True, check=True,
                         env={**__import__("os").environ, "PYTHONPATH": str(lab)})
    assert out.stdout.strip() == "[]", out.stdout


def test_frame_prepass_once_per_frame():
    """frame_prepass: computed once per frame number and stored in state; always recomputed without state or frame (R64)."""
    calls = []
    make = lambda: calls.append(1) or object()  # noqa: E731
    state = {}
    a = modkit.frame_prepass({"state": state, "frame": 3}, "mod", make)
    assert list(state) == [modkit.PREPASS_KEY]
    assert modkit.frame_prepass({"state": state, "frame": 3}, "mod", make) is a and len(calls) == 1
    assert modkit.frame_prepass({"state": state, "frame": 4}, "mod", make) is not a and len(calls) == 2
    modkit.frame_prepass({}, "mod", make)
    modkit.frame_prepass({"state": state}, "mod", make)
    assert len(calls) == 4


def test_mackie_with_given_source_bit_identical():
    """mackie(…, around=mackie_source(d1t, σ)) is bit-identical to mackie(…) without around (nlglab.effects.sabattier)."""
    from nlglab.effects.sabattier import mackie, mackie_source

    rng = np.random.default_rng(5)
    d1t, d2 = rng.random((20, 30)).astype(np.float32), rng.random((20, 30)).astype(np.float32)
    ref = mackie(d2, d1t, 3.0, 2.5)
    assert np.array_equal(mackie(d2, d1t, 3.0, 2.5, around=mackie_source(d1t, 2.5)), ref)


def test_tinted_density_one_source():
    """tinted_density has one source (Plan 5a, task 8; since Plan 5b, task 5 in modules/graduated/lab.py): The
    pack path passes grid and V(λ), without them it computes on WL and cmfs()[:, 1], bit-identical; pack_creative and
    modkit have no version of their own."""
    from nlglab import pack_creative
    from nlglab.gen import modules as reg
    from nlglab.spectral import WL, cmfs

    tinted_density = reg.LAB["graduated"].tinted_density
    assert not hasattr(pack_creative, "tinted_density") and not hasattr(modkit, "tinted_density")
    for stops, color in ((0.0, "tabak"), (1.0, "neutral"), (2.0, "tabak"), (1.5, "blau")):
        t = tinted_density(stops, color)
        assert np.array_equal(t, tinted_density(stops, color, WL, cmfs()[:, 1]))
        v = cmfs()[:, 1]
        assert np.isclose((t * v).sum() / v.sum(), 2.0**-stops, rtol=1e-9)


# --- Scope cut of modkit (Plan 5b, task 5, scope cut 7) ----------------------------------------------------------
# modkit contains only effect-neutral infrastructure. Moved out: the domain logic of stars and pinhole camera (into the
# modules starburst and pinhole), Sabattier and silver retention (family packages nlglab.effects.*), the transmission of
# the graduated filter (module graduated) and the grain-free density (dropped with the fp16 rounding, scope cut 8).
MOVED_OUT = ("starburst_directions", "starburst_kernels", "spike_kernel", "pinhole_kernels", "pinhole_vignetting",
             "K_RATE", "sabattier_partial", "sabattier_remaining", "mackie", "mackie_source", "silver_spectrum",
             "install_silver", "tinted_density", "keep_noise_free", "NOISE_FREE_KEY")
# dict parameters that belong to the contract with the renderer (not values of a module): u of frame_prepass and require.
# No function in modkit has a ctx parameter today; if one were added, it belongs here by name.
ALLOWED_DICT_PARAMS = {("frame_prepass", "u"), ("require", "u")}
# Names that point to values of a module
VALUE_PARAM_NAMES = ("v", "values", "p")


def _repo():
    from pathlib import Path

    return Path(__file__).resolve().parents[2]


def _module_value_keys() -> set[str]:
    """All keys from the params of the modules: name in module.yaml and every part of the pack path (camelCase)."""
    from nlglab.modules_schema import load_modules

    keys = set()
    for m in load_modules(_repo() / "modules"):
        for name, p in m.params.items():
            keys.add(name)
            if p.pack is not None:
                keys.update(p.pack.path.split("."))
    return keys


def _callables_of(obj):
    """(name, function) for a function or the own methods of a class."""
    import inspect

    if inspect.isclass(obj):
        return [(f"{obj.__name__}.{n}", f) for n, f in vars(obj).items() if inspect.isfunction(f)]
    return [(obj.__name__, obj)] if inspect.isfunction(obj) else []


def test_modkit_takes_no_module_values():
    """No function in modkit.__all__ takes a values dict of a module: no parameter v, values or p,
    no parameter of type dict (except ALLOWED_DICT_PARAMS) and none that is read in the body with a key from the params
    of a module (p["…"] or p.get("…"))."""
    import ast
    import inspect
    import textwrap

    keys = _module_value_keys()
    bad = []
    for public in modkit.__all__:
        for qual, fn in _callables_of(getattr(modkit, public)):
            base = qual.split(".")[-1]
            sig = inspect.signature(fn).parameters
            params = [n for n in sig if n != "self"]
            for name in params:
                ann = str(sig[name].annotation)
                if name in VALUE_PARAM_NAMES:
                    bad.append(f"{qual}({name}): name of a values dict")
                elif "dict" in ann and (base, name) not in ALLOWED_DICT_PARAMS:
                    bad.append(f"{qual}({name}: {ann}): dict parameter")
            tree = ast.parse(textwrap.dedent(inspect.getsource(fn)))
            for node in ast.walk(tree):
                target, key = None, None
                if isinstance(node, ast.Subscript) and isinstance(node.slice, ast.Constant):
                    target, key = node.value, node.slice.value
                elif (isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute) and node.func.attr == "get"
                      and node.args and isinstance(node.args[0], ast.Constant)):
                    target, key = node.func.value, node.args[0].value
                if isinstance(target, ast.Name) and target.id in params and key in keys:
                    bad.append(f"{qual}: reads {target.id}[{key!r}] (value of a module)")
    assert not bad, bad


def _effect_modules():
    import importlib
    import pkgutil

    import nlglab.effects as effects

    return [importlib.import_module(f"nlglab.effects.{info.name}") for info in pkgutil.iter_modules(effects.__path__)]


def _effect_names_used(path, family: str, source: str | None = None) -> set[str]:
    """Names of the family package nlglab.effects.<family> that a file uses: imports
    `from nlglab.effects.<family> import name`, accesses `<family>.name` (after `from nlglab.effects import
    <family>`, also with an alias, or `import nlglab.effects.<family> as <alias>`) and accesses
    `nlglab.effects.<family>.name` (after `import nlglab.effects.<family>` without an alias)."""
    import ast

    used, aliases = set(), set()
    full = False  # import nlglab.effects.<family> without an alias
    tree = ast.parse(source if source is not None else path.read_text(encoding="utf-8"))
    for node in ast.walk(tree):
        if isinstance(node, ast.ImportFrom) and node.module == f"nlglab.effects.{family}":
            used.update(a.name for a in node.names)
        elif isinstance(node, ast.ImportFrom) and node.module == "nlglab.effects":
            aliases.update(a.asname or a.name for a in node.names if a.name == family)
        elif isinstance(node, ast.Import):
            for a in node.names:
                if a.name == f"nlglab.effects.{family}":
                    if a.asname:
                        aliases.add(a.asname)
                    else:
                        full = True
    for node in ast.walk(tree):
        if not isinstance(node, ast.Attribute):
            continue
        if isinstance(node.value, ast.Name) and node.value.id in aliases:
            used.add(node.attr)
        elif full and ast.unparse(node.value) == f"nlglab.effects.{family}":
            used.add(node.attr)
    return used


def test_effect_names_used_forms():
    """_effect_names_used recognizes all import forms, also `import nlglab.effects.<x>` without an alias."""
    src = ("from nlglab.effects.sabattier import mackie\n"
           "import nlglab.effects.sabattier\n"
           "import nlglab.effects.sabattier as sab\n"
           "from nlglab.effects import sabattier as fam\n"
           "a = nlglab.effects.sabattier.K_RATE\n"
           "b = sab.sabattier_partial\n"
           "c = fam.sabattier_remaining\n"
           "d = nlglab.effects.silver.silver_spectrum\n")
    assert _effect_names_used(None, "sabattier", source=src) == {
        "mackie", "K_RATE", "sabattier_partial", "sabattier_remaining"}
    # without the import without an alias, the full path does not count
    assert _effect_names_used(None, "silver", source="x = nlglab.effects.silver.silver_spectrum\n") == set()
    assert _effect_names_used(None, "silver", source="import nlglab.effects.silver\n"
                                                      "x = nlglab.effects.silver.silver_spectrum\n") == {
        "silver_spectrum"}


def test_modkit_is_effect_neutral():
    """modkit.__all__ contains no name that was moved out. Every name in __all__ of a family package
    nlglab.effects.* is used by at least two files under modules/*/lab.py and lab/nlglab/*.py (other than the file
    itself); otherwise it belongs in the one module. Only imports from nlglab.effects.<family> and accesses
    <family>.name are counted. The set of family packages is fixed below: a new family is added there."""
    from pathlib import Path

    assert not set(MOVED_OUT) & set(modkit.__all__)
    repo = _repo()
    files = sorted(repo.glob("modules/*/lab.py")) + sorted((repo / "lab" / "nlglab").glob("*.py"))
    mods = _effect_modules()
    assert {m.__name__ for m in mods} == {"nlglab.effects.sabattier", "nlglab.effects.silver",
                                            "nlglab.effects.plate"}
    for mod in mods:
        assert mod.__all__, mod.__name__
        own = Path(mod.__file__).resolve()
        family = mod.__name__.rsplit(".", 1)[1]
        used = {f: _effect_names_used(f, family) for f in files}
        for name in mod.__all__:
            users = [f.relative_to(repo).as_posix() for f in files if f.resolve() != own and name in used[f]]
            assert len(users) >= 2, (mod.__name__, name, users)


def test_scene_ops_from_registry():
    """SCENE_OPS (lab/nlglab/gen/modules.py) contains exactly the modules with the assignment SCENE_OP = … in lab.py (R73,
    today starburst and pinhole); scene_optics calls them through it and imports neither. scene_optics has its
    own function scene_op (dispatcher of the light sources) without SCENE_OP and is not in it."""
    import ast

    from nlglab.gen import modules as reg
    from nlglab.modules_schema import load_modules

    repo = _repo()
    with_op = set()
    for m in load_modules(repo / "modules"):
        lab = m.path / "lab.py"
        if not lab.is_file():
            continue
        for node in ast.parse(lab.read_text(encoding="utf-8")).body:
            targets = node.targets if isinstance(node, ast.Assign) else []
            if any(isinstance(t, ast.Name) and t.id == "SCENE_OP" for t in targets):
                with_op.add(m.id)
    assert with_op == {"starburst", "pinhole"}
    assert set(reg.SCENE_OPS) == with_op
    assert all(reg.SCENE_OPS[i] is reg.LAB[i].SCENE_OP is reg.LAB[i].scene_op for i in with_op)
    assert hasattr(reg.LAB["scene_optics"], "scene_op") and "scene_optics" not in reg.SCENE_OPS
    src = (repo / "modules" / "scene_optics" / "lab.py").read_text(encoding="utf-8")
    for node in ast.walk(ast.parse(src)):
        if isinstance(node, (ast.Import, ast.ImportFrom)):
            names = [a.name for a in node.names] + [getattr(node, "module", None) or ""]
            assert not any("starburst" in n or "pinhole" in n for n in names), ast.dump(node)


def test_no_late_core_imports_in_modules():
    """No modules/*/lab.py and no modules/*/test_*.py imports nlglab.pack_creative or nlglab.pack_bake, not even
    in a function body; pack_creative no longer defines toner_spectra, toning_components and paper_density."""
    import ast

    from nlglab import pack_creative

    repo = _repo()
    banned = ("nlglab.pack_creative", "nlglab.pack_bake")
    bad = []
    for f in sorted(repo.glob("modules/*/lab.py")) + sorted(repo.glob("modules/*/test_*.py")):
        for node in ast.walk(ast.parse(f.read_text(encoding="utf-8"))):
            if isinstance(node, ast.Import):
                hits = [a.name for a in node.names if a.name in banned]
            elif isinstance(node, ast.ImportFrom):
                mod = node.module or ""
                hits = [mod] if mod in banned else [f"nlglab.{a.name}" for a in node.names
                                                    if mod == "nlglab" and f"nlglab.{a.name}" in banned]
            else:
                continue
            bad += [f"{f.relative_to(repo).as_posix()}:{node.lineno}: {h}" for h in hits]
    assert not bad, bad
    for name in ("toner_spectra", "toning_components", "paper_density"):
        assert not hasattr(pack_creative, name), name
